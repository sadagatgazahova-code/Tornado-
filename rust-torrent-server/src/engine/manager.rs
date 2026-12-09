use crate::engine::peer_conn::{metadata_piece_count, run_peer_session};
use crate::engine::scheduler::{BlockRequest, PieceScheduler};
use crate::engine::storage::TorrentStorage;
use crate::protocol::dht::DhtNode;
use crate::protocol::magnet::{InfoHash, MagnetLink};
use crate::protocol::metainfo::TorrentMetainfo;
use crate::protocol::tracker::{self, AnnounceEvent, AnnounceRequest};
use crate::protocol::wire::{generate_peer_id, METADATA_PIECE_SIZE};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::sync::{broadcast, watch, Mutex, Notify, RwLock};
use tracing::{info, warn};

/// Default fallback open trackers added when a magnet link has zero trackers.
const FALLBACK_TRACKERS: &[&str] = &[
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://exodus.desync.com:6969/announce",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TorrentStatus {
    FetchingMetadata,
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
}

impl Default for ServerSettings {
    fn default() -> Self {
        Self {
            max_download_bps: 0, // unlimited
            max_upload_bps: 0,
            max_peers_per_torrent: 60,
            sequential_default: true, // fast first-file availability for iPhone transfer
            dht_enabled: true,
            pex_enabled: true,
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
}

struct TorrentInner {
    name: String,
    status: TorrentStatus,
    meta: Option<TorrentMetainfo>,
    storage: Option<TorrentStorage>,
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

pub struct TorrentRuntime {
    pub id: String,
    pub info_hash: InfoHash,
    pub magnet_uri: String,
    pub added_at: u64,
    pub download_dir: PathBuf,
    inner: RwLock<TorrentInner>,
    paused_or_stopped: AtomicBool,
    removed: AtomicBool,
    total_downloaded_counter: AtomicU64,
    total_uploaded_counter: AtomicU64,
    pub state_watch: watch::Receiver<bool>,
    state_watch_tx: watch::Sender<bool>,
    pub metadata_ready_notify: Arc<Notify>,
    new_peer_notify: Arc<Notify>,
    events_tx: broadcast::Sender<TorrentEvent>,
    settings: Arc<RwLock<ServerSettings>>,
    write_lock: Mutex<()>,
}

impl TorrentRuntime {
    pub fn is_stopped_or_paused(&self) -> bool {
        self.paused_or_stopped.load(Ordering::Relaxed) || self.removed.load(Ordering::Relaxed)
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

    pub async fn install_metadata(&self, meta: TorrentMetainfo) {
        let (name, file_count, storage, selected) = {
            let mut guard = self.inner.write().await;
            if guard.meta.is_some() {
                return;
            }
            let name = meta.name.clone();
            let file_count = meta.files.len();
            let sched = PieceScheduler::new(
                meta.clone(),
                guard.sequential,
                guard.initial_selected_files.clone(),
            );
            let selected = sched.selected_files.clone();
            let storage = TorrentStorage::new(self.download_dir.clone(), meta.clone());
            guard.name = name.clone();
            guard.meta = Some(meta);
            guard.storage = Some(storage.clone());
            guard.scheduler = Some(sched);
            guard.status = if self.is_stopped_or_paused() {
                TorrentStatus::Paused
            } else {
                TorrentStatus::Downloading
            };
            (name, file_count, storage, selected)
        };

        if let Err(e) = storage.prepare_files(&selected).await {
            warn!("Failed to prepare files for {}: {e}", self.id);
        }

        // Verify any pre-existing files on disk for instant resume
        let verified = storage.verify_existing_pieces().await;
        if verified.iter().any(|&v| v) {
            let mut guard = self.inner.write().await;
            if let Some(sched) = guard.scheduler.as_mut() {
                sched.set_verified_bitmap(verified);
                if sched.is_complete() {
                    guard.status = TorrentStatus::Seeding;
                }
            }
        }

        self.metadata_ready_notify.notify_waiters();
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
        let client_guess = String::from_utf8_lossy(&peer_id[..8]).to_string();
        let mut guard = self.inner.write().await;
        guard.connected_peers.insert(
            addr,
            PeerStats {
                client: client_guess,
                downloaded_bytes: 0,
                uploaded_bytes: 0,
            },
        );
    }

    pub async fn set_peer_client(&self, addr: SocketAddr, client: String) {
        if let Some(p) = self.inner.write().await.connected_peers.get_mut(&addr) {
            p.client = client;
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

        let completed_piece = {
            let mut guard = self.inner.write().await;
            if let Some(p) = guard.connected_peers.get_mut(&addr) {
                p.downloaded_bytes += block_len;
            }
            let maybe_piece = guard
                .scheduler
                .as_mut()
                .and_then(|s| s.record_block(piece_idx, begin, block));
            let storage = guard.storage.clone();
            (maybe_piece, storage)
        };

        if let (Some(piece_data), Some(storage)) = completed_piece {
            if storage.verify_piece_hash(piece_idx, &piece_data) {
                let _lock = self.write_lock.lock().await;
                if let Err(e) = storage.write_piece(piece_idx, &piece_data).await {
                    warn!("Disk write failed for {} piece {}: {e}", self.id, piece_idx);
                    return;
                }
                let mut completed_now = None;
                {
                    let mut guard = self.inner.write().await;
                    if let Some(sched) = guard.scheduler.as_mut() {
                        sched.mark_piece_verified(piece_idx);
                        if sched.is_complete() && !guard.completed_emitted {
                            guard.status = TorrentStatus::Seeding;
                            guard.completed_emitted = true;
                            completed_now = Some(guard.name.clone());
                        }
                    }
                }
                if let Some(name) = completed_now {
                    info!("Torrent completed: {} ({})", name, self.id);
                    let _ = self.events_tx.send(TorrentEvent::Completed {
                        id: self.id.clone(),
                        name,
                    });
                }
            } else {
                warn!("SHA-1 hash mismatch for {} piece {} from {addr}", self.id, piece_idx);
            }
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

    pub async fn read_verified_slice(
        &self,
        piece_idx: usize,
        begin: u32,
        length: u32,
    ) -> Option<Vec<u8>> {
        let storage = {
            let guard = self.inner.read().await;
            let has = guard
                .scheduler
                .as_ref()
                .map(|s| s.has_verified_piece(piece_idx))
                .unwrap_or(false);
            if !has {
                return None;
            }
            guard.storage.clone()?
        };
        storage.read_slice(piece_idx, begin, length).await.ok()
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
                if guard.known_peers.len() < 1000 && guard.known_peers.insert(p) {
                    added = true;
                }
            }
        }
        if added {
            self.new_peer_notify.notify_waiters();
        }
    }

    pub async fn summary(&self) -> TorrentSummary {
        let guard = self.inner.read().await;
        let (total_bytes, downloaded_bytes, file_count) = match (&guard.meta, &guard.scheduler) {
            (Some(meta), Some(sched)) => (
                sched.wanted_total_bytes(),
                sched.wanted_verified_bytes(),
                meta.files.len(),
            ),
            _ => (0, 0, 0),
        };
        let progress = if total_bytes == 0 {
            if matches!(guard.status, TorrentStatus::Seeding) {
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
                                name: file_name,
                                length: f.length,
                                downloaded_bytes: dl,
                                progress: prog,
                                selected: sched.selected_files.get(i).copied().unwrap_or(true),
                                ready_for_iphone: prog >= 0.9999 && f.length > 0,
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

    pub async fn file_disk_path(&self, file_index: usize) -> Option<(PathBuf, String, u64)> {
        let guard = self.inner.read().await;
        let meta = guard.meta.as_ref()?;
        let storage = guard.storage.as_ref()?;
        let entry = meta.files.get(file_index)?;
        let abs = storage.file_abs_path(file_index)?;
        let file_name = entry
            .path
            .file_name()
            .map(|s| s.to_string_lossy().to_string())
            .unwrap_or_else(|| entry.display_path.clone());
        Some((abs, file_name, entry.length))
    }

    pub async fn completed_files_for_archive(&self) -> Option<(String, Vec<(String, PathBuf, u64)>)> {
        let guard = self.inner.read().await;
        let meta = guard.meta.as_ref()?;
        let storage = guard.storage.as_ref()?;
        let sched = guard.scheduler.as_ref()?;
        let mut items = Vec::new();
        for (i, f) in meta.files.iter().enumerate() {
            if !sched.selected_files.get(i).copied().unwrap_or(true) {
                continue;
            }
            let (_, prog) = sched.file_progress(i);
            if prog >= 0.9999 {
                if let Some(abs) = storage.file_abs_path(i) {
                    if abs.exists() {
                        items.push((f.display_path.clone(), abs, f.length));
                    }
                }
            }
        }
        Some((meta.name.clone(), items))
    }
}

pub struct TorrentManager {
    pub download_dir: PathBuf,
    pub listen_port: u16,
    peer_id: [u8; 20],
    started_at: Instant,
    dht: Option<Arc<DhtNode>>,
    torrents: Arc<RwLock<HashMap<String, Arc<TorrentRuntime>>>>,
    settings: Arc<RwLock<ServerSettings>>,
    events_tx: broadcast::Sender<TorrentEvent>,
}

impl TorrentManager {
    pub async fn new(
        download_dir: PathBuf,
        listen_port: u16,
        enable_dht: bool,
    ) -> std::io::Result<Arc<Self>> {
        tokio::fs::create_dir_all(&download_dir).await?;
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

        let (events_tx, _) = broadcast::channel(256);
        let settings = Arc::new(RwLock::new(ServerSettings {
            dht_enabled: enable_dht,
            ..Default::default()
        }));

        let mgr = Arc::new(Self {
            download_dir,
            listen_port,
            peer_id: generate_peer_id(),
            started_at: Instant::now(),
            dht,
            torrents: Arc::new(RwLock::new(HashMap::new())),
            settings,
            events_tx,
        });

        // Start 1-second speed & progress ticker
        let tick_mgr = mgr.clone();
        tokio::spawn(async move {
            let mut prev_dl: HashMap<String, u64> = HashMap::new();
            let mut prev_ul: HashMap<String, u64> = HashMap::new();
            let mut interval = tokio::time::interval(Duration::from_secs(1));
            loop {
                interval.tick().await;
                let list: Vec<Arc<TorrentRuntime>> =
                    tick_mgr.torrents.read().await.values().cloned().collect();
                for rt in list {
                    let cur_dl = rt.total_downloaded_counter.load(Ordering::Relaxed);
                    let cur_ul = rt.total_uploaded_counter.load(Ordering::Relaxed);
                    let dl_bps = cur_dl.saturating_sub(*prev_dl.get(&rt.id).unwrap_or(&cur_dl));
                    let ul_bps = cur_ul.saturating_sub(*prev_ul.get(&rt.id).unwrap_or(&cur_ul));
                    prev_dl.insert(rt.id.clone(), cur_dl);
                    prev_ul.insert(rt.id.clone(), cur_ul);

                    {
                        let mut guard = rt.inner.write().await;
                        guard.download_bps = dl_bps;
                        guard.upload_bps = ul_bps;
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

    pub async fn update_settings(&self, new_settings: ServerSettings) -> ServerSettings {
        let mut guard = self.settings.write().await;
        *guard = new_settings.clone();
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
        if trackers.is_empty() && parsed.peer_addresses.is_empty() {
            trackers.extend(FALLBACK_TRACKERS.iter().map(|s| s.to_string()));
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
            download_dir: self.download_dir.clone(),
            inner: RwLock::new(TorrentInner {
                name: display_name,
                status: if auto_start {
                    TorrentStatus::FetchingMetadata
                } else {
                    TorrentStatus::Paused
                },
                meta: None,
                storage: None,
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
            state_watch: state_rx,
            state_watch_tx: state_tx,
            metadata_ready_notify: Arc::new(Notify::new()),
            new_peer_notify: Arc::new(Notify::new()),
            events_tx: self.events_tx.clone(),
            settings: self.settings.clone(),
            write_lock: Mutex::new(()),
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
        let magnet = MagnetLink {
            info_hash: meta.info_hash,
            info_hash_hex: id.clone(),
            display_name: Some(meta.name.clone()),
            trackers: meta.trackers.clone(),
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
            download_dir: self.download_dir.clone(),
            inner: RwLock::new(TorrentInner {
                name: meta.name.clone(),
                status: if auto_start {
                    TorrentStatus::Downloading
                } else {
                    TorrentStatus::Paused
                },
                meta: None,
                storage: None,
                scheduler: None,
                metadata_assembler: MetadataAssembler::default(),
                sequential: seq,
                initial_selected_files: selected_files,
                trackers: meta.trackers.clone(),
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
            state_watch: state_rx,
            state_watch_tx: state_tx,
            metadata_ready_notify: Arc::new(Notify::new()),
            new_peer_notify: Arc::new(Notify::new()),
            events_tx: self.events_tx.clone(),
            settings: self.settings.clone(),
            write_lock: Mutex::new(()),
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
        let settings = self.settings.clone();

        // 1. Peer Discovery Loop (Trackers + DHT)
        let disc_rt = runtime.clone();
        let disc_settings = settings.clone();
        tokio::spawn(async move {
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

                    // Query all trackers concurrently
                    let req = AnnounceRequest {
                        info_hash: disc_rt.info_hash,
                        peer_id,
                        port: listen_port,
                        uploaded: disc_rt.total_uploaded_counter.load(Ordering::Relaxed),
                        downloaded: disc_rt.total_downloaded_counter.load(Ordering::Relaxed),
                        left: 1,
                        event: AnnounceEvent::Started,
                        numwant: 80,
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

                    // Query Mainline DHT if enabled and torrent is not private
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
                tokio::time::sleep(Duration::from_secs(30)).await;
            }
        });

        // 2. Peer Connection Pool Loop
        tokio::spawn(async move {
            let mut attempted: HashMap<SocketAddr, Instant> = HashMap::new();
            loop {
                if runtime.removed.load(Ordering::Relaxed) {
                    break;
                }
                if !runtime.is_stopped_or_paused() {
                    let max_peers = settings.read().await.max_peers_per_torrent;
                    let (active_count, candidates): (usize, Vec<SocketAddr>) = {
                        let g = runtime.inner.read().await;
                        let active = g.connected_peers.len();
                        let now = Instant::now();
                        let cands = g
                            .known_peers
                            .iter()
                            .copied()
                            .filter(|addr| {
                                !g.connected_peers.contains_key(addr)
                                    && attempted
                                        .get(addr)
                                        .map(|t| now.duration_since(*t) > Duration::from_secs(20))
                                        .unwrap_or(true)
                            })
                            .collect();
                        (active, cands)
                    };

                    let slots = max_peers.saturating_sub(active_count);
                    for addr in candidates.into_iter().take(slots.min(12)) {
                        attempted.insert(addr, Instant::now());
                        let rt_p = runtime.clone();
                        tokio::spawn(async move {
                            run_peer_session(addr, rt_p, peer_id, listen_port).await;
                        });
                    }
                }
                tokio::select! {
                    _ = runtime.new_peer_notify.notified() => {},
                    _ = tokio::time::sleep(Duration::from_secs(2)) => {},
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
            g.status = if g.meta.is_none() {
                TorrentStatus::FetchingMetadata
            } else if g.scheduler.as_ref().map(|s| s.is_complete()).unwrap_or(false) {
                TorrentStatus::Seeding
            } else {
                TorrentStatus::Downloading
            };
        }
        rt.new_peer_notify.notify_waiters();
        true
    }

    pub async fn recheck(&self, id: &str) -> bool {
        let Some(rt) = self.get_runtime(id).await else {
            return false;
        };
        let storage = {
            let mut g = rt.inner.write().await;
            g.status = TorrentStatus::Checking;
            g.storage.clone()
        };
        if let Some(st) = storage {
            let verified = st.verify_existing_pieces().await;
            let mut g = rt.inner.write().await;
            if let Some(sched) = g.scheduler.as_mut() {
                sched.set_verified_bitmap(verified);
                g.status = if rt.is_stopped_or_paused() {
                    TorrentStatus::Paused
                } else if sched.is_complete() {
                    TorrentStatus::Seeding
                } else {
                    TorrentStatus::Downloading
                };
            }
        }
        true
    }

    pub async fn update_torrent_settings(
        &self,
        id: &str,
        sequential: Option<bool>,
        selected_files: Option<Vec<usize>>,
    ) -> Option<TorrentDetail> {
        let rt = self.get_runtime(id).await?;
        let storage_prep = {
            let mut g = rt.inner.write().await;
            if let Some(seq) = sequential {
                g.sequential = seq;
                if let Some(sched) = g.scheduler.as_mut() {
                    sched.sequential = seq;
                }
            }
            if let Some(sel) = selected_files {
                g.initial_selected_files = Some(sel.clone());
                let sched_res = if let Some(sched) = g.scheduler.as_mut() {
                    sched.set_selected_files(&sel);
                    Some((sched.is_complete(), sched.selected_files.clone()))
                } else {
                    None
                };
                if let Some((complete, sel_mask)) = sched_res {
                    if !complete && !rt.is_stopped_or_paused() {
                        g.status = TorrentStatus::Downloading;
                        g.completed_emitted = false;
                    }
                    Some((g.storage.clone(), sel_mask))
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some((Some(st), sel_mask)) = storage_prep {
            let _ = st.prepare_files(&sel_mask).await;
        }
        Some(rt.detail().await)
    }

    pub async fn remove(&self, id: &str, delete_files: bool) -> bool {
        let removed = self.torrents.write().await.remove(id);
        let Some(rt) = removed else {
            return false;
        };
        rt.removed.store(true, Ordering::Relaxed);
        let _ = rt.state_watch_tx.send(true);
        if delete_files {
            if let Some(st) = rt.inner.read().await.storage.clone() {
                let _ = st.delete_files().await;
            }
        }
        let _ = self.events_tx.send(TorrentEvent::Removed {
            id: id.to_string(),
        });
        true
    }
}
