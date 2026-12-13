use crate::protocol::metainfo::TorrentMetainfo;
use crate::protocol::wire::DEFAULT_BLOCK_SIZE;
use std::collections::{HashMap, HashSet};
use std::net::SocketAddr;
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct BlockRequest {
    pub piece: u32,
    pub begin: u32,
    pub length: u32,
}

#[derive(Debug, Clone, Copy)]
pub struct StreamWindow {
    pub head_piece: usize,
    pub current_piece: usize,
    pub end_piece: usize,
    pub tail_hint_piece: Option<usize>,
}

#[derive(Debug)]
struct PieceBuffer {
    data: Vec<u8>,
    received_blocks: Vec<bool>,
    in_flight: HashMap<u32, Instant>,
    block_count: usize,
}

impl PieceBuffer {
    fn new(piece_size: usize) -> Self {
        let block_count = piece_size.div_ceil(DEFAULT_BLOCK_SIZE as usize);
        Self {
            data: vec![0u8; piece_size],
            received_blocks: vec![false; block_count],
            in_flight: HashMap::new(),
            block_count,
        }
    }

    fn is_complete(&self) -> bool {
        self.received_blocks.iter().all(|&b| b)
    }

    fn block_bounds(&self, block_idx: usize) -> (u32, u32) {
        let begin = (block_idx as u32) * DEFAULT_BLOCK_SIZE;
        let remaining = self.data.len() - (begin as usize);
        let len = remaining.min(DEFAULT_BLOCK_SIZE as usize) as u32;
        (begin, len)
    }
}

/// On-demand stream-first piece and block scheduler for Zero-Disk BitTorrent Relay.
/// Prioritizes live HTTP stream & Range cursors so pieces flow straight from BitTorrent peers
/// through RAM to the iPhone/Android client with zero pre-downloading to server disk.
pub struct PieceScheduler {
    meta: TorrentMetainfo,
    pub sequential: bool,
    pub on_demand_only: bool,
    pub selected_files: Vec<bool>,
    wanted_pieces: Vec<bool>,
    /// Pieces currently present and verified in RAM cache.
    cached_pieces: Vec<bool>,
    /// Pieces that have been verified & streamed at least once during this session.
    ever_verified_pieces: Vec<bool>,
    active_pieces: HashMap<usize, PieceBuffer>,
    peer_bitfields: HashMap<SocketAddr, Vec<bool>>,
    piece_availability: Vec<u32>,
    /// Live HTTP download / video stream cursors keyed by stream ID.
    stream_windows: HashMap<u64, StreamWindow>,
    /// Explicit short-lived head/tail pre-warm pieces requested by the client right before playback.
    prewarm_pieces: Vec<usize>,
    prewarm_expires: Option<Instant>,
    lookahead_pieces: usize,
}

impl PieceScheduler {
    pub fn new(
        meta: TorrentMetainfo,
        sequential: bool,
        on_demand_only: bool,
        selected_indices: Option<Vec<usize>>,
        ram_cache_bytes: usize,
    ) -> Self {
        let file_count = meta.files.len();
        let mut selected_files = vec![true; file_count];
        if let Some(indices) = selected_indices {
            if !indices.is_empty() {
                selected_files.fill(false);
                for idx in indices {
                    if idx < file_count {
                        selected_files[idx] = true;
                    }
                }
            }
        }

        let piece_len = (meta.piece_length as usize).max(16 * 1024);
        // Pre-fetch up to half the RAM cache budget ahead of each live stream cursor (clamped 4..=48 pieces)
        let lookahead_pieces = ((ram_cache_bytes / 2) / piece_len).clamp(4, 48);
        let piece_count = meta.pieces.len();

        let mut sched = Self {
            meta,
            sequential,
            on_demand_only,
            selected_files,
            wanted_pieces: vec![true; piece_count],
            cached_pieces: vec![false; piece_count],
            ever_verified_pieces: vec![false; piece_count],
            active_pieces: HashMap::new(),
            peer_bitfields: HashMap::new(),
            piece_availability: vec![0; piece_count],
            stream_windows: HashMap::new(),
            prewarm_pieces: Vec::new(),
            prewarm_expires: None,
            lookahead_pieces,
        };
        sched.recompute_wanted_pieces();
        sched
    }

    pub fn update_cache_budget(&mut self, ram_cache_bytes: usize) {
        let piece_len = (self.meta.piece_length as usize).max(16 * 1024);
        self.lookahead_pieces = ((ram_cache_bytes / 2) / piece_len).clamp(4, 48);
    }

    pub fn register_stream(
        &mut self,
        stream_id: u64,
        start_piece: usize,
        end_piece: usize,
        tail_hint_piece: Option<usize>,
    ) {
        let max_idx = self.meta.pieces.len().saturating_sub(1);
        let clamped_start = start_piece.min(max_idx);
        self.stream_windows.insert(
            stream_id,
            StreamWindow {
                head_piece: clamped_start,
                current_piece: clamped_start,
                end_piece: end_piece.min(max_idx),
                tail_hint_piece: tail_hint_piece.map(|p| p.min(max_idx)),
            },
        );
    }

    pub fn advance_stream(&mut self, stream_id: u64, next_piece: usize) {
        let max_idx = self.meta.pieces.len().saturating_sub(1);
        if let Some(w) = self.stream_windows.get_mut(&stream_id) {
            w.current_piece = next_piece.min(max_idx);
        }
    }

    pub fn unregister_stream(&mut self, stream_id: u64) {
        self.stream_windows.remove(&stream_id);
        if self.on_demand_only && self.stream_windows.is_empty() {
            // Stop assembling pieces that are no longer needed by any active client stream
            self.active_pieces.clear();
        }
    }

    /// Schedules a tiny bounded set of pieces (e.g. head + tail of a video file) for immediate RAM
    /// pre-warming before the player opens the HTTP Range connection. Automatically expires after `ttl`.
    pub fn set_prewarm(&mut self, pieces: Vec<usize>, ttl: Duration) {
        let max_idx = self.meta.pieces.len();
        self.prewarm_pieces = pieces
            .into_iter()
            .filter(|&p| p < max_idx)
            .collect();
        self.prewarm_expires = if self.prewarm_pieces.is_empty() {
            None
        } else {
            Some(Instant::now() + ttl)
        };
    }

    fn has_active_prewarm(&self) -> bool {
        if self.prewarm_pieces.is_empty() {
            return false;
        }
        self.prewarm_expires
            .map(|exp| Instant::now() < exp)
            .unwrap_or(false)
    }

    pub fn active_stream_count(&self) -> usize {
        self.stream_windows.len()
    }

    /// Returns the set of piece indices currently protected by active HTTP streams or prewarm
    /// (head piece + short rewind cushion + current cursor + lookahead window + tail moov/cues),
    /// preventing premature RAM cache eviction during seeks and -10s rewinds.
    pub fn protected_pieces(&self) -> HashSet<usize> {
        let mut set = HashSet::new();
        for w in self.stream_windows.values() {
            set.insert(w.head_piece);
            let rewind_start = w.current_piece.saturating_sub(2).max(w.head_piece);
            let lookahead_end = (w.current_piece + self.lookahead_pieces).min(w.end_piece);
            for p in rewind_start..=lookahead_end {
                set.insert(p);
            }
            if let Some(tail) = w.tail_hint_piece {
                set.insert(tail);
            }
        }
        if self.has_active_prewarm() {
            for &p in &self.prewarm_pieces {
                set.insert(p);
            }
        }
        set
    }

    pub fn set_selected_files(&mut self, indices: &[usize]) {
        self.selected_files.fill(false);
        for &idx in indices {
            if idx < self.selected_files.len() {
                self.selected_files[idx] = true;
            }
        }
        self.recompute_wanted_pieces();
    }

    fn recompute_wanted_pieces(&mut self) {
        self.wanted_pieces.fill(false);
        for (file_idx, &selected) in self.selected_files.iter().enumerate() {
            if selected {
                if let Some((start, end)) = self.meta.file_piece_range(file_idx) {
                    for p in start..=end {
                        self.wanted_pieces[p] = true;
                    }
                }
            }
        }
    }

    pub fn update_peer_bitfield(&mut self, peer: SocketAddr, bits: &[u8]) {
        self.remove_peer(&peer);
        let piece_count = self.meta.pieces.len();
        let mut peer_has = vec![false; piece_count];
        for piece_idx in 0..piece_count {
            let byte_idx = piece_idx / 8;
            let bit_idx = 7 - (piece_idx % 8);
            if let Some(&b) = bits.get(byte_idx) {
                if (b & (1 << bit_idx)) != 0 {
                    peer_has[piece_idx] = true;
                    self.piece_availability[piece_idx] += 1;
                }
            }
        }
        self.peer_bitfields.insert(peer, peer_has);
    }

    pub fn set_peer_have_all(&mut self, peer: SocketAddr) {
        self.remove_peer(&peer);
        let piece_count = self.meta.pieces.len();
        for a in &mut self.piece_availability {
            *a += 1;
        }
        self.peer_bitfields.insert(peer, vec![true; piece_count]);
    }

    pub fn peer_have(&mut self, peer: SocketAddr, piece_idx: usize) {
        if piece_idx >= self.meta.pieces.len() {
            return;
        }
        let entry = self
            .peer_bitfields
            .entry(peer)
            .or_insert_with(|| vec![false; self.meta.pieces.len()]);
        if !entry[piece_idx] {
            entry[piece_idx] = true;
            self.piece_availability[piece_idx] += 1;
        }
    }

    pub fn remove_peer(&mut self, peer: &SocketAddr) {
        if let Some(old) = self.peer_bitfields.remove(peer) {
            for (idx, has) in old.into_iter().enumerate() {
                if has {
                    self.piece_availability[idx] = self.piece_availability[idx].saturating_sub(1);
                }
            }
        }
    }

    /// True if there is at least one piece we currently want to pull from peers.
    pub fn needs_any_piece(&self) -> bool {
        if !self.stream_windows.is_empty() {
            for w in self.stream_windows.values() {
                let end = (w.current_piece + self.lookahead_pieces).min(w.end_piece);
                for p in w.current_piece..=end {
                    if !self.cached_pieces[p] {
                        return true;
                    }
                }
                if let Some(tail) = w.tail_hint_piece {
                    if !self.cached_pieces[tail] {
                        return true;
                    }
                }
            }
            return false;
        }
        if self.has_active_prewarm() {
            if self.prewarm_pieces.iter().any(|&p| !self.cached_pieces[p]) {
                return true;
            }
        }
        if self.on_demand_only {
            return false;
        }
        self.wanted_pieces
            .iter()
            .enumerate()
            .any(|(i, &w)| w && !self.cached_pieces[i])
    }

    pub fn is_complete(&self) -> bool {
        !self.needs_any_piece() && !self.on_demand_only
    }

    pub fn wanted_total_bytes(&self) -> u64 {
        self.wanted_pieces
            .iter()
            .enumerate()
            .filter(|(_, &w)| w)
            .map(|(i, _)| self.meta.piece_size(i) as u64)
            .sum()
    }

    pub fn wanted_verified_bytes(&self) -> u64 {
        self.wanted_pieces
            .iter()
            .enumerate()
            .filter(|(i, &w)| w && self.ever_verified_pieces[*i])
            .map(|(i, _)| self.meta.piece_size(i) as u64)
            .sum()
    }

    pub fn file_progress(&self, file_idx: usize) -> (u64, f64) {
        let Some(file) = self.meta.files.get(file_idx) else {
            return (0, 0.0);
        };
        if file.length == 0 {
            return (0, 1.0);
        }
        let Some((start, end)) = self.meta.file_piece_range(file_idx) else {
            return (0, 0.0);
        };
        let mut verified = 0u64;
        let file_start = file.offset;
        let file_end = file.offset + file.length;
        for p in start..=end {
            if self.ever_verified_pieces[p] {
                let p_start = (p as u64) * (self.meta.piece_length as u64);
                let p_end = p_start + (self.meta.piece_size(p) as u64);
                let overlap_start = p_start.max(file_start);
                let overlap_end = p_end.min(file_end);
                if overlap_end > overlap_start {
                    verified += overlap_end - overlap_start;
                }
            }
        }
        let pct = (verified as f64) / (file.length as f64);
        (verified, pct.clamp(0.0, 1.0))
    }

    /// Piece map state for UI canvas:
    /// `0` = not yet fetched, `1` = actively streaming/downloading, `2` = cached in RAM / streamed, `3` = skipped.
    pub fn piece_states(&self) -> Vec<u8> {
        (0..self.meta.pieces.len())
            .map(|i| {
                if self.cached_pieces[i] {
                    2
                } else if self.active_pieces.contains_key(&i) {
                    1
                } else if self.ever_verified_pieces[i] {
                    2
                } else if !self.wanted_pieces[i] {
                    3
                } else {
                    0
                }
            })
            .collect()
    }

    pub fn our_bitfield(&self) -> Vec<u8> {
        let byte_len = self.meta.pieces.len().div_ceil(8);
        let mut out = vec![0u8; byte_len];
        for (idx, &done) in self.cached_pieces.iter().enumerate() {
            if done {
                out[idx / 8] |= 1 << (7 - (idx % 8));
            }
        }
        out
    }

    /// Picks up to `max_requests` 16 KiB block requests for an unchoked peer,
    /// strictly prioritizing active HTTP stream cursors first!
    ///
    /// Uses a 2-pass strategy to maximize aggregate swarm throughput:
    /// - Pass 1 (Zero-Duplicate Parallel Spread): assigns ONLY blocks not currently in-flight on
    ///   other peers (or whose in-flight request timed out: 800ms on the immediate playback cursor
    ///   piece, 1.8s on other urgent pieces, 2.5s on lookahead pieces). This lets 10+ peers
    ///   download different 16 KiB blocks of the SAME 4–8 MiB piece simultaneously instead of
    ///   duplicating blocks 0..127!
    /// - Pass 2 (Capped Endgame Straggler Recovery): ONLY when Pass 1 could not fill `max_requests`
    ///   (meaning every missing block across the priority window is already in-flight), duplicates
    ///   up to 16 oldest in-flight blocks of the top 2 urgent pieces so a single slow peer can
    ///   never stall playback start or seeks.
    pub fn next_requests_for_peer(
        &mut self,
        peer: &SocketAddr,
        already_in_flight_on_peer: &HashSet<BlockRequest>,
        max_requests: usize,
    ) -> Vec<BlockRequest> {
        let Some(peer_has) = self.peer_bitfields.get(peer) else {
            return Vec::new();
        };

        let priority_list = self.build_priority_piece_list(peer_has);
        if priority_list.is_empty() || max_requests == 0 {
            return Vec::new();
        }

        let now = Instant::now();
        let cursor_stale_timeout = Duration::from_millis(800);
        let urgent_stale_timeout = Duration::from_millis(1800);
        let normal_stale_timeout = Duration::from_millis(2500);
        let cursor_piece = priority_list[0];
        let urgent_set: HashSet<usize> = priority_list.iter().take(3).copied().collect();

        let mut requests = Vec::with_capacity(max_requests);
        let mut picked_now = HashSet::with_capacity(max_requests);

        // Pass 1: Parallel spread — only request unassigned or stale blocks across all priority pieces
        for &piece_idx in &priority_list {
            if requests.len() >= max_requests {
                break;
            }
            let block_timeout = if piece_idx == cursor_piece {
                cursor_stale_timeout
            } else if urgent_set.contains(&piece_idx) {
                urgent_stale_timeout
            } else {
                normal_stale_timeout
            };

            let piece_size = self.meta.piece_size(piece_idx);
            let buf = self
                .active_pieces
                .entry(piece_idx)
                .or_insert_with(|| PieceBuffer::new(piece_size));

            for b_idx in 0..buf.block_count {
                if requests.len() >= max_requests {
                    break;
                }
                if buf.received_blocks[b_idx] {
                    continue;
                }
                let (begin, length) = buf.block_bounds(b_idx);
                let req = BlockRequest {
                    piece: piece_idx as u32,
                    begin,
                    length,
                };
                if already_in_flight_on_peer.contains(&req) || picked_now.contains(&req) {
                    continue;
                }
                let recently_requested = buf
                    .in_flight
                    .get(&begin)
                    .map(|t| now.duration_since(*t) < block_timeout)
                    .unwrap_or(false);
                if recently_requested {
                    continue;
                }
                buf.in_flight.insert(begin, now);
                picked_now.insert(req);
                requests.push(req);
            }
        }

        // Pass 2: Capped Endgame — only if every missing block in the priority window is already
        // in-flight elsewhere, duplicate up to 16 oldest stragglers on the top 2 urgent pieces.
        if requests.len() < max_requests {
            let endgame_budget = (max_requests - requests.len()).min(16);
            let mut stragglers: Vec<(Duration, usize, BlockRequest)> = Vec::new();
            for &piece_idx in priority_list.iter().take(2) {
                let Some(buf) = self.active_pieces.get(&piece_idx) else {
                    continue;
                };
                for b_idx in 0..buf.block_count {
                    if buf.received_blocks[b_idx] {
                        continue;
                    }
                    let (begin, length) = buf.block_bounds(b_idx);
                    let req = BlockRequest {
                        piece: piece_idx as u32,
                        begin,
                        length,
                    };
                    if already_in_flight_on_peer.contains(&req) || picked_now.contains(&req) {
                        continue;
                    }
                    if let Some(&sent_at) = buf.in_flight.get(&begin) {
                        let age = now.duration_since(sent_at);
                        stragglers.push((age, piece_idx, req));
                    }
                }
            }
            // Race the oldest in-flight blocks first (highest stall risk)
            stragglers.sort_by(|a, b| b.0.cmp(&a.0));
            for (_age, piece_idx, req) in stragglers.into_iter().take(endgame_budget) {
                if let Some(buf) = self.active_pieces.get_mut(&piece_idx) {
                    buf.in_flight.insert(req.begin, now);
                }
                picked_now.insert(req);
                requests.push(req);
            }
        }

        requests
    }

    fn build_priority_piece_list(&self, peer_has: &[bool]) -> Vec<usize> {
        let mut ordered = Vec::new();
        let mut seen = HashSet::new();

        // 1. Live HTTP stream cursors (strictly in playback/transfer order!)
        if !self.stream_windows.is_empty() {
            let windows: Vec<&StreamWindow> = self.stream_windows.values().collect();
            // First schedule immediate playback head (offset 0 & 1)
            for offset in 0..=1usize.min(self.lookahead_pieces) {
                for w in &windows {
                    let p = w.current_piece + offset;
                    if p <= w.end_piece
                        && p < self.meta.pieces.len()
                        && !self.cached_pieces[p]
                        && peer_has.get(p).copied().unwrap_or(false)
                        && seen.insert(p)
                    {
                        ordered.push(p);
                    }
                }
            }
            // Immediately prioritize tail hint piece (MP4 moov atom / MKV cues) right after head
            // so ExoPlayer/video players parse duration & seek table in <1s instead of waiting for 48 pieces!
            for w in &windows {
                if let Some(tail) = w.tail_hint_piece {
                    if !self.cached_pieces[tail]
                        && peer_has.get(tail).copied().unwrap_or(false)
                        && seen.insert(tail)
                    {
                        ordered.push(tail);
                    }
                }
            }
            // Remaining sequential lookahead window
            for offset in 2..=self.lookahead_pieces {
                for w in &windows {
                    let p = w.current_piece + offset;
                    if p <= w.end_piece
                        && p < self.meta.pieces.len()
                        && !self.cached_pieces[p]
                        && peer_has.get(p).copied().unwrap_or(false)
                        && seen.insert(p)
                    {
                        ordered.push(p);
                    }
                }
            }
            return ordered;
        }

        // 2. Explicit short-lived head+tail prewarm (triggered by Android client right before Cinema opens)
        if self.has_active_prewarm() {
            for &p in &self.prewarm_pieces {
                if p < self.meta.pieces.len()
                    && !self.cached_pieces[p]
                    && peer_has.get(p).copied().unwrap_or(false)
                    && seen.insert(p)
                {
                    ordered.push(p);
                }
            }
            if !ordered.is_empty() {
                return ordered;
            }
        }

        // 3. If strictly on-demand relay and no client is reading right now, don't pre-download anything!
        if self.on_demand_only {
            return ordered;
        }

        // 3. Background prefetch mode (only when user disables on_demand_only)
        let mut candidates: Vec<(usize, u32)> = (0..self.meta.pieces.len())
            .filter(|&i| {
                self.wanted_pieces[i]
                    && !self.cached_pieces[i]
                    && peer_has.get(i).copied().unwrap_or(false)
            })
            .map(|i| (i, self.piece_availability[i]))
            .collect();

        if !self.sequential {
            candidates.sort_by_key(|&(idx, avail)| (avail, idx));
        }
        ordered.extend(candidates.into_iter().take(self.lookahead_pieces).map(|(i, _)| i));
        ordered
    }

    pub fn record_block(&mut self, piece_idx: usize, begin: u32, block: &[u8]) -> Option<Vec<u8>> {
        if self.cached_pieces.get(piece_idx).copied().unwrap_or(true) {
            return None;
        }
        let buf = self.active_pieces.get_mut(&piece_idx)?;
        let start = begin as usize;
        let end = start + block.len();
        if end > buf.data.len() || begin % DEFAULT_BLOCK_SIZE != 0 {
            return None;
        }
        let block_idx = (begin / DEFAULT_BLOCK_SIZE) as usize;
        if block_idx >= buf.received_blocks.len() {
            return None;
        }
        buf.data[start..end].copy_from_slice(block);
        buf.received_blocks[block_idx] = true;
        buf.in_flight.remove(&begin);

        if buf.is_complete() {
            let finished = self.active_pieces.remove(&piece_idx)?;
            Some(finished.data)
        } else {
            None
        }
    }

    pub fn mark_piece_cached(&mut self, piece_idx: usize) {
        if let Some(slot) = self.cached_pieces.get_mut(piece_idx) {
            *slot = true;
        }
        if let Some(slot) = self.ever_verified_pieces.get_mut(piece_idx) {
            *slot = true;
        }
        self.active_pieces.remove(&piece_idx);
    }

    pub fn mark_pieces_evicted(&mut self, evicted: &[usize]) {
        for &p in evicted {
            if let Some(slot) = self.cached_pieces.get_mut(p) {
                *slot = false;
            }
        }
    }

    pub fn release_request(&mut self, req: BlockRequest) {
        if let Some(buf) = self.active_pieces.get_mut(&(req.piece as usize)) {
            buf.in_flight.remove(&req.begin);
        }
    }

    pub fn has_cached_piece(&self, piece_idx: usize) -> bool {
        self.cached_pieces.get(piece_idx).copied().unwrap_or(false)
    }

    pub fn verified_count(&self) -> usize {
        self.ever_verified_pieces.iter().filter(|&&v| v).count()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::metainfo::build_single_file_info_bytes;

    #[test]
    fn on_demand_stream_cursor_prioritizes_exact_seek_piece() {
        let data = vec![0x55u8; 16 * 16 * 1024]; // 16 pieces of 16 KiB
        let (raw, hash) = build_single_file_info_bytes("video.mp4", &data, 16 * 1024);
        let meta = TorrentMetainfo::from_info_bytes(&raw, Some(hash)).unwrap();
        let peer: SocketAddr = "10.0.0.1:6881".parse().unwrap();

        let mut sched = PieceScheduler::new(meta, true, true, None, 4 * 1024 * 1024);
        sched.set_peer_have_all(peer);

        // With no active client stream in on-demand mode, 0 pieces are requested
        assert!(sched.next_requests_for_peer(&peer, &HashSet::new(), 4).is_empty());

        // Client seeks directly to piece 10 -> scheduler immediately requests piece 10, 11, then tail hint 15!
        sched.register_stream(1, 10, 15, Some(15));
        let reqs = sched.next_requests_for_peer(&peer, &HashSet::new(), 3);
        assert_eq!(reqs[0].piece, 10);
        assert_eq!(reqs[1].piece, 11);
        assert_eq!(reqs[2].piece, 15);
    }

    #[test]
    fn explicit_prewarm_schedules_head_and_tail_pieces() {
        let data = vec![0x77u8; 16 * 16 * 1024];
        let (raw, hash) = build_single_file_info_bytes("movie.mkv", &data, 16 * 1024);
        let meta = TorrentMetainfo::from_info_bytes(&raw, Some(hash)).unwrap();
        let peer: SocketAddr = "10.0.0.2:6881".parse().unwrap();

        let mut sched = PieceScheduler::new(meta, true, true, None, 4 * 1024 * 1024);
        sched.set_peer_have_all(peer);
        assert!(!sched.needs_any_piece());

        sched.set_prewarm(vec![0, 1, 15], Duration::from_secs(30));
        assert!(sched.needs_any_piece());
        let reqs = sched.next_requests_for_peer(&peer, &HashSet::new(), 3);
        assert_eq!(reqs.iter().map(|r| r.piece).collect::<Vec<_>>(), vec![0, 1, 15]);
    }

    #[test]
    fn parallel_peers_split_blocks_instead_of_duplicating_urgent_piece() {
        // 2 pieces of 256 KiB (16 blocks each)
        let piece_len = 256 * 1024;
        let data = vec![0x33u8; 2 * piece_len];
        let (raw, hash) = build_single_file_info_bytes("big_movie.mkv", &data, piece_len as u32);
        let meta = TorrentMetainfo::from_info_bytes(&raw, Some(hash)).unwrap();
        let peer_a: SocketAddr = "10.0.0.10:6881".parse().unwrap();
        let peer_b: SocketAddr = "10.0.0.11:6881".parse().unwrap();

        let mut sched = PieceScheduler::new(meta, true, true, None, 4 * 1024 * 1024);
        sched.set_peer_have_all(peer_a);
        sched.set_peer_have_all(peer_b);
        sched.register_stream(1, 0, 1, Some(1));

        // Peer A takes first 8 blocks of Piece 0; Peer B MUST take blocks 8..15 (zero overlap!)
        let reqs_a = sched.next_requests_for_peer(&peer_a, &HashSet::new(), 8);
        let reqs_b = sched.next_requests_for_peer(&peer_b, &HashSet::new(), 8);
        assert_eq!(reqs_a.len(), 8);
        assert_eq!(reqs_b.len(), 8);
        assert!(reqs_a.iter().all(|r| r.piece == 0));
        assert!(reqs_b.iter().all(|r| r.piece == 0));
        let set_a: HashSet<BlockRequest> = reqs_a.into_iter().collect();
        let set_b: HashSet<BlockRequest> = reqs_b.into_iter().collect();
        assert!(set_a.is_disjoint(&set_b), "peers must split blocks of urgent piece in parallel");
    }
}
