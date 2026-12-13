use crate::engine::manager::TorrentRuntime;
use crate::engine::scheduler::BlockRequest;
use crate::protocol::metainfo::TorrentMetainfo;
use crate::protocol::mse::{self, PeerReadHalf, PeerWriteHalf};
use crate::protocol::wire::{
    decode_pex_added_peers, ExtendedHandshake, Handshake, MetadataMessage, PeerMessage,
    LOCAL_EXT_UT_METADATA, LOCAL_EXT_UT_PEX, METADATA_PIECE_SIZE,
};
use std::collections::HashSet;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tracing::{debug, trace, warn};

const MAX_PIPELINE_DEPTH: usize = 160;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(5);
const READ_TIMEOUT: Duration = Duration::from_secs(25);
const STALLED_IN_FLIGHT_TIMEOUT: Duration = Duration::from_secs(10);
const INTERESTED_GRACE_PERIOD: Duration = Duration::from_secs(15);
const CHOKED_ROTATION_AGE: Duration = Duration::from_secs(35);

/// Connects to an outgoing peer using MSE/PE encryption first (for remote peers) with instant
/// fallback to plaintext BitTorrent handshake. Loopback peers use plaintext directly so local
/// test seeders succeed on the first accept.
///
/// Returns `true` if TCP + BitTorrent handshake succeeded, or `false` if dialing/handshake failed.
pub async fn run_peer_session(
    addr: SocketAddr,
    runtime: Arc<TorrentRuntime>,
    peer_id: [u8; 20],
    listen_port: u16,
    dial_permit: Option<tokio::sync::OwnedSemaphorePermit>,
) -> bool {
    let our_hs = Handshake::new(runtime.info_hash, peer_id);

    let (reader, writer, remote_hs) = if addr.ip().is_loopback() {
        let Some(conn) = connect_plain(addr, &our_hs).await else {
            return false;
        };
        conn
    } else {
        // Step 1: Connect TCP once; if unreachable/timed out, do not waste time on a second dial.
        let Ok(Ok(stream)) = timeout(CONNECT_TIMEOUT, TcpStream::connect(addr)).await else {
            return false;
        };
        let _ = stream.set_nodelay(true);

        // Step 2: Prefer MSE/PE encrypted handshake (unlocks encryption-required peers & defeats DPI).
        match timeout(
            CONNECT_TIMEOUT,
            mse::outgoing_mse_handshake(stream, runtime.info_hash, &our_hs),
        )
        .await
        {
            Ok(Ok((r, w, hs, _encrypted))) => (r, w, hs),
            _ => {
                // Peer rejected MSE/PE or only speaks plaintext: immediately retry with plain TCP.
                let Some(conn) = connect_plain(addr, &our_hs).await else {
                    return false;
                };
                conn
            }
        }
    };

    if remote_hs.info_hash != runtime.info_hash {
        return false;
    }

    runtime.register_peer(addr, remote_hs.peer_id).await;
    // Handshake succeeded: release dial concurrency permit immediately so up to max_peers_per_torrent
    // connections can remain active while other peers continue dialing.
    drop(dial_permit);

    let res = run_peer_loop(reader, writer, addr, &runtime, remote_hs, listen_port).await;

    if let Err(e) = res {
        trace!("Peer {addr} disconnected: {e}");
    }
    runtime.unregister_peer(&addr).await;
    true
}

async fn connect_plain(
    addr: SocketAddr,
    our_hs: &Handshake,
) -> Option<(PeerReadHalf, PeerWriteHalf, Handshake)> {
    let Ok(Ok(mut stream)) = timeout(CONNECT_TIMEOUT, TcpStream::connect(addr)).await else {
        return None;
    };
    let _ = stream.set_nodelay(true);

    timeout(CONNECT_TIMEOUT, our_hs.write_to(&mut stream))
        .await
        .ok()?
        .ok()?;

    let remote_hs = timeout(CONNECT_TIMEOUT, Handshake::read_from(&mut stream))
        .await
        .ok()?
        .ok()?;

    if remote_hs.info_hash != our_hs.info_hash {
        return None;
    }

    let (rx, tx) = stream.into_split();
    Some((PeerReadHalf::plain(rx), PeerWriteHalf::plain(tx), remote_hs))
}

/// Runs a BitTorrent peer session for an already-accepted incoming TCP connection (plain or MSE/PE).
pub async fn run_incoming_peer_session(
    addr: SocketAddr,
    runtime: Arc<TorrentRuntime>,
    remote_hs: Handshake,
    peer_id: [u8; 20],
    listen_port: u16,
    reader: PeerReadHalf,
    mut writer: PeerWriteHalf,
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
    if timeout(CONNECT_TIMEOUT, our_hs.write_to(&mut writer))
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

/// Ensures the background TCP frame reader task is aborted whenever `run_peer_loop` exits.
struct AbortOnDrop(tokio::task::JoinHandle<()>);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

async fn run_peer_loop(
    mut reader: PeerReadHalf,
    mut writer: PeerWriteHalf,
    addr: SocketAddr,
    runtime: &Arc<TorrentRuntime>,
    remote_hs: Handshake,
    listen_port: u16,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    // Dedicated cancel-safe reader task: `PeerMessage::read_from` performs multiple `read_exact`
    // calls, so running it in its own task ensures `tokio::select!` wakeups can NEVER drop a
    // BitTorrent frame mid-read and corrupt TCP/RC4 framing.
    let (msg_tx, mut msg_rx) = tokio::sync::mpsc::channel(256);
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
    let mut peer_choking = true;
    let mut am_interested = false;
    let mut peer_interested = false;
    let mut peer_downloaded_bytes: u64 = 0;
    let mut idle_since: Option<Instant> = None;
    let mut stall_strikes: u8 = 0;
    let mut remote_ut_metadata_id: Option<u8> = None;
    let mut remote_metadata_size: Option<usize> = None;
    let mut requested_meta_pieces: HashSet<usize> = HashSet::new();
    let mut in_flight: HashSet<BlockRequest> = HashSet::new();
    let mut last_keepalive = Instant::now();
    let mut last_block_progress = Instant::now();
    let mut buffered_bitfield: Option<Vec<u8>> = None;
    let mut buffered_have_all = false;
    let mut buffered_haves: Vec<u32> = Vec::new();

    let mut pause_rx = runtime.state_watch.clone();
    let meta_notify = runtime.metadata_ready_notify.clone();
    let work_notify = runtime.work_notify.clone();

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
            if let Some(bf) = buffered_bitfield.take() {
                runtime.peer_bitfield(addr, &bf).await;
            }
            if buffered_have_all {
                buffered_have_all = false;
                runtime.peer_have_all(addr).await;
            }
            if !buffered_haves.is_empty() {
                for p in buffered_haves.drain(..) {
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
            } else if am_interested && in_flight.is_empty() {
                // Keep our unchoked upload slot warm across momentary Range-request gaps (15s grace)
                let since = *idle_since.get_or_insert_with(Instant::now);
                if since.elapsed() >= INTERESTED_GRACE_PERIOD {
                    PeerMessage::NotInterested.write_to(&mut writer).await?;
                    am_interested = false;
                    idle_since = None;
                }
            }

            // Rotate out persistently choked peers that delivered 0 bytes when plenty of fresh
            // peers wait in the pool, freeing slots for real seeders.
            if peer_choking
                && peer_downloaded_bytes == 0
                && connected_at.elapsed() >= CHOKED_ROTATION_AGE
                && runtime.has_many_known_peers().await
            {
                release_all_in_flight(runtime, &mut in_flight).await;
                return Ok(());
            }

            // Fill piece block request pipeline if unchoked and client stream needs pieces
            if !peer_choking && needs_work {
                let was_empty = in_flight.is_empty();
                let headroom = MAX_PIPELINE_DEPTH.saturating_sub(in_flight.len());
                if headroom > 0 {
                    let reqs = runtime
                        .next_block_requests(&addr, &in_flight, headroom)
                        .await;
                    for req in reqs {
                        PeerMessage::Request {
                            index: req.piece,
                            begin: req.begin,
                            length: req.length,
                        }
                        .write_to(&mut writer)
                        .await?;
                        in_flight.insert(req);
                    }
                    if was_empty && !in_flight.is_empty() {
                        last_block_progress = Instant::now();
                    }
                }
            }
        } else {
            // Still missing Magnet metadata: request up to 8 BEP 9 metadata pieces in parallel
            if let (Some(ext_id), Some(total_sz)) = (remote_ut_metadata_id, remote_metadata_size) {
                let missing = runtime
                    .next_missing_metadata_pieces(total_sz, &requested_meta_pieces, 8)
                    .await;
                for piece_idx in missing {
                    let req = MetadataMessage::Request { piece: piece_idx };
                    PeerMessage::Extended {
                        ext_id,
                        payload: req.encode(),
                    }
                    .write_to(&mut writer)
                    .await?;
                    requested_meta_pieces.insert(piece_idx);
                }
            }
        }

        // Periodic KeepAlive every 60s to keep warm peer sockets alive during zero-disk idle
        if last_keepalive.elapsed() >= Duration::from_secs(60) {
            PeerMessage::KeepAlive.write_to(&mut writer).await?;
            last_keepalive = Instant::now();
        }

        // Release stalled in-flight requests after 10s without progress; allow 1 recovery strike
        // before disconnecting so fast seeders aren't dropped on transient congestion.
        if !in_flight.is_empty() && last_block_progress.elapsed() >= STALLED_IN_FLIGHT_TIMEOUT {
            release_all_in_flight(runtime, &mut in_flight).await;
            stall_strikes += 1;
            if stall_strikes >= 2 {
                return Ok(());
            }
            last_block_progress = Instant::now();
        }

        let wait_limit = if in_flight.is_empty() {
            READ_TIMEOUT
        } else {
            STALLED_IN_FLIGHT_TIMEOUT
                .saturating_sub(last_block_progress.elapsed())
                .max(Duration::from_millis(250))
        };

        // Wait for next incoming message (cancel-safe mpsc recv!), on-demand stream wake,
        // metadata arrival, or pause/stop.
        let msg = tokio::select! {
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
                        release_all_in_flight(runtime, &mut in_flight).await;
                        return Err(Box::new(e));
                    }
                    Ok(None) => {
                        release_all_in_flight(runtime, &mut in_flight).await;
                        return Ok(());
                    }
                    Err(_) => {
                        if !in_flight.is_empty() {
                            release_all_in_flight(runtime, &mut in_flight).await;
                            stall_strikes += 1;
                            if stall_strikes >= 2 {
                                return Ok(());
                            }
                            last_block_progress = Instant::now();
                            continue;
                        }
                        PeerMessage::KeepAlive.write_to(&mut writer).await?;
                        last_keepalive = Instant::now();
                        continue;
                    }
                }
            }
        };

        match msg {
            PeerMessage::KeepAlive => {}
            PeerMessage::Choke => {
                peer_choking = true;
                release_all_in_flight(runtime, &mut in_flight).await;
            }
            PeerMessage::Unchoke => {
                peer_choking = false;
            }
            PeerMessage::Interested => {
                peer_interested = true;
                // Stealth zero-upload mode: never unchoke leechers so we spend 0 B/s uploading.
                if !runtime.no_upload_enabled() {
                    PeerMessage::Unchoke.write_to(&mut writer).await?;
                }
            }
            PeerMessage::NotInterested => {
                peer_interested = false;
            }
            PeerMessage::Bitfield(bits) => {
                if runtime.has_metadata().await {
                    runtime.peer_bitfield(addr, &bits).await;
                } else {
                    buffered_bitfield = Some(bits);
                }
            }
            PeerMessage::HaveAll => {
                if runtime.has_metadata().await {
                    runtime.peer_have_all(addr).await;
                } else {
                    buffered_have_all = true;
                }
            }
            PeerMessage::HaveNone => {}
            PeerMessage::Have(piece_idx) => {
                if runtime.has_metadata().await {
                    runtime.peer_have(addr, piece_idx as usize).await;
                } else {
                    buffered_haves.push(piece_idx);
                }
            }
            PeerMessage::Piece { index, begin, block } => {
                last_block_progress = Instant::now();
                stall_strikes = 0;
                peer_downloaded_bytes += block.len() as u64;
                let req = BlockRequest {
                    piece: index,
                    begin,
                    length: block.len() as u32,
                };
                in_flight.remove(&req);
                runtime.on_block_received(addr, index as usize, begin, &block).await;
            }
            PeerMessage::RejectRequest { index, begin, length } => {
                let req = BlockRequest {
                    piece: index,
                    begin,
                    length,
                };
                in_flight.remove(&req);
                runtime.release_block_request(req).await;
            }
            PeerMessage::Request { index, begin, length } => {
                if runtime.no_upload_enabled() {
                    // Never upload piece blocks in stealth zero-upload mode.
                    if remote_hs.supports_fast() {
                        PeerMessage::RejectRequest {
                            index,
                            begin,
                            length,
                        }
                        .write_to(&mut writer)
                        .await?;
                    }
                } else if peer_interested && length <= 64 * 1024 {
                    if let Some(block) = runtime
                        .read_verified_slice(index as usize, begin, length)
                        .await
                    {
                        let len = block.len() as u64;
                        PeerMessage::Piece { index, begin, block }
                            .write_to(&mut writer)
                            .await?;
                        runtime.record_uploaded(addr, len).await;
                    }
                }
            }
            PeerMessage::Extended { ext_id, payload } => {
                if ext_id == 0 {
                    if let Ok(ext) = ExtendedHandshake::decode(&payload) {
                        remote_ut_metadata_id = ext.ut_metadata_id;
                        remote_metadata_size = ext.metadata_size;
                        if let Some(client) = ext.client_version {
                            runtime.set_peer_client(addr, client).await;
                        }
                        debug!(
                            "Peer {addr} ext handshake: ut_metadata={:?}, meta_size={:?}",
                            remote_ut_metadata_id, remote_metadata_size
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
                                    remote_metadata_size.unwrap_or(0)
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
                                                requested_meta_pieces.clear();
                                            }
                                        }
                                    }
                                }
                            }
                            MetadataMessage::Request { piece } => {
                                if let Some(remote_id) = remote_ut_metadata_id {
                                    if runtime.no_upload_enabled() {
                                        let rej = MetadataMessage::Reject { piece };
                                        PeerMessage::Extended {
                                            ext_id: remote_id,
                                            payload: rej.encode(),
                                        }
                                        .write_to(&mut writer)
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
                                        .write_to(&mut writer)
                                        .await?;
                                    } else {
                                        let rej = MetadataMessage::Reject { piece };
                                        PeerMessage::Extended {
                                            ext_id: remote_id,
                                            payload: rej.encode(),
                                        }
                                        .write_to(&mut writer)
                                        .await?;
                                    }
                                }
                            }
                            MetadataMessage::Reject { piece } => {
                                requested_meta_pieces.remove(&piece);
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
    }

    release_all_in_flight(runtime, &mut in_flight).await;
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
