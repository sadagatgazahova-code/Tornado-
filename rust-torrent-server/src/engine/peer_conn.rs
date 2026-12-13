use crate::engine::manager::TorrentRuntime;
use crate::engine::scheduler::BlockRequest;
use crate::protocol::metainfo::TorrentMetainfo;
use crate::protocol::mse::{self, DynPeerReader, DynPeerWriter};
use crate::protocol::wire::{
    decode_pex_added_peers, ExtendedHandshake, Handshake, MetadataMessage, PeerMessage,
    LOCAL_EXT_UT_METADATA, LOCAL_EXT_UT_PEX, METADATA_PIECE_SIZE,
};
use librqbit_utp::UtpSocketUdp;
use std::collections::HashSet;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncRead, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::mpsc::error::TryRecvError;
use tokio::time::timeout;
use tracing::{debug, trace, warn};

const MAX_PIPELINE_DEPTH: usize = 250;
const PIPELINE_REFILL_BATCH: usize = 16;
const TCP_CONNECT_TIMEOUT: Duration = Duration::from_secs(4);
const UTP_CONNECT_TIMEOUT: Duration = Duration::from_secs(5);
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(4);
const READ_TIMEOUT: Duration = Duration::from_secs(25);
const STALLED_IN_FLIGHT_TIMEOUT: Duration = Duration::from_secs(10);
const INTERESTED_GRACE_PERIOD: Duration = Duration::from_secs(30);
const CHOKED_ROTATION_AGE: Duration = Duration::from_secs(90);

type ConnectedPeer = (DynPeerReader, DynPeerWriter, Handshake, bool);

/// Connects to an outgoing peer using Happy-Eyeballs racing across TCP and uTP (BEP 29 over UDP),
/// with adaptive Plaintext <-> MSE/PE encryption fallback. Loopback peers connect directly over
/// plain TCP so local test seeders succeed on the first accept.
///
/// Returns `true` if transport + BitTorrent handshake succeeded, or `false` if dialing failed.
pub async fn run_peer_session(
    addr: SocketAddr,
    runtime: Arc<TorrentRuntime>,
    peer_id: [u8; 20],
    listen_port: u16,
    utp: Option<Arc<UtpSocketUdp>>,
    dial_permit: Option<tokio::sync::OwnedSemaphorePermit>,
) -> bool {
    let our_hs = Handshake::new(runtime.info_hash, peer_id);

    let connected = if addr.ip().is_loopback() {
        connect_tcp_plain_only(addr, &our_hs).await
    } else {
        let tcp_fut = connect_tcp_adaptive(addr, &our_hs, &runtime);
        let utp_fut = async {
            let utp_sock = utp?;
            // 250ms Happy-Eyeballs stagger: reachable TCP peers win first with zero UDP overhead,
            // while NAT/firewalled peers immediately get reached via uTP without waiting for TCP timeout!
            tokio::time::sleep(Duration::from_millis(250)).await;
            connect_utp_adaptive(&utp_sock, addr, &our_hs, &runtime).await
        };
        tokio::pin!(tcp_fut);
        tokio::pin!(utp_fut);

        tokio::select! {
            res = &mut tcp_fut => match res {
                Some(conn) => Some(conn),
                None => utp_fut.await,
            },
            res = &mut utp_fut => match res {
                Some(conn) => Some(conn),
                None => tcp_fut.await,
            },
        }
    };

    let Some((reader, writer, remote_hs, is_utp)) = connected else {
        return false;
    };

    if remote_hs.info_hash != runtime.info_hash {
        return false;
    }

    runtime
        .register_peer_with_transport(addr, remote_hs.peer_id, is_utp)
        .await;
    // Handshake succeeded: release dial concurrency permit immediately so active peers can scale
    // freely up to `max_peers_per_torrent` while other peers keep dialing.
    drop(dial_permit);

    let res = run_peer_loop(reader, writer, addr, &runtime, remote_hs, listen_port).await;

    if let Err(e) = res {
        trace!("Peer {addr} disconnected: {e}");
    }
    runtime.unregister_peer(&addr).await;
    true
}

async fn finish_plain_handshake<S>(
    mut stream: S,
    our_hs: &Handshake,
    is_utp: bool,
) -> Option<ConnectedPeer>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    timeout(HANDSHAKE_TIMEOUT, our_hs.write_to(&mut stream))
        .await
        .ok()?
        .ok()?;

    let remote_hs = timeout(HANDSHAKE_TIMEOUT, Handshake::read_from(&mut stream))
        .await
        .ok()?
        .ok()?;

    if remote_hs.info_hash != our_hs.info_hash {
        return None;
    }

    let (rx, tx) = tokio::io::split(stream);
    Some((Box::new(rx), Box::new(tx), remote_hs, is_utp))
}

async fn finish_mse_handshake<S>(
    stream: S,
    our_hs: &Handshake,
    is_utp: bool,
) -> Option<ConnectedPeer>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let (r, w, hs, _encrypted) = timeout(
        HANDSHAKE_TIMEOUT,
        mse::outgoing_mse_handshake(stream, our_hs.info_hash, our_hs),
    )
    .await
    .ok()?
    .ok()?;
    Some((Box::new(r), Box::new(w), hs, is_utp))
}

async fn connect_tcp_plain_only(addr: SocketAddr, our_hs: &Handshake) -> Option<ConnectedPeer> {
    let stream = timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
        .await
        .ok()?
        .ok()?;
    let _ = stream.set_nodelay(true);
    finish_plain_handshake(stream, our_hs, false).await
}

async fn connect_tcp_adaptive(
    addr: SocketAddr,
    our_hs: &Handshake,
    runtime: &TorrentRuntime,
) -> Option<ConnectedPeer> {
    let stream = timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
        .await
        .ok()?
        .ok()?;
    let _ = stream.set_nodelay(true);

    if runtime.prefer_mse_first() {
        if let Some(conn) = finish_mse_handshake(stream, our_hs, false).await {
            return Some(conn);
        }
        let retry = timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
            .await
            .ok()?
            .ok()?;
        let _ = retry.set_nodelay(true);
        let conn = finish_plain_handshake(retry, our_hs, false).await?;
        runtime.record_plain_win();
        return Some(conn);
    }

    // Fast 1-RTT plaintext path (zero DH CPU overhead, zero libtorrent reconnect penalty).
    if let Some(conn) = finish_plain_handshake(stream, our_hs, false).await {
        runtime.record_plain_win();
        return Some(conn);
    }

    // TCP connected OK, but plaintext handshake was rejected (encryption-required peer or DPI):
    // immediately reconnect with MSE/PE encrypted handshake!
    let retry = timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
        .await
        .ok()?
        .ok()?;
    let _ = retry.set_nodelay(true);
    let conn = finish_mse_handshake(retry, our_hs, false).await?;
    runtime.record_mse_fallback_win();
    Some(conn)
}

async fn connect_utp_adaptive(
    utp: &Arc<UtpSocketUdp>,
    addr: SocketAddr,
    our_hs: &Handshake,
    runtime: &TorrentRuntime,
) -> Option<ConnectedPeer> {
    let stream = timeout(UTP_CONNECT_TIMEOUT, utp.connect(addr))
        .await
        .ok()?
        .ok()?;

    if runtime.prefer_mse_first() {
        if let Some(conn) = finish_mse_handshake(stream, our_hs, true).await {
            return Some(conn);
        }
        let retry = timeout(UTP_CONNECT_TIMEOUT, utp.connect(addr))
            .await
            .ok()?
            .ok()?;
        let conn = finish_plain_handshake(retry, our_hs, true).await?;
        runtime.record_plain_win();
        return Some(conn);
    }

    if let Some(conn) = finish_plain_handshake(stream, our_hs, true).await {
        runtime.record_plain_win();
        return Some(conn);
    }

    let retry = timeout(UTP_CONNECT_TIMEOUT, utp.connect(addr))
        .await
        .ok()?
        .ok()?;
    let conn = finish_mse_handshake(retry, our_hs, true).await?;
    runtime.record_mse_fallback_win();
    Some(conn)
}

/// Runs a BitTorrent peer session for an already-accepted incoming connection (plain or MSE/PE).
pub async fn run_incoming_peer_session(
    addr: SocketAddr,
    runtime: Arc<TorrentRuntime>,
    remote_hs: Handshake,
    peer_id: [u8; 20],
    listen_port: u16,
    reader: DynPeerReader,
    mut writer: DynPeerWriter,
) {
    if runtime.is_stopped_or_paused() {
        return;
    }
    if !runtime
        .try_register_incoming_peer(addr, remote_hs.peer_id)
        .await
    {
        return;
    }

    let our_hs = Handshake::new(runtime.info_hash, peer_id);
    if timeout(HANDSHAKE_TIMEOUT, our_hs.write_to(&mut writer))
        .await
        .ok()
        .and_then(|r| r.ok())
        .is_none()
    {
        runtime.unregister_peer(&addr).await;
        return;
    }

    let res = run_peer_loop(reader, writer, addr, &runtime, remote_hs, listen_port).await;
    if let Err(e) = res {
        trace!("Incoming peer {addr} disconnected: {e}");
    }
    runtime.unregister_peer(&addr).await;
}

/// Ensures the background frame reader task is aborted whenever `run_peer_loop` exits.
struct AbortOnDrop(tokio::task::JoinHandle<()>);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

struct PeerLoopState {
    peer_choking: bool,
    peer_interested: bool,
    peer_downloaded_bytes: u64,
    stall_strikes: u8,
    remote_ut_metadata_id: Option<u8>,
    remote_metadata_size: Option<usize>,
    requested_meta_pieces: HashSet<usize>,
    in_flight: HashSet<BlockRequest>,
    last_block_progress: Instant,
    buffered_bitfield: Option<Vec<u8>>,
    buffered_have_all: bool,
    buffered_haves: Vec<u32>,
}

async fn run_peer_loop(
    mut reader: DynPeerReader,
    mut writer: DynPeerWriter,
    addr: SocketAddr,
    runtime: &Arc<TorrentRuntime>,
    remote_hs: Handshake,
    listen_port: u16,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    // Dedicated cancel-safe reader task: `PeerMessage::read_from` performs multiple `read_exact`
    // calls, so running it in its own task ensures `tokio::select!` wakeups can NEVER drop a
    // BitTorrent frame mid-read and corrupt TCP/uTP/RC4 framing.
    let (msg_tx, mut msg_rx) = tokio::sync::mpsc::channel(512);
    let _reader_guard = AbortOnDrop(tokio::spawn(async move {
        loop {
            match PeerMessage::read_from(&mut reader).await {
                Ok(msg) => {
                    if msg_tx.send(Ok(msg)).await.is_err() {
                        break;
                    }
                }
                Err(e) => {
                    let _ = msg_tx.send(Err(e)).await;
                    break;
                }
            }
        }
    }));

    // Send BEP 10 Extended Handshake if remote supports extensions.
    // In stealth no-upload mode, omit `metadata_size` so peers don't request metadata upload from us,
    // while still advertising `ut_metadata` and `ut_pex` so we receive metadata & fresh peer lists.
    if remote_hs.supports_extensions() {
        let meta_size = if runtime.no_upload_enabled() {
            None
        } else {
            runtime.raw_info_size().await
        };
        let ext_payload = ExtendedHandshake::encode_ours(meta_size, listen_port);
        PeerMessage::Extended {
            ext_id: 0,
            payload: ext_payload,
        }
        .write_to(&mut writer)
        .await?;
    }

    // If we already have metainfo, send our initial piece availability.
    // In stealth no-upload mode, NEVER advertise downloaded pieces — send HaveNone (BEP 6) or nothing.
    let mut sent_bitfield = false;
    if runtime.has_metadata().await {
        if runtime.no_upload_enabled() {
            if remote_hs.supports_fast() {
                PeerMessage::HaveNone.write_to(&mut writer).await?;
            }
        } else if let Some(bf) = runtime.our_bitfield().await {
            if bf.iter().any(|&b| b != 0) {
                PeerMessage::Bitfield(bf).write_to(&mut writer).await?;
            } else if remote_hs.supports_fast() {
                PeerMessage::HaveNone.write_to(&mut writer).await?;
            }
        }
        sent_bitfield = true;
    }

    let connected_at = Instant::now();
    let mut am_interested = false;
    let mut idle_since: Option<Instant> = None;
    let mut last_keepalive = Instant::now();
    let mut st = PeerLoopState {
        peer_choking: true,
        peer_interested: false,
        peer_downloaded_bytes: 0,
        stall_strikes: 0,
        remote_ut_metadata_id: None,
        remote_metadata_size: None,
        requested_meta_pieces: HashSet::new(),
        in_flight: HashSet::new(),
        last_block_progress: Instant::now(),
        buffered_bitfield: None,
        buffered_have_all: false,
        buffered_haves: Vec::new(),
    };

    let mut pause_rx = runtime.state_watch.clone();
    let meta_notify = runtime.metadata_ready_notify.clone();
    let work_notify = runtime.work_notify.clone();
    let mut req_write_buf: Vec<u8> = Vec::with_capacity(MAX_PIPELINE_DEPTH * 17);

    loop {
        if runtime.is_stopped_or_paused() {
            break;
        }

        // Register & enable waiters BEFORE checking runtime state so concurrent
        // `notify_waiters()` calls (from live stream open/advance/metadata) can never be missed.
        let work_fut = work_notify.notified();
        tokio::pin!(work_fut);
        work_fut.as_mut().enable();

        let meta_fut = meta_notify.notified();
        tokio::pin!(meta_fut);
        meta_fut.as_mut().enable();

        let has_meta = runtime.has_metadata().await;

        // Apply any buffered bitfield/haves once metadata arrives
        if has_meta {
            if !sent_bitfield {
                if runtime.no_upload_enabled() {
                    if remote_hs.supports_fast() {
                        PeerMessage::HaveNone.write_to(&mut writer).await?;
                    }
                } else if let Some(bf) = runtime.our_bitfield().await {
                    if bf.iter().any(|&b| b != 0) {
                        PeerMessage::Bitfield(bf).write_to(&mut writer).await?;
                    } else if remote_hs.supports_fast() {
                        PeerMessage::HaveNone.write_to(&mut writer).await?;
                    }
                }
                sent_bitfield = true;
            }
            if let Some(bf) = st.buffered_bitfield.take() {
                runtime.peer_bitfield(addr, &bf).await;
            }
            if st.buffered_have_all {
                st.buffered_have_all = false;
                runtime.peer_have_all(addr).await;
            }
            if !st.buffered_haves.is_empty() {
                for p in st.buffered_haves.drain(..) {
                    runtime.peer_have(addr, p as usize).await;
                }
            }

            let needs_work = runtime.needs_any_piece().await;
            if needs_work {
                idle_since = None;
                if !am_interested {
                    PeerMessage::Interested.write_to(&mut writer).await?;
                    am_interested = true;
                }
            } else if am_interested && st.in_flight.is_empty() {
                // Keep our unchoked upload slot warm across momentary Range-request gaps (30s grace)
                let since = *idle_since.get_or_insert_with(Instant::now);
                if since.elapsed() >= INTERESTED_GRACE_PERIOD {
                    PeerMessage::NotInterested.write_to(&mut writer).await?;
                    am_interested = false;
                    idle_since = None;
                }
            }

            // Only rotate out a persistently choked 0-byte peer when we are ACTUALLY downloading
            // AND our active peer table is near capacity (>= 85% of max_peers_per_torrent).
            // Never evict live peers when we still have empty slots!
            if needs_work
                && st.peer_choking
                && st.peer_downloaded_bytes == 0
                && connected_at.elapsed() >= CHOKED_ROTATION_AGE
                && runtime.is_peer_pool_near_full().await
            {
                release_all_in_flight(runtime, &mut st.in_flight).await;
                return Ok(());
            }

            // Fill piece block request pipeline in a single coalesced write (20x fewer packets)
            if !st.peer_choking && needs_work {
                let headroom = MAX_PIPELINE_DEPTH.saturating_sub(st.in_flight.len());
                if st.in_flight.is_empty() || headroom >= PIPELINE_REFILL_BATCH {
                    let was_empty = st.in_flight.is_empty();
                    let reqs = runtime
                        .next_block_requests(&addr, &st.in_flight, headroom)
                        .await;
                    if !reqs.is_empty() {
                        req_write_buf.clear();
                        for req in reqs {
                            let encoded = PeerMessage::Request {
                                index: req.piece,
                                begin: req.begin,
                                length: req.length,
                            }
                            .encode();
                            req_write_buf.extend_from_slice(&encoded);
                            st.in_flight.insert(req);
                        }
                        writer.write_all(&req_write_buf).await?;
                        if was_empty && !st.in_flight.is_empty() {
                            st.last_block_progress = Instant::now();
                        }
                    }
                }
            }
        } else {
            // Still missing Magnet metadata: request up to 8 BEP 9 metadata pieces in parallel
            if let (Some(ext_id), Some(total_sz)) =
                (st.remote_ut_metadata_id, st.remote_metadata_size)
            {
                let missing = runtime
                    .next_missing_metadata_pieces(total_sz, &st.requested_meta_pieces, 8)
                    .await;
                for piece_idx in missing {
                    let req = MetadataMessage::Request { piece: piece_idx };
                    PeerMessage::Extended {
                        ext_id,
                        payload: req.encode(),
                    }
                    .write_to(&mut writer)
                    .await?;
                    st.requested_meta_pieces.insert(piece_idx);
                }
            }
        }

        // Periodic KeepAlive every 45s to keep warm peer sockets alive during zero-disk idle
        if last_keepalive.elapsed() >= Duration::from_secs(45) {
            PeerMessage::KeepAlive.write_to(&mut writer).await?;
            last_keepalive = Instant::now();
        }

        // Release stalled in-flight requests after 10s without progress; allow 1 recovery strike
        // before disconnecting so fast seeders aren't dropped on transient congestion.
        if !st.in_flight.is_empty() && st.last_block_progress.elapsed() >= STALLED_IN_FLIGHT_TIMEOUT
        {
            release_all_in_flight(runtime, &mut st.in_flight).await;
            st.stall_strikes += 1;
            if st.stall_strikes >= 2 {
                return Ok(());
            }
            st.last_block_progress = Instant::now();
        }

        let wait_limit = if st.in_flight.is_empty() {
            READ_TIMEOUT
        } else {
            STALLED_IN_FLIGHT_TIMEOUT
                .saturating_sub(st.last_block_progress.elapsed())
                .max(Duration::from_millis(250))
        };

        // Wait for next incoming message (cancel-safe mpsc recv!), on-demand stream wake,
        // metadata arrival, or pause/stop.
        let first_msg = tokio::select! {
            _ = pause_rx.changed() => {
                if runtime.is_stopped_or_paused() {
                    break;
                }
                continue;
            }
            _ = meta_fut, if !sent_bitfield => {
                continue;
            }
            _ = work_fut, if has_meta => {
                continue;
            }
            read_res = timeout(wait_limit, msg_rx.recv()) => {
                match read_res {
                    Ok(Some(Ok(m))) => m,
                    Ok(Some(Err(e))) => {
                        release_all_in_flight(runtime, &mut st.in_flight).await;
                        return Err(Box::new(e));
                    }
                    Ok(None) => {
                        release_all_in_flight(runtime, &mut st.in_flight).await;
                        return Ok(());
                    }
                    Err(_) => {
                        if !st.in_flight.is_empty() {
                            release_all_in_flight(runtime, &mut st.in_flight).await;
                            st.stall_strikes += 1;
                            if st.stall_strikes >= 2 {
                                return Ok(());
                            }
                            st.last_block_progress = Instant::now();
                            continue;
                        }
                        PeerMessage::KeepAlive.write_to(&mut writer).await?;
                        last_keepalive = Instant::now();
                        continue;
                    }
                }
            }
        };

        handle_peer_message(first_msg, addr, runtime, &remote_hs, &mut writer, &mut st).await?;

        // Drain up to 31 additional already-buffered messages before refilling pipeline,
        // slashing global RwLock acquisitions and outgoing syscall rate by >10x at high speeds!
        for _ in 0..31 {
            match msg_rx.try_recv() {
                Ok(Ok(next_msg)) => {
                    handle_peer_message(next_msg, addr, runtime, &remote_hs, &mut writer, &mut st)
                        .await?;
                }
                Ok(Err(e)) => {
                    release_all_in_flight(runtime, &mut st.in_flight).await;
                    return Err(Box::new(e));
                }
                Err(TryRecvError::Disconnected) => {
                    release_all_in_flight(runtime, &mut st.in_flight).await;
                    return Ok(());
                }
                Err(TryRecvError::Empty) => break,
            }
        }
    }

    release_all_in_flight(runtime, &mut st.in_flight).await;
    Ok(())
}

async fn handle_peer_message(
    msg: PeerMessage,
    addr: SocketAddr,
    runtime: &Arc<TorrentRuntime>,
    remote_hs: &Handshake,
    writer: &mut DynPeerWriter,
    st: &mut PeerLoopState,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    match msg {
        PeerMessage::KeepAlive => {}
        PeerMessage::Choke => {
            st.peer_choking = true;
            release_all_in_flight(runtime, &mut st.in_flight).await;
        }
        PeerMessage::Unchoke => {
            st.peer_choking = false;
        }
        PeerMessage::Interested => {
            st.peer_interested = true;
            // Stealth zero-upload mode: never unchoke leechers so we spend 0 B/s uploading.
            if !runtime.no_upload_enabled() {
                PeerMessage::Unchoke.write_to(writer).await?;
            }
        }
        PeerMessage::NotInterested => {
            st.peer_interested = false;
        }
        PeerMessage::Bitfield(bits) => {
            if runtime.has_metadata().await {
                runtime.peer_bitfield(addr, &bits).await;
            } else {
                st.buffered_bitfield = Some(bits);
            }
        }
        PeerMessage::HaveAll => {
            if runtime.has_metadata().await {
                runtime.peer_have_all(addr).await;
            } else {
                st.buffered_have_all = true;
            }
        }
        PeerMessage::HaveNone => {}
        PeerMessage::Have(piece_idx) => {
            if runtime.has_metadata().await {
                runtime.peer_have(addr, piece_idx as usize).await;
            } else {
                st.buffered_haves.push(piece_idx);
            }
        }
        PeerMessage::Piece {
            index,
            begin,
            block,
        } => {
            st.last_block_progress = Instant::now();
            st.stall_strikes = 0;
            st.peer_downloaded_bytes += block.len() as u64;
            let req = BlockRequest {
                piece: index,
                begin,
                length: block.len() as u32,
            };
            st.in_flight.remove(&req);
            runtime
                .on_block_received(addr, index as usize, begin, &block)
                .await;
        }
        PeerMessage::RejectRequest {
            index,
            begin,
            length,
        } => {
            let req = BlockRequest {
                piece: index,
                begin,
                length,
            };
            st.in_flight.remove(&req);
            runtime.release_block_request(req).await;
        }
        PeerMessage::Request {
            index,
            begin,
            length,
        } => {
            if runtime.no_upload_enabled() {
                // Never upload piece blocks in stealth zero-upload mode.
                if remote_hs.supports_fast() {
                    PeerMessage::RejectRequest {
                        index,
                        begin,
                        length,
                    }
                    .write_to(writer)
                    .await?;
                }
            } else if st.peer_interested && length <= 64 * 1024 {
                if let Some(block) = runtime
                    .read_verified_slice(index as usize, begin, length)
                    .await
                {
                    let len = block.len() as u64;
                    PeerMessage::Piece {
                        index,
                        begin,
                        block,
                    }
                    .write_to(writer)
                    .await?;
                    runtime.record_uploaded(addr, len).await;
                }
            }
        }
        PeerMessage::Extended { ext_id, payload } => {
            if ext_id == 0 {
                if let Ok(ext) = ExtendedHandshake::decode(&payload) {
                    st.remote_ut_metadata_id = ext.ut_metadata_id;
                    st.remote_metadata_size = ext.metadata_size;
                    if let Some(client) = ext.client_version {
                        runtime.set_peer_client(addr, client).await;
                    }
                    debug!(
                        "Peer {addr} ext handshake: ut_metadata={:?}, meta_size={:?}",
                        st.remote_ut_metadata_id, st.remote_metadata_size
                    );
                }
            } else if ext_id == LOCAL_EXT_UT_METADATA {
                if let Ok(meta_msg) = MetadataMessage::decode(&payload) {
                    match meta_msg {
                        MetadataMessage::Data {
                            piece,
                            total_size,
                            data,
                        } => {
                            let eff_total = if total_size > 0 {
                                total_size
                            } else {
                                st.remote_metadata_size.unwrap_or(0)
                            };
                            if eff_total > 0 {
                                if let Some(raw_info) = runtime
                                    .record_metadata_piece(piece, eff_total, data)
                                    .await
                                {
                                    match TorrentMetainfo::from_info_bytes(
                                        &raw_info,
                                        Some(runtime.info_hash),
                                    ) {
                                        Ok(meta) => {
                                            runtime.install_metadata(meta).await;
                                        }
                                        Err(e) => {
                                            warn!("Invalid Magnet metadata hash from {addr}: {e}");
                                            runtime.reset_metadata_assembler().await;
                                            st.requested_meta_pieces.clear();
                                        }
                                    }
                                }
                            }
                        }
                        MetadataMessage::Request { piece } => {
                            if let Some(remote_id) = st.remote_ut_metadata_id {
                                if runtime.no_upload_enabled() {
                                    let rej = MetadataMessage::Reject { piece };
                                    PeerMessage::Extended {
                                        ext_id: remote_id,
                                        payload: rej.encode(),
                                    }
                                    .write_to(writer)
                                    .await?;
                                } else if let Some((total, chunk)) =
                                    runtime.get_metadata_piece(piece).await
                                {
                                    let resp = MetadataMessage::Data {
                                        piece,
                                        total_size: total,
                                        data: chunk,
                                    };
                                    PeerMessage::Extended {
                                        ext_id: remote_id,
                                        payload: resp.encode(),
                                    }
                                    .write_to(writer)
                                    .await?;
                                } else {
                                    let rej = MetadataMessage::Reject { piece };
                                    PeerMessage::Extended {
                                        ext_id: remote_id,
                                        payload: rej.encode(),
                                    }
                                    .write_to(writer)
                                    .await?;
                                }
                            }
                        }
                        MetadataMessage::Reject { piece } => {
                            st.requested_meta_pieces.remove(&piece);
                        }
                    }
                }
            } else if ext_id == LOCAL_EXT_UT_PEX {
                if let Ok(new_peers) = decode_pex_added_peers(&payload) {
                    runtime.add_discovered_peers(new_peers).await;
                }
            }
        }
        PeerMessage::Cancel { .. }
        | PeerMessage::Port(_)
        | PeerMessage::SuggestPiece(_)
        | PeerMessage::AllowedFast(_) => {}
    }
    Ok(())
}

async fn release_all_in_flight(
    runtime: &Arc<TorrentRuntime>,
    in_flight: &mut HashSet<BlockRequest>,
) {
    for req in in_flight.drain() {
        runtime.release_block_request(req).await;
    }
}

/// Helper: total number of 16 KiB metadata pieces for a given `metadata_size`.
pub fn metadata_piece_count(total_size: usize) -> usize {
    total_size.div_ceil(METADATA_PIECE_SIZE)
}
