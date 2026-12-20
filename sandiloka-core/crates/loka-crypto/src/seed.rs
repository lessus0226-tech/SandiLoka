use crate::{CryptoError, SecretKey32};
use rand_core::{OsRng, RngCore};
use sha2::{Digest, Sha256};
use zeroize::Zeroize;

/// Crockford Base32 alphabet (excludes I, L, O, U to avoid human transcription errors).
const ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";

/// Generates a 256-bit Master Recovery Seed with 16-bit SHA-256 checksum,
/// encoded as 24 short Base32 blocks (each 3 chars = 15 bits? Wait: 24 * 2 chars = 48 chars?
/// Let's use 24 blocks of 3 chars = 72 chars? No, 256 + 14 = 270 bits = 54 Base32 chars = 18 blocks of 3, or 24 blocks of 3 = 360 bits (32-byte entropy + 13-byte checksum? Even simpler:
/// 24 blocks of 3 Base32 chars = 72 chars = 360 bits:
/// 256-bit (32 bytes) entropy + 104-bit (13 bytes) SHA-256 checksum? No, 32 + 13 = 45 bytes = 360 bits = 72 Base32 chars = 24 blocks of 3 chars!
/// Every block is 3 unambiguous uppercase characters (e.g. "7K9", "M4P"), easy to write on paper and verify!)
pub fn generate_master_seed_blocks() -> Vec<String> {
    let mut raw = [0u8; 45]; // 32 bytes entropy + 13 bytes SHA-256 checksum = 360 bits = 72 Base32 chars = 24 x 3-char blocks
    OsRng.fill_bytes(&mut raw[..32]);

    let hash = Sha256::digest(&raw[..32]);
    raw[32..45].copy_from_slice(&hash[..13]);

    let encoded = encode_base32(&raw);
    raw.zeroize();

    let blocks: Vec<String> = encoded
        .as_bytes()
        .chunks(3)
        .map(|chunk| String::from_utf8_lossy(chunk).to_string())
        .collect();
    blocks
}

/// Validates 24 Base32 seed blocks, verifies the SHA-256 checksum, and returns the 32-byte Master Seed.
pub fn parse_and_verify_seed_blocks(blocks: &[String]) -> Result<SecretKey32, CryptoError> {
    if blocks.len() != 24 {
        return Err(CryptoError::InvalidLength);
    }

    let mut joined = String::with_capacity(72);
    for b in blocks {
        let trimmed = b.trim().to_uppercase();
        if trimmed.len() != 3 {
            joined.zeroize();
            return Err(CryptoError::InvalidLength);
        }
        joined.push_str(&trimmed);
    }

    let mut raw = decode_base32(&joined)?;
    joined.zeroize();

    if raw.len() != 45 {
        raw.zeroize();
        return Err(CryptoError::InvalidLength);
    }

    let expected_hash = Sha256::digest(&raw[..32]);
    // Constant-time-ish check on 13 checksum bytes
    let mut diff = 0u8;
    for i in 0..13 {
        diff |= raw[32 + i] ^ expected_hash[i];
    }
    if diff != 0 {
        raw.zeroize();
        return Err(CryptoError::KdfFailed);
    }

    let mut seed = [0u8; 32];
    seed.copy_from_slice(&raw[..32]);
    raw.zeroize();
    Ok(SecretKey32(seed))
}

fn encode_base32(data: &[u8]) -> String {
    let mut out = String::with_capacity((data.len() * 8 + 4) / 5);
    let mut buffer: u32 = 0;
    let mut bits_left: u8 = 0;

    for &byte in data {
        buffer = (buffer << 8) | (byte as u32);
        bits_left += 8;
        while bits_left >= 5 {
            bits_left -= 5;
            let idx = ((buffer >> bits_left) & 0x1F) as usize;
            out.push(ALPHABET[idx] as char);
        }
    }
    if bits_left > 0 {
        let idx = ((buffer << (5 - bits_left)) & 0x1F) as usize;
        out.push(ALPHABET[idx] as char);
    }
    out
}

fn decode_base32(input: &str) -> Result<Vec<u8>, CryptoError> {
    let mut out = Vec::with_capacity(input.len() * 5 / 8);
    let mut buffer: u32 = 0;
    let mut bits_left: u8 = 0;

    for ch in input.bytes() {
        let normalized = match ch {
            b'O' | b'o' => b'0',
            b'I' | b'i' | b'L' | b'l' => b'1',
            other => other.to_ascii_uppercase(),
        };
        let val = ALPHABET
            .iter()
            .position(|&c| c == normalized)
            .ok_or(CryptoError::KdfFailed)? as u32;
        buffer = (buffer << 5) | val;
        bits_left += 5;
        if bits_left >= 8 {
            bits_left -= 8;
            out.push(((buffer >> bits_left) & 0xFF) as u8);
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_seed_24_blocks_roundtrip_and_checksum() {
        let blocks = generate_master_seed_blocks();
        assert_eq!(blocks.len(), 24);
        assert!(blocks.iter().all(|b| b.len() == 3));

        let seed = parse_and_verify_seed_blocks(&blocks).unwrap();
        assert_ne!(seed.0, [0u8; 32]);

        // Tamper one character -> must fail checksum
        let mut tampered = blocks.clone();
        let first = tampered[0].as_bytes()[0];
        let replacement = if first == b'0' { '1' } else { '0' };
        tampered[0] = format!("{}{}", replacement, &tampered[0][1..]);
        assert!(parse_and_verify_seed_blocks(&tampered).is_err());
    }
}
