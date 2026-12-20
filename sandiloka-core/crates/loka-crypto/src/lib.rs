pub mod seed;
use argon2::{Algorithm, Argon2, Params, Version};
use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    XChaCha20Poly1305, XNonce,
};
use hkdf::Hkdf;
use rand_core::{OsRng, RngCore};
use sha2::Sha256;
use thiserror::Error;
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::{Zeroize, ZeroizeOnDrop};

pub const STREAM_CHUNK_SIZE: usize = 64 * 1024;
pub const FORMAT_VERSION: u8 = 1;

#[derive(Debug, Error)]
pub enum CryptoError {
    #[error("AEAD encryption/decryption failed")]
    AeadFailed,
    #[error("KDF derivation failed")]
    KdfFailed,
    #[error("Invalid ciphertext length")]
    InvalidLength,
}

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct SecretKey32(pub [u8; 32]);

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct BackupSubkeys {
    pub k_dedup: [u8; 32],
    pub k_snapshot: [u8; 32],
    pub k_blob: [u8; 32],
    pub k_manifest: [u8; 32],
}

pub fn generate_random_key32() -> SecretKey32 {
    let mut key = [0u8; 32];
    OsRng.fill_bytes(&mut key);
    SecretKey32(key)
}

/// Derives `KEK_recovery_<space_id>` from the Master Recovery Seed using HKDF-SHA256.
pub fn derive_recovery_kek(master_seed: &[u8], space_id: &str) -> Result<SecretKey32, CryptoError> {
    let hk = Hkdf::<Sha256>::new(Some(b"sandiloka-v1-recovery"), master_seed);
    let info = format!("kek-recovery-{space_id}");
    let mut out = [0u8; 32];
    hk.expand(info.as_bytes(), &mut out)
        .map_err(|_| CryptoError::KdfFailed)?;
    Ok(SecretKey32(out))
}

/// Derives domain-separated backup subkeys from `backup_subkey_<space_id>`.
pub fn derive_backup_subkeys(backup_subkey: &[u8; 32]) -> Result<BackupSubkeys, CryptoError> {
    let hk = Hkdf::<Sha256>::new(Some(b"sandiloka-v1-backup"), backup_subkey);
    let mut k_dedup = [0u8; 32];
    let mut k_snapshot = [0u8; 32];
    let mut k_blob = [0u8; 32];
    let mut k_manifest = [0u8; 32];

    hk.expand(b"blob-dedup", &mut k_dedup)
        .map_err(|_| CryptoError::KdfFailed)?;
    hk.expand(b"db-snapshot-aead", &mut k_snapshot)
        .map_err(|_| CryptoError::KdfFailed)?;
    hk.expand(b"blob-aead", &mut k_blob)
        .map_err(|_| CryptoError::KdfFailed)?;
    hk.expand(b"manifest-aead", &mut k_manifest)
        .map_err(|_| CryptoError::KdfFailed)?;

    Ok(BackupSubkeys {
        k_dedup,
        k_snapshot,
        k_blob,
        k_manifest,
    })
}

/// Derives deterministic X25519 Blind Drop keypair from `KEK_recovery_privasi`.
pub fn derive_blind_drop_keypair(
    kek_recovery_privasi: &[u8; 32],
) -> Result<(StaticSecret, PublicKey), CryptoError> {
    let hk = Hkdf::<Sha256>::new(Some(b"sandiloka-v1-blind-drop"), kek_recovery_privasi);
    let mut secret_bytes = [0u8; 32];
    hk.expand(b"blind-drop-x25519", &mut secret_bytes)
        .map_err(|_| CryptoError::KdfFailed)?;
    let secret = StaticSecret::from(secret_bytes);
    let public = PublicKey::from(&secret);
    secret_bytes.zeroize();
    Ok((secret, public))
}

/// Derives KEK_pin = HKDF(Argon2id(pin, salt), hardware_pepper).
pub fn derive_pin_kek(
    pin: &[u8],
    salt: &[u8; 16],
    hardware_pepper: &[u8; 32],
    mem_cost_kib: u32,
) -> Result<SecretKey32, CryptoError> {
    let params = Params::new(mem_cost_kib, 2, 1, Some(32)).map_err(|_| CryptoError::KdfFailed)?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut argon_out = [0u8; 32];
    argon2
        .hash_password_into(pin, salt, &mut argon_out)
        .map_err(|_| CryptoError::KdfFailed)?;

    let hk = Hkdf::<Sha256>::new(Some(hardware_pepper), &argon_out);
    argon_out.zeroize();

    let mut kek = [0u8; 32];
    hk.expand(b"sandiloka-v1-pin-slot", &mut kek)
        .map_err(|_| CryptoError::KdfFailed)?;
    Ok(SecretKey32(kek))
}

/// Wraps a 32-byte DEK using XChaCha20-Poly1305 with a 192-bit random nonce and AAD.
/// Output format: [24-byte nonce || ciphertext+tag].
pub fn wrap_dek_xchacha20(
    kek: &[u8; 32],
    dek: &[u8; 32],
    aad: &[u8],
) -> Result<Vec<u8>, CryptoError> {
    let cipher = XChaCha20Poly1305::new(kek.into());
    let mut nonce_bytes = [0u8; 24];
    OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = XNonce::from_slice(&nonce_bytes);

    let ct = cipher
        .encrypt(nonce, Payload { msg: dek, aad })
        .map_err(|_| CryptoError::AeadFailed)?;

    let mut out = Vec::with_capacity(24 + ct.len());
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ct);
    Ok(out)
}

pub fn unwrap_dek_xchacha20(
    kek: &[u8; 32],
    wrapped: &[u8],
    aad: &[u8],
) -> Result<SecretKey32, CryptoError> {
    if wrapped.len() < 24 + 16 {
        return Err(CryptoError::InvalidLength);
    }
    let (nonce_bytes, ct) = wrapped.split_at(24);
    let cipher = XChaCha20Poly1305::new(kek.into());
    let nonce = XNonce::from_slice(nonce_bytes);

    let mut pt = cipher
        .decrypt(nonce, Payload { msg: ct, aad })
        .map_err(|_| CryptoError::AeadFailed)?;
    if pt.len() != 32 {
        pt.zeroize();
        return Err(CryptoError::InvalidLength);
    }
    let mut key = [0u8; 32];
    key.copy_from_slice(&pt);
    pt.zeroize();
    Ok(SecretKey32(key))
}

/// Blind Drop Sealed Box: ephemeral X25519 + HKDF-SHA256 + XChaCha20-Poly1305.
/// Output format: [32-byte ephemeral_pk || 24-byte nonce || ciphertext+tag].
pub fn blind_drop_seal(
    recipient_pk: &PublicKey,
    plaintext: &[u8],
    aad: &[u8],
) -> Result<Vec<u8>, CryptoError> {
    let mut eph_bytes = [0u8; 32];
    OsRng.fill_bytes(&mut eph_bytes);
    let eph_sk = StaticSecret::from(eph_bytes);
    eph_bytes.zeroize();
    let eph_pk = PublicKey::from(&eph_sk);

    let shared = eph_sk.diffie_hellman(recipient_pk);
    let hk = Hkdf::<Sha256>::new(Some(eph_pk.as_bytes()), shared.as_bytes());
    let mut sym_key = [0u8; 32];
    hk.expand(b"sandiloka-v1-sealed-box", &mut sym_key)
        .map_err(|_| CryptoError::KdfFailed)?;

    let cipher = XChaCha20Poly1305::new((&sym_key).into());
    sym_key.zeroize();

    let mut nonce_bytes = [0u8; 24];
    OsRng.fill_bytes(&mut nonce_bytes);
    let ct = cipher
        .encrypt(XNonce::from_slice(&nonce_bytes), Payload { msg: plaintext, aad })
        .map_err(|_| CryptoError::AeadFailed)?;

    let mut out = Vec::with_capacity(32 + 24 + ct.len());
    out.extend_from_slice(eph_pk.as_bytes());
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ct);
    Ok(out)
}

pub fn blind_drop_open(
    recipient_sk: &StaticSecret,
    sealed: &[u8],
    aad: &[u8],
) -> Result<Vec<u8>, CryptoError> {
    if sealed.len() < 32 + 24 + 16 {
        return Err(CryptoError::InvalidLength);
    }
    let (eph_pk_bytes, rest) = sealed.split_at(32);
    let (nonce_bytes, ct) = rest.split_at(24);
    let mut pk_arr = [0u8; 32];
    pk_arr.copy_from_slice(eph_pk_bytes);
    let eph_pk = PublicKey::from(pk_arr);

    let shared = recipient_sk.diffie_hellman(&eph_pk);
    let hk = Hkdf::<Sha256>::new(Some(eph_pk.as_bytes()), shared.as_bytes());
    let mut sym_key = [0u8; 32];
    hk.expand(b"sandiloka-v1-sealed-box", &mut sym_key)
        .map_err(|_| CryptoError::KdfFailed)?;

    let cipher = XChaCha20Poly1305::new((&sym_key).into());
    sym_key.zeroize();

    cipher
        .decrypt(XNonce::from_slice(nonce_bytes), Payload { msg: ct, aad })
        .map_err(|_| CryptoError::AeadFailed)
}

/// Keyed BLAKE3 for deterministic deduplication without confirmation attacks.
pub fn keyed_blake3_id(k_dedup: &[u8; 32], data: &[u8]) -> [u8; 32] {
    *blake3::keyed_hash(k_dedup, data).as_bytes()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_hkdf_domain_separation_vectors() {
        let master_seed = [0x42u8; 32];
        let umum = derive_recovery_kek(&master_seed, "umum").unwrap();
        let privasi = derive_recovery_kek(&master_seed, "privasi").unwrap();
        assert_ne!(umum.0, privasi.0, "Space KEKs must be domain-separated");

        let subkeys = derive_backup_subkeys(&umum.0).unwrap();
        assert_ne!(subkeys.k_dedup, subkeys.k_snapshot);
        assert_ne!(subkeys.k_snapshot, subkeys.k_blob);
        assert_ne!(subkeys.k_blob, subkeys.k_manifest);
    }

    #[test]
    fn test_key_slot_wrap_unwrap_and_aad_protection() {
        let kek = SecretKey32([0x11u8; 32]);
        let dek = SecretKey32([0x22u8; 32]);
        let aad = b"v1|privasi|slot1";

        let wrapped = wrap_dek_xchacha20(&kek.0, &dek.0, aad).unwrap();
        let unwrapped = unwrap_dek_xchacha20(&kek.0, &wrapped, aad).unwrap();
        assert_eq!(unwrapped.0, dek.0);

        // Wrong AAD must fail (anti-blob-swap)
        assert!(unwrap_dek_xchacha20(&kek.0, &wrapped, b"v1|umum|slot1").is_err());
    }

    #[test]
    fn test_argon2id_pin_slot_low_ram_profile() {
        let salt = [0x01u8; 16];
        let pepper = [0x99u8; 32];
        let k1 = derive_pin_kek(b"123456", &salt, &pepper, 16 * 1024).unwrap();
        let k2 = derive_pin_kek(b"123456", &salt, &pepper, 16 * 1024).unwrap();
        let k3 = derive_pin_kek(b"654321", &salt, &pepper, 16 * 1024).unwrap();
        assert_eq!(k1.0, k2.0);
        assert_ne!(k1.0, k3.0);
    }

    #[test]
    fn test_blind_drop_sealed_box() {
        let kek_privasi = [0x77u8; 32];
        let (sk, pk) = derive_blind_drop_keypair(&kek_privasi).unwrap();
        let msg = b"Catatan rahasia dari Ruang Umum saat Privasi terkunci";
        let aad = b"v1|privasi_inbox|msg1";

        let sealed = blind_drop_seal(&pk, msg, aad).unwrap();
        let opened = blind_drop_open(&sk, &sealed, aad).unwrap();
        assert_eq!(opened, msg);
        assert!(blind_drop_open(&sk, &sealed, b"tampered-aad").is_err());
    }
}
