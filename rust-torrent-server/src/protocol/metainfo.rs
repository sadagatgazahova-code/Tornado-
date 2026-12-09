use crate::protocol::bencode::{self, Value};
use crate::protocol::magnet::InfoHash;
use serde::{Deserialize, Serialize};
use sha1::{Digest, Sha1};
use std::path::{Component, PathBuf};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum MetainfoError {
    #[error("bencode error: {0}")]
    Bencode(#[from] bencode::BencodeError),
    #[error("missing required field: {0}")]
    MissingField(&'static str),
    #[error("invalid field '{0}': {1}")]
    InvalidField(&'static str, String),
    #[error("metadata SHA-1 does not match expected info_hash")]
    InfoHashMismatch,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FileEntry {
    pub index: usize,
    pub path: PathBuf,
    pub display_path: String,
    pub length: u64,
    pub offset: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TorrentMetainfo {
    pub info_hash: InfoHash,
    pub info_hash_hex: String,
    pub name: String,
    pub piece_length: u32,
    pub pieces: Vec<[u8; 20]>,
    pub total_length: u64,
    pub files: Vec<FileEntry>,
    pub trackers: Vec<String>,
    pub raw_info_bytes: Vec<u8>,
    pub is_private: bool,
}

impl TorrentMetainfo {
    /// Parses a full `.torrent` file (root bencoded dictionary containing `info`).
    pub fn from_torrent_bytes(data: &[u8]) -> Result<Self, MetainfoError> {
        let root = bencode::decode(data)?;
        let raw_info = bencode::extract_raw_dict_value(data, b"info")?
            .ok_or(MetainfoError::MissingField("info"))?;

        let mut trackers = Vec::new();
        if let Some(announce) = root.dict_get(b"announce").and_then(|v| v.as_str()) {
            if !announce.is_empty() {
                trackers.push(announce.to_string());
            }
        }
        if let Some(tiers) = root.dict_get(b"announce-list").and_then(|v| v.as_list()) {
            for tier in tiers {
                if let Some(urls) = tier.as_list() {
                    for u in urls {
                        if let Some(s) = u.as_str() {
                            if !s.is_empty() && !trackers.contains(&s.to_string()) {
                                trackers.push(s.to_string());
                            }
                        }
                    }
                }
            }
        }

        let mut meta = Self::from_info_bytes(raw_info, None)?;
        meta.trackers = trackers;
        Ok(meta)
    }

    /// Parses raw `info` dictionary bytes (used directly by BEP 9 `ut_metadata` for Magnet links)
    /// and optionally verifies that `SHA1(raw_info) == expected_info_hash`.
    pub fn from_info_bytes(
        raw_info: &[u8],
        expected_info_hash: Option<InfoHash>,
    ) -> Result<Self, MetainfoError> {
        let mut hasher = Sha1::new();
        hasher.update(raw_info);
        let digest = hasher.finalize();
        let mut info_hash = [0u8; 20];
        info_hash.copy_from_slice(&digest);

        if let Some(expected) = expected_info_hash {
            if info_hash != expected {
                return Err(MetainfoError::InfoHashMismatch);
            }
        }

        let info_val = bencode::decode(raw_info)?;
        let raw_name = info_val
            .dict_get(b"name")
            .and_then(|v| v.as_bytes())
            .ok_or(MetainfoError::MissingField("info.name"))?;
        let name = sanitize_component(&String::from_utf8_lossy(raw_name));
        let name = if name.is_empty() {
            format!("torrent_{}", &hex::encode(info_hash)[..8])
        } else {
            name
        };

        let piece_length_i64 = info_val
            .dict_get(b"piece length")
            .and_then(|v| v.as_int())
            .ok_or(MetainfoError::MissingField("info.piece length"))?;
        if piece_length_i64 <= 0 || piece_length_i64 > (256 * 1024 * 1024) {
            return Err(MetainfoError::InvalidField(
                "info.piece length",
                format!("out of range: {piece_length_i64}"),
            ));
        }
        let piece_length = piece_length_i64 as u32;

        let pieces_raw = info_val
            .dict_get(b"pieces")
            .and_then(|v| v.as_bytes())
            .ok_or(MetainfoError::MissingField("info.pieces"))?;
        if pieces_raw.is_empty() || pieces_raw.len() % 20 != 0 {
            return Err(MetainfoError::InvalidField(
                "info.pieces",
                format!("invalid length {}", pieces_raw.len()),
            ));
        }
        let mut pieces = Vec::with_capacity(pieces_raw.len() / 20);
        for chunk in pieces_raw.chunks_exact(20) {
            let mut hash = [0u8; 20];
            hash.copy_from_slice(chunk);
            pieces.push(hash);
        }

        let is_private = info_val
            .dict_get(b"private")
            .and_then(|v| v.as_int())
            .map(|n| n == 1)
            .unwrap_or(false);

        let mut files = Vec::new();
        let mut offset = 0u64;

        if let Some(file_list) = info_val.dict_get(b"files").and_then(|v| v.as_list()) {
            // Multi-file torrent
            for (idx, item) in file_list.iter().enumerate() {
                let len = item
                    .dict_get(b"length")
                    .and_then(|v| v.as_int())
                    .ok_or(MetainfoError::MissingField("info.files[].length"))?;
                if len < 0 {
                    return Err(MetainfoError::InvalidField(
                        "info.files[].length",
                        "negative length".to_string(),
                    ));
                }
                let path_list = item
                    .dict_get(b"path")
                    .and_then(|v| v.as_list())
                    .ok_or(MetainfoError::MissingField("info.files[].path"))?;

                let mut rel_path = PathBuf::from(&name);
                let mut display_parts = vec![name.clone()];
                for comp in path_list {
                    let part_raw = comp
                        .as_bytes()
                        .ok_or(MetainfoError::MissingField("info.files[].path[]"))?;
                    let clean = sanitize_component(&String::from_utf8_lossy(part_raw));
                    if !clean.is_empty() {
                        rel_path.push(&clean);
                        display_parts.push(clean);
                    }
                }
                let len_u64 = len as u64;
                files.push(FileEntry {
                    index: idx,
                    path: rel_path,
                    display_path: display_parts.join("/"),
                    length: len_u64,
                    offset,
                });
                offset = offset.saturating_add(len_u64);
            }
        } else {
            // Single-file torrent
            let len = info_val
                .dict_get(b"length")
                .and_then(|v| v.as_int())
                .ok_or(MetainfoError::MissingField("info.length"))?;
            if len < 0 {
                return Err(MetainfoError::InvalidField(
                    "info.length",
                    "negative length".to_string(),
                ));
            }
            let len_u64 = len as u64;
            files.push(FileEntry {
                index: 0,
                path: PathBuf::from(&name),
                display_path: name.clone(),
                length: len_u64,
                offset: 0,
            });
            offset = len_u64;
        }

        let total_length = offset;
        let expected_pieces = if total_length == 0 {
            0
        } else {
            total_length.div_ceil(piece_length as u64) as usize
        };
        if expected_pieces > 0 && pieces.len() != expected_pieces {
            return Err(MetainfoError::InvalidField(
                "info.pieces",
                format!(
                    "expected {} piece hashes for total length {}, got {}",
                    expected_pieces,
                    total_length,
                    pieces.len()
                ),
            ));
        }

        Ok(Self {
            info_hash,
            info_hash_hex: hex::encode(info_hash),
            name,
            piece_length,
            pieces,
            total_length,
            files,
            trackers: Vec::new(),
            raw_info_bytes: raw_info.to_vec(),
            is_private,
        })
    }

    pub fn piece_size(&self, piece_index: usize) -> usize {
        if piece_index + 1 < self.pieces.len() {
            self.piece_length as usize
        } else {
            let rem = self.total_length % (self.piece_length as u64);
            if rem == 0 && self.total_length > 0 {
                self.piece_length as usize
            } else {
                rem as usize
            }
        }
    }

    /// Returns the inclusive piece index range `[start..=end]` covering a given file index.
    pub fn file_piece_range(&self, file_index: usize) -> Option<(usize, usize)> {
        let file = self.files.get(file_index)?;
        if file.length == 0 || self.pieces.is_empty() {
            return None;
        }
        let start = (file.offset / self.piece_length as u64) as usize;
        let end = ((file.offset + file.length - 1) / self.piece_length as u64) as usize;
        Some((start, end.min(self.pieces.len() - 1)))
    }
}

/// Prevents path traversal (`../`, root `/`, Windows drive letters, NUL bytes) from malicious torrents.
fn sanitize_component(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .filter(|&c| c != '\0' && c != '/' && c != '\\')
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        return String::new();
    }
    let p = PathBuf::from(trimmed);
    for comp in p.components() {
        if !matches!(comp, Component::Normal(_)) {
            return String::new();
        }
    }
    trimmed.to_string()
}

/// Helper to build a valid `.torrent` info dictionary in tests or CLI tooling.
pub fn build_single_file_info_bytes(name: &str, data: &[u8], piece_length: u32) -> (Vec<u8>, InfoHash) {
    let mut pieces = Vec::new();
    for chunk in data.chunks(piece_length as usize) {
        let mut hasher = Sha1::new();
        hasher.update(chunk);
        pieces.extend_from_slice(&hasher.finalize());
    }
    let mut info = std::collections::BTreeMap::new();
    info.insert(b"length".to_vec(), Value::Int(data.len() as i64));
    info.insert(b"name".to_vec(), Value::Bytes(name.as_bytes().to_vec()));
    info.insert(b"piece length".to_vec(), Value::Int(piece_length as i64));
    info.insert(b"pieces".to_vec(), Value::Bytes(pieces));
    let raw = Value::Dict(info).encode();
    let mut hasher = Sha1::new();
    hasher.update(&raw);
    let mut hash = [0u8; 20];
    hash.copy_from_slice(&hasher.finalize());
    (raw, hash)
}
