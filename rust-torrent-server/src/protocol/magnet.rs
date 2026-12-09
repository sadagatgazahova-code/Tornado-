use serde::{Deserialize, Serialize};
use std::net::SocketAddr;
use thiserror::Error;

pub type InfoHash = [u8; 20];

#[derive(Debug, Error, PartialEq, Eq)]
pub enum MagnetError {
    #[error("URI must begin with 'magnet:?'")]
    InvalidScheme,
    #[error("missing exact topic (xt=urn:btih:...) info hash")]
    MissingInfoHash,
    #[error("invalid BitTorrent info hash format")]
    InvalidInfoHash,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct MagnetLink {
    pub info_hash: InfoHash,
    pub info_hash_hex: String,
    pub display_name: Option<String>,
    pub trackers: Vec<String>,
    pub exact_length: Option<u64>,
    pub web_seeds: Vec<String>,
    pub peer_addresses: Vec<SocketAddr>,
    pub selected_files: Option<Vec<usize>>,
    pub raw_uri: String,
}

impl MagnetLink {
    pub fn parse(uri: &str) -> Result<Self, MagnetError> {
        let trimmed = uri.trim();
        let query = trimmed
            .strip_prefix("magnet:?")
            .ok_or(MagnetError::InvalidScheme)?;

        let mut info_hash: Option<InfoHash> = None;
        let mut display_name: Option<String> = None;
        let mut trackers: Vec<String> = Vec::new();
        let mut exact_length: Option<u64> = None;
        let mut web_seeds: Vec<String> = Vec::new();
        let mut peer_addresses: Vec<SocketAddr> = Vec::new();
        let mut selected_files: Option<Vec<usize>> = None;

        for pair in query.split('&') {
            if pair.is_empty() {
                continue;
            }
            let (raw_key, raw_val) = match pair.split_once('=') {
                Some((k, v)) => (k, v),
                None => continue,
            };
            let key = raw_key.to_ascii_lowercase();
            let decoded_val = decode_query_component(raw_val);

            match key.as_str() {
                "xt" => {
                    let lower = decoded_val.to_ascii_lowercase();
                    if let Some(hash_str) = lower.strip_prefix("urn:btih:") {
                        info_hash = Some(parse_btih(hash_str)?);
                    }
                }
                "dn" => {
                    if !decoded_val.is_empty() {
                        display_name = Some(decoded_val);
                    }
                }
                "tr" => {
                    if !decoded_val.is_empty() && !trackers.contains(&decoded_val) {
                        trackers.push(decoded_val);
                    }
                }
                "xl" => {
                    if let Ok(len) = decoded_val.parse::<u64>() {
                        exact_length = Some(len);
                    }
                }
                "ws" => {
                    if !decoded_val.is_empty() && !web_seeds.contains(&decoded_val) {
                        web_seeds.push(decoded_val);
                    }
                }
                "x.pe" => {
                    if let Ok(addr) = decoded_val.parse::<SocketAddr>() {
                        if !peer_addresses.contains(&addr) {
                            peer_addresses.push(addr);
                        }
                    }
                }
                "so" => {
                    // BEP 53: select only specific file indices (e.g. "0,2,4-6")
                    let parsed = parse_bep53_indices(&decoded_val);
                    if !parsed.is_empty() {
                        selected_files = Some(parsed);
                    }
                }
                _ => {}
            }
        }

        let info_hash = info_hash.ok_or(MagnetError::MissingInfoHash)?;
        let info_hash_hex = hex::encode(info_hash);

        Ok(Self {
            info_hash,
            info_hash_hex,
            display_name,
            trackers,
            exact_length,
            web_seeds,
            peer_addresses,
            selected_files,
            raw_uri: trimmed.to_string(),
        })
    }

    pub fn to_uri(&self) -> String {
        let mut parts = vec![format!("xt=urn:btih:{}", self.info_hash_hex)];
        if let Some(dn) = &self.display_name {
            parts.push(format!("dn={}", urlencoding::encode(dn)));
        }
        for tr in &self.trackers {
            parts.push(format!("tr={}", urlencoding::encode(tr)));
        }
        if let Some(xl) = self.exact_length {
            parts.push(format!("xl={xl}"));
        }
        format!("magnet:?{}", parts.join("&"))
    }
}

fn decode_query_component(input: &str) -> String {
    let plus_replaced = input.replace('+', " ");
    urlencoding::decode(&plus_replaced)
        .map(|s| s.into_owned())
        .unwrap_or(plus_replaced)
}

fn parse_btih(s: &str) -> Result<InfoHash, MagnetError> {
    let clean = s.trim();
    match clean.len() {
        40 => {
            let bytes = hex::decode(clean).map_err(|_| MagnetError::InvalidInfoHash)?;
            let mut arr = [0u8; 20];
            arr.copy_from_slice(&bytes);
            Ok(arr)
        }
        32 => decode_base32_sha1(clean).ok_or(MagnetError::InvalidInfoHash),
        _ => Err(MagnetError::InvalidInfoHash),
    }
}

/// RFC 4648 Base32 decoder for 32-character BitTorrent v1 info hashes (160 bits = 20 bytes).
fn decode_base32_sha1(input: &str) -> Option<InfoHash> {
    let mut out = [0u8; 20];
    let mut buffer: u32 = 0;
    let mut bits_left: u8 = 0;
    let mut out_idx = 0usize;

    for ch in input.bytes() {
        let val: u32 = match ch {
            b'A'..=b'Z' => (ch - b'A') as u32,
            b'a'..=b'z' => (ch - b'a') as u32,
            b'2'..=b'7' => (ch - b'2' + 26) as u32,
            _ => return None,
        };
        buffer = (buffer << 5) | val;
        bits_left += 5;
        if bits_left >= 8 {
            bits_left -= 8;
            if out_idx >= 20 {
                return None;
            }
            out[out_idx] = ((buffer >> bits_left) & 0xff) as u8;
            out_idx += 1;
        }
    }
    if out_idx == 20 {
        Some(out)
    } else {
        None
    }
}

fn parse_bep53_indices(spec: &str) -> Vec<usize> {
    let mut result = Vec::new();
    for token in spec.split(',') {
        let t = token.trim();
        if let Some((start_s, end_s)) = t.split_once('-') {
            if let (Ok(start), Ok(end)) = (start_s.parse::<usize>(), end_s.parse::<usize>()) {
                if start <= end && end - start <= 10_000 {
                    for i in start..=end {
                        if !result.contains(&i) {
                            result.push(i);
                        }
                    }
                }
            }
        } else if let Ok(idx) = t.parse::<usize>() {
            if !result.contains(&idx) {
                result.push(idx);
            }
        }
    }
    result.sort_unstable();
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_hex_magnet_with_trackers_and_bep53() {
        let uri = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Ubuntu+24.04+ISO&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&tr=https%3A%2F%2Ftracker.example.com%2Fannounce&xl=4294967296&x.pe=127.0.0.1:6881&so=0,2-4";
        let m = MagnetLink::parse(uri).unwrap();
        assert_eq!(m.info_hash_hex, "0123456789abcdef0123456789abcdef01234567");
        assert_eq!(m.display_name.as_deref(), Some("Ubuntu 24.04 ISO"));
        assert_eq!(m.trackers.len(), 2);
        assert_eq!(m.exact_length, Some(4294967296));
        assert_eq!(m.peer_addresses, vec!["127.0.0.1:6881".parse().unwrap()]);
        assert_eq!(m.selected_files, Some(vec![0, 2, 3, 4]));
    }

    #[test]
    fn parses_base32_magnet() {
        // 20 bytes of 0x00..=0x13 encoded in RFC4648 base32:
        // AEBAEBAFAYQQEAYFA4QSAJAU
        // Let's test all-zeros: 32 'A's => 20 zero bytes
        let uri = "magnet:?xt=urn:btih:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        let m = MagnetLink::parse(uri).unwrap();
        assert_eq!(m.info_hash, [0u8; 20]);
    }

    #[test]
    fn rejects_bad_magnet() {
        assert_eq!(MagnetLink::parse("http://example.com"), Err(MagnetError::InvalidScheme));
        assert_eq!(MagnetLink::parse("magnet:?dn=NoHash"), Err(MagnetError::MissingInfoHash));
        assert_eq!(MagnetLink::parse("magnet:?xt=urn:btih:short"), Err(MagnetError::InvalidInfoHash));
    }
}
