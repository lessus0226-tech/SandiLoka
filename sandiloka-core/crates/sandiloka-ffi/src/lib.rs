use loka_crypto::{
    derive_pin_kek, derive_recovery_kek, generate_random_key32,
    seed::{generate_master_seed_blocks, parse_and_verify_seed_blocks},
    unwrap_dek_xchacha20, wrap_dek_xchacha20,
};
use loka_db::{CategoryRecord, DbError, NoteDetail, NoteSummary, VaultDb};
use loka_parser::{parse_native_blocks, NativeBlockKind};
use std::sync::Mutex;
use zeroize::Zeroize;

uniffi::setup_scaffolding!();

static UMUM_VAULT: Mutex<Option<VaultDb>> = Mutex::new(None);
static PRIVASI_VAULT: Mutex<Option<VaultDb>> = Mutex::new(None);

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SpaceKind {
    Umum,
    Privasi,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum VaultError {
    #[error("Vault belum dibuka")]
    VaultNotOpen,
    #[error("Panjang kunci tidak valid (harus 32 byte)")]
    InvalidKeyLength,
    #[error("Panjang salt tidak valid (harus 16 byte)")]
    InvalidSaltLength,
    #[error("Seed pemulihan tidak valid atau salah ketik")]
    InvalidRecoverySeed,
    #[error("PIN atau kunci slot tidak cocok")]
    AuthenticationFailed,
    #[error("Kesalahan database: {msg}")]
    Database { msg: String },
    #[error("Catatan tidak ditemukan")]
    NotFound,
    #[error("Konflik suntingan terdeteksi, muat ulang catatan")]
    ConcurrentConflict,
    #[error("Kesalahan internal lock")]
    LockPoisoned,
}

impl From<DbError> for VaultError {
    fn from(err: DbError) -> Self {
        match err {
            DbError::NoteNotFound(_) => VaultError::NotFound,
            DbError::HashMismatch => VaultError::ConcurrentConflict,
            other => VaultError::Database {
                msg: other.to_string(),
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct CategoryInfo {
    pub cat_id: String,
    pub name: String,
    pub color: Option<String>,
}

impl From<CategoryRecord> for CategoryInfo {
    fn from(c: CategoryRecord) -> Self {
        Self {
            cat_id: c.cat_id,
            name: c.name,
            color: c.color,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct NoteSummaryDto {
    pub id: String,
    pub title: String,
    pub preview: String,
    pub updated_at: i64,
    pub categories: Vec<CategoryInfo>,
}

impl From<NoteSummary> for NoteSummaryDto {
    fn from(n: NoteSummary) -> Self {
        Self {
            id: n.id,
            title: n.title,
            preview: n.preview,
            updated_at: n.updated_at,
            categories: n.categories.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct NoteDetailDto {
    pub id: String,
    pub title: String,
    pub body_md: String,
    pub scroll_pos: i64,
    pub content_hash: String,
    pub updated_at: i64,
    pub copied_to_umum_at: Option<i64>,
    pub categories: Vec<CategoryInfo>,
}

impl From<NoteDetail> for NoteDetailDto {
    fn from(n: NoteDetail) -> Self {
        Self {
            id: n.id,
            title: n.title,
            body_md: n.body_md,
            scroll_pos: n.scroll_pos,
            content_hash: n.content_hash,
            updated_at: n.updated_at,
            copied_to_umum_at: n.copied_to_umum_at,
            categories: n.categories.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum BlockKind {
    Heading,
    Paragraph,
    CodeBlock,
    Quote,
    BulletItem,
    TaskItem,
    Divider,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct NativeBlockDto {
    pub kind: BlockKind,
    pub level: u8,
    pub text: String,
    pub extra: String,
    pub checked: bool,
    pub task_index: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct VaultStatsDto {
    pub note_count: i64,
    pub schema_version: i32,
    pub temp_store_mode: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RecoveryKeksDto {
    pub kek_umum: Vec<u8>,
    pub kek_privasi: Vec<u8>,
}

fn vault_mutex(space: SpaceKind) -> &'static Mutex<Option<VaultDb>> {
    match space {
        SpaceKind::Umum => &UMUM_VAULT,
        SpaceKind::Privasi => &PRIVASI_VAULT,
    }
}

#[uniffi::export]
pub fn core_version() -> String {
    format!("sandiloka-core v{}", env!("CARGO_PKG_VERSION"))
}

#[uniffi::export]
pub fn generate_random_dek() -> Vec<u8> {
    generate_random_key32().0.to_vec()
}

#[uniffi::export]
pub fn generate_recovery_seed_blocks() -> Vec<String> {
    generate_master_seed_blocks()
}

#[uniffi::export]
pub fn derive_recovery_keks_from_blocks(blocks: Vec<String>) -> Result<RecoveryKeksDto, VaultError> {
    let seed = parse_and_verify_seed_blocks(&blocks).map_err(|_| VaultError::InvalidRecoverySeed)?;
    let kek_umum = derive_recovery_kek(&seed.0, "umum").map_err(|_| VaultError::InvalidRecoverySeed)?;
    let kek_privasi =
        derive_recovery_kek(&seed.0, "privasi").map_err(|_| VaultError::InvalidRecoverySeed)?;
    Ok(RecoveryKeksDto {
        kek_umum: kek_umum.0.to_vec(),
        kek_privasi: kek_privasi.0.to_vec(),
    })
}

#[uniffi::export]
pub fn derive_pin_kek_ffi(
    mut pin_bytes: Vec<u8>,
    salt: Vec<u8>,
    mut hardware_pepper: Vec<u8>,
    mem_cost_kib: u32,
) -> Result<Vec<u8>, VaultError> {
    if salt.len() != 16 {
        pin_bytes.zeroize();
        hardware_pepper.zeroize();
        return Err(VaultError::InvalidSaltLength);
    }
    if hardware_pepper.len() != 32 {
        pin_bytes.zeroize();
        hardware_pepper.zeroize();
        return Err(VaultError::InvalidKeyLength);
    }
    let mut salt_arr = [0u8; 16];
    salt_arr.copy_from_slice(&salt);
    let mut pepper_arr = [0u8; 32];
    pepper_arr.copy_from_slice(&hardware_pepper);
    hardware_pepper.zeroize();

    let kek_res = derive_pin_kek(&pin_bytes, &salt_arr, &pepper_arr, mem_cost_kib);
    pin_bytes.zeroize();
    pepper_arr.zeroize();

    let kek = kek_res.map_err(|_| VaultError::AuthenticationFailed)?;
    Ok(kek.0.to_vec())
}

#[uniffi::export]
pub fn wrap_dek_with_kek(
    mut kek: Vec<u8>,
    mut dek: Vec<u8>,
    aad: String,
) -> Result<Vec<u8>, VaultError> {
    if kek.len() != 32 || dek.len() != 32 {
        kek.zeroize();
        dek.zeroize();
        return Err(VaultError::InvalidKeyLength);
    }
    let mut k = [0u8; 32];
    let mut d = [0u8; 32];
    k.copy_from_slice(&kek);
    d.copy_from_slice(&dek);
    kek.zeroize();
    dek.zeroize();

    let res = wrap_dek_xchacha20(&k, &d, aad.as_bytes());
    k.zeroize();
    d.zeroize();
    res.map_err(|_| VaultError::AuthenticationFailed)
}

#[uniffi::export]
pub fn unwrap_dek_with_kek(
    mut kek: Vec<u8>,
    wrapped: Vec<u8>,
    aad: String,
) -> Result<Vec<u8>, VaultError> {
    if kek.len() != 32 {
        kek.zeroize();
        return Err(VaultError::InvalidKeyLength);
    }
    let mut k = [0u8; 32];
    k.copy_from_slice(&kek);
    kek.zeroize();

    let res = unwrap_dek_xchacha20(&k, &wrapped, aad.as_bytes());
    k.zeroize();
    let dek = res.map_err(|_| VaultError::AuthenticationFailed)?;
    Ok(dek.0.to_vec())
}

#[uniffi::export]
pub fn open_vault(space: SpaceKind, db_path: String, mut dek: Vec<u8>) -> Result<(), VaultError> {
    if dek.len() != 32 {
        dek.zeroize();
        return Err(VaultError::InvalidKeyLength);
    }
    let mut key = [0u8; 32];
    key.copy_from_slice(&dek);
    dek.zeroize();

    let db_res = VaultDb::open(&db_path, &key);
    key.zeroize();
    let db = db_res?;

    let mut guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    *guard = Some(db);
    Ok(())
}

#[uniffi::export]
pub fn close_vault(space: SpaceKind) {
    if let Ok(mut guard) = vault_mutex(space).lock() {
        if let Some(db) = guard.take() {
            let _ = db.wal_checkpoint_truncate();
        }
    }
}

#[uniffi::export]
pub fn is_vault_open(space: SpaceKind) -> bool {
    vault_mutex(space)
        .lock()
        .map(|g| g.is_some())
        .unwrap_or(false)
}

#[uniffi::export]
pub fn open_umum_vault(db_path: String, dek: Vec<u8>) -> Result<(), VaultError> {
    open_vault(SpaceKind::Umum, db_path, dek)
}

#[uniffi::export]
pub fn close_umum_vault() {
    close_vault(SpaceKind::Umum);
}

#[uniffi::export]
pub fn list_notes(
    space: SpaceKind,
    category_id: Option<String>,
    query: Option<String>,
) -> Result<Vec<NoteSummaryDto>, VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let notes = db.list_notes(category_id.as_deref(), query.as_deref())?;
    Ok(notes.into_iter().map(Into::into).collect())
}

#[uniffi::export]
pub fn get_note(space: SpaceKind, id: String) -> Result<NoteDetailDto, VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let note = db.get_note(&id)?.ok_or(VaultError::NotFound)?;
    Ok(note.into())
}

#[uniffi::export]
pub fn save_note(
    space: SpaceKind,
    id: Option<String>,
    title: String,
    body_md: String,
    category_ids: Vec<String>,
) -> Result<NoteDetailDto, VaultError> {
    let mut guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let saved = db.save_note(id.as_deref(), &title, &body_md, &category_ids)?;
    Ok(saved.into())
}

#[uniffi::export]
pub fn delete_note(space: SpaceKind, id: String) -> Result<(), VaultError> {
    let mut guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    db.delete_note(&id)?;
    Ok(())
}

#[uniffi::export]
pub fn update_note_scroll(
    space: SpaceKind,
    id: String,
    scroll_pos: i64,
) -> Result<(), VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    db.update_scroll_pos(&id, scroll_pos)?;
    Ok(())
}

#[uniffi::export]
pub fn toggle_checklist_item(
    space: SpaceKind,
    note_id: String,
    item_index: u32,
    expected_hash: String,
) -> Result<NoteDetailDto, VaultError> {
    let mut guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let updated = db.toggle_checklist(&note_id, item_index as usize, &expected_hash)?;
    Ok(updated.into())
}

#[uniffi::export]
pub fn move_note_umum_to_privasi(note_id: String) -> Result<NoteDetailDto, VaultError> {
    let mut umum_guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let mut privasi_guard = PRIVASI_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let umum = umum_guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let privasi = privasi_guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let moved = umum.move_note_to(privasi, &note_id)?;
    Ok(moved.into())
}

#[uniffi::export]
pub fn copy_note_privasi_to_umum(
    note_id: String,
    strip_secrets: bool,
) -> Result<NoteDetailDto, VaultError> {
    let mut umum_guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let privasi_guard = PRIVASI_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let umum = umum_guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let privasi = privasi_guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let copied = privasi.copy_note_to(umum, &note_id, strip_secrets)?;
    privasi.mark_copied_to_umum(&note_id)?;
    Ok(copied.into())
}

#[uniffi::export]
pub fn parse_markdown_blocks(body_md: String) -> Vec<NativeBlockDto> {
    parse_native_blocks(&body_md)
        .into_iter()
        .map(|b| NativeBlockDto {
            kind: match b.kind {
                NativeBlockKind::Heading => BlockKind::Heading,
                NativeBlockKind::Paragraph => BlockKind::Paragraph,
                NativeBlockKind::CodeBlock => BlockKind::CodeBlock,
                NativeBlockKind::Quote => BlockKind::Quote,
                NativeBlockKind::BulletItem => BlockKind::BulletItem,
                NativeBlockKind::TaskItem => BlockKind::TaskItem,
                NativeBlockKind::Divider => BlockKind::Divider,
            },
            level: b.level,
            text: b.text,
            extra: b.extra,
            checked: b.checked,
            task_index: b.task_index,
        })
        .collect()
}

#[uniffi::export]
pub fn list_categories(space: SpaceKind) -> Result<Vec<CategoryInfo>, VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    Ok(db.list_categories()?.into_iter().map(Into::into).collect())
}

#[uniffi::export]
pub fn create_category(
    space: SpaceKind,
    name: String,
    color: Option<String>,
) -> Result<CategoryInfo, VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    Ok(db.create_category(&name, color.as_deref())?.into())
}

#[uniffi::export]
pub fn delete_category(space: SpaceKind, cat_id: String) -> Result<(), VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    db.delete_category(&cat_id)?;
    Ok(())
}

#[uniffi::export]
pub fn vault_stats(space: SpaceKind) -> Result<VaultStatsDto, VaultError> {
    let guard = vault_mutex(space).lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let stats = db.stats()?;
    Ok(VaultStatsDto {
        note_count: stats.note_count,
        schema_version: stats.schema_version,
        temp_store_mode: stats.temp_store_mode,
    })
}
