use crate::engine::peer_conn::{
    metadata_piece_count, run_incoming_peer_session, run_peer_session,
};
use crate::engine::scheduler::{BlockRequest, PieceScheduler};
use crate::engine::storage::MemoryPieceCache;
use crate::protocol::dht::DhtNode;
use crate::protocol::magnet::{InfoHash, MagnetLink};
use crate::protocol::metainfo::TorrentMetainfo;
use crate::protocol::mse;
use crate::protocol::tracker::{self, AnnounceEvent, AnnounceRequest};
use crate::protocol::wire::{generate_peer_id, METADATA_PIECE_SIZE};
use librqbit_utp::UtpSocketUdp;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, watch, Mutex, Notify, RwLock, Semaphore};
use tracing::{info, warn};

/// Fast public & RuTracker-compatible open trackers merged into every non-private torrent.
const FALLBACK_TRACKERS: &[&str] = &[
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://exodus.desync.com:6969/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://tracker.openbittorrent.com:6969/announce",
    "udp://tracker.dler.org:6969/announce",
    "udp://explodie.org:6969/announce",
    "udp://tracker.bittor.pw:1337/announce",
    "udp://tracker.tiny-vps.com:6969/announce",
    "udp://opentor.net:6969/announce",
    "udp://tracker.cyberia.is:6969/announce",
    "udp://retracker.lanta-net.ru:2710/announce",
    "http://bt.t-ru.org/ann?magnet",
    "http://bt2.t-ru.org/ann?magnet",
    "http://bt3.t-ru.org/ann?magnet",
    "http://bt4.t-ru.org/ann?magnet",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TorrentStatus {
    FetchingMetadata,
    Ready,
    Streaming,
    Checking,
    Downloading,
    Seeding,
    Paused,
    Error,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TorrentSummary {
    pub id: String,
    pub name: String,
    pub status: TorrentStatus,
    pub progress: f64,
    pub total_bytes: u64,
    pub downloaded_bytes: u64,
    pub uploaded_bytes: u64,
    pub download_bps: u64,
    pub upload_bps: u64,
    pub eta_secs: Option<u64>,
    pub active_peers: usize,
    pub known_peers: usize,
    pub seeders: u32,
    pub leechers: u32,
    pub sequential: bool,
    pub file_count: usize,
    pub added_at: u64,
    pub error: Option<String>,
    pub ram_cache_used_bytes: u64,
    pub active_streams: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TorrentFileInfo {
    pub index: usize,
    pub path: String,
    pub name: String,
    pub length: u64,
    pub downloaded_bytes: u64,
    pub progress: f64,
    pub selected: bool,
    pub ready_for_iphone: bool,
    pub is_media: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PeerSnapshot {
    pub addr: String,
    pub client: String,
    pub downloaded_bytes: u64,
    pub uploaded_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrackerStatus {
    pub url: String,
    pub status: String,
    pub peers_found: usize,
    pub seeders: u32,
    pub leechers: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TorrentDetail {
    #[serde(flatten)]
    pub summary: TorrentSummary,
    pub magnet_uri: String,
    pub piece_count: usize,
    pub piece_length: u32,
    pub verified_pieces: usize,
    pub piece_states: Vec<u8>,
    pub files: Vec<TorrentFileInfo>,
    pub peers: Vec<PeerSnapshot>,
    pub trackers: Vec<TrackerStatus>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerSettings {
    pub max_download_bps: u64,
    pub max_upload_bps: u64,
    pub max_peers_per_torrent: usize,
    pub sequential_default: bool,
    pub dht_enabled: bool,
    pub pex_enabled: bool,
    #[serde(default = "default_ram_cache_mb")]
    pub ram_cache_mb: usize,
    #[serde(default = "default_on_demand_only")]
    pub on_demand_only: bool,
    #[serde(default = "default_no_upload")]
    pub no_upload: bool,
}

fn default_ram_cache_mb() -> usize {
    128
}

fn default_on_demand_only() -> bool {
    true
}

fn default_no_upload() -> bool {
    true
}

impl Default for ServerSettings {
    fn default() -> Self {
        Self {
            max_download_bps: 0, // unlimited
            max_upload_bps: 0,
            max_peers_per_torrent: 200,
            sequential_default: true,
            dht_enabled: true,
            pex_enabled: true,
            ram_cache_mb: 128,
            on_demand_only: true, // Zero-disk on-demand relay by default
            no_upload: true,      // Stealth zero-upload leech-only mode by default
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum TorrentEvent {
    Snapshot { torrents: Vec<TorrentSummary> },
    Progress { torrent: TorrentSummary },
    MetadataReady { id: String, name: String, file_count: usize },
    Completed { id: String, name: String },
    Removed { id: String },
    Error { id: String, message: String },
}

#[derive(Debug, Clone)]
pub struct FileStreamDescriptor {
    pub index: usize,
    pub name: String,
    pub display_path: String,
    pub global_offset: u64,
    pub length: u64,
    pub piece_length: u64,
    pub is_media: bool,
}

/// RAII guard for a live HTTP download or video/audio stream cursor.
/// Dropping this guard automatically unregisters the stream window and frees RAM cache protection.
pub struct StreamGuard {
    runtime: Arc<TorrentRuntime>,
    pub stream_id: u64,
}

impl Drop for StreamGuard {
    fn drop(&mut self) {
        let rt = self.runtime.clone();
        let sid = self.stream_id;
        tokio::spawn(async move {
            rt.unregister_stream(sid).await;
        });
    }
}

pub fn is_media_filename(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    let Some(ext) = lower.rsplit('.').next() else {
        return false;
    };
    matches!(
        ext,
        "mp4"
            | "m4v"
            | "mkv"
            | "webm"
            | "mov"
            | "avi"
            | "ts"
            | "m2ts"
            | "mts"
            | "flv"
            | "wmv"
            | "mpg"
            | "mpeg"
            | "vob"
            | "ogv"
            | "3gp"
            | "3g2"
            | "f4v"
            | "asf"
            | "rmvb"
            | "mp3"
            | "m4a"
            | "flac"
            | "aac"
            | "wav"
            | "ogg"
            | "opus"
    )
}

#[derive(Default)]
struct MetadataAssembler {
    total_size: Option<usize>,
    pieces: HashMap<usize, Vec<u8>>,
}

impl MetadataAssembler {
    fn record(&mut self, piece: usize, total_size: usize, data: Vec<u8>) -> Option<Vec<u8>> {
        if total_size == 0 || total_size > 32 * 1024 * 1024 {
            return None;
        }
        if self.total_size != Some(total_size) {
            self.total_size = Some(total_size);
            self.pieces.clear();
        }
        self.pieces.insert(piece, data);
        let needed = metadata_piece_count(total_size);
        if self.pieces.len() == needed {
            let mut full = Vec::with_capacity(total_size);
            for i in 0..needed {
                if let Some(chunk) = self.pieces.get(&i) {
                    full.extend_from_slice(chunk);
                } else {
                    return None;
                }
            }
            full.truncate(total_size);
            Some(full)
        } else {
            None
        }
    }
}

struct PeerStats {
    client: String,
    downloaded_bytes: u64,
    uploaded_bytes: u64,
    is_utp: bool,
}

struct TorrentInner {
    name: String,
    status: TorrentStatus,
    meta: Option<TorrentMetainfo>,
    cache: Option<MemoryPieceCache>,
    scheduler: Option<PieceScheduler>,
    metadata_assembler: MetadataAssembler,
    sequential: bool,
    initial_selected_files: Option<Vec<usize>>,
    trackers: Vec<String>,
    tracker_statuses: HashMap<String, TrackerStatus>,
    known_peers: HashSet<SocketAddr>,
    connected_peers: HashMap<SocketAddr, PeerStats>,
    seeders: u32,
    leechers: u32,
    download_bps: u64,
    upload_bps: u64,
    error: Option<String>,
    completed_emitted: bool,
}

impl TorrentInner {
    fn recompute_status(&mut self, is_paused: bool) {
        if is_paused {
            self.status = TorrentStatus::Paused;
            return;
        }
        let Some(sched) = self.scheduler.as_ref() else {
            self.status = TorrentStatus::FetchingMetadata;
            return;
        };
        if sched.active_stream_count() > 0 {
            self.status = TorrentStatus::Streaming;
        } else if sched.on_demand_only {
            self.status = TorrentStatus::Ready;
        } else if sched.is_complete() {
            self.status = TorrentStatus::Seeding;
        } else {
            self.status = TorrentStatus::Downloading;
        }
    }
}

pub struct TorrentRuntime {
    pub id: String,
    pub info_hash: InfoHash,
    pub magnet_uri: String,
    pub added_at: u64,
    inner: RwLock<TorrentInner>,
    paused_or_stopped: AtomicBool,
    removed: AtomicBool,
    total_downloaded_counter: AtomicU64,
    total_uploaded_counter: AtomicU64,
    next_stream_id: AtomicU64,
    pub state_watch: watch::Receiver<bool>,
    state_watch_tx: watch::Sender<bool>,
    pub metadata_ready_notify: Arc<Notify>,
    pub work_notify: Arc<Notify>,
    pub piece_ready_notify: Arc<Notify>,
    new_peer_notify: Arc<Notify>,
    reannounce_notify: Arc<Notify>,
    events_tx: broadcast::Sender<TorrentEvent>,
    settings: Arc<RwLock<ServerSettings>>,
    no_upload_flag: Arc<AtomicBool>,
    plain_wins: AtomicU64,
    mse_fallback_wins: AtomicU64,
}

impl TorrentRuntime {
    pub fn is_stopped_or_paused(&self) -> bool {
        self.paused_or_stopped.load(Ordering::Relaxed) || self.removed.load(Ordering::Relaxed)
    }

    pub fn no_upload_enabled(&self) -> bool {
        self.no_upload_flag.load(Ordering::Relaxed)
    }

    pub fn prefer_mse_first(&self) -> bool {
        let mse = self.mse_fallback_wins.load(Ordering::Relaxed);
        let plain = self.plain_wins.load(Ordering::Relaxed);
        mse >= 5 && mse > plain.saturating_mul(2)
    }

    pub fn record_plain_win(&self) {
        self.plain_wins.fetch_add(1, Ordering::Relaxed);
    }

    pub fn record_mse_fallback_win(&self) {
        self.mse_fallback_wins.fetch_add(1, Ordering::Relaxed);
    }

    pub async fn is_peer_pool_near_full(&self) -> bool {
        let max_peers = self.settings.read().await.max_peers_per_torrent;
        let threshold = (max_peers * 85) / 100;
        let g = self.inner.read().await;
        g.connected_peers.len() >= threshold
            && g.known_peers.len() > g.connected_peers.len().saturating_add(20)
    }

    pub async fn has_metadata(&self) -> bool {
        self.inner.read().await.meta.is_some()
    }

    pub async fn raw_info_size(&self) -> Option<usize> {
        self.inner
            .read()
            .await
            .meta
            .as_ref()
            .map(|m| m.raw_info_bytes.len())
    }

    pub async fn get_metadata_piece(&self, piece: usize) -> Option<(usize, Vec<u8>)> {
        let guard = self.inner.read().await;
        let meta = guard.meta.as_ref()?;
        let total = meta.raw_info_bytes.len();
        let start = piece * METADATA_PIECE_SIZE;
        if start >= total {
            return None;
        }
        let end = (start + METADATA_PIECE_SIZE).min(total);
        Some((total, meta.raw_info_bytes[start..end].to_vec()))
    }

    pub async fn next_missing_metadata_pieces(
        &self,
        total_size: usize,
        already_requested: &HashSet<usize>,
        limit: usize,
    ) -> Vec<usize> {
        let guard = self.inner.read().await;
        let count = metadata_piece_count(total_size);
        let mut out = Vec::new();
        for i in 0..count {
            if out.len() >= limit {
                break;
            }
            if !guard.metadata_assembler.pieces.contains_key(&i) && !already_requested.contains(&i) {
                out.push(i);
            }
        }
        out
    }

    pub async fn record_metadata_piece(
        &self,
        piece: usize,
        total_size: usize,
        data: Vec<u8>,
    ) -> Option<Vec<u8>> {
        let mut guard = self.inner.write().await;
        if guard.meta.is_some() {
            return None;
        }
        guard.metadata_assembler.record(piece, total_size, data)
    }

    pub async fn reset_metadata_assembler(&self) {
        let mut guard = self.inner.write().await;
        guard.metadata_assembler = MetadataAssembler::default();
    }

    /// Installs resolved BEP 9 / `.torrent` metadata purely into RAM (zero disk files created!).
    pub async fn install_metadata(&self, meta: TorrentMetainfo) {
        let cfg = self.settings.read().await.clone();
        let ram_bytes = cfg.ram_cache_mb.clamp(16, 2048) * 1024 * 1024;
        let (name, file_count) = {
            let mut guard = self.inner.write().await;
            if guard.meta.is_some() {
                return;
            }
            let name = meta.name.clone();
            let file_count = meta.files.len();
            let sched = PieceScheduler::new(
                meta.clone(),
                guard.sequential,
                cfg.on_demand_only,
                guard.initial_selected_files.clone(),
                ram_bytes,
            );
            let cache = MemoryPieceCache::new(meta.clone(), ram_bytes);
            guard.name = name.clone();
            guard.meta = Some(meta);
            guard.cache = Some(cache);
            guard.scheduler = Some(sched);
            guard.recompute_status(self.is_stopped_or_paused());
            (name, file_count)
        };

        self.metadata_ready_notify.notify_waiters();
        self.work_notify.notify_waiters();
        let _ = self.events_tx.send(TorrentEvent::MetadataReady {
            id: self.id.clone(),
            name,
            file_count,
        });
    }

    pub async fn our_bitfield(&self) -> Option<Vec<u8>> {
        self.inner
            .read()
            .await
            .scheduler
            .as_ref()
            .map(|s| s.our_bitfield())
    }

    pub async fn needs_any_piece(&self) -> bool {
        self.inner
            .read()
            .await
            .scheduler
            .as_ref()
            .map(|s| s.needs_any_piece())
            .unwrap_or(false)
    }

    pub async fn is_complete(&self) -> bool {
        self.inner
            .read()
            .await
            .scheduler
            .as_ref()
            .map(|s| s.is_complete())
            .unwrap_or(false)
    }

    pub async fn register_peer(&self, addr: SocketAddr, peer_id: [u8; 20]) {
        self.register_peer_with_transport(addr, peer_id, false).await;
    }

    pub async fn register_peer_with_transport(
        &self,
        addr: SocketAddr,
        peer_id: [u8; 20],
        is_utp: bool,
    ) {
        let base = String::from_utf8_lossy(&peer_id[..8]).to_string();
        let client_guess = if is_utp { format!("{base} [uTP]") } else { base };
        let mut guard = self.inner.write().await;
        guard.connected_peers.insert(
            addr,
            PeerStats {
                client: client_guess,
                downloaded_bytes: 0,
                uploaded_bytes: 0,
                is_utp,
            },
        );
    }

    pub async fn try_register_incoming_peer(&self, addr: SocketAddr, peer_id: [u8; 20]) -> bool {
        let max_peers = self.settings.read().await.max_peers_per_torrent;
        let client_guess = String::from_utf8_lossy(&peer_id[..8]).to_string();
        let mut guard = self.inner.write().await;
        if guard.connected_peers.contains_key(&addr) || guard.connected_peers.len() >= max_peers {
            return false;
        }
        guard.connected_peers.insert(
            addr,
            PeerStats {
                client: client_guess,
                downloaded_bytes: 0,
                uploaded_bytes: 0,
                is_utp: false,
            },
        );
        true
    }

    pub async fn set_peer_client(&self, addr: SocketAddr, client: String) {
        if let Some(p) = self.inner.write().await.connected_peers.get_mut(&addr) {
            p.client = if p.is_utp {
                format!("{client} [uTP]")
            } else {
                client
            };
        }
    }

    pub async fn unregister_peer(&self, addr: &SocketAddr) {
        let mut guard = self.inner.write().await;
        guard.connected_peers.remove(addr);
        if let Some(sched) = guard.scheduler.as_mut() {
            sched.remove_peer(addr);
        }
    }

    pub async fn peer_bitfield(&self, addr: SocketAddr, bits: &[u8]) {
        if let Some(sched) = self.inner.write().await.scheduler.as_mut() {
            sched.update_peer_bitfield(addr, bits);
        }
    }

    pub async fn peer_have_all(&self, addr: SocketAddr) {
        if let Some(sched) = self.inner.write().await.scheduler.as_mut() {
            sched.set_peer_have_all(addr);
        }
    }

    pub async fn peer_have(&self, addr: SocketAddr, piece_idx: usize) {
        if let Some(sched) = self.inner.write().await.scheduler.as_mut() {
            sched.peer_have(addr, piece_idx);
        }
    }

    pub async fn next_block_requests(
        &self,
        addr: &SocketAddr,
        in_flight: &HashSet<BlockRequest>,
        max: usize,
    ) -> Vec<BlockRequest> {
        let mut guard = self.inner.write().await;
        if let Some(sched) = guard.scheduler.as_mut() {
            sched.next_requests_for_peer(addr, in_flight, max)
        } else {
            Vec::new()
        }
    }

    pub async fn release_block_request(&self, req: BlockRequest) {
        if let Some(sched) = self.inner.write().await.scheduler.as_mut() {
            sched.release_request(req);
        }
    }

    pub async fn on_block_received(
        &self,
        addr: SocketAddr,
        piece_idx: usize,
        begin: u32,
        block: &[u8],
    ) {
        let block_len = block.len() as u64;
        self.total_downloaded_counter
            .fetch_add(block_len, Ordering::Relaxed);

        let mut completed_now = None;
        let mut piece_cached_now = false;
        {
            let mut guard = self.inner.write().await;
            if let Some(p) = guard.connected_peers.get_mut(&addr) {
                p.downloaded_bytes += block_len;
            }
            let maybe_piece = guard
                .scheduler
                .as_mut()
                .and_then(|s| s.record_block(piece_idx, begin, block));

            if let Some(piece_data) = maybe_piece {
                let hash_ok = guard
                    .cache
                    .as_ref()
                    .map(|c| c.verify_piece_hash(piece_idx, &piece_data))
                    .unwrap_or(false);

                if hash_ok {
                    let protected = guard
                        .scheduler
                        .as_ref()
                        .map(|s| s.protected_pieces())
                        .unwrap_or_default();

                    let evicted = if let Some(cache) = guard.cache.as_mut() {
                        cache.insert_piece(piece_idx, piece_data, &protected)
                    } else {
                        Vec::new()
                    };

                    if let Some(sched) = guard.scheduler.as_mut() {
                        sched.mark_piece_cached(piece_idx);
                        if !evicted.is_empty() {
                            sched.mark_pieces_evicted(&evicted);
                        }
                        if sched.is_complete() && !guard.completed_emitted {
                            guard.completed_emitted = true;
                            completed_now = Some(guard.name.clone());
                        }
                    }
                    guard.recompute_status(self.is_stopped_or_paused());
                    piece_cached_now = true;
                } else {
                    warn!(
                        "SHA-1 hash mismatch for {} piece {} from {addr}",
                        self.id, piece_idx
                    );
                }
            }
        }

        if piece_cached_now {
            self.piece_ready_notify.notify_waiters();
        }
        if let Some(name) = completed_now {
            info!("Torrent completed in RAM cache: {} ({})", name, self.id);
            let _ = self.events_tx.send(TorrentEvent::Completed {
                id: self.id.clone(),
                name,
            });
        }

        // Optional download bandwidth cap
        let max_dl = self.settings.read().await.max_download_bps;
        if max_dl > 0 && block_len > 0 {
            let delay_ms = (block_len * 1000) / max_dl.max(1);
            if delay_ms > 0 {
                tokio::time::sleep(Duration::from_millis(delay_ms.min(250))).await;
            }
        }
    }

    /// Reads a slice from a piece currently in RAM cache (to reciprocate/seed to swarm peers).
    pub async fn read_verified_slice(
        &self,
        piece_idx: usize,
        begin: u32,
        length: u32,
    ) -> Option<Vec<u8>> {
        let guard = self.inner.read().await;
        guard.cache.as_ref()?.read_slice(piece_idx, begin, length)
    }

    pub async fn record_uploaded(&self, addr: SocketAddr, bytes: u64) {
        self.total_uploaded_counter
            .fetch_add(bytes, Ordering::Relaxed);
        if let Some(p) = self.inner.write().await.connected_peers.get_mut(&addr) {
            p.uploaded_bytes += bytes;
        }
    }

    pub async fn add_discovered_peers(&self, peers: Vec<SocketAddr>) {
        if peers.is_empty() {
            return;
        }
        let mut added = false;
        {
            let mut guard = self.inner.write().await;
            for p in peers {
                if guard.known_peers.len() < 4000 && guard.known_peers.insert(p) {
                    added = true;
                }
            }
        }
        if added {
            self.new_peer_notify.notify_waiters();
        }
    }

    /// Registers a live HTTP client stream / Range cursor and wakes all connected peers immediately.
    pub async fn open_stream(
        self: &Arc<Self>,
        start_piece: usize,
        end_piece: usize,
        tail_hint_piece: Option<usize>,
    ) -> StreamGuard {
        let stream_id = self.next_stream_id.fetch_add(1, Ordering::Relaxed) + 1;
        {
            let mut guard = self.inner.write().await;
            if let Some(sched) = guard.scheduler.as_mut() {
                sched.register_stream(stream_id, start_piece, end_piece, tail_hint_piece);
            }
            guard.recompute_status(self.is_stopped_or_paused());
        }
        self.work_notify.notify_waiters();
        self.new_peer_notify.notify_waiters();
        StreamGuard {
            runtime: self.clone(),
            stream_id,
        }
    }

    pub async fn unregister_stream(&self, stream_id: u64) {
        {
            let mut guard = self.inner.write().await;
            if let Some(sched) = guard.scheduler.as_mut() {
                sched.unregister_stream(stream_id);
            }
            guard.recompute_status(self.is_stopped_or_paused());
        }
        self.work_notify.notify_waiters();
    }

    /// Pre-warms the head (first 2 pieces) and tail (last piece: MP4 moov / MKV cues) of a video
    /// file in RAM for 30s so ExoPlayer starts playback instantaneously with zero disk writes.
    pub async fn prewarm_file(&self, file_index: Option<usize>) -> Option<(usize, usize)> {
        let (target_idx, piece_count) = {
            let mut guard = self.inner.write().await;
            let meta = guard.meta.as_ref()?;
            let idx = match file_index {
                Some(i) if i < meta.files.len() => i,
                _ => meta
                    .files
                    .iter()
                    .filter(|f| {
                        let name = f
                            .path
                            .file_name()
                            .map(|s| s.to_string_lossy().to_string())
                            .unwrap_or_else(|| f.display_path.clone());
                        is_media_filename(&name)
                    })
                    .max_by_key(|f| f.length)
                    .or_else(|| meta.files.iter().max_by_key(|f| f.length))
                    .map(|f| f.index)?,
            };
            let (start, end) = meta.file_piece_range(idx)?;
            let mut pieces = vec![start];
            if start + 1 <= end {
                pieces.push(start + 1);
            }
            if start + 2 <= end {
                pieces.push(start + 2);
            }
            if end > start + 2 {
                pieces.push(end);
            }
            let count = pieces.len();
            if let Some(sched) = guard.scheduler.as_mut() {
                sched.set_prewarm(pieces, Duration::from_secs(30));
            }
            (idx, count)
        };
        self.work_notify.notify_waiters();
        self.new_peer_notify.notify_waiters();
        Some((target_idx, piece_count))
    }

    /// Reads `piece_idx` directly from RAM cache or waits for BitTorrent peers to deliver and SHA-1
    /// verify it on demand. Optionally releases `prev_piece_to_release` immediately once no active
    /// stream protects it, keeping server RAM usage low even for 50 GB transfers!
    pub async fn read_piece_for_stream(
        &self,
        stream_id: u64,
        piece_idx: usize,
        prev_piece_to_release: Option<usize>,
        wait_timeout: Duration,
    ) -> Result<Arc<Vec<u8>>, String> {
        let deadline = Instant::now() + wait_timeout;

        loop {
            if self.removed.load(Ordering::Relaxed) {
                return Err("Torrent removed".to_string());
            }
            if self.paused_or_stopped.load(Ordering::Relaxed) {
                return Err("Torrent paused".to_string());
            }

            // Register & enable waiter BEFORE acquiring lock so we can never miss a piece_ready notification
            let notified = self.piece_ready_notify.notified();
            tokio::pin!(notified);
            notified.as_mut().enable();

            {
                let mut guard = self.inner.write().await;
                let protected = if let Some(sched) = guard.scheduler.as_mut() {
                    sched.advance_stream(stream_id, piece_idx);
                    sched.protected_pieces()
                } else {
                    return Err("Torrent metadata not ready yet".to_string());
                };

                // Keep recently streamed pieces hot in RAM for instant seeks & -10s rewinds
                // until the RAM cache reaches 75% capacity, then proactively free old pieces.
                if let Some(prev) = prev_piece_to_release {
                    if prev != piece_idx {
                        let should_trim = guard
                            .cache
                            .as_ref()
                            .map(|c| c.used_bytes() > (c.max_bytes() * 3) / 4)
                            .unwrap_or(false);
                        if should_trim {
                            let freed = guard
                                .cache
                                .as_mut()
                                .map(|c| c.release_if_unprotected(prev, &protected))
                                .unwrap_or(false);
                            if freed {
                                if let Some(sched) = guard.scheduler.as_mut() {
                                    sched.mark_pieces_evicted(&[prev]);
                                }
                            }
                        }
                    }
                }

                if let Some(piece) = guard.cache.as_mut().and_then(|c| c.get_piece(piece_idx)) {
                    // Wake peers so lookahead pieces ahead of our advanced cursor keep streaming
                    drop(guard);
                    self.work_notify.notify_waiters();
                    return Ok(piece);
                }
            }

            // Piece not yet in RAM: wake peers to prioritize it immediately
            self.work_notify.notify_waiters();

            let now = Instant::now();
            if now >= deadline {
                return Err(format!(
                    "Timed out waiting for piece {piece_idx} from BitTorrent peers"
                ));
            }
            let step = (deadline - now).min(Duration::from_secs(2));
            let _ = tokio::time::timeout(step, notified).await;
        }
    }

    pub async fn file_stream_info(&self, file_index: usize) -> Option<FileStreamDescriptor> {
        let guard = self.inner.read().await;
        let meta = guard.meta.as_ref()?;
        let entry = meta.files.get(file_index)?;
        let file_name = entry
            .path
            .file_name()
            .map(|s| s.to_string_lossy().to_string())
            .unwrap_or_else(|| entry.display_path.clone());
        let is_media = is_media_filename(&file_name);
        Some(FileStreamDescriptor {
            index: entry.index,
            name: file_name,
            display_path: entry.display_path.clone(),
            global_offset: entry.offset,
            length: entry.length,
            piece_length: meta.piece_length as u64,
            is_media,
        })
    }

    pub async fn selected_files_for_archive(&self) -> Option<(String, Vec<FileStreamDescriptor>)> {
        let guard = self.inner.read().await;
        let meta = guard.meta.as_ref()?;
        let sched = guard.scheduler.as_ref()?;
        let mut items = Vec::new();
        for (i, entry) in meta.files.iter().enumerate() {
            if !sched.selected_files.get(i).copied().unwrap_or(true) {
                continue;
            }
            let file_name = entry
                .path
                .file_name()
                .map(|s| s.to_string_lossy().to_string())
                .unwrap_or_else(|| entry.display_path.clone());
            items.push(FileStreamDescriptor {
                index: entry.index,
                name: file_name.clone(),
                display_path: entry.display_path.clone(),
                global_offset: entry.offset,
                length: entry.length,
                piece_length: meta.piece_length as u64,
                is_media: is_media_filename(&file_name),
            });
        }
        Some((meta.name.clone(), items))
    }

    pub async fn all_files_descriptors(&self) -> Option<(String, Vec<FileStreamDescriptor>)> {
        let guard = self.inner.read().await;
        let meta = guard.meta.as_ref()?;
        let items = meta
            .files
            .iter()
            .map(|entry| {
                let file_name = entry
                    .path
                    .file_name()
                    .map(|s| s.to_string_lossy().to_string())
                    .unwrap_or_else(|| entry.display_path.clone());
                FileStreamDescriptor {
                    index: entry.index,
                    name: file_name.clone(),
                    display_path: entry.display_path.clone(),
                    global_offset: entry.offset,
                    length: entry.length,
                    piece_length: meta.piece_length as u64,
                    is_media: is_media_filename(&file_name),
                }
            })
            .collect();
        Some((meta.name.clone(), items))
    }

    pub async fn summary(&self) -> TorrentSummary {
        let guard = self.inner.read().await;
        let (total_bytes, downloaded_bytes, file_count, active_streams) =
            match (&guard.meta, &guard.scheduler) {
                (Some(meta), Some(sched)) => (
                    sched.wanted_total_bytes(),
                    sched.wanted_verified_bytes(),
                    meta.files.len(),
                    sched.active_stream_count(),
                ),
                _ => (0, 0, 0, 0),
            };
        let ram_cache_used_bytes = guard
            .cache
            .as_ref()
            .map(|c| c.used_bytes() as u64)
            .unwrap_or(0);
        let progress = if total_bytes == 0 {
            if matches!(guard.status, TorrentStatus::Seeding | TorrentStatus::Ready) {
                1.0
            } else {
                0.0
            }
        } else {
            ((downloaded_bytes as f64) / (total_bytes as f64)).clamp(0.0, 1.0)
        };
        let remaining = total_bytes.saturating_sub(downloaded_bytes);
        let eta_secs = if guard.download_bps > 0 && remaining > 0 {
            Some(remaining / guard.download_bps)
        } else if remaining == 0 && total_bytes > 0 {
            Some(0)
        } else {
            None
        };

        TorrentSummary {
            id: self.id.clone(),
            name: guard.name.clone(),
            status: guard.status,
            progress,
            total_bytes,
            downloaded_bytes,
            uploaded_bytes: self.total_uploaded_counter.load(Ordering::Relaxed),
            download_bps: guard.download_bps,
            upload_bps: guard.upload_bps,
            eta_secs,
            active_peers: guard.connected_peers.len(),
            known_peers: guard.known_peers.len(),
            seeders: guard.seeders,
            leechers: guard.leechers,
            sequential: guard.sequential,
            file_count,
            added_at: self.added_at,
            error: guard.error.clone(),
            ram_cache_used_bytes,
            active_streams,
        }
    }

    pub async fn detail(&self) -> TorrentDetail {
        let summary = self.summary().await;
        let guard = self.inner.read().await;
        let (piece_count, piece_length, verified_pieces, piece_states, files) =
            match (&guard.meta, &guard.scheduler) {
                (Some(meta), Some(sched)) => {
                    let files = meta
                        .files
                        .iter()
                        .enumerate()
                        .map(|(i, f)| {
                            let (dl, prog) = sched.file_progress(i);
                            let file_name = f
                                .path
                                .file_name()
                                .map(|s| s.to_string_lossy().to_string())
                                .unwrap_or_else(|| f.display_path.clone());
                            TorrentFileInfo {
                                index: f.index,
                                path: f.display_path.clone(),
                                name: file_name.clone(),
                                length: f.length,
                                downloaded_bytes: dl,
                                progress: prog,
                                selected: sched.selected_files.get(i).copied().unwrap_or(true),
                                // In Zero-Disk Live Stream Relay, every file is IMMEDIATELY
                                // downloadable & streamable directly to the phone as soon as metadata arrives!
                                ready_for_iphone: f.length > 0,
                                is_media: is_media_filename(&file_name),
                            }
                        })
                        .collect();
                    (
                        meta.pieces.len(),
                        meta.piece_length,
                        sched.verified_count(),
                        sched.piece_states(),
                        files,
                    )
                }
                _ => (0, 0, 0, Vec::new(), Vec::new()),
            };

        let peers = guard
            .connected_peers
            .iter()
            .map(|(addr, st)| PeerSnapshot {
                addr: addr.to_string(),
                client: st.client.clone(),
                downloaded_bytes: st.downloaded_bytes,
                uploaded_bytes: st.uploaded_bytes,
            })
            .collect();

        let trackers = guard.tracker_statuses.values().cloned().collect();

        TorrentDetail {
            summary,
            magnet_uri: self.magnet_uri.clone(),
            piece_count,
            piece_length,
            verified_pieces,
            piece_states,
            files,
            peers,
            trackers,
        }
    }
}

pub struct TorrentManager {
    pub download_dir: PathBuf,
    pub listen_port: u16,
    peer_id: [u8; 20],
    started_at: Instant,
    dht: Option<Arc<DhtNode>>,
    utp: Option<Arc<UtpSocketUdp>>,
    torrents: Arc<RwLock<HashMap<String, Arc<TorrentRuntime>>>>,
    settings: Arc<RwLock<ServerSettings>>,
    no_upload_flag: Arc<AtomicBool>,
    events_tx: broadcast::Sender<TorrentEvent>,
}

impl TorrentManager {
    pub async fn new(
        download_dir: PathBuf,
        listen_port: u16,
        enable_dht: bool,
    ) -> std::io::Result<Arc<Self>> {
        Self::new_with_ram_cache(download_dir, listen_port, enable_dht, 128).await
    }

    pub async fn new_with_ram_cache(
        download_dir: PathBuf,
        listen_port: u16,
        enable_dht: bool,
        ram_cache_mb: usize,
    ) -> std::io::Result<Arc<Self>> {
        // Zero-Disk mode: do NOT create or write anything inside download_dir!
        let dht = if enable_dht {
            match DhtNode::start(listen_port).await {
                Ok(n) => Some(n),
                Err(e) => {
                    warn!("DHT bind on port {listen_port} failed ({e}), binding ephemeral port");
                    DhtNode::start(0).await.ok()
                }
            }
        } else {
            None
        };

        // Start uTP (BEP 29 over UDP) transport for reaching NAT/firewalled residential peers
        let utp = if listen_port > 0 {
            let bind_addr: SocketAddr = "0.0.0.0:0".parse().unwrap();
            match UtpSocketUdp::new_udp(bind_addr).await {
                Ok(sock) => {
                    info!("BitTorrent uTP (BEP 29 over UDP) transport enabled");
                    Some(sock)
                }
                Err(e) => {
                    warn!("uTP socket bind failed ({e}); continuing with TCP-only peers");
                    None
                }
            }
        } else {
            None
        };

        let (events_tx, _) = broadcast::channel(256);
        let initial_settings = ServerSettings {
            dht_enabled: enable_dht,
            ram_cache_mb: ram_cache_mb.clamp(16, 2048),
            ..Default::default()
        };
        let no_upload_flag = Arc::new(AtomicBool::new(initial_settings.no_upload));
        let settings = Arc::new(RwLock::new(initial_settings));

        let mgr = Arc::new(Self {
            download_dir,
            listen_port,
            peer_id: generate_peer_id(),
            started_at: Instant::now(),
            dht,
            utp,
            torrents: Arc::new(RwLock::new(HashMap::new())),
            settings,
            no_upload_flag,
            events_tx,
        });

        // Start Incoming BitTorrent TCP Listener (accepts both Plaintext and MSE/PE encrypted peers)
        if listen_port > 0 {
            let inc_mgr = mgr.clone();
            tokio::spawn(async move {
                match TcpListener::bind(("0.0.0.0", listen_port)).await {
                    Ok(listener) => {
                        info!(
                            "BitTorrent incoming TCP listener (Plain + MSE/PE) bound on 0.0.0.0:{listen_port}"
                        );
                        let handshake_sem = Arc::new(Semaphore::new(64));
                        loop {
                            let Ok((stream, addr)) = listener.accept().await else {
                                tokio::time::sleep(Duration::from_millis(50)).await;
                                continue;
                            };
                            let Ok(permit) = handshake_sem.clone().try_acquire_owned() else {
                                drop(stream);
                                continue;
                            };
                            let mgr_conn = inc_mgr.clone();
                            tokio::spawn(async move {
                                let _ = stream.set_nodelay(true);
                                let hashes: Vec<InfoHash> = mgr_conn
                                    .torrents
                                    .read()
                                    .await
                                    .values()
                                    .filter(|rt| !rt.is_stopped_or_paused())
                                    .map(|rt| rt.info_hash)
                                    .collect();
                                if hashes.is_empty() {
                                    drop(permit);
                                    return;
                                }
                                let incoming = match tokio::time::timeout(
                                    Duration::from_secs(5),
                                    mse::accept_incoming_peer(stream, &hashes),
                                )
                                .await
                                {
                                    Ok(Ok(inc)) => inc,
                                    _ => {
                                        drop(permit);
                                        return;
                                    }
                                };
                                // Release handshake concurrency slot before running long-lived peer loop
                                drop(permit);

                                let runtime = {
                                    let map = mgr_conn.torrents.read().await;
                                    map.values()
                                        .find(|rt| rt.info_hash == incoming.info_hash)
                                        .cloned()
                                };
                                if let Some(rt) = runtime {
                                    run_incoming_peer_session(
                                        addr,
                                        rt,
                                        incoming.remote_hs,
                                        mgr_conn.peer_id,
                                        mgr_conn.listen_port,
                                        incoming.reader,
                                        incoming.writer,
                                    )
                                    .await;
                                }
                            });
                        }
                    }
                    Err(e) => {
                        warn!(
                            "BitTorrent incoming TCP listener on port {listen_port} failed ({e}); outgoing peers still active"
                        );
                    }
                }
            });
        }

        // Start 1-second speed & progress ticker
        let tick_mgr = mgr.clone();
        tokio::spawn(async move {
            let mut prev_dl: HashMap<String, u64> = HashMap::new();
            let mut prev_ul: HashMap<String, u64> = HashMap::new();
            let mut interval = tokio::time::interval(Duration::from_secs(1));
            let mut tick_count: u64 = 0;
            loop {
                interval.tick().await;
                tick_count = tick_count.wrapping_add(1);
                let list: Vec<Arc<TorrentRuntime>> =
                    tick_mgr.torrents.read().await.values().cloned().collect();
                for rt in list {
                    let cur_dl = rt.total_downloaded_counter.load(Ordering::Relaxed);
                    let cur_ul = rt.total_uploaded_counter.load(Ordering::Relaxed);
                    let dl_bps = cur_dl.saturating_sub(*prev_dl.get(&rt.id).unwrap_or(&cur_dl));
                    let ul_bps = cur_ul.saturating_sub(*prev_ul.get(&rt.id).unwrap_or(&cur_ul));
                    prev_dl.insert(rt.id.clone(), cur_dl);
                    prev_ul.insert(rt.id.clone(), cur_ul);

                    let (active_tcp, active_utp, known) = {
                        let mut guard = rt.inner.write().await;
                        guard.download_bps = dl_bps;
                        guard.upload_bps = ul_bps;
                        let utp_n = guard.connected_peers.values().filter(|p| p.is_utp).count();
                        let tcp_n = guard.connected_peers.len().saturating_sub(utp_n);
                        (tcp_n, utp_n, guard.known_peers.len())
                    };
                    if tick_count % 15 == 0 && known > 0 && !rt.is_stopped_or_paused() {
                        info!(
                            "Swarm {}: peers={} (tcp={}, utp={}) / known={} | dl={} KB/s | ul={} KB/s",
                            &rt.id[..8.min(rt.id.len())],
                            active_tcp + active_utp,
                            active_tcp,
                            active_utp,
                            known,
                            dl_bps / 1024,
                            ul_bps / 1024
                        );
                    }
                    let summary = rt.summary().await;
                    let _ = tick_mgr.events_tx.send(TorrentEvent::Progress { torrent: summary });
                }
            }
        });

        Ok(mgr)
    }

    pub fn subscribe(&self) -> broadcast::Receiver<TorrentEvent> {
        self.events_tx.subscribe()
    }

    pub fn uptime_secs(&self) -> u64 {
        self.started_at.elapsed().as_secs()
    }

    pub async fn dht_node_count(&self) -> usize {
        if let Some(d) = &self.dht {
            d.node_count().await
        } else {
            0
        }
    }

    pub async fn settings(&self) -> ServerSettings {
        self.settings.read().await.clone()
    }

    pub async fn update_settings(&self, mut new_settings: ServerSettings) -> ServerSettings {
        new_settings.ram_cache_mb = new_settings.ram_cache_mb.clamp(16, 2048);
        new_settings.max_peers_per_torrent = new_settings.max_peers_per_torrent.clamp(5, 500);
        self.no_upload_flag
            .store(new_settings.no_upload, Ordering::Relaxed);
        {
            let mut guard = self.settings.write().await;
            *guard = new_settings.clone();
        }
        // Apply updated RAM cache limit and on-demand mode to all live torrents immediately
        let ram_bytes = new_settings.ram_cache_mb * 1024 * 1024;
        let rts: Vec<Arc<TorrentRuntime>> = self.torrents.read().await.values().cloned().collect();
        for rt in rts {
            {
                let mut g = rt.inner.write().await;
                if let Some(cache) = g.cache.as_mut() {
                    cache.set_max_bytes(ram_bytes);
                }
                if let Some(sched) = g.scheduler.as_mut() {
                    sched.on_demand_only = new_settings.on_demand_only;
                    sched.update_cache_budget(ram_bytes);
                }
                g.recompute_status(rt.is_stopped_or_paused());
            }
            rt.work_notify.notify_waiters();
        }
        new_settings
    }

    pub async fn add_magnet(
        &self,
        magnet_uri: &str,
        sequential: Option<bool>,
        selected_files: Option<Vec<usize>>,
        auto_start: bool,
    ) -> Result<TorrentSummary, String> {
        let parsed = MagnetLink::parse(magnet_uri).map_err(|e| e.to_string())?;
        let id = parsed.info_hash_hex.clone();

        if let Some(existing) = self.torrents.read().await.get(&id) {
            return Ok(existing.summary().await);
        }

        let seq = sequential.unwrap_or(self.settings.read().await.sequential_default);
        let mut trackers = parsed.trackers.clone();
        // Always merge fast public & RU open trackers for magnets (unless pinned to explicit test x.pe peers)
        if parsed.peer_addresses.is_empty() {
            for &tr in FALLBACK_TRACKERS {
                if !trackers.iter().any(|existing| existing == tr) {
                    trackers.push(tr.to_string());
                }
            }
        }
        let initial_peers: HashSet<SocketAddr> = parsed.peer_addresses.iter().copied().collect();
        let display_name = parsed
            .display_name
            .clone()
            .unwrap_or_else(|| format!("Magnet {}", &id[..12]));

        let (state_tx, state_rx) = watch::channel(!auto_start);
        let now_ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();

        let runtime = Arc::new(TorrentRuntime {
            id: id.clone(),
            info_hash: parsed.info_hash,
            magnet_uri: parsed.raw_uri.clone(),
            added_at: now_ts,
            inner: RwLock::new(TorrentInner {
                name: display_name,
                status: if auto_start {
                    TorrentStatus::FetchingMetadata
                } else {
                    TorrentStatus::Paused
                },
                meta: None,
                cache: None,
                scheduler: None,
                metadata_assembler: MetadataAssembler::default(),
                sequential: seq,
                initial_selected_files: selected_files.or(parsed.selected_files),
                trackers,
                tracker_statuses: HashMap::new(),
                known_peers: initial_peers,
                connected_peers: HashMap::new(),
                seeders: 0,
                leechers: 0,
                download_bps: 0,
                upload_bps: 0,
                error: None,
                completed_emitted: false,
            }),
            paused_or_stopped: AtomicBool::new(!auto_start),
            removed: AtomicBool::new(false),
            total_downloaded_counter: AtomicU64::new(0),
            total_uploaded_counter: AtomicU64::new(0),
            next_stream_id: AtomicU64::new(0),
            state_watch: state_rx,
            state_watch_tx: state_tx,
            metadata_ready_notify: Arc::new(Notify::new()),
            work_notify: Arc::new(Notify::new()),
            piece_ready_notify: Arc::new(Notify::new()),
            new_peer_notify: Arc::new(Notify::new()),
            reannounce_notify: Arc::new(Notify::new()),
            events_tx: self.events_tx.clone(),
            settings: self.settings.clone(),
            no_upload_flag: self.no_upload_flag.clone(),
            plain_wins: AtomicU64::new(0),
            mse_fallback_wins: AtomicU64::new(0),
        });

        self.torrents.write().await.insert(id.clone(), runtime.clone());
        self.spawn_torrent_orchestrator(runtime.clone());
        Ok(runtime.summary().await)
    }

    pub async fn add_torrent_bytes(
        &self,
        bytes: &[u8],
        sequential: Option<bool>,
        selected_files: Option<Vec<usize>>,
        auto_start: bool,
    ) -> Result<TorrentSummary, String> {
        let meta = TorrentMetainfo::from_torrent_bytes(bytes).map_err(|e| e.to_string())?;
        let id = meta.info_hash_hex.clone();

        if let Some(existing) = self.torrents.read().await.get(&id) {
            return Ok(existing.summary().await);
        }

        let seq = sequential.unwrap_or(self.settings.read().await.sequential_default);
        let mut merged_trackers = meta.trackers.clone();
        if !meta.is_private {
            for &tr in FALLBACK_TRACKERS {
                if !merged_trackers.iter().any(|existing| existing == tr) {
                    merged_trackers.push(tr.to_string());
                }
            }
        }
        let magnet = MagnetLink {
            info_hash: meta.info_hash,
            info_hash_hex: id.clone(),
            display_name: Some(meta.name.clone()),
            trackers: merged_trackers.clone(),
            exact_length: Some(meta.total_length),
            web_seeds: Vec::new(),
            peer_addresses: Vec::new(),
            selected_files: selected_files.clone(),
            raw_uri: String::new(),
        };
        let magnet_uri = magnet.to_uri();

        let (state_tx, state_rx) = watch::channel(!auto_start);
        let now_ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();

        let runtime = Arc::new(TorrentRuntime {
            id: id.clone(),
            info_hash: meta.info_hash,
            magnet_uri,
            added_at: now_ts,
            inner: RwLock::new(TorrentInner {
                name: meta.name.clone(),
                status: if auto_start {
                    TorrentStatus::Ready
                } else {
                    TorrentStatus::Paused
                },
                meta: None,
                cache: None,
                scheduler: None,
                metadata_assembler: MetadataAssembler::default(),
                sequential: seq,
                initial_selected_files: selected_files,
                trackers: merged_trackers,
                tracker_statuses: HashMap::new(),
                known_peers: HashSet::new(),
                connected_peers: HashMap::new(),
                seeders: 0,
                leechers: 0,
                download_bps: 0,
                upload_bps: 0,
                error: None,
                completed_emitted: false,
            }),
            paused_or_stopped: AtomicBool::new(!auto_start),
            removed: AtomicBool::new(false),
            total_downloaded_counter: AtomicU64::new(0),
            total_uploaded_counter: AtomicU64::new(0),
            next_stream_id: AtomicU64::new(0),
            state_watch: state_rx,
            state_watch_tx: state_tx,
            metadata_ready_notify: Arc::new(Notify::new()),
            work_notify: Arc::new(Notify::new()),
            piece_ready_notify: Arc::new(Notify::new()),
            new_peer_notify: Arc::new(Notify::new()),
            reannounce_notify: Arc::new(Notify::new()),
            events_tx: self.events_tx.clone(),
            settings: self.settings.clone(),
            no_upload_flag: self.no_upload_flag.clone(),
            plain_wins: AtomicU64::new(0),
            mse_fallback_wins: AtomicU64::new(0),
        });

        runtime.install_metadata(meta).await;
        self.torrents.write().await.insert(id.clone(), runtime.clone());
        self.spawn_torrent_orchestrator(runtime.clone());
        Ok(runtime.summary().await)
    }

    fn spawn_torrent_orchestrator(&self, runtime: Arc<TorrentRuntime>) {
        let peer_id = self.peer_id;
        let listen_port = self.listen_port;
        let dht = self.dht.clone();
        let utp = self.utp.clone();
        let settings = self.settings.clone();

        // 1. Peer Discovery Loop (Trackers + DHT + instant manual reannounce)
        let disc_rt = runtime.clone();
        let disc_settings = settings.clone();
        tokio::spawn(async move {
            let mut announced_once = false;
            loop {
                if disc_rt.removed.load(Ordering::Relaxed) {
                    break;
                }
                if !disc_rt.is_stopped_or_paused() {
                    let (trackers, is_private) = {
                        let g = disc_rt.inner.read().await;
                        (
                            g.trackers.clone(),
                            g.meta.as_ref().map(|m| m.is_private).unwrap_or(false),
                        )
                    };

                    let event = if !announced_once {
                        announced_once = true;
                        AnnounceEvent::Started
                    } else {
                        AnnounceEvent::None
                    };

                    let req = AnnounceRequest {
                        info_hash: disc_rt.info_hash,
                        peer_id,
                        port: listen_port,
                        uploaded: if disc_rt.no_upload_enabled() {
                            0
                        } else {
                            disc_rt.total_uploaded_counter.load(Ordering::Relaxed)
                        },
                        downloaded: disc_rt.total_downloaded_counter.load(Ordering::Relaxed),
                        left: 1,
                        event,
                        numwant: 200,
                    };

                    for url in trackers {
                        let rt_tr = disc_rt.clone();
                        let req_cl = req.clone();
                        tokio::spawn(async move {
                            match tracker::announce(&url, &req_cl).await {
                                Ok(resp) => {
                                    let count = resp.peers.len();
                                    {
                                        let mut g = rt_tr.inner.write().await;
                                        g.seeders = g.seeders.max(resp.seeders);
                                        g.leechers = g.leechers.max(resp.leechers);
                                        g.tracker_statuses.insert(
                                            url.clone(),
                                            TrackerStatus {
                                                url,
                                                status: "ok".to_string(),
                                                peers_found: count,
                                                seeders: resp.seeders,
                                                leechers: resp.leechers,
                                            },
                                        );
                                    }
                                    rt_tr.add_discovered_peers(resp.peers).await;
                                }
                                Err(e) => {
                                    let mut g = rt_tr.inner.write().await;
                                    g.tracker_statuses.insert(
                                        url.clone(),
                                        TrackerStatus {
                                            url,
                                            status: format!("error: {e}"),
                                            peers_found: 0,
                                            seeders: 0,
                                            leechers: 0,
                                        },
                                    );
                                }
                            }
                        });
                    }

                    if !is_private && disc_settings.read().await.dht_enabled {
                        if let Some(dht_node) = dht.clone() {
                            let rt_dht = disc_rt.clone();
                            tokio::spawn(async move {
                                let peers = dht_node.get_peers(rt_dht.info_hash, listen_port).await;
                                rt_dht.add_discovered_peers(peers).await;
                            });
                        }
                    }
                }
                let active_peers = disc_rt.inner.read().await.connected_peers.len();
                let wait_secs = if active_peers < 30 { 12 } else { 30 };
                tokio::select! {
                    _ = disc_rt.reannounce_notify.notified() => {},
                    _ = tokio::time::sleep(Duration::from_secs(wait_secs)) => {},
                }
            }
        });

        // 2. Smart Peer Connection Pool Loop:
        //    - Strictly prioritizes NEVER-TRIED peers ahead of retries (prevents dead-IP retry storms)
        //    - Exponential failure backoff: 30s -> 90s -> 300s -> 900s
        //    - Bounded 96 concurrent dials (released immediately after handshake so active peers reach max_peers)
        tokio::spawn(async move {
            #[derive(Clone, Copy)]
            struct DialState {
                last_attempt: Instant,
                failures: u32,
                in_progress: bool,
            }

            fn backoff_for_failures(failures: u32) -> Duration {
                match failures {
                    0 => Duration::from_secs(20),
                    1 => Duration::from_secs(30),
                    2 => Duration::from_secs(90),
                    3 => Duration::from_secs(300),
                    _ => Duration::from_secs(900),
                }
            }

            let dial_states: Arc<Mutex<HashMap<SocketAddr, DialState>>> =
                Arc::new(Mutex::new(HashMap::new()));
            let dial_sem = Arc::new(Semaphore::new(160));

            loop {
                if runtime.removed.load(Ordering::Relaxed) {
                    break;
                }
                let mut active_count = 0usize;
                if !runtime.is_stopped_or_paused() {
                    let max_peers = settings.read().await.max_peers_per_torrent;
                    let (active, disconnected_known): (usize, Vec<SocketAddr>) = {
                        let g = runtime.inner.read().await;
                        let active = g.connected_peers.len();
                        let list = g
                            .known_peers
                            .iter()
                            .copied()
                            .filter(|addr| !g.connected_peers.contains_key(addr))
                            .collect();
                        (active, list)
                    };
                    active_count = active;

                    let slots = max_peers.saturating_sub(active_count);
                    if slots > 0 && !disconnected_known.is_empty() {
                        let now = Instant::now();
                        let mut untried: Vec<SocketAddr> = Vec::new();
                        let mut retryable: Vec<(u32, Instant, SocketAddr)> = Vec::new();

                        {
                            let mut states = dial_states.lock().await;
                            // Keep dial_states bounded over long sessions
                            if states.len() > 8000 {
                                states.retain(|_, st| {
                                    st.in_progress
                                        || now.duration_since(st.last_attempt)
                                            < Duration::from_secs(1800)
                                });
                            }

                            for addr in disconnected_known {
                                match states.get(&addr) {
                                    None => untried.push(addr),
                                    Some(st) if !st.in_progress => {
                                        if now.duration_since(st.last_attempt)
                                            >= backoff_for_failures(st.failures)
                                        {
                                            retryable.push((st.failures, st.last_attempt, addr));
                                        }
                                    }
                                    Some(_) => {}
                                }
                            }
                        }

                        retryable.sort_by_key(|(fails, ts, _)| (*fails, *ts));

                        let batch_limit = slots.min(120);
                        let ordered = untried
                            .into_iter()
                            .chain(retryable.into_iter().map(|(_, _, addr)| addr))
                            .take(batch_limit);

                        for addr in ordered {
                            let Ok(permit) = dial_sem.clone().try_acquire_owned() else {
                                break;
                            };
                            {
                                let mut states = dial_states.lock().await;
                                states
                                    .entry(addr)
                                    .and_modify(|st| {
                                        st.in_progress = true;
                                        st.last_attempt = Instant::now();
                                    })
                                    .or_insert(DialState {
                                        last_attempt: Instant::now(),
                                        failures: 0,
                                        in_progress: true,
                                    });
                            }
                            let rt_p = runtime.clone();
                            let ds = dial_states.clone();
                            let utp_p = utp.clone();
                            tokio::spawn(async move {
                                let connected = run_peer_session(
                                    addr,
                                    rt_p,
                                    peer_id,
                                    listen_port,
                                    utp_p,
                                    Some(permit),
                                )
                                .await;
                                let mut states = ds.lock().await;
                                if let Some(st) = states.get_mut(&addr) {
                                    st.in_progress = false;
                                    st.last_attempt = Instant::now();
                                    if connected {
                                        st.failures = 0;
                                    } else {
                                        st.failures = st.failures.saturating_add(1);
                                    }
                                }
                            });
                        }
                    }
                }
                let poll_ms = if active_count < 30 { 500 } else { 1000 };
                tokio::select! {
                    _ = runtime.new_peer_notify.notified() => {},
                    _ = tokio::time::sleep(Duration::from_millis(poll_ms)) => {},
                }
            }
        });
    }

    pub async fn list_torrents(&self) -> Vec<TorrentSummary> {
        let rts: Vec<Arc<TorrentRuntime>> = self.torrents.read().await.values().cloned().collect();
        let mut out = Vec::with_capacity(rts.len());
        for rt in rts {
            out.push(rt.summary().await);
        }
        out.sort_by(|a, b| b.added_at.cmp(&a.added_at));
        out
    }

    pub async fn get_runtime(&self, id: &str) -> Option<Arc<TorrentRuntime>> {
        self.torrents.read().await.get(id).cloned()
    }

    pub async fn pause(&self, id: &str) -> bool {
        let Some(rt) = self.get_runtime(id).await else {
            return false;
        };
        rt.paused_or_stopped.store(true, Ordering::Relaxed);
        let _ = rt.state_watch_tx.send(true);
        rt.inner.write().await.status = TorrentStatus::Paused;
        rt.piece_ready_notify.notify_waiters();
        true
    }

    pub async fn resume(&self, id: &str) -> bool {
        let Some(rt) = self.get_runtime(id).await else {
            return false;
        };
        rt.paused_or_stopped.store(false, Ordering::Relaxed);
        let _ = rt.state_watch_tx.send(false);
        {
            let mut g = rt.inner.write().await;
            g.recompute_status(false);
        }
        rt.new_peer_notify.notify_waiters();
        rt.work_notify.notify_waiters();
        true
    }

    /// Re-verifies cached pieces in RAM (Zero-Disk mode) and wakes swarm discovery.
    pub async fn recheck(&self, id: &str) -> bool {
        let Some(rt) = self.get_runtime(id).await else {
            return false;
        };
        {
            let mut g = rt.inner.write().await;
            g.recompute_status(rt.is_stopped_or_paused());
        }
        rt.reannounce_notify.notify_waiters();
        rt.new_peer_notify.notify_waiters();
        true
    }

    /// Adds custom tracker URLs and/or manual `ip:port` peers to a live torrent and wakes discovery.
    pub async fn add_trackers_or_peers(
        &self,
        id: &str,
        trackers: Vec<String>,
        peers: Vec<String>,
    ) -> Option<(usize, usize)> {
        let rt = self.get_runtime(id).await?;
        let mut added_trackers = 0usize;
        let mut added_peers = 0usize;

        {
            let mut g = rt.inner.write().await;
            for raw in trackers {
                let url = raw.trim().to_string();
                if (url.starts_with("udp://")
                    || url.starts_with("http://")
                    || url.starts_with("https://"))
                    && !g.trackers.contains(&url)
                {
                    g.trackers.push(url);
                    added_trackers += 1;
                }
            }
            for raw_peer in peers {
                if let Ok(addr) = raw_peer.trim().parse::<SocketAddr>() {
                    if g.known_peers.insert(addr) {
                        added_peers += 1;
                    }
                }
            }
        }

        if added_trackers > 0 {
            rt.reannounce_notify.notify_waiters();
        }
        if added_peers > 0 {
            rt.new_peer_notify.notify_waiters();
        }
        Some((added_trackers, added_peers))
    }

    /// Forces immediate tracker announce + DHT peer refresh for a torrent.
    pub async fn reannounce(&self, id: &str) -> bool {
        let Some(rt) = self.get_runtime(id).await else {
            return false;
        };
        rt.reannounce_notify.notify_waiters();
        rt.new_peer_notify.notify_waiters();
        true
    }

    /// Pre-warms head + tail pieces of a video file into RAM for instant Android ExoPlayer start.
    pub async fn prewarm_file(&self, id: &str, file_index: Option<usize>) -> Option<(usize, usize)> {
        let rt = self.get_runtime(id).await?;
        rt.prewarm_file(file_index).await
    }

    /// Purges all unprotected pieces from RAM cache for a torrent and returns freed bytes.
    pub async fn purge_cache(&self, id: &str) -> Option<u64> {
        let rt = self.get_runtime(id).await?;
        let freed = {
            let mut g = rt.inner.write().await;
            let protected = g
                .scheduler
                .as_ref()
                .map(|s| s.protected_pieces())
                .unwrap_or_default();
            let before = g.cache.as_ref().map(|c| c.used_bytes()).unwrap_or(0);
            let evicted = g
                .cache
                .as_mut()
                .map(|c| c.purge(&protected))
                .unwrap_or_default();
            let after = g.cache.as_ref().map(|c| c.used_bytes()).unwrap_or(0);
            if let Some(sched) = g.scheduler.as_mut() {
                sched.mark_pieces_evicted(&evicted);
            }
            before.saturating_sub(after) as u64
        };
        Some(freed)
    }

    pub async fn update_torrent_settings(
        &self,
        id: &str,
        sequential: Option<bool>,
        selected_files: Option<Vec<usize>>,
    ) -> Option<TorrentDetail> {
        let rt = self.get_runtime(id).await?;
        {
            let mut g = rt.inner.write().await;
            if let Some(seq) = sequential {
                g.sequential = seq;
                if let Some(sched) = g.scheduler.as_mut() {
                    sched.sequential = seq;
                }
            }
            if let Some(sel) = selected_files {
                g.initial_selected_files = Some(sel.clone());
                if let Some(sched) = g.scheduler.as_mut() {
                    sched.set_selected_files(&sel);
                }
                g.completed_emitted = false;
                g.recompute_status(rt.is_stopped_or_paused());
            }
        }
        rt.work_notify.notify_waiters();
        Some(rt.detail().await)
    }

    pub async fn remove(&self, id: &str, _delete_files: bool) -> bool {
        let removed = self.torrents.write().await.remove(id);
        let Some(rt) = removed else {
            return false;
        };
        rt.removed.store(true, Ordering::Relaxed);
        let _ = rt.state_watch_tx.send(true);
        rt.piece_ready_notify.notify_waiters();
        // Zero-disk mode: dropping TorrentRuntime automatically frees its RAM piece cache!
        let _ = self.events_tx.send(TorrentEvent::Removed {
            id: id.to_string(),
        });
        true
    }
}
