use crate::engine::manager::{
    ServerSettings, StreamGuard, TorrentEvent, TorrentManager, TorrentRuntime, TorrentSummary,
};
use crate::protocol::magnet::MagnetLink;
use crate::server::zip_stream::stream_zip_archive;
use axum::body::Body;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{Multipart, Path, Query, State};
use axum::http::{header, HeaderMap, HeaderValue, Request, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, patch, post};
use axum::{Json, Router};
use bytes::Bytes;
use futures_util::stream;
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use std::time::Duration;
use tower_http::cors::CorsLayer;

#[derive(Clone)]
pub struct AppState {
    pub manager: Arc<TorrentManager>,
    pub api_token: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct HealthResponse {
    pub status: &'static str,
    pub version: &'static str,
    pub uptime_secs: u64,
    pub dht_nodes: usize,
    pub active_torrents: usize,
    pub total_download_bps: u64,
    pub total_upload_bps: u64,
    pub download_dir: String,
    pub free_disk_bytes: u64,
    pub zero_disk_mode: bool,
    pub ram_cache_used_bytes: u64,
    pub ram_cache_limit_bytes: u64,
    pub active_streams: usize,
}

#[derive(Debug, Deserialize)]
pub struct AddMagnetPayload {
    pub magnet_uri: String,
    pub sequential: Option<bool>,
    pub selected_files: Option<Vec<usize>>,
    pub auto_start: Option<bool>,
}

#[derive(Debug, Deserialize)]
pub struct InspectMagnetPayload {
    pub magnet_uri: String,
}

#[derive(Debug, Serialize)]
pub struct TorrentCreatedResponse {
    pub torrent: TorrentSummary,
}

#[derive(Debug, Deserialize)]
pub struct UpdateTorrentPayload {
    pub sequential: Option<bool>,
    pub selected_files: Option<Vec<usize>>,
}

#[derive(Debug, Deserialize)]
pub struct AddTrackersPayload {
    pub trackers: Option<Vec<String>>,
    pub peers: Option<Vec<String>>,
}

#[derive(Debug, Deserialize, Default)]
pub struct PrewarmPayload {
    pub file_index: Option<usize>,
}

#[derive(Debug, Deserialize)]
pub struct DeleteQuery {
    pub delete_files: Option<bool>,
}

#[derive(Debug, Deserialize)]
pub struct DownloadQuery {
    pub inline: Option<u8>,
    pub token: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct TokenQuery {
    pub token: Option<String>,
}

pub fn build_router(state: AppState) -> Router {
    let protected = Router::new()
        .route("/api/health", get(health_handler))
        .route("/api/inspect-magnet", post(inspect_magnet_handler))
        .route("/api/torrents", get(list_torrents_handler))
        .route("/api/torrents/magnet", post(add_magnet_handler))
        .route("/api/torrents/file", post(add_torrent_file_handler))
        .route(
            "/api/torrents/:id",
            get(get_torrent_detail_handler).delete(delete_torrent_handler),
        )
        .route("/api/torrents/:id/pause", post(pause_torrent_handler))
        .route("/api/torrents/:id/resume", post(resume_torrent_handler))
        .route("/api/torrents/:id/recheck", post(recheck_torrent_handler))
        .route("/api/torrents/:id/reannounce", post(reannounce_torrent_handler))
        .route("/api/torrents/:id/prewarm", post(prewarm_torrent_handler))
        .route("/api/torrents/:id/purge-cache", post(purge_cache_handler))
        .route("/api/torrents/:id/trackers", post(add_trackers_handler))
        .route(
            "/api/torrents/:id/settings",
            patch(update_torrent_settings_handler),
        )
        .route(
            "/api/torrents/:id/files/:file_index/download",
            get(download_file_handler).head(head_file_handler),
        )
        .route("/api/torrents/:id/playlist.m3u", get(playlist_m3u_handler))
        .route("/api/torrents/:id/archive", get(download_archive_handler))
        .route(
            "/api/settings",
            get(get_settings_handler).patch(update_settings_handler),
        )
        .route("/ws/events", get(ws_events_handler))
        .layer(middleware::from_fn_with_state(state.clone(), auth_middleware));

    Router::new()
        .merge(protected)
        .layer(CorsLayer::permissive())
        .with_state(state)
}

async fn auth_middleware(
    State(state): State<AppState>,
    req: Request<Body>,
    next: Next,
) -> Response {
    let Some(expected) = &state.api_token else {
        return next.run(req).await;
    };
    if expected.is_empty() {
        return next.run(req).await;
    }

    // 1. Check Authorization: Bearer <token>
    let header_ok = req
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .map(|tok| constant_time_eq(tok.as_bytes(), expected.as_bytes()))
        .unwrap_or(false);

    if header_ok {
        return next.run(req).await;
    }

    // 2. Fallback: ?token=<token> (needed by iOS/Android video players, M3U playlists & WebSocket URLs)
    let query_ok = req
        .uri()
        .query()
        .and_then(|q| {
            q.split('&')
                .find_map(|kv| kv.strip_prefix("token="))
                .and_then(|v| urlencoding::decode(v).ok())
        })
        .map(|tok| constant_time_eq(tok.as_bytes(), expected.as_bytes()))
        .unwrap_or(false);

    if query_ok {
        return next.run(req).await;
    }

    (
        StatusCode::UNAUTHORIZED,
        Json(serde_json::json!({ "error": "Unauthorized: invalid or missing Bearer token" })),
    )
        .into_response()
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

async fn health_handler(State(state): State<AppState>) -> Json<HealthResponse> {
    let torrents = state.manager.list_torrents().await;
    let settings = state.manager.settings().await;
    let total_download_bps = torrents.iter().map(|t| t.download_bps).sum();
    let total_upload_bps = torrents.iter().map(|t| t.upload_bps).sum();
    let ram_cache_used_bytes = torrents.iter().map(|t| t.ram_cache_used_bytes).sum();
    let active_streams = torrents.iter().map(|t| t.active_streams).sum();
    let ram_cache_limit_bytes = (settings.ram_cache_mb as u64) * 1024 * 1024;

    Json(HealthResponse {
        status: "ok",
        version: env!("CARGO_PKG_VERSION"),
        uptime_secs: state.manager.uptime_secs(),
        dht_nodes: state.manager.dht_node_count().await,
        active_torrents: torrents.len(),
        total_download_bps,
        total_upload_bps,
        download_dir: "RAM (Zero-Disk Relay)".to_string(),
        free_disk_bytes: 0,
        zero_disk_mode: true,
        ram_cache_used_bytes,
        ram_cache_limit_bytes,
        active_streams,
    })
}

async fn inspect_magnet_handler(Json(payload): Json<InspectMagnetPayload>) -> Response {
    match MagnetLink::parse(&payload.magnet_uri) {
        Ok(parsed) => Json(parsed).into_response(),
        Err(e) => (
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({ "error": e.to_string() })),
        )
            .into_response(),
    }
}

async fn list_torrents_handler(State(state): State<AppState>) -> Json<Vec<TorrentSummary>> {
    Json(state.manager.list_torrents().await)
}

async fn add_magnet_handler(
    State(state): State<AppState>,
    Json(payload): Json<AddMagnetPayload>,
) -> Response {
    match state
        .manager
        .add_magnet(
            &payload.magnet_uri,
            payload.sequential,
            payload.selected_files,
            payload.auto_start.unwrap_or(true),
        )
        .await
    {
        Ok(torrent) => (StatusCode::CREATED, Json(TorrentCreatedResponse { torrent })).into_response(),
        Err(msg) => (
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({ "error": msg })),
        )
            .into_response(),
    }
}

async fn add_torrent_file_handler(
    State(state): State<AppState>,
    mut multipart: Multipart,
) -> Response {
    let mut torrent_bytes: Option<Vec<u8>> = None;
    let mut sequential: Option<bool> = None;

    while let Ok(Some(field)) = multipart.next_field().await {
        let name = field.name().unwrap_or("").to_string();
        if name == "file" || name == "torrent" {
            if let Ok(bytes) = field.bytes().await {
                torrent_bytes = Some(bytes.to_vec());
            }
        } else if name == "sequential" {
            if let Ok(text) = field.text().await {
                sequential = Some(text == "true" || text == "1");
            }
        }
    }

    let Some(bytes) = torrent_bytes else {
        return (
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({ "error": "Missing multipart 'file' field with .torrent data" })),
        )
            .into_response();
    };

    match state
        .manager
        .add_torrent_bytes(&bytes, sequential, None, true)
        .await
    {
        Ok(torrent) => (StatusCode::CREATED, Json(TorrentCreatedResponse { torrent })).into_response(),
        Err(msg) => (
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({ "error": msg })),
        )
            .into_response(),
    }
}

async fn get_torrent_detail_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    match state.manager.get_runtime(&id).await {
        Some(rt) => Json(rt.detail().await).into_response(),
        None => (
            StatusCode::NOT_FOUND,
            Json(serde_json::json!({ "error": "Torrent not found" })),
        )
            .into_response(),
    }
}

async fn pause_torrent_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    if state.manager.pause(&id).await {
        Json(serde_json::json!({ "ok": true })).into_response()
    } else {
        StatusCode::NOT_FOUND.into_response()
    }
}

async fn resume_torrent_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    if state.manager.resume(&id).await {
        Json(serde_json::json!({ "ok": true })).into_response()
    } else {
        StatusCode::NOT_FOUND.into_response()
    }
}

async fn recheck_torrent_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    if state.manager.recheck(&id).await {
        Json(serde_json::json!({ "ok": true })).into_response()
    } else {
        StatusCode::NOT_FOUND.into_response()
    }
}

async fn reannounce_torrent_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    if state.manager.reannounce(&id).await {
        Json(serde_json::json!({ "ok": true })).into_response()
    } else {
        StatusCode::NOT_FOUND.into_response()
    }
}

async fn prewarm_torrent_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Bytes,
) -> Response {
    let file_index = serde_json::from_slice::<PrewarmPayload>(&body)
        .ok()
        .and_then(|p| p.file_index);
    match state.manager.prewarm_file(&id, file_index).await {
        Some((idx, pieces)) => Json(serde_json::json!({
            "ok": true,
            "file_index": idx,
            "prewarmed_pieces": pieces
        }))
        .into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn purge_cache_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    match state.manager.purge_cache(&id).await {
        Some(freed_bytes) => Json(serde_json::json!({
            "ok": true,
            "freed_bytes": freed_bytes
        }))
        .into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn add_trackers_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Json(payload): Json<AddTrackersPayload>,
) -> Response {
    match state
        .manager
        .add_trackers_or_peers(
            &id,
            payload.trackers.unwrap_or_default(),
            payload.peers.unwrap_or_default(),
        )
        .await
    {
        Some((added_trackers, added_peers)) => Json(serde_json::json!({
            "ok": true,
            "added_trackers": added_trackers,
            "added_peers": added_peers
        }))
        .into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn update_torrent_settings_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Json(payload): Json<UpdateTorrentPayload>,
) -> Response {
    match state
        .manager
        .update_torrent_settings(&id, payload.sequential, payload.selected_files)
        .await
    {
        Some(detail) => Json(serde_json::json!({ "torrent": detail })).into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn delete_torrent_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Query(q): Query<DeleteQuery>,
) -> Response {
    if state
        .manager
        .remove(&id, q.delete_files.unwrap_or(false))
        .await
    {
        Json(serde_json::json!({ "ok": true })).into_response()
    } else {
        StatusCode::NOT_FOUND.into_response()
    }
}

struct RelayStreamState {
    runtime: Arc<TorrentRuntime>,
    guard: StreamGuard,
    piece_length: u64,
    cursor: u64,
    global_end: u64,
    current_piece: Option<(usize, Arc<Vec<u8>>)>,
    prev_piece_to_release: Option<usize>,
    first_chunk_sent: bool,
}

/// Instant zero-wait HTTP HEAD handler so ExoPlayer / VLC / MX probes learn `Content-Length`,
/// `Accept-Ranges: bytes`, and `Content-Type` in <1 ms without blocking on piece 0.
async fn head_file_handler(
    State(state): State<AppState>,
    Path((id, file_index)): Path<(String, usize)>,
) -> Response {
    let Some(rt) = state.manager.get_runtime(&id).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some(file) = rt.file_stream_info(file_index).await else {
        return StatusCode::CONFLICT.into_response();
    };
    let mime = mime_guess::from_path(&file.name)
        .first_or_octet_stream()
        .to_string();
    let etag = format!("\"{id}-{file_index}-{}\"", file.length);
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, mime)
        .header(header::CONTENT_LENGTH, file.length.to_string())
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::ETAG, etag)
        .header(header::CACHE_CONTROL, "no-store")
        .body(Body::empty())
        .unwrap()
}

/// Zero-Disk Live Stream Relay (`200 OK` / `206 Partial Content`):
/// Streams verified BitTorrent pieces directly from swarm peers through a bounded RAM ring buffer
/// straight to the client phone/player. Supports instant seek for video players, 4-stream parallel
/// Range downloads, and `?inline=1` for native video/audio playback.
async fn download_file_handler(
    State(state): State<AppState>,
    Path((id, file_index)): Path<(String, usize)>,
    Query(query): Query<DownloadQuery>,
    headers: HeaderMap,
) -> Response {
    let Some(rt) = state.manager.get_runtime(&id).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some(file) = rt.file_stream_info(file_index).await else {
        return (
            StatusCode::CONFLICT,
            Json(serde_json::json!({ "error": "Torrent metadata not resolved yet" })),
        )
            .into_response();
    };

    let actual_len = file.length;
    if actual_len == 0 {
        return Response::builder()
            .status(StatusCode::OK)
            .header(header::CONTENT_LENGTH, "0")
            .header(header::ACCEPT_RANGES, "bytes")
            .body(Body::empty())
            .unwrap();
    }

    let range_header = headers.get(header::RANGE).and_then(|v| v.to_str().ok());

    let (status, start, end) = if let Some(rh) = range_header {
        match parse_byte_range(rh, actual_len) {
            Some((s, e)) => (StatusCode::PARTIAL_CONTENT, s, e),
            None => {
                return Response::builder()
                    .status(StatusCode::RANGE_NOT_SATISFIABLE)
                    .header(header::CONTENT_RANGE, format!("bytes */{actual_len}"))
                    .body(Body::empty())
                    .unwrap();
            }
        }
    } else {
        (StatusCode::OK, 0, actual_len - 1)
    };

    let remaining = end - start + 1;
    let global_start = file.global_offset + start;
    let global_end = file.global_offset + end;
    let piece_len = file.piece_length.max(1);
    let start_piece = (global_start / piece_len) as usize;
    let end_piece = (global_end / piece_len) as usize;

    // For video/audio files starting at offset 0, hint the tail piece too (MP4 moov atom / MKV cues)
    let tail_hint = if file.is_media && start == 0 && end_piece > start_piece {
        Some(end_piece)
    } else {
        None
    };

    let guard = rt.open_stream(start_piece, end_piece, tail_hint).await;

    let mime = mime_guess::from_path(&file.name)
        .first_or_octet_stream()
        .to_string();
    let encoded_name = urlencoding::encode(&file.name);
    let safe_ascii = file
        .name
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_') {
                c
            } else {
                '_'
            }
        })
        .collect::<String>();
    let disp_kind = if query.inline == Some(1) {
        "inline"
    } else {
        "attachment"
    };
    let disposition =
        format!("{disp_kind}; filename=\"{safe_ascii}\"; filename*=UTF-8''{encoded_name}");
    let etag = format!("\"{id}-{file_index}-{actual_len}\"");

    let initial_state = RelayStreamState {
        runtime: rt,
        guard,
        piece_length: piece_len,
        cursor: global_start,
        global_end,
        current_piece: None,
        prev_piece_to_release: None,
        first_chunk_sent: false,
    };

    let chunk_stream = stream::unfold(initial_state, |mut st| async move {
        if st.cursor > st.global_end {
            return None;
        }
        let piece_idx = (st.cursor / st.piece_length) as usize;

        let need_fetch = st
            .current_piece
            .as_ref()
            .map(|(idx, _)| *idx != piece_idx)
            .unwrap_or(true);

        if need_fetch {
            let prev = st.current_piece.take().map(|(idx, _)| idx).or(st.prev_piece_to_release.take());
            match st
                .runtime
                .read_piece_for_stream(st.guard.stream_id, piece_idx, prev, Duration::from_secs(90))
                .await
            {
                Ok(data) => {
                    st.current_piece = Some((piece_idx, data));
                }
                Err(e) => {
                    return Some((
                        Err(std::io::Error::new(std::io::ErrorKind::TimedOut, e)),
                        RelayStreamState {
                            cursor: st.global_end + 1,
                            ..st
                        },
                    ));
                }
            }
        }

        let Some((_, ref piece_arc)) = st.current_piece else {
            return None;
        };

        let piece_base = (piece_idx as u64) * st.piece_length;
        let offset_in_piece = (st.cursor - piece_base) as usize;
        let avail_in_piece = piece_arc.len().saturating_sub(offset_in_piece);
        let remaining_in_req = (st.global_end - st.cursor + 1) as usize;
        let chunk_cap = if st.first_chunk_sent { 256 * 1024 } else { 64 * 1024 };
        let to_send = avail_in_piece.min(remaining_in_req).min(chunk_cap);

        if to_send == 0 {
            return None;
        }

        let chunk = Bytes::copy_from_slice(&piece_arc[offset_in_piece..offset_in_piece + to_send]);
        st.first_chunk_sent = true;
        st.cursor += to_send as u64;
        if offset_in_piece + to_send >= piece_arc.len() {
            st.prev_piece_to_release = Some(piece_idx);
            st.current_piece = None;
        }

        Some((Ok::<Bytes, std::io::Error>(chunk), st))
    });

    let mut builder = Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, mime)
        .header(header::CONTENT_LENGTH, remaining.to_string())
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::ETAG, etag)
        .header(header::CACHE_CONTROL, "no-store")
        .header("X-Accel-Buffering", "no")
        .header(header::CONTENT_DISPOSITION, disposition);

    if status == StatusCode::PARTIAL_CONTENT {
        builder = builder.header(
            header::CONTENT_RANGE,
            format!("bytes {start}-{end}/{actual_len}"),
        );
    }

    builder.body(Body::from_stream(chunk_stream)).unwrap()
}

/// Generates an authenticated `.m3u` playlist of direct inline stream URLs for VLC / Infuse / MX Player.
async fn playlist_m3u_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
    headers: HeaderMap,
) -> Response {
    let Some(rt) = state.manager.get_runtime(&id).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some((name, all_files)) = rt.all_files_descriptors().await else {
        return (
            StatusCode::CONFLICT,
            Json(serde_json::json!({ "error": "Torrent metadata not resolved yet" })),
        )
            .into_response();
    };

    let media_files: Vec<_> = all_files.iter().filter(|f| f.is_media).collect();
    let targets: Vec<_> = if media_files.is_empty() {
        all_files.iter().collect()
    } else {
        media_files
    };

    let scheme = headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("http");
    let host = headers
        .get(header::HOST)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("localhost:8080");

    let token_suffix = state
        .api_token
        .as_deref()
        .filter(|t| !t.is_empty())
        .map(|t| format!("&token={}", urlencoding::encode(t)))
        .unwrap_or_default();

    let mut m3u = String::from("#EXTM3U\n");
    for f in targets {
        m3u.push_str(&format!("#EXTINF:-1,{}\n", f.name));
        m3u.push_str(&format!(
            "{scheme}://{host}/api/torrents/{id}/files/{}/download?inline=1{token_suffix}\n",
            f.index
        ));
    }

    let playlist_name = format!("{name}.m3u");
    let encoded_name = urlencoding::encode(&playlist_name);
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "audio/x-mpegurl; charset=utf-8")
        .header(
            header::CONTENT_DISPOSITION,
            format!("inline; filename*=UTF-8''{encoded_name}"),
        )
        .body(Body::from(m3u))
        .unwrap()
}

/// Streams all selected files of a torrent directly from BitTorrent peers through RAM as a single ZIP.
async fn download_archive_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    let Some(rt) = state.manager.get_runtime(&id).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some((name, files)) = rt.selected_files_for_archive().await else {
        return (
            StatusCode::CONFLICT,
            Json(serde_json::json!({ "error": "Torrent metadata not resolved yet" })),
        )
            .into_response();
    };
    if files.is_empty() {
        return (
            StatusCode::CONFLICT,
            Json(serde_json::json!({ "error": "No selected files to archive" })),
        )
            .into_response();
    }

    let rx = stream_zip_archive(rt, files);
    let body_stream = stream::unfold(rx, |mut rx| async move {
        rx.recv().await.map(|item| (item, rx))
    });

    let zip_name = format!("{name}.zip");
    let encoded_name = urlencoding::encode(&zip_name);
    let disposition = format!("attachment; filename*=UTF-8''{encoded_name}");

    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, HeaderValue::from_static("application/zip"))
        .header(header::CONTENT_DISPOSITION, disposition)
        .body(Body::from_stream(body_stream))
        .unwrap()
}

async fn get_settings_handler(State(state): State<AppState>) -> Json<ServerSettings> {
    Json(state.manager.settings().await)
}

async fn update_settings_handler(
    State(state): State<AppState>,
    Json(payload): Json<ServerSettings>,
) -> Json<ServerSettings> {
    Json(state.manager.update_settings(payload).await)
}

async fn ws_events_handler(
    ws: WebSocketUpgrade,
    State(state): State<AppState>,
    Query(_q): Query<TokenQuery>,
) -> Response {
    ws.on_upgrade(move |socket| handle_ws_connection(socket, state))
}

async fn handle_ws_connection(mut socket: WebSocket, state: AppState) {
    let initial = TorrentEvent::Snapshot {
        torrents: state.manager.list_torrents().await,
    };
    if let Ok(json) = serde_json::to_string(&initial) {
        if socket.send(Message::Text(json)).await.is_err() {
            return;
        }
    }

    let mut rx = state.manager.subscribe();
    loop {
        tokio::select! {
            ev = rx.recv() => {
                match ev {
                    Ok(event) => {
                        if let Ok(json) = serde_json::to_string(&event) {
                            if socket.send(Message::Text(json)).await.is_err() {
                                break;
                            }
                        }
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                    Err(_) => break,
                }
            }
            incoming = socket.recv() => {
                match incoming {
                    Some(Ok(Message::Ping(p))) => {
                        let _ = socket.send(Message::Pong(p)).await;
                    }
                    Some(Ok(Message::Close(_))) | None => break,
                    _ => {}
                }
            }
        }
    }
}

pub fn parse_byte_range(header_val: &str, total_len: u64) -> Option<(u64, u64)> {
    let spec = header_val.strip_prefix("bytes=")?;
    let first_range = spec.split(',').next()?.trim();
    let (start_s, end_s) = first_range.split_once('-')?;

    if start_s.is_empty() {
        let suffix = end_s.parse::<u64>().ok()?;
        if suffix == 0 {
            return None;
        }
        let start = total_len.saturating_sub(suffix);
        Some((start, total_len - 1))
    } else {
        let start = start_s.parse::<u64>().ok()?;
        if start >= total_len {
            return None;
        }
        let end = if end_s.is_empty() {
            total_len - 1
        } else {
            end_s.parse::<u64>().ok()?.min(total_len - 1)
        };
        if start > end {
            return None;
        }
        Some((start, end))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_standard_http_byte_ranges() {
        assert_eq!(parse_byte_range("bytes=0-99", 1000), Some((0, 99)));
        assert_eq!(parse_byte_range("bytes=500-", 1000), Some((500, 999)));
        assert_eq!(parse_byte_range("bytes=-100", 1000), Some((900, 999)));
        assert_eq!(parse_byte_range("bytes=1000-1005", 1000), None);
        assert_eq!(parse_byte_range("bytes=500-200", 1000), None);
    }
}
