use clap::{Parser, Subcommand};
use magflow_server::engine::manager::TorrentManager;
use magflow_server::protocol::magnet::MagnetLink;
use magflow_server::protocol::metainfo::TorrentMetainfo;
use magflow_server::server::api::{build_router, AppState};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::time::Duration;
use tokio::io::AsyncWriteExt;
use tracing::info;
use tracing_subscriber::EnvFilter;

#[derive(Parser)]
#[command(
    name = "magflow-server",
    version,
    about = "MagFlow — Zero-Disk Rust BitTorrent/Magnet Live Stream Relay for iOS & Android"
)]
struct Cli {
    #[command(subcommand)]
    command: Commands,
}

#[derive(Subcommand)]
enum Commands {
    /// Start the Zero-Disk BitTorrent/Magnet live stream relay server (0 bytes saved to server disk)
    Serve {
        /// HTTP/WS bind address (e.g. 0.0.0.0:8080)
        #[arg(long, env = "MAGFLOW_BIND", default_value = "0.0.0.0:8080")]
        bind: SocketAddr,

        /// Legacy flag kept for CLI compatibility (ignored in Zero-Disk RAM relay mode)
        #[arg(long, env = "MAGFLOW_DOWNLOAD_DIR", default_value = "./downloads")]
        download_dir: PathBuf,

        /// BitTorrent & DHT listen port
        #[arg(long, env = "MAGFLOW_BT_PORT", default_value_t = 6881)]
        bt_port: u16,

        /// RAM ring buffer cache limit per torrent in MiB (16..2048)
        #[arg(long, env = "MAGFLOW_RAM_CACHE_MB", default_value_t = 128)]
        ram_cache_mb: usize,

        /// Optional Bearer API token for securing client connections
        #[arg(long, env = "MAGFLOW_TOKEN")]
        token: Option<String>,

        /// Disable Mainline DHT (BEP 5)
        #[arg(long, default_value_t = false)]
        no_dht: bool,
    },

    /// Stream-download a Magnet link or .torrent file directly to a local directory from the terminal
    Download {
        /// Magnet URI (magnet:?xt=...) or path to .torrent file
        input: String,

        /// Output directory
        #[arg(short, long, default_value = "./downloads")]
        output: PathBuf,

        /// Download pieces sequentially
        #[arg(long, default_value_t = true)]
        sequential: bool,
    },

    /// Parse and inspect a Magnet URI in the terminal
    InspectMagnet {
        /// Magnet URI string
        uri: String,
    },

    /// Parse and inspect a .torrent file in the terminal
    InspectTorrent {
        /// Path to .torrent file
        path: PathBuf,
    },
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let default_workers = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(2)
        .clamp(2, 6);
    let worker_threads = std::env::var("MAGFLOW_WORKERS")
        .ok()
        .and_then(|v| v.parse::<usize>().ok())
        .map(|n| n.clamp(1, 32))
        .unwrap_or(default_workers);

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(worker_threads)
        .thread_stack_size(4 * 1024 * 1024)
        .enable_all()
        .build()?;

    runtime.block_on(async_main())
}

async fn async_main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    let cli = Cli::parse();

    match cli.command {
        Commands::Serve {
            bind,
            download_dir,
            bt_port,
            ram_cache_mb,
            token,
            no_dht,
        } => {
            let manager = TorrentManager::new_with_ram_cache(
                download_dir,
                bt_port,
                !no_dht,
                ram_cache_mb,
            )
            .await?;
            let state = AppState {
                manager,
                api_token: token.clone(),
            };
            let app = build_router(state);

            info!("MagFlow Zero-Disk BitTorrent Relay listening on http://{bind}");
            info!(
                "Mode: ZERO-DISK LIVE STREAM RELAY (RAM ring buffer: {} MiB/torrent, 0 bytes written to server disk)",
                ram_cache_mb.clamp(16, 2048)
            );
            info!("BitTorrent / DHT UDP port: {bt_port} (DHT={})", !no_dht);
            if token.is_some() {
                info!("API authentication: Bearer token ENABLED");
            } else {
                info!("API authentication: open (set --token or MAGFLOW_TOKEN for remote VPS use)");
            }

            let listener = tokio::net::TcpListener::bind(bind).await?;
            axum::serve(listener, app).await?;
        }

        Commands::Download {
            input,
            output,
            sequential,
        } => {
            let manager = TorrentManager::new_with_ram_cache(output.clone(), 0, true, 64).await?;
            let summary = if input.starts_with("magnet:?") {
                manager
                    .add_magnet(&input, Some(sequential), None, true)
                    .await
                    .map_err(|e| format!("Invalid magnet URI: {e}"))?
            } else {
                let bytes = tokio::fs::read(&input).await?;
                manager
                    .add_torrent_bytes(&bytes, Some(sequential), None, true)
                    .await
                    .map_err(|e| format!("Invalid torrent file: {e}"))?
            };

            println!("Waiting for metadata: {} [{}]", summary.name, summary.id);
            let rt = manager
                .get_runtime(&summary.id)
                .await
                .ok_or("Torrent vanished")?;
            while !rt.has_metadata().await {
                tokio::time::sleep(Duration::from_millis(250)).await;
            }

            let Some((name, files)) = rt.all_files_descriptors().await else {
                return Err("Metadata missing".into());
            };
            println!("Metadata ready: {name} ({} files). Streaming to {}...", files.len(), output.display());
            tokio::fs::create_dir_all(&output).await?;

            for file in files {
                let target_path = output.join(&file.display_path);
                if let Some(parent) = target_path.parent() {
                    tokio::fs::create_dir_all(parent).await?;
                }
                let mut out_file = tokio::fs::File::create(&target_path).await?;
                if file.length == 0 {
                    continue;
                }
                let global_start = file.global_offset;
                let global_end = file.global_offset + file.length - 1;
                let start_piece = (global_start / file.piece_length) as usize;
                let end_piece = (global_end / file.piece_length) as usize;
                let guard = rt.open_stream(start_piece, end_piece, None).await;
                let mut prev_piece = None;
                let mut cursor = global_start;
                while cursor <= global_end {
                    let piece_idx = (cursor / file.piece_length) as usize;
                    let data = rt
                        .read_piece_for_stream(
                            guard.stream_id,
                            piece_idx,
                            prev_piece,
                            Duration::from_secs(120),
                        )
                        .await?;
                    prev_piece = Some(piece_idx);
                    let piece_base = (piece_idx as u64) * file.piece_length;
                    let offset_in = (cursor - piece_base) as usize;
                    let take = (data.len() - offset_in).min((global_end - cursor + 1) as usize);
                    out_file.write_all(&data[offset_in..offset_in + take]).await?;
                    cursor += take as u64;
                }
                out_file.flush().await?;
                println!("Saved: {} ({} bytes)", file.display_path, file.length);
            }
            println!("Done! All files saved to {}", output.display());
        }

        Commands::InspectMagnet { uri } => {
            let m = MagnetLink::parse(&uri)?;
            println!("{}", serde_json::to_string_pretty(&m)?);
        }

        Commands::InspectTorrent { path } => {
            let bytes = std::fs::read(path)?;
            let meta = TorrentMetainfo::from_torrent_bytes(&bytes)?;
            println!("Name:         {}", meta.name);
            println!("InfoHash:     {}", meta.info_hash_hex);
            println!("Total Size:   {} bytes", meta.total_length);
            println!("Piece Length: {} bytes", meta.piece_length);
            println!("Pieces:       {}", meta.pieces.len());
            println!("Private:      {}", meta.is_private);
            println!("Trackers ({}):", meta.trackers.len());
            for t in &meta.trackers {
                println!("  - {t}");
            }
            println!("Files ({}):", meta.files.len());
            for f in &meta.files {
                println!("  [{}] {} ({} bytes)", f.index, f.display_path, f.length);
            }
        }
    }

    Ok(())
}
