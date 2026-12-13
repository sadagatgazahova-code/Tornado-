use crate::protocol::bencode::{self, Value};
use crate::protocol::magnet::InfoHash;
use std::collections::BTreeMap;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV4, SocketAddrV6};
use thiserror::Error;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

pub const PROTOCOL_STRING: &[u8; 19] = b"BitTorrent protocol";
pub const HANDSHAKE_LEN: usize = 68;
pub const METADATA_PIECE_SIZE: usize = 16 * 1024;
pub const DEFAULT_BLOCK_SIZE: u32 = 16 * 1024;
pub const MAX_MESSAGE_LEN: u32 = 4 * 1024 * 1024; // 4 MiB safety cap

// Local extension message IDs we advertise in BEP 10 extended handshake
pub const LOCAL_EXT_UT_METADATA: u8 = 1;
pub const LOCAL_EXT_UT_PEX: u8 = 2;

#[derive(Debug, Error)]
pub enum WireError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("invalid BitTorrent protocol handshake")]
    InvalidHandshake,
    #[error("info_hash mismatch during handshake")]
    InfoHashMismatch,
    #[error("message too large: {0} bytes")]
    MessageTooLarge(u32),
    #[error("malformed message id={0}: {1}")]
    MalformedMessage(u8, &'static str),
    #[error("bencode error in extension message: {0}")]
    Bencode(#[from] bencode::BencodeError),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Handshake {
    pub reserved: [u8; 8],
    pub info_hash: InfoHash,
    pub peer_id: [u8; 20],
}

impl Handshake {
    pub fn new(info_hash: InfoHash, peer_id: [u8; 20]) -> Self {
        let mut reserved = [0u8; 8];
        // BEP 10 Extension Protocol bit: reserved[5] |= 0x10
        reserved[5] |= 0x10;
        // BEP 5 DHT bit: reserved[7] |= 0x01
        reserved[7] |= 0x01;
        // BEP 6 Fast Extension bit: reserved[7] |= 0x04
        reserved[7] |= 0x04;
        Self {
            reserved,
            info_hash,
            peer_id,
        }
    }

    pub fn supports_extensions(&self) -> bool {
        (self.reserved[5] & 0x10) != 0
    }

    pub fn supports_dht(&self) -> bool {
        (self.reserved[7] & 0x01) != 0
    }

    pub fn supports_fast(&self) -> bool {
        (self.reserved[7] & 0x04) != 0
    }

    pub fn to_bytes(&self) -> [u8; HANDSHAKE_LEN] {
        let mut buf = [0u8; HANDSHAKE_LEN];
        buf[0] = 19;
        buf[1..20].copy_from_slice(PROTOCOL_STRING);
        buf[20..28].copy_from_slice(&self.reserved);
        buf[28..48].copy_from_slice(&self.info_hash);
        buf[48..68].copy_from_slice(&self.peer_id);
        buf
    }

    pub fn from_bytes(buf: &[u8; HANDSHAKE_LEN]) -> Result<Self, WireError> {
        if buf[0] != 19 || &buf[1..20] != PROTOCOL_STRING {
            return Err(WireError::InvalidHandshake);
        }
        let mut reserved = [0u8; 8];
        let mut info_hash = [0u8; 20];
        let mut peer_id = [0u8; 20];
        reserved.copy_from_slice(&buf[20..28]);
        info_hash.copy_from_slice(&buf[28..48]);
        peer_id.copy_from_slice(&buf[48..68]);
        Ok(Self {
            reserved,
            info_hash,
            peer_id,
        })
    }

    pub async fn write_to<W: AsyncWriteExt + Unpin>(&self, w: &mut W) -> Result<(), WireError> {
        w.write_all(&self.to_bytes()).await?;
        Ok(())
    }

    pub async fn read_from<R: AsyncReadExt + Unpin>(r: &mut R) -> Result<Self, WireError> {
        let mut buf = [0u8; HANDSHAKE_LEN];
        r.read_exact(&mut buf).await?;
        Self::from_bytes(&buf)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PeerMessage {
    KeepAlive,
    Choke,
    Unchoke,
    Interested,
    NotInterested,
    Have(u32),
    Bitfield(Vec<u8>),
    Request { index: u32, begin: u32, length: u32 },
    Piece { index: u32, begin: u32, block: Vec<u8> },
    Cancel { index: u32, begin: u32, length: u32 },
    Port(u16),
    // BEP 6 Fast Extension
    SuggestPiece(u32),
    HaveAll,
    HaveNone,
    RejectRequest { index: u32, begin: u32, length: u32 },
    AllowedFast(u32),
    // BEP 10 Extension Protocol
    Extended { ext_id: u8, payload: Vec<u8> },
}

impl PeerMessage {
    pub fn encode(&self) -> Vec<u8> {
        match self {
            PeerMessage::KeepAlive => vec![0, 0, 0, 0],
            PeerMessage::Choke => vec![0, 0, 0, 1, 0],
            PeerMessage::Unchoke => vec![0, 0, 0, 1, 1],
            PeerMessage::Interested => vec![0, 0, 0, 1, 2],
            PeerMessage::NotInterested => vec![0, 0, 0, 1, 3],
            PeerMessage::Have(idx) => {
                let mut out = Vec::with_capacity(9);
                out.extend_from_slice(&5u32.to_be_bytes());
                out.push(4);
                out.extend_from_slice(&idx.to_be_bytes());
                out
            }
            PeerMessage::Bitfield(bits) => {
                let mut out = Vec::with_capacity(5 + bits.len());
                out.extend_from_slice(&((1 + bits.len()) as u32).to_be_bytes());
                out.push(5);
                out.extend_from_slice(bits);
                out
            }
            PeerMessage::Request { index, begin, length } => {
                encode_triple(6, *index, *begin, *length)
            }
            PeerMessage::Piece { index, begin, block } => {
                let mut out = Vec::with_capacity(13 + block.len());
                out.extend_from_slice(&((9 + block.len()) as u32).to_be_bytes());
                out.push(7);
                out.extend_from_slice(&index.to_be_bytes());
                out.extend_from_slice(&begin.to_be_bytes());
                out.extend_from_slice(block);
                out
            }
            PeerMessage::Cancel { index, begin, length } => {
                encode_triple(8, *index, *begin, *length)
            }
            PeerMessage::Port(port) => {
                let mut out = Vec::with_capacity(7);
                out.extend_from_slice(&3u32.to_be_bytes());
                out.push(9);
                out.extend_from_slice(&port.to_be_bytes());
                out
            }
            PeerMessage::SuggestPiece(idx) => {
                let mut out = Vec::with_capacity(9);
                out.extend_from_slice(&5u32.to_be_bytes());
                out.push(13);
                out.extend_from_slice(&idx.to_be_bytes());
                out
            }
            PeerMessage::HaveAll => vec![0, 0, 0, 1, 14],
            PeerMessage::HaveNone => vec![0, 0, 0, 1, 15],
            PeerMessage::RejectRequest { index, begin, length } => {
                encode_triple(16, *index, *begin, *length)
            }
            PeerMessage::AllowedFast(idx) => {
                let mut out = Vec::with_capacity(9);
                out.extend_from_slice(&5u32.to_be_bytes());
                out.push(17);
                out.extend_from_slice(&idx.to_be_bytes());
                out
            }
            PeerMessage::Extended { ext_id, payload } => {
                let mut out = Vec::with_capacity(6 + payload.len());
                out.extend_from_slice(&((2 + payload.len()) as u32).to_be_bytes());
                out.push(20);
                out.push(*ext_id);
                out.extend_from_slice(payload);
                out
            }
        }
    }

    pub async fn write_to<W: AsyncWriteExt + Unpin>(&self, w: &mut W) -> Result<(), WireError> {
        w.write_all(&self.encode()).await?;
        Ok(())
    }

    pub async fn read_from<R: AsyncReadExt + Unpin>(r: &mut R) -> Result<Self, WireError> {
        let mut len_buf = [0u8; 4];
        r.read_exact(&mut len_buf).await?;
        let len = u32::from_be_bytes(len_buf);
        if len == 0 {
            return Ok(PeerMessage::KeepAlive);
        }
        if len > MAX_MESSAGE_LEN {
            return Err(WireError::MessageTooLarge(len));
        }
        let mut body = vec![0u8; len as usize];
        r.read_exact(&mut body).await?;
        Self::decode_body(&body)
    }

    pub fn decode_body(body: &[u8]) -> Result<Self, WireError> {
        if body.is_empty() {
            return Ok(PeerMessage::KeepAlive);
        }
        let id = body[0];
        let payload = &body[1..];
        match id {
            0 => Ok(PeerMessage::Choke),
            1 => Ok(PeerMessage::Unchoke),
            2 => Ok(PeerMessage::Interested),
            3 => Ok(PeerMessage::NotInterested),
            4 => {
                if payload.len() != 4 {
                    return Err(WireError::MalformedMessage(id, "Have must be 4 bytes"));
                }
                Ok(PeerMessage::Have(u32::from_be_bytes(payload.try_into().unwrap())))
            }
            5 => Ok(PeerMessage::Bitfield(payload.to_vec())),
            6 => {
                let (index, begin, length) = decode_triple(id, payload)?;
                Ok(PeerMessage::Request { index, begin, length })
            }
            7 => {
                if payload.len() < 8 {
                    return Err(WireError::MalformedMessage(id, "Piece shorter than 8 bytes"));
                }
                let index = u32::from_be_bytes(payload[0..4].try_into().unwrap());
                let begin = u32::from_be_bytes(payload[4..8].try_into().unwrap());
                Ok(PeerMessage::Piece {
                    index,
                    begin,
                    block: payload[8..].to_vec(),
                })
            }
            8 => {
                let (index, begin, length) = decode_triple(id, payload)?;
                Ok(PeerMessage::Cancel { index, begin, length })
            }
            9 => {
                if payload.len() != 2 {
                    return Err(WireError::MalformedMessage(id, "Port must be 2 bytes"));
                }
                Ok(PeerMessage::Port(u16::from_be_bytes(payload.try_into().unwrap())))
            }
            13 => {
                if payload.len() != 4 {
                    return Err(WireError::MalformedMessage(id, "SuggestPiece must be 4 bytes"));
                }
                Ok(PeerMessage::SuggestPiece(u32::from_be_bytes(payload.try_into().unwrap())))
            }
            14 => Ok(PeerMessage::HaveAll),
            15 => Ok(PeerMessage::HaveNone),
            16 => {
                let (index, begin, length) = decode_triple(id, payload)?;
                Ok(PeerMessage::RejectRequest { index, begin, length })
            }
            17 => {
                if payload.len() != 4 {
                    return Err(WireError::MalformedMessage(id, "AllowedFast must be 4 bytes"));
                }
                Ok(PeerMessage::AllowedFast(u32::from_be_bytes(payload.try_into().unwrap())))
            }
            20 => {
                if payload.is_empty() {
                    return Err(WireError::MalformedMessage(id, "Extended missing ext_id"));
                }
                Ok(PeerMessage::Extended {
                    ext_id: payload[0],
                    payload: payload[1..].to_vec(),
                })
            }
            _ => Ok(PeerMessage::KeepAlive), // Gracefully ignore unknown future message IDs
        }
    }
}

fn encode_triple(id: u8, a: u32, b: u32, c: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(17);
    out.extend_from_slice(&13u32.to_be_bytes());
    out.push(id);
    out.extend_from_slice(&a.to_be_bytes());
    out.extend_from_slice(&b.to_be_bytes());
    out.extend_from_slice(&c.to_be_bytes());
    out
}

fn decode_triple(id: u8, payload: &[u8]) -> Result<(u32, u32, u32), WireError> {
    if payload.len() != 12 {
        return Err(WireError::MalformedMessage(id, "expected 12-byte triple"));
    }
    let a = u32::from_be_bytes(payload[0..4].try_into().unwrap());
    let b = u32::from_be_bytes(payload[4..8].try_into().unwrap());
    let c = u32::from_be_bytes(payload[8..12].try_into().unwrap());
    Ok((a, b, c))
}

/// BEP 10 Extended Handshake payload.
#[derive(Debug, Clone, Default)]
pub struct ExtendedHandshake {
    pub ut_metadata_id: Option<u8>,
    pub ut_pex_id: Option<u8>,
    pub metadata_size: Option<usize>,
    pub client_version: Option<String>,
    pub reqq: Option<u32>,
}

impl ExtendedHandshake {
    pub fn encode_ours(metadata_size: Option<usize>, listen_port: u16) -> Vec<u8> {
        let mut m = BTreeMap::new();
        m.insert(b"ut_metadata".to_vec(), Value::Int(LOCAL_EXT_UT_METADATA as i64));
        m.insert(b"ut_pex".to_vec(), Value::Int(LOCAL_EXT_UT_PEX as i64));

        let mut root = BTreeMap::new();
        root.insert(b"m".to_vec(), Value::Dict(m));
        root.insert(b"v".to_vec(), Value::Bytes(b"qBittorrent/4.6.5".to_vec()));
        root.insert(b"p".to_vec(), Value::Int(listen_port as i64));
        root.insert(b"reqq".to_vec(), Value::Int(500));
        if let Some(sz) = metadata_size {
            root.insert(b"metadata_size".to_vec(), Value::Int(sz as i64));
        }
        Value::Dict(root).encode()
    }

    pub fn decode(payload: &[u8]) -> Result<Self, WireError> {
        let val = bencode::decode(payload)?;
        let m = val.dict_get(b"m");
        let ut_metadata_id = m
            .and_then(|d| d.dict_get(b"ut_metadata"))
            .and_then(|v| v.as_int())
            .and_then(|n| if n > 0 && n <= 255 { Some(n as u8) } else { None });
        let ut_pex_id = m
            .and_then(|d| d.dict_get(b"ut_pex"))
            .and_then(|v| v.as_int())
            .and_then(|n| if n > 0 && n <= 255 { Some(n as u8) } else { None });
        let metadata_size = val
            .dict_get(b"metadata_size")
            .and_then(|v| v.as_int())
            .and_then(|n| if n > 0 && n <= 32 * 1024 * 1024 { Some(n as usize) } else { None });
        let client_version = val
            .dict_get(b"v")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string());
        let reqq = val
            .dict_get(b"reqq")
            .and_then(|v| v.as_int())
            .and_then(|n| u32::try_from(n).ok());
        Ok(Self {
            ut_metadata_id,
            ut_pex_id,
            metadata_size,
            client_version,
            reqq,
        })
    }
}

/// BEP 9 Metadata Extension (`ut_metadata`) messages.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MetadataMessage {
    Request { piece: usize },
    Data { piece: usize, total_size: usize, data: Vec<u8> },
    Reject { piece: usize },
}

impl MetadataMessage {
    pub fn encode(&self) -> Vec<u8> {
        let mut dict = BTreeMap::new();
        match self {
            MetadataMessage::Request { piece } => {
                dict.insert(b"msg_type".to_vec(), Value::Int(0));
                dict.insert(b"piece".to_vec(), Value::Int(*piece as i64));
                Value::Dict(dict).encode()
            }
            MetadataMessage::Data {
                piece,
                total_size,
                data,
            } => {
                dict.insert(b"msg_type".to_vec(), Value::Int(1));
                dict.insert(b"piece".to_vec(), Value::Int(*piece as i64));
                dict.insert(b"total_size".to_vec(), Value::Int(*total_size as i64));
                let mut out = Value::Dict(dict).encode();
                out.extend_from_slice(data);
                out
            }
            MetadataMessage::Reject { piece } => {
                dict.insert(b"msg_type".to_vec(), Value::Int(2));
                dict.insert(b"piece".to_vec(), Value::Int(*piece as i64));
                Value::Dict(dict).encode()
            }
        }
    }

    pub fn decode(payload: &[u8]) -> Result<Self, WireError> {
        let (header, consumed) = bencode::decode_prefix(payload)?;
        let msg_type = header
            .dict_get(b"msg_type")
            .and_then(|v| v.as_int())
            .ok_or(WireError::MalformedMessage(20, "ut_metadata missing msg_type"))?;
        let piece = header
            .dict_get(b"piece")
            .and_then(|v| v.as_int())
            .and_then(|n| usize::try_from(n).ok())
            .ok_or(WireError::MalformedMessage(20, "ut_metadata invalid piece"))?;

        match msg_type {
            0 => Ok(MetadataMessage::Request { piece }),
            1 => {
                let total_size = header
                    .dict_get(b"total_size")
                    .and_then(|v| v.as_int())
                    .and_then(|n| usize::try_from(n).ok())
                    .unwrap_or(0);
                Ok(MetadataMessage::Data {
                    piece,
                    total_size,
                    data: payload[consumed..].to_vec(),
                })
            }
            2 => Ok(MetadataMessage::Reject { piece }),
            _ => Err(WireError::MalformedMessage(20, "unknown ut_metadata msg_type")),
        }
    }
}

/// BEP 11 Peer Exchange (`ut_pex`) compact IPv4 & IPv6 added peers decoder.
pub fn decode_pex_added_peers(payload: &[u8]) -> Result<Vec<SocketAddr>, WireError> {
    let val = bencode::decode(payload)?;
    let mut peers = Vec::new();

    if let Some(added_v4) = val.dict_get(b"added").and_then(|v| v.as_bytes()) {
        peers.extend(parse_compact_peers_v4(added_v4));
    }
    if let Some(added_v6) = val.dict_get(b"added6").and_then(|v| v.as_bytes()) {
        peers.extend(parse_compact_peers_v6(added_v6));
    }
    Ok(peers)
}

pub fn parse_compact_peers_v4(bytes: &[u8]) -> Vec<SocketAddr> {
    bytes
        .chunks_exact(6)
        .filter_map(|c| {
            let ip = Ipv4Addr::new(c[0], c[1], c[2], c[3]);
            let port = u16::from_be_bytes([c[4], c[5]]);
            if port == 0 || ip.is_unspecified() {
                None
            } else {
                Some(SocketAddr::V4(SocketAddrV4::new(ip, port)))
            }
        })
        .collect()
}

pub fn parse_compact_peers_v6(bytes: &[u8]) -> Vec<SocketAddr> {
    bytes
        .chunks_exact(18)
        .filter_map(|c| {
            let mut octets = [0u8; 16];
            octets.copy_from_slice(&c[0..16]);
            let ip = Ipv6Addr::from(octets);
            let port = u16::from_be_bytes([c[16], c[17]]);
            if port == 0 || ip.is_unspecified() {
                None
            } else {
                Some(SocketAddr::V6(SocketAddrV6::new(ip, port, 0, 0)))
            }
        })
        .collect()
}

pub fn generate_peer_id() -> [u8; 20] {
    let mut id = [0u8; 20];
    // Standard widely-whitelisted Azureus-style peer ID (-qB4650- + 12 random alphanumeric bytes)
    id[..8].copy_from_slice(b"-qB4650-");
    let alphabet = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    for b in &mut id[8..] {
        let idx = rand::random::<usize>() % alphabet.len();
        *b = alphabet[idx];
    }
    id
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn handshake_roundtrip_and_extension_bits() {
        let info_hash = [0xABu8; 20];
        let peer_id = generate_peer_id();
        let hs = Handshake::new(info_hash, peer_id);
        assert!(hs.supports_extensions());
        assert!(hs.supports_dht());
        assert!(hs.supports_fast());
        let decoded = Handshake::from_bytes(&hs.to_bytes()).unwrap();
        assert_eq!(hs, decoded);
    }

    #[test]
    fn ut_metadata_data_roundtrip() {
        let msg = MetadataMessage::Data {
            piece: 2,
            total_size: 40000,
            data: vec![1, 2, 3, 4, 5],
        };
        let encoded = msg.encode();
        let decoded = MetadataMessage::decode(&encoded).unwrap();
        assert_eq!(msg, decoded);
    }

    #[test]
    fn pex_compact_peers_parsing() {
        let mut dict = BTreeMap::new();
        dict.insert(b"added".to_vec(), Value::Bytes(vec![192, 168, 1, 10, 0x1A, 0xE1]));
        let peers = decode_pex_added_peers(&Value::Dict(dict).encode()).unwrap();
        assert_eq!(peers, vec!["192.168.1.10:6881".parse().unwrap()]);
    }
}
