use crate::engine::manager::TorrentRuntime;
use crate::engine::scheduler::BlockRequest;
use crate::protocol::metainfo::TorrentMetainfo;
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

const MAX_PIPELINE_DEPTH: usize = 24;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(7);
const READ_TIMEOUT: Duration = Duration::from_secs(45);

/// Runs the full BitTorrent Peer Wire + BEP 10 + BEP 9 (`ut_metadata`) + BEP 11 (`ut_pex`)
/// session for a single peer connection.
pub async fn run_peer_session(
    addr: SocketAddr,
    runtime: Arc<TorrentRuntime>,
    peer_id: [u8; 20],
    listen_port: u16,
) {
    let Ok(Ok(mut stream)) = timeout(CONNECT_TIMEOUT, TcpStream::connect(addr)).await else {
        return;
    };
    let _ = stream.set_nodelay(true);

    // 1. BitTorrent Handshake
    let our_hs = Handshake::new(runtime.info_hash, peer_id);
    if timeout(CONNECT_TIMEOUT, our_hs.write_to(&mut stream))
        .await
        .ok()
        .and_then(|r| r.ok())
        .is_none()
    {
        return;
    }

    let remote_hs = match timeout(CONNECT_TIMEOUT, Handshake::read_from(&mut stream)).await {
        Ok(Ok(hs)) => hs,
        _ => return,
    };

    if remote_hs.info_hash != runtime.info_hash {
        return;
    }

    runtime.register_peer(addr, remote_hs.peer_id).await;

    let res = run_peer_loop(
        &mut stream,
        addr,
        &runtime,
        remote_hs,
        listen_port,
    )
    .await;

    if let Err(e) = res {
        trace!("Peer {addr} disconnected: {e}");
    }
    runtime.unregister_peer(&addr).await;
}

async fn run_peer_loop(
    stream: &mut TcpStream,
    addr: SocketAddr,
    runtime: &Arc<TorrentRuntime>,
    remote_hs: Handshake,
    listen_port: u16,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    // Send BEP 10 Extended Handshake if remote supports extensions
    if remote_hs.supports_extensions() {
        let meta_size = runtime.raw_info_size().await;
        let ext_payload = ExtendedHandshake::encode_ours(meta_size, listen_port);
        PeerMessage::Extended {
            ext_id: 0,
            payload: ext_payload,
        }
        .write_to(stream)
        .await?;
    }

    // If we already have metainfo, send our bitfield right away
    let mut sent_bitfield = false;
    if let Some(bf) = runtime.our_bitfield().await {
        if bf.iter().any(|&b| b != 0) {
            PeerMessage::Bitfield(bf).write_to(stream).await?;
        } else if remote_hs.supports_fast() {
            PeerMessage::HaveNone.write_to(stream).await?;
        }
        sent_bitfield = true;
    }

    let mut peer_choking = true;
    let mut am_interested = false;
    let mut peer_interested = false;
    let mut remote_ut_metadata_id: Option<u8> = None;
    let mut remote_metadata_size: Option<usize> = None;
    let mut requested_meta_pieces: HashSet<usize> = HashSet::new();
    let mut in_flight: HashSet<BlockRequest> = HashSet::new();
    let mut last_keepalive = Instant::now();
    let mut buffered_bitfield: Option<Vec<u8>> = None;
    let mut buffered_have_all = false;
    let mut buffered_haves: Vec<u32> = Vec::new();

    let mut pause_rx = runtime.state_watch.clone();
    let meta_notify = runtime.metadata_ready_notify.clone();

    loop {
        if runtime.is_stopped_or_paused() {
            break;
        }

        // Apply any buffered bitfield/haves once metadata arrives
        if runtime.has_metadata().await {
            if !sent_bitfield {
                if let Some(bf) = runtime.our_bitfield().await {
                    if bf.iter().any(|&b| b != 0) {
                        PeerMessage::Bitfield(bf).write_to(stream).await?;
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
            if !am_interested && !runtime.is_complete().await {
                PeerMessage::Interested.write_to(stream).await?;
                am_interested = true;
            }
        }

        // If we are still missing Magnet metadata and peer supports BEP 9, request metadata pieces
        if !runtime.has_metadata().await {
            if let (Some(ext_id), Some(total_sz)) = (remote_ut_metadata_id, remote_metadata_size) {
                let missing = runtime
                    .next_missing_metadata_pieces(total_sz, &requested_meta_pieces, 4)
                    .await;
                for piece_idx in missing {
                    let req = MetadataMessage::Request { piece: piece_idx };
                    PeerMessage::Extended {
                        ext_id,
                        payload: req.encode(),
                    }
                    .write_to(stream)
                    .await?;
                    requested_meta_pieces.insert(piece_idx);
                }
            }
        }

        // Fill piece block request pipeline if unchoked and we have metadata
        if !peer_choking && runtime.has_metadata().await && !runtime.is_complete().await {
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
                    .write_to(stream)
                    .await?;
                    in_flight.insert(req);
                }
            }
        }

        // Periodic KeepAlive every 60s
        if last_keepalive.elapsed() >= Duration::from_secs(60) {
            PeerMessage::KeepAlive.write_to(stream).await?;
            last_keepalive = Instant::now();
        }

        // Wait for next incoming message, metadata arrival, or pause/stop signal
        let msg = tokio::select! {
            _ = pause_rx.changed() => {
                if runtime.is_stopped_or_paused() {
                    break;
                }
                continue;
            }
            _ = meta_notify.notified(), if !sent_bitfield => {
                continue;
            }
            read_res = timeout(READ_TIMEOUT, PeerMessage::read_from(stream)) => {
                match read_res {
                    Ok(Ok(m)) => m,
                    Ok(Err(e)) => {
                        release_all_in_flight(runtime, &mut in_flight).await;
                        return Err(Box::new(e));
                    }
                    Err(_) => {
                        // Read timeout: release stale in-flight requests and send KeepAlive
                        release_all_in_flight(runtime, &mut in_flight).await;
                        PeerMessage::KeepAlive.write_to(stream).await?;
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
                // Unchoke peers so we can seed/reciprocate
                PeerMessage::Unchoke.write_to(stream).await?;
            }
            PeerMessage::NotInterested => {
                peer_interested = false;
            }
            PeerMessage::Bitfield(bits) => {
                if runtime.has_metadata().await {
                    runtime.peer_bitfield(addr, &bits).await;
                    if !am_interested && !runtime.is_complete().await {
                        PeerMessage::Interested.write_to(stream).await?;
                        am_interested = true;
                    }
                } else {
                    buffered_bitfield = Some(bits);
                }
            }
            PeerMessage::HaveAll => {
                if runtime.has_metadata().await {
                    runtime.peer_have_all(addr).await;
                    if !am_interested && !runtime.is_complete().await {
                        PeerMessage::Interested.write_to(stream).await?;
                        am_interested = true;
                    }
                } else {
                    buffered_have_all = true;
                }
            }
            PeerMessage::HaveNone => {}
            PeerMessage::Have(piece_idx) => {
                if runtime.has_metadata().await {
                    runtime.peer_have(addr, piece_idx as usize).await;
                    if !am_interested && !runtime.is_complete().await {
                        PeerMessage::Interested.write_to(stream).await?;
                        am_interested = true;
                    }
                } else {
                    buffered_haves.push(piece_idx);
                }
            }
            PeerMessage::Piece { index, begin, block } => {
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
                if peer_interested && length <= 64 * 1024 {
                    if let Some(block) = runtime.read_verified_slice(index as usize, begin, length).await {
                        let len = block.len() as u64;
                        PeerMessage::Piece { index, begin, block }
                            .write_to(stream)
                            .await?;
                        runtime.record_uploaded(addr, len).await;
                    }
                }
            }
            PeerMessage::Extended { ext_id, payload } => {
                if ext_id == 0 {
                    // BEP 10 Extended Handshake from remote peer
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
                                    if let Some((total, chunk)) = runtime.get_metadata_piece(piece).await {
                                        let resp = MetadataMessage::Data {
                                            piece,
                                            total_size: total,
                                            data: chunk,
                                        };
                                        PeerMessage::Extended {
                                            ext_id: remote_id,
                                            payload: resp.encode(),
                                        }
                                        .write_to(stream)
                                        .await?;
                                    } else {
                                        let rej = MetadataMessage::Reject { piece };
                                        PeerMessage::Extended {
                                            ext_id: remote_id,
                                            payload: rej.encode(),
                                        }
                                        .write_to(stream)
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
