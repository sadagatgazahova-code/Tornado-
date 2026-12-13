//! BitTorrent Message Stream Encryption / Protocol Encryption (MSE/PE).
//!
//! Pure-Rust 768-bit Diffie-Hellman + RC4-drop1024 implementation compatible with
//! libtorrent, qBittorrent, Transmission, and uTorrent. Generic over any Tokio
//! `AsyncRead + AsyncWrite` transport (works identically over both TCP and uTP).

use crate::protocol::magnet::InfoHash;
use crate::protocol::wire::{Handshake, WireError, HANDSHAKE_LEN, PROTOCOL_STRING};
use num_bigint::BigUint;
use sha1::{Digest, Sha1};
use std::io;
use std::pin::Pin;
use std::sync::OnceLock;
use std::task::{Context, Poll};
use thiserror::Error;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, ReadBuf, ReadHalf, WriteHalf};

const DH_KEY_LEN: usize = 96;
const MAX_PAD_LEN: usize = 512;
const MAX_IA_LEN: usize = 4096;
const CRYPTO_PLAINTEXT: u32 = 0x01;
const CRYPTO_RC4: u32 = 0x02;

pub type DynPeerReader = Box<dyn AsyncRead + Unpin + Send>;
pub type DynPeerWriter = Box<dyn AsyncWrite + Unpin + Send>;

/// Official 768-bit BitTorrent MSE/PE Diffie-Hellman prime P (96 bytes big-endian).
const DH_PRIME_HEX: &str = concat!(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234",
    "C4C6628B80DC1CD129024E088A67CC74",
    "020BBEA63B139B22514A08798E3404DD",
    "EF9519B3CD3A431B302B0A6DF25F1437",
    "4FE1356D6D51C245E485B576625E7EC6",
    "F44C42E9A63A36210000000000090563"
);

static DH_PRIME: OnceLock<BigUint> = OnceLock::new();

fn dh_prime() -> &'static BigUint {
    DH_PRIME.get_or_init(|| {
        let bytes = hex::decode(DH_PRIME_HEX).expect("valid MSE prime hex");
        BigUint::from_bytes_be(&bytes)
    })
}

fn dh_generator() -> BigUint {
    BigUint::from(2u32)
}

fn to_fixed_96_be(val: &BigUint) -> [u8; DH_KEY_LEN] {
    let mut out = [0u8; DH_KEY_LEN];
    let raw = val.to_bytes_be();
    if raw.len() >= DH_KEY_LEN {
        out.copy_from_slice(&raw[raw.len() - DH_KEY_LEN..]);
    } else {
        out[DH_KEY_LEN - raw.len()..].copy_from_slice(&raw);
    }
    out
}

fn generate_dh_keypair() -> (BigUint, [u8; DH_KEY_LEN]) {
    let mut priv_bytes = [0u8; 20];
    for b in &mut priv_bytes {
        *b = rand::random();
    }
    // Ensure non-zero 160-bit exponent
    priv_bytes[0] |= 0x01;
    let priv_key = BigUint::from_bytes_be(&priv_bytes);
    let pub_val = dh_generator().modpow(&priv_key, dh_prime());
    (priv_key, to_fixed_96_be(&pub_val))
}

fn compute_shared_secret(peer_pub: &[u8; DH_KEY_LEN], our_priv: &BigUint) -> [u8; DH_KEY_LEN] {
    let peer_val = BigUint::from_bytes_be(peer_pub);
    let secret = peer_val.modpow(our_priv, dh_prime());
    to_fixed_96_be(&secret)
}

fn sha1_parts(parts: &[&[u8]]) -> [u8; 20] {
    let mut hasher = Sha1::new();
    for p in parts {
        hasher.update(p);
    }
    let digest = hasher.finalize();
    let mut out = [0u8; 20];
    out.copy_from_slice(&digest);
    out
}

/// Standard RC4 stream cipher with drop-1024 keystream initialization (per MSE/PE spec).
#[derive(Clone)]
pub struct Rc4 {
    s: [u8; 256],
    i: u8,
    j: u8,
}

impl Rc4 {
    pub fn new(key: &[u8]) -> Self {
        let mut s = [0u8; 256];
        for (idx, slot) in s.iter_mut().enumerate() {
            *slot = idx as u8;
        }
        let mut j: u8 = 0;
        for i in 0..256 {
            j = j.wrapping_add(s[i]).wrapping_add(key[i % key.len()]);
            s.swap(i, j as usize);
        }
        Self { s, i: 0, j: 0 }
    }

    pub fn new_mse(key: &[u8]) -> Self {
        let mut rc4 = Self::new(key);
        rc4.discard(1024);
        rc4
    }

    pub fn discard(&mut self, count: usize) {
        for _ in 0..count {
            let _ = self.next_byte();
        }
    }

    #[inline]
    fn next_byte(&mut self) -> u8 {
        self.i = self.i.wrapping_add(1);
        self.j = self.j.wrapping_add(self.s[self.i as usize]);
        self.s.swap(self.i as usize, self.j as usize);
        let idx = self.s[self.i as usize].wrapping_add(self.s[self.j as usize]);
        self.s[idx as usize]
    }

    pub fn apply_in_place(&mut self, data: &mut [u8]) {
        for b in data.iter_mut() {
            *b ^= self.next_byte();
        }
    }

    /// Returns the next 8 keystream bytes without advancing this cipher's state.
    /// Since `VC` is `[0u8; 8]`, `ENCRYPT(VC)` equals these exact 8 keystream bytes.
    pub fn peek_keystream_8(&self) -> [u8; 8] {
        let mut cloned = self.clone();
        let mut out = [0u8; 8];
        cloned.apply_in_place(&mut out);
        out
    }
}

#[derive(Debug, Error)]
pub enum MseError {
    #[error("I/O error during MSE handshake: {0}")]
    Io(#[from] io::Error),
    #[error("BitTorrent wire error during MSE handshake: {0}")]
    Wire(#[from] WireError),
    #[error("MSE synchronization pattern not found within padding limit")]
    SyncFailed,
    #[error("MSE verification constant mismatch")]
    InvalidVerificationConstant,
    #[error("MSE padding or initial payload exceeds protocol limit")]
    InvalidLength,
    #[error("unsupported MSE crypto method bitmask: 0x{0:08x}")]
    UnsupportedCrypto(u32),
    #[error("incoming peer requested unknown torrent info_hash")]
    UnknownInfoHash,
    #[error("remote peer handshake info_hash mismatch")]
    InfoHashMismatch,
}

/// Async reader over either plaintext or RC4-encrypted MSE stream (TCP or uTP).
/// Supports already-decrypted prefix bytes (e.g. MSE Initial Payload `IA`) and
/// raw buffered socket bytes without double-decryption.
pub struct PeerReadHalf<R> {
    inner: R,
    plain_prefix: Vec<u8>,
    plain_pos: usize,
    raw_prefix: Vec<u8>,
    raw_pos: usize,
    rc4: Option<Rc4>,
}

impl<R> PeerReadHalf<R> {
    pub fn plain(inner: R) -> Self {
        Self {
            inner,
            plain_prefix: Vec::new(),
            plain_pos: 0,
            raw_prefix: Vec::new(),
            raw_pos: 0,
            rc4: None,
        }
    }

    pub fn new(inner: R, plain_prefix: Vec<u8>, raw_prefix: Vec<u8>, rc4: Option<Rc4>) -> Self {
        Self {
            inner,
            plain_prefix,
            plain_pos: 0,
            raw_prefix,
            raw_pos: 0,
            rc4,
        }
    }
}

impl<R: AsyncRead + Unpin> AsyncRead for PeerReadHalf<R> {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        if buf.remaining() == 0 {
            return Poll::Ready(Ok(()));
        }

        let me = self.as_mut().get_mut();

        if me.plain_pos < me.plain_prefix.len() {
            let avail = me.plain_prefix.len() - me.plain_pos;
            let n = avail.min(buf.remaining());
            buf.put_slice(&me.plain_prefix[me.plain_pos..me.plain_pos + n]);
            me.plain_pos += n;
            if me.plain_pos == me.plain_prefix.len() {
                me.plain_prefix.clear();
                me.plain_pos = 0;
            }
            return Poll::Ready(Ok(()));
        }

        if me.raw_pos < me.raw_prefix.len() {
            let avail = me.raw_prefix.len() - me.raw_pos;
            let n = avail.min(buf.remaining());
            let slice = &mut me.raw_prefix[me.raw_pos..me.raw_pos + n];
            if let Some(rc4) = &mut me.rc4 {
                rc4.apply_in_place(slice);
            }
            buf.put_slice(slice);
            me.raw_pos += n;
            if me.raw_pos == me.raw_prefix.len() {
                me.raw_prefix.clear();
                me.raw_pos = 0;
            }
            return Poll::Ready(Ok(()));
        }

        let before = buf.filled().len();
        match Pin::new(&mut me.inner).poll_read(cx, buf) {
            Poll::Ready(Ok(())) => {
                if let Some(rc4) = &mut me.rc4 {
                    let newly_read = &mut buf.filled_mut()[before..];
                    rc4.apply_in_place(newly_read);
                }
                Poll::Ready(Ok(()))
            }
            other => other,
        }
    }
}

/// Async writer over either plaintext or RC4-encrypted MSE stream (TCP or uTP).
/// Encrypts each chunk exactly once into an internal staging buffer before writing,
/// guaranteeing RC4 keystream integrity across partial writes and `Poll::Pending`.
pub struct PeerWriteHalf<W> {
    inner: W,
    rc4: Option<Rc4>,
    pending: Vec<u8>,
    pending_pos: usize,
}

impl<W> PeerWriteHalf<W> {
    pub fn plain(inner: W) -> Self {
        Self {
            inner,
            rc4: None,
            pending: Vec::new(),
            pending_pos: 0,
        }
    }

    pub fn new(inner: W, rc4: Option<Rc4>) -> Self {
        Self {
            inner,
            rc4,
            pending: Vec::new(),
            pending_pos: 0,
        }
    }
}

impl<W: AsyncWrite + Unpin> PeerWriteHalf<W> {
    fn poll_flush_pending(&mut self, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        while self.pending_pos < self.pending.len() {
            match Pin::new(&mut self.inner).poll_write(cx, &self.pending[self.pending_pos..]) {
                Poll::Ready(Ok(0)) => {
                    return Poll::Ready(Err(io::Error::new(
                        io::ErrorKind::WriteZero,
                        "failed to flush encrypted MSE frame",
                    )));
                }
                Poll::Ready(Ok(n)) => {
                    self.pending_pos += n;
                }
                Poll::Ready(Err(e)) => {
                    self.pending.clear();
                    self.pending_pos = 0;
                    return Poll::Ready(Err(e));
                }
                Poll::Pending => return Poll::Pending,
            }
        }
        Poll::Ready(Ok(()))
    }
}

impl<W: AsyncWrite + Unpin> AsyncWrite for PeerWriteHalf<W> {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        let me = self.as_mut().get_mut();
        if me.rc4.is_none() && me.pending.is_empty() {
            return Pin::new(&mut me.inner).poll_write(cx, buf);
        }

        if me.pending.is_empty() {
            if buf.is_empty() {
                return Poll::Ready(Ok(0));
            }
            let chunk_len = buf.len().min(64 * 1024);
            me.pending.extend_from_slice(&buf[..chunk_len]);
            if let Some(rc4) = &mut me.rc4 {
                rc4.apply_in_place(&mut me.pending);
            }
            me.pending_pos = 0;
        }

        match me.poll_flush_pending(cx) {
            Poll::Ready(Ok(())) => {
                let written = me.pending.len().min(buf.len());
                me.pending.clear();
                me.pending_pos = 0;
                Poll::Ready(Ok(written))
            }
            Poll::Ready(Err(e)) => Poll::Ready(Err(e)),
            Poll::Pending => Poll::Pending,
        }
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let me = self.as_mut().get_mut();
        match me.poll_flush_pending(cx) {
            Poll::Ready(Ok(())) => {
                me.pending.clear();
                me.pending_pos = 0;
                Pin::new(&mut me.inner).poll_flush(cx)
            }
            other => other,
        }
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let me = self.as_mut().get_mut();
        match me.poll_flush_pending(cx) {
            Poll::Ready(Ok(())) => {
                me.pending.clear();
                me.pending_pos = 0;
                Pin::new(&mut me.inner).poll_shutdown(cx)
            }
            other => other,
        }
    }
}

/// Ensures `buf` has at least `needed` bytes by reading from `stream`.
async fn ensure_bytes<S: AsyncRead + Unpin>(
    stream: &mut S,
    buf: &mut Vec<u8>,
    needed: usize,
) -> Result<(), MseError> {
    while buf.len() < needed {
        let mut tmp = [0u8; 512];
        let n = stream.read(&mut tmp).await?;
        if n == 0 {
            return Err(MseError::Io(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "EOF during MSE handshake",
            )));
        }
        buf.extend_from_slice(&tmp[..n]);
    }
    Ok(())
}

/// Scans `stream` until `pattern` appears within `max_scan` bytes, returning the leftover bytes
/// immediately following `pattern`.
async fn scan_for_pattern<S: AsyncRead + Unpin>(
    stream: &mut S,
    pattern: &[u8],
    max_scan: usize,
) -> Result<Vec<u8>, MseError> {
    let mut buf = Vec::with_capacity(max_scan);
    loop {
        if let Some(pos) = buf.windows(pattern.len()).position(|w| w == pattern) {
            return Ok(buf.split_off(pos + pattern.len()));
        }
        if buf.len() >= max_scan {
            return Err(MseError::SyncFailed);
        }
        let mut tmp = [0u8; 256];
        let to_read = (max_scan - buf.len()).min(tmp.len());
        let n = stream.read(&mut tmp[..to_read]).await?;
        if n == 0 {
            return Err(MseError::Io(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "EOF while scanning for MSE sync",
            )));
        }
        buf.extend_from_slice(&tmp[..n]);
    }
}

/// Performs an outgoing MSE/PE initiator handshake (Steps 1–4) plus BitTorrent handshake exchange
/// over any Tokio stream (TCP or uTP).
pub async fn outgoing_mse_handshake<S>(
    mut stream: S,
    info_hash: InfoHash,
    our_hs: &Handshake,
) -> Result<(PeerReadHalf<ReadHalf<S>>, PeerWriteHalf<WriteHalf<S>>, Handshake, bool), MseError>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    // Step 1: A -> B: Ya (96B) || PadA (0..=64B)
    let (xa, ya) = generate_dh_keypair();
    let pad_a_len = (rand::random::<u8>() % 65) as usize;
    let mut step1 = Vec::with_capacity(DH_KEY_LEN + pad_a_len);
    step1.extend_from_slice(&ya);
    for _ in 0..pad_a_len {
        step1.push(rand::random());
    }
    stream.write_all(&step1).await?;

    // Step 2: B -> A: Yb (96B) (PadB follows and is skipped during Step 4 VC sync)
    let mut yb = [0u8; DH_KEY_LEN];
    stream.read_exact(&mut yb).await?;

    let shared_s = compute_shared_secret(&yb, &xa);
    let req1 = sha1_parts(&[b"req1", &shared_s]);
    let req2 = sha1_parts(&[b"req2", &info_hash]);
    let req3 = sha1_parts(&[b"req3", &shared_s]);
    let mut req2_xor_req3 = [0u8; 20];
    for i in 0..20 {
        req2_xor_req3[i] = req2[i] ^ req3[i];
    }

    let key_a = sha1_parts(&[b"keyA", &shared_s, &info_hash]);
    let key_b = sha1_parts(&[b"keyB", &shared_s, &info_hash]);
    let mut enc = Rc4::new_mse(&key_a);
    let mut dec = Rc4::new_mse(&key_b);

    // Step 3: A -> B: req1 || (req2 ^ req3) || ENCRYPT_A(VC || crypto_provide || len(PadC)=0 || len(IA)=68 || IA)
    let mut enc_payload = Vec::with_capacity(8 + 4 + 2 + 2 + HANDSHAKE_LEN);
    enc_payload.extend_from_slice(&[0u8; 8]); // VC
    enc_payload.extend_from_slice(&(CRYPTO_PLAINTEXT | CRYPTO_RC4).to_be_bytes());
    enc_payload.extend_from_slice(&0u16.to_be_bytes()); // len(PadC) = 0
    enc_payload.extend_from_slice(&(HANDSHAKE_LEN as u16).to_be_bytes()); // len(IA) = 68
    enc_payload.extend_from_slice(&our_hs.to_bytes());
    enc.apply_in_place(&mut enc_payload);

    let mut step3 = Vec::with_capacity(20 + 20 + enc_payload.len());
    step3.extend_from_slice(&req1);
    step3.extend_from_slice(&req2_xor_req3);
    step3.extend_from_slice(&enc_payload);
    stream.write_all(&step3).await?;

    // Step 4: B -> A: PadB || ENCRYPT_B(VC || crypto_select || len(PadD) || PadD)
    let expected_enc_vc = dec.peek_keystream_8();
    let mut leftover = scan_for_pattern(&mut stream, &expected_enc_vc, MAX_PAD_LEN + 8).await?;
    // Advance decryptor past the 8-byte VC
    dec.discard(8);

    ensure_bytes(&mut stream, &mut leftover, 6).await?;
    let mut hdr: Vec<u8> = leftover.drain(..6).collect();
    dec.apply_in_place(&mut hdr);
    let crypto_select = u32::from_be_bytes(hdr[0..4].try_into().unwrap());
    let pad_d_len = u16::from_be_bytes(hdr[4..6].try_into().unwrap()) as usize;
    if pad_d_len > MAX_PAD_LEN {
        return Err(MseError::InvalidLength);
    }

    if pad_d_len > 0 {
        ensure_bytes(&mut stream, &mut leftover, pad_d_len).await?;
        let mut pad_d: Vec<u8> = leftover.drain(..pad_d_len).collect();
        dec.apply_in_place(&mut pad_d);
    }

    let encrypted = match crypto_select {
        CRYPTO_RC4 => true,
        CRYPTO_PLAINTEXT => false,
        other => return Err(MseError::UnsupportedCrypto(other)),
    };

    let (rx, tx) = tokio::io::split(stream);
    let (read_rc4, write_rc4) = if encrypted {
        (Some(dec), Some(enc))
    } else {
        (None, None)
    };
    let mut reader = PeerReadHalf::new(rx, Vec::new(), leftover, read_rc4);
    let writer = PeerWriteHalf::new(tx, write_rc4);

    let remote_hs = Handshake::read_from(&mut reader).await?;
    if remote_hs.info_hash != info_hash {
        return Err(MseError::InfoHashMismatch);
    }

    Ok((reader, writer, remote_hs, encrypted))
}

pub struct IncomingPeer {
    pub info_hash: InfoHash,
    pub remote_hs: Handshake,
    pub reader: DynPeerReader,
    pub writer: DynPeerWriter,
    pub encrypted: bool,
}

/// Accepts an incoming BitTorrent connection (TCP or uTP), automatically detecting either:
/// 1) Standard plaintext BitTorrent handshake (`\x13BitTorrent protocol`), OR
/// 2) MSE/PE encrypted handshake (768-bit DH + RC4-drop1024), matched against `known_hashes`.
pub async fn accept_incoming_peer<S>(
    mut stream: S,
    known_hashes: &[InfoHash],
) -> Result<IncomingPeer, MseError>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    if known_hashes.is_empty() {
        return Err(MseError::UnknownInfoHash);
    }

    let mut first20 = [0u8; 20];
    stream.read_exact(&mut first20).await?;

    // Case 1: Plaintext BitTorrent handshake
    if first20[0] == 19 && &first20[1..20] == PROTOCOL_STRING {
        let mut full = [0u8; HANDSHAKE_LEN];
        full[..20].copy_from_slice(&first20);
        stream.read_exact(&mut full[20..]).await?;
        let remote_hs = Handshake::from_bytes(&full)?;
        if !known_hashes.contains(&remote_hs.info_hash) {
            return Err(MseError::UnknownInfoHash);
        }
        let (rx, tx) = tokio::io::split(stream);
        return Ok(IncomingPeer {
            info_hash: remote_hs.info_hash,
            remote_hs,
            reader: Box::new(PeerReadHalf::plain(rx)),
            writer: Box::new(PeerWriteHalf::plain(tx)),
            encrypted: false,
        });
    }

    // Case 2: MSE/PE encrypted handshake — first 96 bytes are Ya
    let mut ya = [0u8; DH_KEY_LEN];
    ya[..20].copy_from_slice(&first20);
    stream.read_exact(&mut ya[20..]).await?;

    // Step 2: B -> A: Yb (96B) || PadB (0..=32B)
    let (xb, yb) = generate_dh_keypair();
    let pad_b_len = (rand::random::<u8>() % 33) as usize;
    let mut step2 = Vec::with_capacity(DH_KEY_LEN + pad_b_len);
    step2.extend_from_slice(&yb);
    for _ in 0..pad_b_len {
        step2.push(rand::random());
    }
    stream.write_all(&step2).await?;

    let shared_s = compute_shared_secret(&ya, &xb);
    let req1 = sha1_parts(&[b"req1", &shared_s]);
    let req3 = sha1_parts(&[b"req3", &shared_s]);

    // Step 3: Find req1 after PadA
    let mut leftover = scan_for_pattern(&mut stream, &req1, MAX_PAD_LEN + 20).await?;
    ensure_bytes(&mut stream, &mut leftover, 20).await?;
    let req2_xor_req3: Vec<u8> = leftover.drain(..20).collect();

    let mut req2 = [0u8; 20];
    for i in 0..20 {
        req2[i] = req2_xor_req3[i] ^ req3[i];
    }

    let info_hash = known_hashes
        .iter()
        .copied()
        .find(|h| sha1_parts(&[b"req2", h]) == req2)
        .ok_or(MseError::UnknownInfoHash)?;

    let key_a = sha1_parts(&[b"keyA", &shared_s, &info_hash]);
    let key_b = sha1_parts(&[b"keyB", &shared_s, &info_hash]);
    let mut dec = Rc4::new_mse(&key_a);
    let mut enc = Rc4::new_mse(&key_b);

    // Decrypt VC (8B) || crypto_provide (4B) || len(PadC) (2B)
    ensure_bytes(&mut stream, &mut leftover, 14).await?;
    let mut hdr: Vec<u8> = leftover.drain(..14).collect();
    dec.apply_in_place(&mut hdr);
    if hdr[0..8] != [0u8; 8] {
        return Err(MseError::InvalidVerificationConstant);
    }
    let crypto_provide = u32::from_be_bytes(hdr[8..12].try_into().unwrap());
    let pad_c_len = u16::from_be_bytes(hdr[12..14].try_into().unwrap()) as usize;
    if pad_c_len > MAX_PAD_LEN {
        return Err(MseError::InvalidLength);
    }

    ensure_bytes(&mut stream, &mut leftover, pad_c_len + 2).await?;
    let mut pad_c_and_ia_len: Vec<u8> = leftover.drain(..pad_c_len + 2).collect();
    dec.apply_in_place(&mut pad_c_and_ia_len);
    let ia_len = u16::from_be_bytes([
        pad_c_and_ia_len[pad_c_len],
        pad_c_and_ia_len[pad_c_len + 1],
    ]) as usize;
    if ia_len > MAX_IA_LEN {
        return Err(MseError::InvalidLength);
    }

    let mut ia = Vec::new();
    if ia_len > 0 {
        ensure_bytes(&mut stream, &mut leftover, ia_len).await?;
        ia = leftover.drain(..ia_len).collect();
        dec.apply_in_place(&mut ia);
    }

    let (crypto_select, encrypted) = if (crypto_provide & CRYPTO_RC4) != 0 {
        (CRYPTO_RC4, true)
    } else if (crypto_provide & CRYPTO_PLAINTEXT) != 0 {
        (CRYPTO_PLAINTEXT, false)
    } else {
        return Err(MseError::UnsupportedCrypto(crypto_provide));
    };

    // Step 4: B -> A: ENCRYPT_B(VC || crypto_select || len(PadD)=0)
    let mut step4 = Vec::with_capacity(14);
    step4.extend_from_slice(&[0u8; 8]);
    step4.extend_from_slice(&crypto_select.to_be_bytes());
    step4.extend_from_slice(&0u16.to_be_bytes());
    enc.apply_in_place(&mut step4);
    stream.write_all(&step4).await?;

    let (rx, tx) = tokio::io::split(stream);
    let (read_rc4, write_rc4) = if encrypted {
        (Some(dec), Some(enc))
    } else {
        (None, None)
    };
    let mut reader = PeerReadHalf::new(rx, ia, leftover, read_rc4);
    let writer = PeerWriteHalf::new(tx, write_rc4);

    let remote_hs = Handshake::read_from(&mut reader).await?;
    if remote_hs.info_hash != info_hash {
        return Err(MseError::InfoHashMismatch);
    }

    Ok(IncomingPeer {
        info_hash,
        remote_hs,
        reader: Box::new(reader),
        writer: Box::new(writer),
        encrypted,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::wire::PeerMessage;
    use tokio::net::{TcpListener, TcpStream};

    #[test]
    fn rc4_standard_vector_and_roundtrip() {
        // RFC 6229 / classic test vector: Key = "Key", Plaintext = "Plaintext" -> BBF316E8D940AF0AD3
        let mut cipher = Rc4::new(b"Key");
        let mut data = b"Plaintext".to_vec();
        cipher.apply_in_place(&mut data);
        assert_eq!(hex::encode_upper(&data), "BBF316E8D940AF0AD3");

        let mut decipher = Rc4::new(b"Key");
        decipher.apply_in_place(&mut data);
        assert_eq!(&data, b"Plaintext");
    }

    #[tokio::test]
    async fn mse_loopback_handshake_and_encrypted_messages() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let info_hash: InfoHash = [0x42u8; 20];
        let client_id = *b"-qB4650-CLIENT123456";
        let server_id = *b"-qB4650-SERVER123456";

        let server_task = tokio::spawn(async move {
            let (sock, _) = listener.accept().await.unwrap();
            let mut inc = accept_incoming_peer(sock, &[info_hash]).await.unwrap();
            assert!(inc.encrypted);
            assert_eq!(inc.remote_hs.peer_id, client_id);

            let server_hs = Handshake::new(info_hash, server_id);
            server_hs.write_to(&mut inc.writer).await.unwrap();

            // Send an encrypted BitTorrent message and read one back
            PeerMessage::Unchoke.write_to(&mut inc.writer).await.unwrap();
            let msg = PeerMessage::read_from(&mut inc.reader).await.unwrap();
            assert_eq!(msg, PeerMessage::Interested);
        });

        let sock = TcpStream::connect(addr).await.unwrap();
        let client_hs = Handshake::new(info_hash, client_id);
        let (mut reader, mut writer, remote_hs, encrypted) =
            outgoing_mse_handshake(sock, info_hash, &client_hs)
                .await
                .unwrap();

        assert!(encrypted);
        assert_eq!(remote_hs.peer_id, server_id);
        let msg = PeerMessage::read_from(&mut reader).await.unwrap();
        assert_eq!(msg, PeerMessage::Unchoke);
        PeerMessage::Interested.write_to(&mut writer).await.unwrap();

        server_task.await.unwrap();
    }
}
