use crate::engine::manager::{ServerSettings, TorrentEvent, TorrentManager, TorrentSummary};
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
use tokio::fs::File;
use tokio::io::{AsyncReadExt, AsyncSeekExt, SeekFrom};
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
}

#[derive(Debug, Deserialize)]
pub struct AddMagnetPayload {
    pub magnet_uri: String,
    pub sequential: Option<bool>,
    pub selected_files: Option<Vec<usize>>,
    pub auto_start: Option<bool>,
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
pub struct DeleteQuery {
    pub delete_files: Option<bool>,
}

#[derive(Debug, Deserialize)]
pub struct TokenQuery {
    pub token: Option<String>,
}

pub fn build_router(state: AppState) -> Router {
    let protected = Router::new()
        .route("/api/health", get(health_handler))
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
        .route(
            "/api/torrents/:id/settings",
            patch(update_torrent_settings_handler),
        )
        .route(
            "/api/torrents/:id/files/:file_index/download",
            get(download_file_handler),
        )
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

    // 2. Fallback: ?token=<token> (needed by iOS background URLSession & WebSocket URLs)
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
    let total_download_bps = torrents.iter().map(|t| t.download_bps).sum();
    let total_upload_bps = torrents.iter().map(|t| t.upload_bps).sum();
    let free_disk_bytes = get_free_disk_bytes(&state.manager.download_dir);

    Json(HealthResponse {
        status: "ok",
        version: env!("CARGO_PKG_VERSION"),
        uptime_secs: state.manager.uptime_secs(),
        dht_nodes: state.manager.dht_node_count().await,
        active_torrents: torrents.len(),
        total_download_bps,
        total_upload_bps,
        download_dir: state.manager.download_dir.display().to_string(),
        free_disk_bytes,
    })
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

/// High-speed HTTP Range (`206 Partial Content` / `200 OK`) file transfer directly to iPhone.
/// Streams in 256 KiB async chunks with `Accept-Ranges: bytes`, `ETag`, and UTF-8 `Content-Disposition`
/// so iOS `URLSessionDownloadTask` supports background downloading, resume, and multi-chunk acceleration.
async fn download_file_handler(
    State(state): State<AppState>,
    Path((id, file_index)): Path<(String, usize)>,
    headers: HeaderMap,
) -> Response {
    let Some(rt) = state.manager.get_runtime(&id).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some((abs_path, file_name, expected_len)) = rt.file_disk_path(file_index).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Ok(mut file) = File::open(&abs_path).await else {
        return (
            StatusCode::NOT_FOUND,
            Json(serde_json::json!({ "error": "File not yet written to disk" })),
        )
            .into_response();
    };
    let actual_len = file
        .metadata()
        .await
        .map(|m| m.len())
        .unwrap_or(expected_len);

    if actual_len == 0 {
        return Response::builder()
            .status(StatusCode::OK)
            .header(header::CONTENT_LENGTH, "0")
            .body(Body::empty())
            .unwrap();
    }

    let range_header = headers
        .get(header::RANGE)
        .and_then(|v| v.to_str().ok());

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

    if start > 0 && file.seek(SeekFrom::Start(start)).await.is_err() {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    }

    let remaining = end - start + 1;
    let mime = mime_guess::from_path(&file_name)
        .first_or_octet_stream()
        .to_string();
    let encoded_name = urlencoding::encode(&file_name);
    let safe_ascii = file_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_') { c } else { '_' })
        .collect::<String>();
    let disposition = format!(
        "attachment; filename=\"{safe_ascii}\"; filename*=UTF-8''{encoded_name}"
    );
    let etag = format!("\"{id}-{file_index}-{actual_len}\"");

    // Stream 256 KiB chunks asynchronously
    let chunk_stream = stream::unfold((file, remaining), |(mut f, mut rem)| async move {
        if rem == 0 {
            return None;
        }
        let to_read = (rem as usize).min(256 * 1024);
        let mut buf = vec![0u8; to_read];
        match f.read(&mut buf).await {
            Ok(0) => None,
            Ok(n) => {
                buf.truncate(n);
                rem -= n as u64;
                Some((Ok::<Bytes, std::io::Error>(Bytes::from(buf)), (f, rem)))
            }
            Err(e) => Some((Err(e), (f, 0))),
        }
    });

    let mut builder = Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, mime)
        .header(header::CONTENT_LENGTH, remaining.to_string())
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::ETAG, etag)
        .header(header::CONTENT_DISPOSITION, disposition);

    if status == StatusCode::PARTIAL_CONTENT {
        builder = builder.header(
            header::CONTENT_RANGE,
            format!("bytes {start}-{end}/{actual_len}"),
        );
    }

    builder.body(Body::from_stream(chunk_stream)).unwrap()
}

/// Streams all completed selected files of a torrent as a single uncompressed ZIP archive.
async fn download_archive_handler(
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Response {
    let Some(rt) = state.manager.get_runtime(&id).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Some((name, files)) = rt.completed_files_for_archive().await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    if files.is_empty() {
        return (
            StatusCode::CONFLICT,
            Json(serde_json::json!({ "error": "No completed files available to archive yet" })),
        )
            .into_response();
    }

    let rx = stream_zip_archive(files);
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
    // Send initial full snapshot immediately upon connect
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
        // Suffix range: bytes=-500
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

#[cfg(unix)]
fn get_free_disk_bytes(path: &std::path::Path) -> u64 {
    // Portable fallback without unsafe libc dependency: read via `df -B1` if available, else 0.
    std::process::Command::new("df")
        .arg("-B1")
        .arg(path)
        .output()
        .ok()
        .and_then(|out| String::from_utf8(out.stdout).ok())
        .and_then(|txt| {
            txt.lines()
                .nth(1)
                .and_then(|line| line.split_whitespace().nth(3))
                .and_then(|s| s.parse::<u64>().ok())
        })
        .unwrap_or(0)
}

#[cfg(not(unix))]
fn get_free_disk_bytes(_path: &std::path::Path) -> u64 {
    0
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
