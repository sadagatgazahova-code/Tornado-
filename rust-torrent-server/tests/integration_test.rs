use magflow_server::engine::manager::{TorrentManager, TorrentStatus};
use magflow_server::protocol::metainfo::build_single_file_info_bytes;
use magflow_server::protocol::wire::{
    ExtendedHandshake, Handshake, MetadataMessage, PeerMessage, LOCAL_EXT_UT_METADATA,
    METADATA_PIECE_SIZE,
};
use magflow_server::server::api::{build_router, AppState};
use std::net::SocketAddr;
use std::time::Duration;
use tokio::net::TcpListener;

/// Spawns a real BitTorrent seeder peer on localhost that speaks BEP 3 + BEP 10 + BEP 9 (`ut_metadata`)
/// and serves both the metadata and every 16 KiB piece block of `payload`.
async fn spawn_local_seeder(
    raw_info: Vec<u8>,
    info_hash: [u8; 20],
    payload: Vec<u8>,
    piece_length: u32,
) -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();

    tokio::spawn(async move {
        let Ok((mut stream, _)) = listener.accept().await else {
            return;
        };

        let remote_hs = Handshake::read_from(&mut stream).await.unwrap();
        assert_eq!(remote_hs.info_hash, info_hash);

        let seeder_id = *b"-SEED01-123456789012";
        Handshake::new(info_hash, seeder_id)
            .write_to(&mut stream)
            .await
            .unwrap();

        // Send BEP 10 extended handshake advertising metadata_size & ut_metadata
        let ext_hs = ExtendedHandshake::encode_ours(Some(raw_info.len()), addr.port());
        PeerMessage::Extended {
            ext_id: 0,
            payload: ext_hs,
        }
        .write_to(&mut stream)
        .await
        .unwrap();

        // Send full bitfield (we have all pieces)
        let piece_count = payload.len().div_ceil(piece_length as usize);
        let mut bf = vec![0u8; piece_count.div_ceil(8)];
        for i in 0..piece_count {
            bf[i / 8] |= 1 << (7 - (i % 8));
        }
        PeerMessage::Bitfield(bf).write_to(&mut stream).await.unwrap();

        let mut peer_ut_metadata_id: u8 = LOCAL_EXT_UT_METADATA;

        while let Ok(msg) = PeerMessage::read_from(&mut stream).await {
            match msg {
                PeerMessage::Extended { ext_id, payload: p } => {
                    if ext_id == 0 {
                        if let Ok(ext) = ExtendedHandshake::decode(&p) {
                            if let Some(id) = ext.ut_metadata_id {
                                peer_ut_metadata_id = id;
                            }
                        }
                    } else if ext_id == LOCAL_EXT_UT_METADATA {
                        if let Ok(MetadataMessage::Request { piece }) = MetadataMessage::decode(&p) {
                            let start = piece * METADATA_PIECE_SIZE;
                            let end = (start + METADATA_PIECE_SIZE).min(raw_info.len());
                            let resp = MetadataMessage::Data {
                                piece,
                                total_size: raw_info.len(),
                                data: raw_info[start..end].to_vec(),
                            };
                            PeerMessage::Extended {
                                ext_id: peer_ut_metadata_id,
                                payload: resp.encode(),
                            }
                            .write_to(&mut stream)
                            .await
                            .unwrap();
                        }
                    }
                }
                PeerMessage::Interested => {
                    PeerMessage::Unchoke.write_to(&mut stream).await.unwrap();
                }
                PeerMessage::Request {
                    index,
                    begin,
                    length,
                } => {
                    let global_start = (index as usize) * (piece_length as usize) + (begin as usize);
                    let global_end = (global_start + (length as usize)).min(payload.len());
                    PeerMessage::Piece {
                        index,
                        begin,
                        block: payload[global_start..global_end].to_vec(),
                    }
                    .write_to(&mut stream)
                    .await
                    .unwrap();
                }
                _ => {}
            }
        }
    });

    addr
}

#[tokio::test]
async fn end_to_end_magnet_metadata_download_and_http_range_transfer() {
    // 1. Build a deterministic 96 KiB test payload across 3 pieces (32 KiB each)
    let piece_length = 32 * 1024u32;
    let payload: Vec<u8> = (0..(96 * 1024)).map(|i| ((i * 31 + 7) % 251) as u8).collect();
    let (raw_info, info_hash) = build_single_file_info_bytes("sample_video.mp4", &payload, piece_length);
    let info_hash_hex = hex::encode(info_hash);

    // 2. Start local BitTorrent seeder peer
    let seeder_addr = spawn_local_seeder(raw_info, info_hash, payload.clone(), piece_length).await;

    // 3. Start TorrentManager & HTTP Transfer Server with Bearer Token auth
    let tmp = tempfile::tempdir().unwrap();
    let manager = TorrentManager::new(tmp.path().to_path_buf(), 0, false)
        .await
        .unwrap();
    let token = "super-secret-ios-token".to_string();
    let app = build_router(AppState {
        manager: manager.clone(),
        api_token: Some(token.clone()),
    });

    let http_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let http_addr = http_listener.local_addr().unwrap();
    tokio::spawn(async move {
        axum::serve(http_listener, app).await.unwrap();
    });

    let client = reqwest::Client::new();
    let base = format!("http://{http_addr}");

    // 4. Verify auth middleware rejects unauthenticated requests
    let unauth = client.get(format!("{base}/api/health")).send().await.unwrap();
    assert_eq!(unauth.status(), reqwest::StatusCode::UNAUTHORIZED);

    // 5. Submit Magnet URI with direct seeder hint (x.pe)
    let magnet_uri = format!("magnet:?xt=urn:btih:{info_hash_hex}&dn=PendingName&x.pe={seeder_addr}");
    let add_resp = client
        .post(format!("{base}/api/torrents/magnet"))
        .bearer_auth(&token)
        .json(&serde_json::json!({
            "magnet_uri": magnet_uri,
            "sequential": true
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(add_resp.status(), reqwest::StatusCode::CREATED);

    // 6. Wait for BEP 9 ut_metadata + full BitTorrent piece download + SHA-1 verification
    let mut completed = false;
    for _ in 0..80 {
        tokio::time::sleep(Duration::from_millis(100)).await;
        if let Some(rt) = manager.get_runtime(&info_hash_hex).await {
            let s = rt.summary().await;
            if s.status == TorrentStatus::Seeding && s.progress >= 0.9999 {
                assert_eq!(s.name, "sample_video.mp4");
                assert_eq!(s.total_bytes, payload.len() as u64);
                completed = true;
                break;
            }
        }
    }
    assert!(completed, "Magnet download did not resolve & complete in time");

    // 7. Verify full file HTTP download matches original payload byte-for-byte
    let dl_full = client
        .get(format!("{base}/api/torrents/{info_hash_hex}/files/0/download"))
        .bearer_auth(&token)
        .send()
        .await
        .unwrap();
    assert_eq!(dl_full.status(), reqwest::StatusCode::OK);
    assert_eq!(
        dl_full.headers().get("accept-ranges").unwrap().to_str().unwrap(),
        "bytes"
    );
    let full_bytes = dl_full.bytes().await.unwrap();
    assert_eq!(full_bytes.as_ref(), payload.as_slice());

    // 8. Verify HTTP 206 Partial Content byte range transfer (for iPhone background resume & multi-chunk)
    let dl_range = client
        .get(format!("{base}/api/torrents/{info_hash_hex}/files/0/download?token={token}"))
        .header("Range", "bytes=1024-5119")
        .send()
        .await
        .unwrap();
    assert_eq!(dl_range.status(), reqwest::StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        dl_range.headers().get("content-range").unwrap().to_str().unwrap(),
        format!("bytes 1024-5119/{}", payload.len())
    );
    let slice_bytes = dl_range.bytes().await.unwrap();
    assert_eq!(slice_bytes.as_ref(), &payload[1024..5120]);

    // 9. Verify streaming ZIP archive endpoint produces a valid PKZIP stream
    let zip_resp = client
        .get(format!("{base}/api/torrents/{info_hash_hex}/archive"))
        .bearer_auth(&token)
        .send()
        .await
        .unwrap();
    assert_eq!(zip_resp.status(), reqwest::StatusCode::OK);
    let zip_bytes = zip_resp.bytes().await.unwrap();
    assert!(zip_bytes.starts_with(b"PK\x03\x04"), "ZIP local header signature missing");
    assert!(
        zip_bytes.windows(4).any(|w| w == b"PK\x05\x06"),
        "ZIP End of Central Directory signature missing"
    );
}
