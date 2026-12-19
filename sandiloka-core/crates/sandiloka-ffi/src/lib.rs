use loka_crypto::{
    blind_drop_open, blind_drop_seal, derive_backup_subkeys, derive_blind_drop_keypair,
    derive_recovery_kek, generate_random_key32, unwrap_dek_xchacha20, wrap_dek_xchacha20,
};
use loka_db::VaultDb;
use loka_parser::parse_markdown_has_math;

uniffi::setup_scaffolding!();

#[uniffi::export]
pub fn core_version() -> String {
    format!("sandiloka-core v{} (Fase 0 Walking Skeleton)", env!("CARGO_PKG_VERSION"))
}

#[uniffi::export]
pub fn run_crypto_self_test() -> String {
    let seed = [0x42u8; 32];
    let kek_umum = match derive_recovery_kek(&seed, "umum") {
        Ok(k) => k,
        Err(e) => return format!("FAIL derive_recovery_kek(umum): {e}"),
    };
    let kek_privasi = match derive_recovery_kek(&seed, "privasi") {
        Ok(k) => k,
        Err(e) => return format!("FAIL derive_recovery_kek(privasi): {e}"),
    };
    if kek_umum.0 == kek_privasi.0 {
        return "FAIL domain separation".to_string();
    }

    let subkeys = match derive_backup_subkeys(&kek_umum.0) {
        Ok(s) => s,
        Err(e) => return format!("FAIL derive_backup_subkeys: {e}"),
    };
    if subkeys.k_dedup == subkeys.k_snapshot {
        return "FAIL backup subkey domain separation".to_string();
    }

    let dek = generate_random_key32();
    let wrapped = match wrap_dek_xchacha20(&kek_privasi.0, &dek.0, b"v1|privasi|slot3") {
        Ok(w) => w,
        Err(e) => return format!("FAIL wrap_dek: {e}"),
    };
    let unwrapped = match unwrap_dek_xchacha20(&kek_privasi.0, &wrapped, b"v1|privasi|slot3") {
        Ok(u) => u,
        Err(e) => return format!("FAIL unwrap_dek: {e}"),
    };
    if unwrapped.0 != dek.0 {
        return "FAIL DEK mismatch".to_string();
    }

    let (sk, pk) = match derive_blind_drop_keypair(&kek_privasi.0) {
        Ok(kp) => kp,
        Err(e) => return format!("FAIL blind_drop_keypair: {e}"),
    };
    let sealed = match blind_drop_seal(&pk, b"uji-blind-drop", b"v1|inbox") {
        Ok(s) => s,
        Err(e) => return format!("FAIL blind_drop_seal: {e}"),
    };
    let opened = match blind_drop_open(&sk, &sealed, b"v1|inbox") {
        Ok(o) => o,
        Err(e) => return format!("FAIL blind_drop_open: {e}"),
    };
    if opened != b"uji-blind-drop" {
        return "FAIL blind_drop payload mismatch".to_string();
    }

    let math_ok = parse_markdown_has_math("Uji LaTeX: $a^2 + b^2 = c^2$");
    if !math_ok {
        return "FAIL pulldown-cmark ENABLE_MATH".to_string();
    }

    "PASS: HKDF, XChaCha20-Poly1305, X25519 Blind Drop, & ENABLE_MATH OK".to_string()
}

#[uniffi::export]
pub fn test_sqlcipher_vault(db_path: String) -> String {
    let dek = [0xA5u8; 32];
    let wrong_dek = [0x5Au8; 32];

    let _ = std::fs::remove_file(&db_path);

    let (temp_store, user_ver, count) = match VaultDb::open(&db_path, &dek) {
        Ok(db) => {
            if let Err(e) = db.insert_note(
                "01900000-0000-7000-8000-000000000001",
                "Fase 0 Spike",
                "# SandiLoka SQLCipher OK",
                "hash0",
                1700000000,
            ) {
                return format!("FAIL insert_note: {e}");
            }
            let ts = db.temp_store_mode().unwrap_or(-1);
            let uv = db.user_version().unwrap_or(-1);
            let c = db.note_count().unwrap_or(-1);
            let _ = db.wal_checkpoint_truncate();
            (ts, uv, c)
        }
        Err(e) => return format!("FAIL VaultDb::open: {e}"),
    };

    if VaultDb::open(&db_path, &wrong_dek).is_ok() {
        return "FAIL: wrong DEK opened SQLCipher database!".to_string();
    }

    let _ = std::fs::remove_file(&db_path);
    let _ = std::fs::remove_file(format!("{db_path}-wal"));
    let _ = std::fs::remove_file(format!("{db_path}-shm"));

    format!("PASS: SQLCipher OK (temp_store={temp_store}, user_version={user_ver}, notes={count}, wrong_key=rejected)")
}
