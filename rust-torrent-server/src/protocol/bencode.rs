use std::collections::BTreeMap;
use thiserror::Error;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum BencodeError {
    #[error("unexpected end of input at offset {0}")]
    UnexpectedEof(usize),
    #[error("unexpected byte 0x{0:02x} at offset {1}")]
    UnexpectedByte(u8, usize),
    #[error("invalid integer at offset {0}")]
    InvalidInteger(usize),
    #[error("invalid string length at offset {0}")]
    InvalidStringLength(usize),
    #[error("dictionary key must be a byte string at offset {0}")]
    NonStringDictKey(usize),
    #[error("trailing bytes after root value at offset {0}")]
    TrailingData(usize),
    #[error("maximum nesting depth exceeded")]
    MaxDepthExceeded,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Value {
    Int(i64),
    Bytes(Vec<u8>),
    List(Vec<Value>),
    Dict(BTreeMap<Vec<u8>, Value>),
}

impl Value {
    pub fn as_int(&self) -> Option<i64> {
        match self {
            Value::Int(n) => Some(*n),
            _ => None,
        }
    }

    pub fn as_bytes(&self) -> Option<&[u8]> {
        match self {
            Value::Bytes(b) => Some(b.as_slice()),
            _ => None,
        }
    }

    pub fn as_str(&self) -> Option<&str> {
        self.as_bytes().and_then(|b| std::str::from_utf8(b).ok())
    }

    pub fn as_list(&self) -> Option<&[Value]> {
        match self {
            Value::List(l) => Some(l.as_slice()),
            _ => None,
        }
    }

    pub fn as_dict(&self) -> Option<&BTreeMap<Vec<u8>, Value>> {
        match self {
            Value::Dict(d) => Some(d),
            _ => None,
        }
    }

    pub fn dict_get(&self, key: &[u8]) -> Option<&Value> {
        self.as_dict().and_then(|d| d.get(key))
    }

    pub fn encode(&self) -> Vec<u8> {
        let mut out = Vec::new();
        self.encode_into(&mut out);
        out
    }

    pub fn encode_into(&self, out: &mut Vec<u8>) {
        match self {
            Value::Int(n) => {
                out.push(b'i');
                out.extend_from_slice(n.to_string().as_bytes());
                out.push(b'e');
            }
            Value::Bytes(b) => {
                out.extend_from_slice(b.len().to_string().as_bytes());
                out.push(b':');
                out.extend_from_slice(b);
            }
            Value::List(items) => {
                out.push(b'l');
                for item in items {
                    item.encode_into(out);
                }
                out.push(b'e');
            }
            Value::Dict(map) => {
                out.push(b'd');
                for (k, v) in map {
                    out.extend_from_slice(k.len().to_string().as_bytes());
                    out.push(b':');
                    out.extend_from_slice(k);
                    v.encode_into(out);
                }
                out.push(b'e');
            }
        }
    }
}

pub fn decode(input: &[u8]) -> Result<Value, BencodeError> {
    let (val, consumed) = decode_prefix(input)?;
    if consumed != input.len() {
        return Err(BencodeError::TrailingData(consumed));
    }
    Ok(val)
}

/// Decodes a single bencoded value from the start of `input` and returns `(value, bytes_consumed)`.
/// Essential for BEP 9 `ut_metadata` data packets where raw metadata bytes immediately follow
/// the bencoded header dictionary.
pub fn decode_prefix(input: &[u8]) -> Result<(Value, usize), BencodeError> {
    let mut parser = Parser { input, pos: 0 };
    let val = parser.parse_value(0)?;
    Ok((val, parser.pos))
}

/// Extracts the exact raw byte slice of a top-level dictionary key (such as `"info"`),
/// preserving original byte ordering for accurate SHA-1 `info_hash` calculation.
pub fn extract_raw_dict_value<'a>(
    input: &'a [u8],
    target_key: &[u8],
) -> Result<Option<&'a [u8]>, BencodeError> {
    let mut parser = Parser { input, pos: 0 };
    if parser.peek() != Some(b'd') {
        return Ok(None);
    }
    parser.pos += 1;
    while let Some(b) = parser.peek() {
        if b == b'e' {
            return Ok(None);
        }
        let key = parser.parse_bytes()?;
        let value_start = parser.pos;
        parser.parse_value(1)?;
        let value_end = parser.pos;
        if key == target_key {
            return Ok(Some(&input[value_start..value_end]));
        }
    }
    Err(BencodeError::UnexpectedEof(parser.pos))
}

const MAX_DEPTH: usize = 64;

struct Parser<'a> {
    input: &'a [u8],
    pos: usize,
}

impl<'a> Parser<'a> {
    fn peek(&self) -> Option<u8> {
        self.input.get(self.pos).copied()
    }

    fn parse_value(&mut self, depth: usize) -> Result<Value, BencodeError> {
        if depth > MAX_DEPTH {
            return Err(BencodeError::MaxDepthExceeded);
        }
        let b = self.peek().ok_or(BencodeError::UnexpectedEof(self.pos))?;
        match b {
            b'i' => self.parse_int().map(Value::Int),
            b'l' => self.parse_list(depth + 1).map(Value::List),
            b'd' => self.parse_dict(depth + 1).map(Value::Dict),
            b'0'..=b'9' => self.parse_bytes().map(Value::Bytes),
            other => Err(BencodeError::UnexpectedByte(other, self.pos)),
        }
    }

    fn parse_int(&mut self) -> Result<i64, BencodeError> {
        let start = self.pos;
        self.pos += 1; // skip 'i'
        let end = self.input[self.pos..]
            .iter()
            .position(|&b| b == b'e')
            .map(|rel| self.pos + rel)
            .ok_or(BencodeError::UnexpectedEof(self.pos))?;

        let raw = &self.input[self.pos..end];
        if raw.is_empty() {
            return Err(BencodeError::InvalidInteger(start));
        }
        // Reject leading zeros like i03e or i-0e per BEP 3
        if (raw.len() > 1 && raw[0] == b'0') || raw == b"-0" || (raw.len() > 2 && raw[0] == b'-' && raw[1] == b'0') {
            return Err(BencodeError::InvalidInteger(start));
        }
        let s = std::str::from_utf8(raw).map_err(|_| BencodeError::InvalidInteger(start))?;
        let val = s
            .parse::<i64>()
            .map_err(|_| BencodeError::InvalidInteger(start))?;
        self.pos = end + 1;
        Ok(val)
    }

    fn parse_bytes(&mut self) -> Result<Vec<u8>, BencodeError> {
        let start = self.pos;
        let colon = self.input[self.pos..]
            .iter()
            .position(|&b| b == b':')
            .map(|rel| self.pos + rel)
            .ok_or(BencodeError::UnexpectedEof(self.pos))?;

        let len_raw = &self.input[self.pos..colon];
        if len_raw.is_empty() || (len_raw.len() > 1 && len_raw[0] == b'0') {
            return Err(BencodeError::InvalidStringLength(start));
        }
        let len_str =
            std::str::from_utf8(len_raw).map_err(|_| BencodeError::InvalidStringLength(start))?;
        let len = len_str
            .parse::<usize>()
            .map_err(|_| BencodeError::InvalidStringLength(start))?;

        let data_start = colon + 1;
        let data_end = data_start
            .checked_add(len)
            .ok_or(BencodeError::InvalidStringLength(start))?;
        if data_end > self.input.len() {
            return Err(BencodeError::UnexpectedEof(self.input.len()));
        }
        self.pos = data_end;
        Ok(self.input[data_start..data_end].to_vec())
    }

    fn parse_list(&mut self, depth: usize) -> Result<Vec<Value>, BencodeError> {
        self.pos += 1; // skip 'l'
        let mut items = Vec::new();
        loop {
            match self.peek() {
                Some(b'e') => {
                    self.pos += 1;
                    return Ok(items);
                }
                Some(_) => items.push(self.parse_value(depth)?),
                None => return Err(BencodeError::UnexpectedEof(self.pos)),
            }
        }
    }

    fn parse_dict(&mut self, depth: usize) -> Result<BTreeMap<Vec<u8>, Value>, BencodeError> {
        self.pos += 1; // skip 'd'
        let mut map = BTreeMap::new();
        loop {
            match self.peek() {
                Some(b'e') => {
                    self.pos += 1;
                    return Ok(map);
                }
                Some(b'0'..=b'9') => {
                    let key = self.parse_bytes()?;
                    let value = self.parse_value(depth)?;
                    map.insert(key, value);
                }
                Some(_) => return Err(BencodeError::NonStringDictKey(self.pos)),
                None => return Err(BencodeError::UnexpectedEof(self.pos)),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_complex_bencode() {
        let mut dict = BTreeMap::new();
        dict.insert(b"announce".to_vec(), Value::Bytes(b"http://tracker.local/announce".to_vec()));
        dict.insert(b"length".to_vec(), Value::Int(123456789));
        dict.insert(
            b"list".to_vec(),
            Value::List(vec![Value::Int(-42), Value::Bytes(b"abc".to_vec())]),
        );
        let root = Value::Dict(dict);
        let encoded = root.encode();
        let decoded = decode(&encoded).unwrap();
        assert_eq!(root, decoded);
    }

    #[test]
    fn decode_prefix_leaves_binary_payload() {
        let mut raw = b"d8:msg_typei1e5:piecei0ee".to_vec();
        let payload = vec![0xde, 0xad, 0xbe, 0xef];
        raw.extend_from_slice(&payload);
        let (val, consumed) = decode_prefix(&raw).unwrap();
        assert_eq!(val.dict_get(b"msg_type").and_then(|v| v.as_int()), Some(1));
        assert_eq!(&raw[consumed..], payload.as_slice());
    }

    #[test]
    fn extract_raw_info_slice() {
        let data = b"d8:announce4:test4:infod4:name4:fileee";
        let slice = extract_raw_dict_value(data, b"info").unwrap().unwrap();
        assert_eq!(slice, b"d4:name4:filee");
    }

    #[test]
    fn rejects_invalid_integers() {
        assert!(decode(b"i-0e").is_err());
        assert!(decode(b"i01e").is_err());
        assert!(decode(b"ie").is_err());
    }
}
