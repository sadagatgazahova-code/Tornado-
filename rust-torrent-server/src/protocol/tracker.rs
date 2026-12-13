use crate::protocol::bencode;
use crate::protocol::magnet::InfoHash;
use crate::protocol::wire::{parse_compact_peers_v4, parse_compact_peers_v6};
use serde::{Deserialize, Serialize};
use std::net::{IpAddr, SocketAddr};
use std::sync::OnceLock;
use std::time::Duration;
use thiserror::Error;
use tokio::net::{lookup_host, UdpSocket};
use tokio::time::timeout;

static SHARED_HTTP_CLIENT: OnceLock<reqwest::Client> = OnceLock::new();

fn http_tracker_client() -> &'static reqwest::Client {
    SHARED_HTTP_CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(3))
            .timeout(Duration::from_secs(5))
            .pool_max_idle_per_host(8)
            .user_agent("qBittorrent/4.6.5")
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

const UDP_PROTOCOL_ID: u64 = 0x417_2710_1980;
const UDP_ACTION_CONNECT: u32 = 0;
const UDP_ACTION_ANNOUNCE: u32 = 1;

#[derive(Debug, Error)]
pub enum TrackerError {
    #[error("unsupported tracker scheme: {0}")]
    UnsupportedScheme(String),
    #[error("invalid tracker URL: {0}")]
    InvalidUrl(String),
    #[error("HTTP request failed: {0}")]
    Http(#[from] reqwest::Error),
    #[error("network I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("tracker request timed out")]
    Timeout,
    #[error("bencode decode error: {0}")]
    Bencode(#[from] bencode::BencodeError),
    #[error("tracker failure: {0}")]
    Failure(String),
    #[error("invalid UDP tracker response: {0}")]
    InvalidUdpResponse(&'static str),
}

#[derive(Debug, Clone, Copy)]
pub enum AnnounceEvent {
    None,
    Started,
    Completed,
    Stopped,
}

impl AnnounceEvent {
    fn http_str(self) -> Option<&'static str> {
        match self {
            AnnounceEvent::None => None,
            AnnounceEvent::Started => Some("started"),
            AnnounceEvent::Completed => Some("completed"),
            AnnounceEvent::Stopped => Some("stopped"),
        }
    }

    fn udp_code(self) -> u32 {
        match self {
            AnnounceEvent::None => 0,
            AnnounceEvent::Completed => 1,
            AnnounceEvent::Started => 2,
            AnnounceEvent::Stopped => 3,
        }
    }
}

#[derive(Debug, Clone)]
pub struct AnnounceRequest {
    pub info_hash: InfoHash,
    pub peer_id: [u8; 20],
    pub port: u16,
    pub uploaded: u64,
    pub downloaded: u64,
    pub left: u64,
    pub event: AnnounceEvent,
    pub numwant: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AnnounceResponse {
    pub interval: u32,
    pub seeders: u32,
    pub leechers: u32,
    pub peers: Vec<SocketAddr>,
}

pub async fn announce(
    tracker_url: &str,
    req: &AnnounceRequest,
) -> Result<AnnounceResponse, TrackerError> {
    if tracker_url.starts_with("http://") || tracker_url.starts_with("https://") {
        announce_http(tracker_url, req).await
    } else if tracker_url.starts_with("udp://") {
        announce_udp(tracker_url, req).await
    } else {
        Err(TrackerError::UnsupportedScheme(tracker_url.to_string()))
    }
}

/// BEP 3 + BEP 23 HTTP/HTTPS Tracker Announce.
async fn announce_http(
    tracker_url: &str,
    req: &AnnounceRequest,
) -> Result<AnnounceResponse, TrackerError> {
    let sep = if tracker_url.contains('?') { '&' } else { '?' };
    let mut url = format!(
        "{}{}info_hash={}&peer_id={}&port={}&uploaded={}&downloaded={}&left={}&compact=1&no_peer_id=1&supportcrypto=1&numwant={}",
        tracker_url,
        sep,
        percent_encode_bytes(&req.info_hash),
        percent_encode_bytes(&req.peer_id),
        req.port,
        req.uploaded,
        req.downloaded,
        req.left,
        req.numwant
    );
    if let Some(ev) = req.event.http_str() {
        url.push_str("&event=");
        url.push_str(ev);
    }

    let resp = http_tracker_client().get(&url).send().await?;
    let body = resp.bytes().await?;
    parse_http_tracker_response(&body)
}

pub fn parse_http_tracker_response(body: &[u8]) -> Result<AnnounceResponse, TrackerError> {
    let val = bencode::decode(body)?;
    if let Some(reason) = val.dict_get(b"failure reason").and_then(|v| v.as_str()) {
        return Err(TrackerError::Failure(reason.to_string()));
    }

    let interval = val
        .dict_get(b"interval")
        .and_then(|v| v.as_int())
        .map(|n| n.clamp(30, 3600) as u32)
        .unwrap_or(1800);
    let seeders = val
        .dict_get(b"complete")
        .and_then(|v| v.as_int())
        .map(|n| n.max(0) as u32)
        .unwrap_or(0);
    let leechers = val
        .dict_get(b"incomplete")
        .and_then(|v| v.as_int())
        .map(|n| n.max(0) as u32)
        .unwrap_or(0);

    let mut peers = Vec::new();
    if let Some(peers_val) = val.dict_get(b"peers") {
        if let Some(compact) = peers_val.as_bytes() {
            peers.extend(parse_compact_peers_v4(compact));
        } else if let Some(list) = peers_val.as_list() {
            for item in list {
                let ip_str = item.dict_get(b"ip").and_then(|v| v.as_str());
                let port = item
                    .dict_get(b"port")
                    .and_then(|v| v.as_int())
                    .and_then(|p| u16::try_from(p).ok());
                if let (Some(ip_s), Some(p)) = (ip_str, port) {
                    if let Ok(ip) = ip_s.parse::<IpAddr>() {
                        if p > 0 {
                            peers.push(SocketAddr::new(ip, p));
                        }
                    }
                }
            }
        }
    }
    if let Some(peers6) = val.dict_get(b"peers6").and_then(|v| v.as_bytes()) {
        peers.extend(parse_compact_peers_v6(peers6));
    }

    Ok(AnnounceResponse {
        interval,
        seeders,
        leechers,
        peers,
    })
}

/// BEP 15 UDP Tracker Protocol (Connect -> Announce -> Compact IPv4 Peers).
async fn announce_udp(
    tracker_url: &str,
    req: &AnnounceRequest,
) -> Result<AnnounceResponse, TrackerError> {
    let stripped = tracker_url
        .strip_prefix("udp://")
        .ok_or_else(|| TrackerError::InvalidUrl(tracker_url.to_string()))?;
    let host_port = stripped.split('/').next().unwrap_or("");
    if host_port.is_empty() {
        return Err(TrackerError::InvalidUrl(tracker_url.to_string()));
    }

    let target = timeout(Duration::from_secs(3), lookup_host(host_port))
        .await
        .map_err(|_| TrackerError::Timeout)??
        .find(|addr| addr.is_ipv4())
        .ok_or_else(|| TrackerError::InvalidUrl(format!("could not resolve {host_port}")))?;

    let socket = UdpSocket::bind("0.0.0.0:0").await?;
    socket.connect(target).await?;

    // Step 1: Connect request (16 bytes)
    let tx_id: u32 = rand::random();
    let connect_pkt = build_udp_connect_packet(tx_id);
    socket.send(&connect_pkt).await?;

    let mut connect_resp = [0u8; 16];
    let n = timeout(Duration::from_secs(3), socket.recv(&mut connect_resp))
        .await
        .map_err(|_| TrackerError::Timeout)??;
    if n < 16 {
        return Err(TrackerError::InvalidUdpResponse("connect response < 16 bytes"));
    }
    let resp_action = u32::from_be_bytes(connect_resp[0..4].try_into().unwrap());
    let resp_tx = u32::from_be_bytes(connect_resp[4..8].try_into().unwrap());
    if resp_action != UDP_ACTION_CONNECT || resp_tx != tx_id {
        return Err(TrackerError::InvalidUdpResponse("connect action or tx_id mismatch"));
    }
    let connection_id = u64::from_be_bytes(connect_resp[8..16].try_into().unwrap());

    // Step 2: Announce request (98 bytes)
    let announce_tx: u32 = rand::random();
    let key: u32 = rand::random();
    let announce_pkt = build_udp_announce_packet(connection_id, announce_tx, key, req);
    socket.send(&announce_pkt).await?;

    let mut buf = vec![0u8; 4096];
    let n = timeout(Duration::from_secs(3), socket.recv(&mut buf))
        .await
        .map_err(|_| TrackerError::Timeout)??;
    parse_udp_announce_response(&buf[..n], announce_tx)
}

pub fn build_udp_connect_packet(tx_id: u32) -> [u8; 16] {
    let mut pkt = [0u8; 16];
    pkt[0..8].copy_from_slice(&UDP_PROTOCOL_ID.to_be_bytes());
    pkt[8..12].copy_from_slice(&UDP_ACTION_CONNECT.to_be_bytes());
    pkt[12..16].copy_from_slice(&tx_id.to_be_bytes());
    pkt
}

pub fn build_udp_announce_packet(
    connection_id: u64,
    tx_id: u32,
    key: u32,
    req: &AnnounceRequest,
) -> [u8; 98] {
    let mut pkt = [0u8; 98];
    pkt[0..8].copy_from_slice(&connection_id.to_be_bytes());
    pkt[8..12].copy_from_slice(&UDP_ACTION_ANNOUNCE.to_be_bytes());
    pkt[12..16].copy_from_slice(&tx_id.to_be_bytes());
    pkt[16..36].copy_from_slice(&req.info_hash);
    pkt[36..56].copy_from_slice(&req.peer_id);
    pkt[56..64].copy_from_slice(&req.downloaded.to_be_bytes());
    pkt[64..72].copy_from_slice(&req.left.to_be_bytes());
    pkt[72..80].copy_from_slice(&req.uploaded.to_be_bytes());
    pkt[80..84].copy_from_slice(&req.event.udp_code().to_be_bytes());
    pkt[84..88].copy_from_slice(&0u32.to_be_bytes()); // IP default
    pkt[88..92].copy_from_slice(&key.to_be_bytes());
    pkt[92..96].copy_from_slice(&req.numwant.to_be_bytes());
    pkt[96..98].copy_from_slice(&req.port.to_be_bytes());
    pkt
}

pub fn parse_udp_announce_response(
    buf: &[u8],
    expected_tx: u32,
) -> Result<AnnounceResponse, TrackerError> {
    if buf.len() < 20 {
        return Err(TrackerError::InvalidUdpResponse("announce response < 20 bytes"));
    }
    let action = u32::from_be_bytes(buf[0..4].try_into().unwrap());
    let tx_id = u32::from_be_bytes(buf[4..8].try_into().unwrap());
    if tx_id != expected_tx {
        return Err(TrackerError::InvalidUdpResponse("announce tx_id mismatch"));
    }
    if action == 3 {
        let msg = String::from_utf8_lossy(&buf[8..]).to_string();
        return Err(TrackerError::Failure(msg));
    }
    if action != UDP_ACTION_ANNOUNCE {
        return Err(TrackerError::InvalidUdpResponse("unexpected announce action"));
    }
    let interval = u32::from_be_bytes(buf[8..12].try_into().unwrap()).clamp(30, 3600);
    let leechers = u32::from_be_bytes(buf[12..16].try_into().unwrap());
    let seeders = u32::from_be_bytes(buf[16..20].try_into().unwrap());
    let peers = parse_compact_peers_v4(&buf[20..]);
    Ok(AnnounceResponse {
        interval,
        seeders,
        leechers,
        peers,
    })
}

fn percent_encode_bytes(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 3);
    for &b in bytes {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::bencode::Value;
    use std::collections::BTreeMap;

    #[test]
    fn parses_http_compact_tracker_response() {
        let mut d = BTreeMap::new();
        d.insert(b"interval".to_vec(), Value::Int(900));
        d.insert(b"complete".to_vec(), Value::Int(12));
        d.insert(b"incomplete".to_vec(), Value::Int(3));
        d.insert(b"peers".to_vec(), Value::Bytes(vec![10, 0, 0, 1, 0x1A, 0xE1]));
        let resp = parse_http_tracker_response(&Value::Dict(d).encode()).unwrap();
        assert_eq!(resp.interval, 900);
        assert_eq!(resp.seeders, 12);
        assert_eq!(resp.leechers, 3);
        assert_eq!(resp.peers, vec!["10.0.0.1:6881".parse().unwrap()]);
    }

    #[test]
    fn parses_udp_announce_response_packets() {
        let mut raw = Vec::new();
        raw.extend_from_slice(&1u32.to_be_bytes()); // action=announce
        raw.extend_from_slice(&42u32.to_be_bytes()); // tx_id
        raw.extend_from_slice(&1200u32.to_be_bytes()); // interval
        raw.extend_from_slice(&5u32.to_be_bytes()); // leechers
        raw.extend_from_slice(&20u32.to_be_bytes()); // seeders
        raw.extend_from_slice(&[127, 0, 0, 1, 0x1A, 0xE2]); // 127.0.0.1:6882
        let resp = parse_udp_announce_response(&raw, 42).unwrap();
        assert_eq!(resp.seeders, 20);
        assert_eq!(resp.leechers, 5);
        assert_eq!(resp.peers, vec!["127.0.0.1:6882".parse().unwrap()]);
    }
}
