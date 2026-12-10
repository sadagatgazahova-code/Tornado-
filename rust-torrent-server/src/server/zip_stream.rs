//! Zero-disk streaming PKZIP (STORE + Data Descriptor flag 0x0008, on-the-fly CRC-32) generator.
//! Streams multi-file torrents straight from the live BitTorrent RAM relay to the client device
//! in a single pass with zero disk writes on the server!

use crate::engine::manager::{FileStreamDescriptor, TorrentRuntime};
use bytes::Bytes;
use crc32fast::Hasher as Crc32;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::mpsc;

struct CentralDirEntry {
    name_bytes: Vec<u8>,
    crc32: u32,
    size: u32,
    local_header_offset: u32,
}

/// Spawns an async producer that streams a valid PKZIP archive (STORE mode, UTF-8 + Data Descriptor)
/// directly from BitTorrent peers through RAM without writing a single byte to server disk.
pub fn stream_zip_archive(
    runtime: Arc<TorrentRuntime>,
    files: Vec<FileStreamDescriptor>,
) -> mpsc::Receiver<Result<Bytes, std::io::Error>> {
    let (tx, rx) = mpsc::channel(16);

    tokio::spawn(async move {
        let mut central_dir = Vec::new();
        let mut offset: u64 = 0;

        for file in files {
            if file.length > u32::MAX as u64 {
                // Skip >4GB individual files in standard 32-bit ZIP header (use direct Range download for >4GB)
                continue;
            }
            let size_u32 = file.length as u32;
            let name_bytes = file.display_path.replace('\\', "/").into_bytes();

            let local_offset = offset as u32;
            // Flags: 0x0800 (UTF-8 filename) | 0x0008 (Data Descriptor follows payload with CRC-32 & sizes)
            let flags: u16 = 0x0808;
            let mut lh = Vec::with_capacity(30 + name_bytes.len());
            lh.extend_from_slice(&0x0403_4b50u32.to_le_bytes()); // Local file header signature
            lh.extend_from_slice(&20u16.to_le_bytes()); // Version needed (2.0)
            lh.extend_from_slice(&flags.to_le_bytes()); // UTF-8 + Data Descriptor
            lh.extend_from_slice(&0u16.to_le_bytes()); // Compression method: 0 (STORE)
            lh.extend_from_slice(&0u16.to_le_bytes()); // Mod time
            lh.extend_from_slice(&0u16.to_le_bytes()); // Mod date
            lh.extend_from_slice(&0u32.to_le_bytes()); // CRC-32 (provided in Data Descriptor)
            lh.extend_from_slice(&0u32.to_le_bytes()); // Compressed size (in Data Descriptor)
            lh.extend_from_slice(&0u32.to_le_bytes()); // Uncompressed size (in Data Descriptor)
            lh.extend_from_slice(&(name_bytes.len() as u16).to_le_bytes());
            lh.extend_from_slice(&0u16.to_le_bytes()); // Extra field len
            lh.extend_from_slice(&name_bytes);

            offset += lh.len() as u64;
            if tx.send(Ok(Bytes::from(lh))).await.is_err() {
                return;
            }

            let mut crc_hasher = Crc32::new();

            if file.length > 0 && file.piece_length > 0 {
                let global_start = file.global_offset;
                let global_end = file.global_offset + file.length - 1;
                let start_piece = (global_start / file.piece_length) as usize;
                let end_piece = (global_end / file.piece_length) as usize;

                let guard = runtime.open_stream(start_piece, end_piece, None).await;
                let mut prev_piece: Option<usize> = None;
                let mut cursor = global_start;

                while cursor <= global_end {
                    let piece_idx = (cursor / file.piece_length) as usize;
                    let piece_data = match runtime
                        .read_piece_for_stream(
                            guard.stream_id,
                            piece_idx,
                            prev_piece,
                            Duration::from_secs(90),
                        )
                        .await
                    {
                        Ok(p) => p,
                        Err(e) => {
                            let _ = tx
                                .send(Err(std::io::Error::new(std::io::ErrorKind::TimedOut, e)))
                                .await;
                            return;
                        }
                    };
                    prev_piece = Some(piece_idx);

                    let piece_base = (piece_idx as u64) * file.piece_length;
                    let slice_start = (cursor - piece_base) as usize;
                    let avail = piece_data.len().saturating_sub(slice_start);
                    let remaining_file = (global_end - cursor + 1) as usize;
                    let to_take = avail.min(remaining_file);
                    if to_take == 0 {
                        break;
                    }

                    let slice = &piece_data[slice_start..slice_start + to_take];
                    crc_hasher.update(slice);
                    offset += to_take as u64;
                    cursor += to_take as u64;

                    if tx.send(Ok(Bytes::copy_from_slice(slice))).await.is_err() {
                        return;
                    }
                }
                drop(guard);
            }

            let crc = crc_hasher.finalize();

            // 16-byte Data Descriptor immediately after file payload
            let mut dd = Vec::with_capacity(16);
            dd.extend_from_slice(&0x0807_4b50u32.to_le_bytes()); // Data descriptor signature
            dd.extend_from_slice(&crc.to_le_bytes());
            dd.extend_from_slice(&size_u32.to_le_bytes());
            dd.extend_from_slice(&size_u32.to_le_bytes());
            offset += dd.len() as u64;
            if tx.send(Ok(Bytes::from(dd))).await.is_err() {
                return;
            }

            central_dir.push(CentralDirEntry {
                name_bytes,
                crc32: crc,
                size: size_u32,
                local_header_offset: local_offset,
            });
        }

        // Write Central Directory + End of Central Directory (EOCD)
        let cd_offset = offset as u32;
        let mut cd_buf = Vec::new();
        for entry in &central_dir {
            cd_buf.extend_from_slice(&0x0201_4b50u32.to_le_bytes()); // Central dir signature
            cd_buf.extend_from_slice(&20u16.to_le_bytes()); // Version made by
            cd_buf.extend_from_slice(&20u16.to_le_bytes()); // Version needed
            cd_buf.extend_from_slice(&0x0808u16.to_le_bytes()); // UTF-8 + Data Descriptor
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // STORE
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Mod time
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Mod date
            cd_buf.extend_from_slice(&entry.crc32.to_le_bytes());
            cd_buf.extend_from_slice(&entry.size.to_le_bytes());
            cd_buf.extend_from_slice(&entry.size.to_le_bytes());
            cd_buf.extend_from_slice(&(entry.name_bytes.len() as u16).to_le_bytes());
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Extra len
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Comment len
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Disk number start
            cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Internal attrs
            cd_buf.extend_from_slice(&0u32.to_le_bytes()); // External attrs
            cd_buf.extend_from_slice(&entry.local_header_offset.to_le_bytes());
            cd_buf.extend_from_slice(&entry.name_bytes);
        }

        let cd_size = cd_buf.len() as u32;
        let count = central_dir.len() as u16;
        cd_buf.extend_from_slice(&0x0605_4b50u32.to_le_bytes()); // EOCD signature
        cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Disk number
        cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Disk with CD
        cd_buf.extend_from_slice(&count.to_le_bytes());
        cd_buf.extend_from_slice(&count.to_le_bytes());
        cd_buf.extend_from_slice(&cd_size.to_le_bytes());
        cd_buf.extend_from_slice(&cd_offset.to_le_bytes());
        cd_buf.extend_from_slice(&0u16.to_le_bytes()); // Comment len

        let _ = tx.send(Ok(Bytes::from(cd_buf))).await;
    });

    rx
}
