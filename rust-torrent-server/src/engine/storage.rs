use crate::protocol::metainfo::TorrentMetainfo;
use sha1::{Digest, Sha1};
use std::path::{Path, PathBuf};
use tokio::fs::{self, OpenOptions};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt, SeekFrom};

/// Maps BitTorrent piece indices and offsets across single or multi-file torrents on disk.
#[derive(Debug, Clone)]
pub struct TorrentStorage {
    base_dir: PathBuf,
    meta: TorrentMetainfo,
}

impl TorrentStorage {
    pub fn new(base_dir: PathBuf, meta: TorrentMetainfo) -> Self {
        Self { base_dir, meta }
    }

    pub fn file_abs_path(&self, file_index: usize) -> Option<PathBuf> {
        let entry = self.meta.files.get(file_index)?;
        Some(self.base_dir.join(&entry.path))
    }

    pub fn base_dir(&self) -> &Path {
        &self.base_dir
    }

    /// Creates parent directories and pre-sizes files (sparse where supported by OS).
    pub async fn prepare_files(&self, selected_files: &[bool]) -> std::io::Result<()> {
        fs::create_dir_all(&self.base_dir).await?;
        for (idx, file) in self.meta.files.iter().enumerate() {
            if !selected_files.get(idx).copied().unwrap_or(true) {
                continue;
            }
            let full_path = self.base_dir.join(&file.path);
            if let Some(parent) = full_path.parent() {
                fs::create_dir_all(parent).await?;
            }
            let f = OpenOptions::new()
                .create(true)
                .read(true)
                .write(true)
                .open(&full_path)
                .await?;
            let meta_len = f.metadata().await?.len();
            if meta_len < file.length {
                f.set_len(file.length).await?;
            }
        }
        Ok(())
    }

    /// Verifies a full piece buffer against its SHA-1 hash from the torrent metainfo.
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

    /// Writes a verified piece across whichever file(s) its byte range spans.
    pub async fn write_piece(&self, piece_index: usize, data: &[u8]) -> std::io::Result<()> {
        let piece_offset = (piece_index as u64) * (self.meta.piece_length as u64);
        let mut remaining = data;
        let mut cursor = piece_offset;

        for file in &self.meta.files {
            if remaining.is_empty() {
                break;
            }
            let file_end = file.offset + file.length;
            if cursor >= file_end {
                continue;
            }
            if cursor + (remaining.len() as u64) <= file.offset {
                break;
            }
            let write_start_in_file = cursor.saturating_sub(file.offset);
            let avail_in_file = (file.length - write_start_in_file) as usize;
            let to_write = remaining.len().min(avail_in_file);

            let full_path = self.base_dir.join(&file.path);
            if let Some(parent) = full_path.parent() {
                fs::create_dir_all(parent).await?;
            }
            let mut f = OpenOptions::new()
                .create(true)
                .read(true)
                .write(true)
                .open(&full_path)
                .await?;
            f.seek(SeekFrom::Start(write_start_in_file)).await?;
            f.write_all(&remaining[..to_write]).await?;

            remaining = &remaining[to_write..];
            cursor += to_write as u64;
        }
        Ok(())
    }

    /// Reads an arbitrary byte slice `(piece_index, begin, length)` from disk (for seeding or verification).
    pub async fn read_slice(
        &self,
        piece_index: usize,
        begin: u32,
        length: u32,
    ) -> std::io::Result<Vec<u8>> {
        let global_start =
            (piece_index as u64) * (self.meta.piece_length as u64) + (begin as u64);
        let mut out = vec![0u8; length as usize];
        let mut filled = 0usize;
        let mut cursor = global_start;

        for file in &self.meta.files {
            if filled >= out.len() {
                break;
            }
            let file_end = file.offset + file.length;
            if cursor >= file_end {
                continue;
            }
            let read_start = cursor.saturating_sub(file.offset);
            let avail = (file.length - read_start) as usize;
            let to_read = (out.len() - filled).min(avail);

            let full_path = self.base_dir.join(&file.path);
            let mut f = OpenOptions::new().read(true).open(&full_path).await?;
            f.seek(SeekFrom::Start(read_start)).await?;
            f.read_exact(&mut out[filled..filled + to_read]).await?;

            filled += to_read;
            cursor += to_read as u64;
        }

        if filled < out.len() {
            return Err(std::io::Error::new(
                std::io::ErrorKind::UnexpectedEof,
                "requested slice exceeds torrent bounds",
            ));
        }
        Ok(out)
    }

    /// Scans existing files on disk and returns a boolean vector of verified pieces (for resume / recheck).
    pub async fn verify_existing_pieces(&self) -> Vec<bool> {
        let mut verified = vec![false; self.meta.pieces.len()];
        for idx in 0..self.meta.pieces.len() {
            let sz = self.meta.piece_size(idx) as u32;
            if let Ok(buf) = self.read_slice(idx, 0, sz).await {
                if self.verify_piece_hash(idx, &buf) {
                    verified[idx] = true;
                }
            }
        }
        verified
    }

    /// Deletes downloaded torrent files safely within `base_dir`.
    pub async fn delete_files(&self) -> std::io::Result<()> {
        if self.meta.files.len() == 1 {
            if let Some(p) = self.file_abs_path(0) {
                let _ = fs::remove_file(p).await;
            }
        } else {
            let folder = self.base_dir.join(&self.meta.name);
            if folder.exists() {
                let _ = fs::remove_dir_all(folder).await;
            }
        }
        Ok(())
    }
}
