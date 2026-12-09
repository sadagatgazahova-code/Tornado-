//! Zero-temporary-disk streaming ZIP (STORE method, CRC-32) generator.
//! Streams multi-file torrents directly to the iPhone client over HTTP.

use bytes::Bytes;
use crc32fast::Hasher as Crc32;
use std::path::PathBuf;
use tokio::fs::File;
use tokio::io::AsyncReadExt;
use tokio::sync::mpsc;

struct CentralDirEntry {
    name_bytes: Vec<u8>,
    crc32: u32,
    size: u32,
    local_header_offset: u32,
}

/// Spawns an async producer that streams a valid PKZIP archive (STORE mode)
/// of the provided `(archive_path, disk_path, length)` files over an `mpsc::Receiver`.
pub fn stream_zip_archive(
    files: Vec<(String, PathBuf, u64)>,
) -> mpsc::Receiver<Result<Bytes, std::io::Error>> {
    let (tx, rx) = mpsc::channel(16);

    tokio::spawn(async move {
        let mut central_dir = Vec::new();
        let mut offset: u64 = 0;

        for (archive_name, disk_path, _) in files {
            let Ok(mut f) = File::open(&disk_path).await else {
                continue;
            };
            let Ok(meta) = f.metadata().await else {
                continue;
            };
            let file_size = meta.len();
            if file_size > u32::MAX as u64 {
                // Skip >4GB individual files in standard 32-bit ZIP header (use direct Range file download for >4GB)
                continue;
            }
            let size_u32 = file_size as u32;
            let name_bytes = archive_name.replace('\\', "/").into_bytes();

            // Pre-compute CRC-32 in 256 KiB chunks so local header has exact CRC (maximum iOS Files compatibility)
            let mut crc_hasher = Crc32::new();
            let mut crc_buf = vec![0u8; 256 * 1024];
            let mut crc_ok = true;
            loop {
                match f.read(&mut crc_buf).await {
                    Ok(0) => break,
                    Ok(n) => crc_hasher.update(&crc_buf[..n]),
                    Err(e) => {
                        let _ = tx.send(Err(e)).await;
                        crc_ok = false;
                        break;
                    }
                }
            }
            if !crc_ok {
                return;
            }
            let crc = crc_hasher.finalize();

            // Re-open from byte 0 to stream payload
            let Ok(mut f_stream) = File::open(&disk_path).await else {
                continue;
            };

            let local_offset = offset as u32;
            let mut lh = Vec::with_capacity(30 + name_bytes.len());
            lh.extend_from_slice(&0x0403_4b50u32.to_le_bytes()); // Local file header signature
            lh.extend_from_slice(&20u16.to_le_bytes()); // Version needed (2.0)
            lh.extend_from_slice(&0x0800u16.to_le_bytes()); // UTF-8 filename flag
            lh.extend_from_slice(&0u16.to_le_bytes()); // Compression method: 0 (STORE)
            lh.extend_from_slice(&0u16.to_le_bytes()); // Mod time
            lh.extend_from_slice(&0u16.to_le_bytes()); // Mod date
            lh.extend_from_slice(&crc.to_le_bytes());
            lh.extend_from_slice(&size_u32.to_le_bytes());
            lh.extend_from_slice(&size_u32.to_le_bytes());
            lh.extend_from_slice(&(name_bytes.len() as u16).to_le_bytes());
            lh.extend_from_slice(&0u16.to_le_bytes()); // Extra field len
            lh.extend_from_slice(&name_bytes);

            offset += lh.len() as u64;
            if tx.send(Ok(Bytes::from(lh))).await.is_err() {
                return;
            }

            let mut buf = vec![0u8; 256 * 1024];
            loop {
                match f_stream.read(&mut buf).await {
                    Ok(0) => break,
                    Ok(n) => {
                        offset += n as u64;
                        if tx
                            .send(Ok(Bytes::copy_from_slice(&buf[..n])))
                            .await
                            .is_err()
                        {
                            return;
                        }
                    }
                    Err(e) => {
                        let _ = tx.send(Err(e)).await;
                        return;
                    }
                }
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
            cd_buf.extend_from_slice(&0x0800u16.to_le_bytes()); // UTF-8 flag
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
