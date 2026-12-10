//! Zero-disk RAM-only LRU piece cache for live BitTorrent-to-HTTP stream relaying.
//! Never writes downloaded torrent payloads to the server's filesystem.

use crate::protocol::metainfo::TorrentMetainfo;
use sha1::{Digest, Sha1};
use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::Arc;

/// Bounded in-memory piece store with LRU eviction and active-cursor protection.
/// Guarantees zero disk usage on the relay server while streaming arbitrary multi-GB torrents.
pub struct MemoryPieceCache {
    meta: TorrentMetainfo,
    max_bytes: usize,
    used_bytes: usize,
    pieces: HashMap<usize, Arc<Vec<u8>>>,
    lru_order: VecDeque<usize>,
}

impl MemoryPieceCache {
    pub fn new(meta: TorrentMetainfo, max_bytes: usize) -> Self {
        Self {
            meta,
            max_bytes: max_bytes.max(4 * 1024 * 1024), // minimum 4 MiB floor
            used_bytes: 0,
            pieces: HashMap::new(),
            lru_order: VecDeque::new(),
        }
    }

    pub fn meta(&self) -> &TorrentMetainfo {
        &self.meta
    }

    pub fn set_max_bytes(&mut self, max_bytes: usize) {
        self.max_bytes = max_bytes.max(4 * 1024 * 1024);
    }

    pub fn max_bytes(&self) -> usize {
        self.max_bytes
    }

    pub fn used_bytes(&self) -> usize {
        self.used_bytes
    }

    pub fn cached_count(&self) -> usize {
        self.pieces.len()
    }

    pub fn has_piece(&self, piece_index: usize) -> bool {
        self.pieces.contains_key(&piece_index)
    }

    /// Strict SHA-1 verification against torrent metainfo before caching or streaming.
    pub fn verify_piece_hash(&self, piece_index: usize, data: &[u8]) -> bool {
        let Some(expected) = self.meta.pieces.get(piece_index) else {
            return false;
        };
        if data.len() != self.meta.piece_size(piece_index) {
            return false;
        }
        let mut hasher = Sha1::new();
        hasher.update(data);
        let actual = hasher.finalize();
        actual.as_slice() == expected.as_slice()
    }

    /// Inserts a SHA-1 verified piece into RAM, evicting oldest unprotected pieces if over budget.
    /// Returns the list of evicted piece indices so the scheduler can mark them uncached.
    pub fn insert_piece(
        &mut self,
        piece_index: usize,
        data: Vec<u8>,
        protected_pieces: &HashSet<usize>,
    ) -> Vec<usize> {
        let len = data.len();
        if let Some(old) = self.pieces.remove(&piece_index) {
            self.used_bytes = self.used_bytes.saturating_sub(old.len());
            self.lru_order.retain(|&p| p != piece_index);
        }

        self.pieces.insert(piece_index, Arc::new(data));
        self.lru_order.push_back(piece_index);
        self.used_bytes += len;

        self.evict_if_needed(protected_pieces)
    }

    /// Reads a cached piece from RAM and refreshes its recency in the LRU queue.
    pub fn get_piece(&mut self, piece_index: usize) -> Option<Arc<Vec<u8>>> {
        let piece = self.pieces.get(&piece_index)?.clone();
        self.lru_order.retain(|&p| p != piece_index);
        self.lru_order.push_back(piece_index);
        Some(piece)
    }

    /// Reads a sub-slice from a cached piece (used for seeding blocks back to swarm peers).
    pub fn read_slice(&self, piece_index: usize, begin: u32, length: u32) -> Option<Vec<u8>> {
        let piece = self.pieces.get(&piece_index)?;
        let start = begin as usize;
        let end = start.checked_add(length as usize)?;
        if end > piece.len() {
            return None;
        }
        Some(piece[start..end].to_vec())
    }

    /// Releases a specific piece immediately once a stream reader has finished sending it,
    /// provided no other active stream protects it.
    pub fn release_if_unprotected(
        &mut self,
        piece_index: usize,
        protected_pieces: &HashSet<usize>,
    ) -> bool {
        if protected_pieces.contains(&piece_index) {
            return false;
        }
        if let Some(removed) = self.pieces.remove(&piece_index) {
            self.used_bytes = self.used_bytes.saturating_sub(removed.len());
            self.lru_order.retain(|&p| p != piece_index);
            return true;
        }
        false
    }

    /// Purges all unprotected pieces from RAM immediately.
    pub fn purge(&mut self, protected_pieces: &HashSet<usize>) -> Vec<usize> {
        let mut evicted = Vec::new();
        let keys: Vec<usize> = self.pieces.keys().copied().collect();
        for p in keys {
            if !protected_pieces.contains(&p) {
                if let Some(removed) = self.pieces.remove(&p) {
                    self.used_bytes = self.used_bytes.saturating_sub(removed.len());
                    evicted.push(p);
                }
            }
        }
        self.lru_order.retain(|p| self.pieces.contains_key(p));
        evicted
    }

    fn evict_if_needed(&mut self, protected_pieces: &HashSet<usize>) -> Vec<usize> {
        let mut evicted = Vec::new();
        let mut attempts = self.lru_order.len();
        while self.used_bytes > self.max_bytes && attempts > 0 {
            attempts -= 1;
            let Some(candidate) = self.lru_order.pop_front() else {
                break;
            };
            if protected_pieces.contains(&candidate) {
                // Keep protected piece in cache and rotate to back
                self.lru_order.push_back(candidate);
                continue;
            }
            if let Some(removed) = self.pieces.remove(&candidate) {
                self.used_bytes = self.used_bytes.saturating_sub(removed.len());
                evicted.push(candidate);
            }
        }
        evicted
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::metainfo::build_single_file_info_bytes;

    #[test]
    fn lru_evicts_unprotected_pieces_and_keeps_protected() {
        let piece_len = 1024 * 1024; // 1 MiB
        let data = vec![0xAAu8; 6 * piece_len];
        let (raw, hash) = build_single_file_info_bytes("movie.mkv", &data, piece_len as u32);
        let meta = TorrentMetainfo::from_info_bytes(&raw, Some(hash)).unwrap();

        let mut cache = MemoryPieceCache::new(meta, 4 * 1024 * 1024); // 4 MiB limit
        let mut protected = HashSet::new();
        protected.insert(0); // protect piece 0

        for i in 0..6 {
            let chunk = vec![i as u8; piece_len];
            cache.insert_piece(i, chunk, &protected);
        }

        assert!(cache.has_piece(0), "protected piece 0 must stay cached");
        assert!(cache.used_bytes() <= 4 * 1024 * 1024);
        assert!(cache.has_piece(5));
    }
}
