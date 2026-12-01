//! Minimal decoder for `rc.x509.signature.v1.DetachedSignature`:
//!
//! ```proto
//! message DetachedSignature { bytes cert_id = 1; bytes signature = 2; }
//! ```
//!
//! A full protobuf runtime (`prost`) costs binary size for two bytes fields,
//! so this file decodes the wire format by hand. It follows proto3 rules:
//! unknown fields are skipped, and the last value of a repeated scalar field
//! wins.

/// The two fields of a `DetachedSignature` envelope.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct DetachedSignature<'a> {
    pub cert_id: &'a [u8],
    pub signature: &'a [u8],
}

/// The envelope bytes are not a valid protobuf message.
#[derive(Debug, PartialEq, Eq)]
pub struct MalformedEnvelope(pub &'static str);

fn read_varint(buf: &mut &[u8]) -> Result<u64, MalformedEnvelope> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let (&byte, rest) = buf.split_first().ok_or(MalformedEnvelope("truncated varint"))?;
        *buf = rest;
        value |= u64::from(byte & 0x7f) << shift;
        if byte & 0x80 == 0 {
            return Ok(value);
        }
    }
    Err(MalformedEnvelope("varint too long"))
}

fn take<'a>(buf: &mut &'a [u8], len: u64) -> Result<&'a [u8], MalformedEnvelope> {
    let len = usize::try_from(len).map_err(|_| MalformedEnvelope("length overflow"))?;
    if len > buf.len() {
        return Err(MalformedEnvelope("truncated field"));
    }
    let (head, rest) = buf.split_at(len);
    *buf = rest;
    Ok(head)
}

/// Decode a `DetachedSignature` envelope.
pub fn decode(mut buf: &[u8]) -> Result<DetachedSignature<'_>, MalformedEnvelope> {
    let mut out = DetachedSignature::default();
    while !buf.is_empty() {
        let key = read_varint(&mut buf)?;
        let field = key >> 3;
        match (field, key & 7) {
            (0, _) => return Err(MalformedEnvelope("field number 0")),
            (1, 2) => {
                let len = read_varint(&mut buf)?;
                out.cert_id = take(&mut buf, len)?;
            }
            (2, 2) => {
                let len = read_varint(&mut buf)?;
                out.signature = take(&mut buf, len)?;
            }
            (1 | 2, _) => return Err(MalformedEnvelope("wrong wire type")),
            // Unknown fields: skip them.
            (_, 0) => {
                read_varint(&mut buf)?;
            }
            (_, 1) => {
                take(&mut buf, 8)?;
            }
            (_, 2) => {
                let len = read_varint(&mut buf)?;
                take(&mut buf, len)?;
            }
            (_, 5) => {
                take(&mut buf, 4)?;
            }
            _ => return Err(MalformedEnvelope("unsupported wire type")),
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_both_fields() {
        let buf = [0x0a, 2, 0xaa, 0xbb, 0x12, 3, 1, 2, 3];
        let got = decode(&buf).unwrap();
        assert_eq!(got.cert_id, &[0xaa, 0xbb]);
        assert_eq!(got.signature, &[1, 2, 3]);
    }

    #[test]
    fn skips_unknown_fields() {
        let buf = [0x18, 0x96, 0x01, 0x0a, 1, 7, 0x22, 1, 9];
        assert_eq!(decode(&buf).unwrap().cert_id, &[7]);
    }

    #[test]
    fn rejects_truncated() {
        assert!(decode(&[0x0a, 5, 1]).is_err());
        assert!(decode(&[0x0a]).is_err());
        assert!(decode(&[0x08, 1]).is_err());
    }
}
