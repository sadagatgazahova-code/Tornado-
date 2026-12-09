use clap::{Parser, Subcommand};
use magflow_server::engine::manager::{TorrentManager, TorrentStatus};
use magflow_server::protocol::magnet::MagnetLink;
use magflow_server::protocol::metainfo::TorrentMetainfo;
use magflow_server::server::api::{build_router, AppState};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::time::Duration;
use tracing::info;
use tracing_subscriber::EnvFilter;

#[derive(Parser)]
#[command(
    name = "magflow-server",
    version,
    about = "MagFlow — Complete Rust BitTorrent & Magnet Engine + High-Speed iOS Transfer Server"
)]
struct Cli {
    #[command(subcommand)]
    command: Commands,
}

#[derive(Subcommand)]
enum Commands {
    /// Start the high-speed BitTorrent/Magnet engine and HTTP/WebSocket transfer server for iOS
    Serve {
        /// HTTP/WS bind address (e.g. 0.0.0.0:8080)
        #[arg(long, env = "MAGFLOW_BIND", default_value = "0.0.0.0:8080")]
        bind: SocketAddr,

        /// Directory for downloaded torrent files
        #[arg(long, env = "MAGFLOW_DOWNLOAD_DIR", default_value = "./downloads")]
        download_dir: PathBuf,

        /// BitTorrent & DHT listen port
        #[arg(long, env = "MAGFLOW_BT_PORT", default_value_t = 6881)]
        bt_port: u16,

        /// Optional Bearer API token for securing the iOS connection
        #[arg(long, env = "MAGFLOW_TOKEN")]
        token: Option<String>,

        /// Disable Mainline DHT (BEP 5)
        #[arg(long, default_value_t = false)]
        no_dht: bool,
    },

    /// Download a Magnet link or .torrent file directly from the terminal
    Download {
        /// Magnet URI (magnet:?xt=...) or path to .torrent file
        input: String,

        /// Output directory
        #[arg(short, long, default_value = "./downloads")]
        output: PathBuf,

        /// Download pieces sequentially
        #[arg(long, default_value_t = false)]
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

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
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
            token,
            no_dht,
        } => {
            let manager = TorrentManager::new(download_dir.clone(), bt_port, !no_dht).await?;
            let state = AppState {
                manager,
                api_token: token.clone(),
            };
            let app = build_router(state);

            info!("MagFlow Rust BitTorrent/Magnet Server listening on http://{bind}");
            info!("Downloads directory: {}", download_dir.display());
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
            let manager = TorrentManager::new(output.clone(), 0, true).await?;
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

            println!("Started: {} [{}]", summary.name, summary.id);
            loop {
                tokio::time::sleep(Duration::from_secs(1)).await;
                if let Some(rt) = manager.get_runtime(&summary.id).await {
                    let s = rt.summary().await;
                    let mb_s = (s.download_bps as f64) / (1024.0 * 1024.0);
                    println!(
                        "[{:?}] {} — {:.1}% | {:.2} MB/s | peers: {}/{}",
                        s.status,
                        s.name,
                        s.progress * 100.0,
                        mb_s,
                        s.active_peers,
                        s.known_peers
                    );
                    if s.status == TorrentStatus::Seeding {
                        println!("Done! Saved in {}", output.display());
                        break;
                    }
                }
            }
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
