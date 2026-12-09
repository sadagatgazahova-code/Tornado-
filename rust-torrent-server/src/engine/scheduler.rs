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

/// High-speed piece and block scheduler with Rarest-First, Sequential/Streaming,
/// Selective File Download, and Endgame modes.
pub struct PieceScheduler {
    meta: TorrentMetainfo,
    pub sequential: bool,
    pub selected_files: Vec<bool>,
    wanted_pieces: Vec<bool>,
    verified_pieces: Vec<bool>,
    active_pieces: HashMap<usize, PieceBuffer>,
    peer_bitfields: HashMap<SocketAddr, Vec<bool>>,
    piece_availability: Vec<u32>,
    verified_bytes: u64,
}

impl PieceScheduler {
    pub fn new(
        meta: TorrentMetainfo,
        sequential: bool,
        selected_indices: Option<Vec<usize>>,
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

        let piece_count = meta.pieces.len();
        let mut sched = Self {
            meta,
            sequential,
            selected_files,
            wanted_pieces: vec![true; piece_count],
            verified_pieces: vec![false; piece_count],
            active_pieces: HashMap::new(),
            peer_bitfields: HashMap::new(),
            piece_availability: vec![0; piece_count],
            verified_bytes: 0,
        };
        sched.recompute_wanted_pieces();
        sched
    }

    pub fn set_verified_bitmap(&mut self, verified: Vec<bool>) {
        self.verified_pieces = verified;
        self.active_pieces.clear();
        self.verified_bytes = 0;
        for (idx, &done) in self.verified_pieces.iter().enumerate() {
            if done {
                self.verified_bytes += self.meta.piece_size(idx) as u64;
            }
        }
    }

    pub fn set_selected_files(&mut self, indices: &[usize]) {
        self.selected_files.fill(false);
        for &idx in indices {
            if idx < self.selected_files.len() {
                self.selected_files[idx] = true;
            }
        }
        self.recompute_wanted_pieces();
        // Drop active buffers for newly deselected pieces
        self.active_pieces
            .retain(|&piece_idx, _| self.wanted_pieces.get(piece_idx).copied().unwrap_or(false));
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

    pub fn is_complete(&self) -> bool {
        self.wanted_pieces
            .iter()
            .enumerate()
            .all(|(i, &wanted)| !wanted || self.verified_pieces[i])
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
            .filter(|(i, &w)| w && self.verified_pieces[*i])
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
            if self.verified_pieces[p] {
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

    /// Compact piece state array for the iOS piece map canvas:
    /// `0` = missing, `1` = downloading, `2` = verified, `3` = skipped (not selected).
    pub fn piece_states(&self) -> Vec<u8> {
        (0..self.meta.pieces.len())
            .map(|i| {
                if self.verified_pieces[i] {
                    2
                } else if !self.wanted_pieces[i] {
                    3
                } else if self.active_pieces.contains_key(&i) {
                    1
                } else {
                    0
                }
            })
            .collect()
    }

    /// Encodes our verified pieces into a BitTorrent Bitfield message payload.
    pub fn our_bitfield(&self) -> Vec<u8> {
        let byte_len = self.meta.pieces.len().div_ceil(8);
        let mut out = vec![0u8; byte_len];
        for (idx, &done) in self.verified_pieces.iter().enumerate() {
            if done {
                out[idx / 8] |= 1 << (7 - (idx % 8));
            }
        }
        out
    }

    /// Picks up to `max_requests` 16 KiB block requests for a given unchoked peer.
    pub fn next_requests_for_peer(
        &mut self,
        peer: &SocketAddr,
        already_in_flight_on_peer: &HashSet<BlockRequest>,
        max_requests: usize,
    ) -> Vec<BlockRequest> {
        let Some(peer_has) = self.peer_bitfields.get(peer) else {
            return Vec::new();
        };

        let now = Instant::now();
        let stale_timeout = Duration::from_secs(12);
        let mut requests = Vec::with_capacity(max_requests);

        // Determine if we are in Endgame mode (<= 4 remaining unverified wanted pieces)
        let remaining_wanted = self
            .wanted_pieces
            .iter()
            .enumerate()
            .filter(|(i, &w)| w && !self.verified_pieces[*i])
            .count();
        let endgame = remaining_wanted <= 4;

        // 1. Prioritize filling blocks of already-active pieces so pieces complete & verify fast.
        let mut active_indices: Vec<usize> = self.active_pieces.keys().copied().collect();
        active_indices.sort_unstable();
        for piece_idx in active_indices {
            if requests.len() >= max_requests {
                break;
            }
            if !peer_has.get(piece_idx).copied().unwrap_or(false) {
                continue;
            }
            if let Some(buf) = self.active_pieces.get_mut(&piece_idx) {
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
                    if already_in_flight_on_peer.contains(&req) {
                        continue;
                    }
                    let recently_requested = buf
                        .in_flight
                        .get(&begin)
                        .map(|t| now.duration_since(*t) < stale_timeout)
                        .unwrap_or(false);
                    if recently_requested && !endgame {
                        continue;
                    }
                    buf.in_flight.insert(begin, now);
                    requests.push(req);
                }
            }
        }

        // 2. Start new pieces if pipeline still has room.
        while requests.len() < max_requests {
            let next_piece = self.pick_new_piece_for_peer(peer_has);
            let Some(piece_idx) = next_piece else {
                break;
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
                let (begin, length) = buf.block_bounds(b_idx);
                let req = BlockRequest {
                    piece: piece_idx as u32,
                    begin,
                    length,
                };
                if !already_in_flight_on_peer.contains(&req) {
                    buf.in_flight.insert(begin, now);
                    requests.push(req);
                }
            }
        }

        requests
    }

    fn pick_new_piece_for_peer(&self, peer_has: &[bool]) -> Option<usize> {
        let mut candidates: Vec<(usize, u32)> = (0..self.meta.pieces.len())
            .filter(|&i| {
                self.wanted_pieces[i]
                    && !self.verified_pieces[i]
                    && !self.active_pieces.contains_key(&i)
                    && peer_has.get(i).copied().unwrap_or(false)
            })
            .map(|i| (i, self.piece_availability[i]))
            .collect();

        if candidates.is_empty() {
            return None;
        }
        if self.sequential {
            // Sequential / Streaming mode: strictly lowest piece index first
            candidates.first().map(|(idx, _)| *idx)
        } else {
            // Rarest-first piece selection for optimal swarm health & speed
            candidates.sort_by_key(|&(idx, avail)| (avail, idx));
            candidates.first().map(|(idx, _)| *idx)
        }
    }

    /// Records a received block. If the full piece is now assembled, returns `Some((piece_idx, full_piece_bytes))`
    /// ready for SHA-1 verification and disk writing.
    pub fn record_block(&mut self, piece_idx: usize, begin: u32, block: &[u8]) -> Option<Vec<u8>> {
        if self.verified_pieces.get(piece_idx).copied().unwrap_or(true) {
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

    pub fn mark_piece_verified(&mut self, piece_idx: usize) {
        if let Some(slot) = self.verified_pieces.get_mut(piece_idx) {
            if !*slot {
                *slot = true;
                self.verified_bytes += self.meta.piece_size(piece_idx) as u64;
            }
        }
        self.active_pieces.remove(&piece_idx);
    }

    /// Releases an in-flight block when a peer rejects or disconnects.
    pub fn release_request(&mut self, req: BlockRequest) {
        if let Some(buf) = self.active_pieces.get_mut(&(req.piece as usize)) {
            buf.in_flight.remove(&req.begin);
        }
    }

    pub fn has_verified_piece(&self, piece_idx: usize) -> bool {
        self.verified_pieces.get(piece_idx).copied().unwrap_or(false)
    }

    pub fn verified_count(&self) -> usize {
        self.verified_pieces.iter().filter(|&&v| v).count()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::metainfo::build_single_file_info_bytes;

    #[test]
    fn sequential_vs_rarest_first_selection() {
        let data = vec![0x55u8; 64 * 1024]; // 4 pieces of 16 KiB
        let (raw, hash) = build_single_file_info_bytes("video.mp4", &data, 16 * 1024);
        let meta = TorrentMetainfo::from_info_bytes(&raw, Some(hash)).unwrap();

        let p1: SocketAddr = "10.0.0.1:6881".parse().unwrap();
        let p2: SocketAddr = "10.0.0.2:6881".parse().unwrap();

        // Rarest-first: p1 has all 4 pieces, p2 only has pieces 0, 1, 2 -> piece 3 is rarest (avail=1)
        let mut rarest = PieceScheduler::new(meta.clone(), false, None);
        rarest.set_peer_have_all(p1);
        rarest.peer_have(p2, 0);
        rarest.peer_have(p2, 1);
        rarest.peer_have(p2, 2);
        let reqs = rarest.next_requests_for_peer(&p1, &HashSet::new(), 1);
        assert_eq!(reqs[0].piece, 3);

        // Sequential: always picks piece 0 first regardless of rarity
        let mut seq = PieceScheduler::new(meta, true, None);
        seq.set_peer_have_all(p1);
        seq.peer_have(p2, 0);
        seq.peer_have(p2, 1);
        seq.peer_have(p2, 2);
        let reqs = seq.next_requests_for_peer(&p1, &HashSet::new(), 1);
        assert_eq!(reqs[0].piece, 0);
    }
}
