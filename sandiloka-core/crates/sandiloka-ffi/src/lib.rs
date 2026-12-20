use loka_crypto::generate_random_key32;
use loka_db::{CategoryRecord, DbError, NoteDetail, NoteSummary, VaultDb};
use loka_parser::{parse_native_blocks, NativeBlockKind};
use std::sync::Mutex;
use zeroize::Zeroize;

uniffi::setup_scaffolding!();

static UMUM_VAULT: Mutex<Option<VaultDb>> = Mutex::new(None);

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum VaultError {
    #[error("Vault belum dibuka")]
    VaultNotOpen,
    #[error("Panjang DEK tidak valid (harus 32 byte)")]
    InvalidDekLength,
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

#[uniffi::export]
pub fn core_version() -> String {
    format!("sandiloka-core v{}", env!("CARGO_PKG_VERSION"))
}

#[uniffi::export]
pub fn generate_random_dek() -> Vec<u8> {
    generate_random_key32().0.to_vec()
}

#[uniffi::export]
pub fn open_umum_vault(db_path: String, mut dek: Vec<u8>) -> Result<(), VaultError> {
    if dek.len() != 32 {
        dek.zeroize();
        return Err(VaultError::InvalidDekLength);
    }
    let mut key = [0u8; 32];
    key.copy_from_slice(&dek);
    dek.zeroize();

    let db_res = VaultDb::open(&db_path, &key);
    key.zeroize();
    let db = db_res?;

    let mut guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    *guard = Some(db);
    Ok(())
}

#[uniffi::export]
pub fn close_umum_vault() {
    if let Ok(mut guard) = UMUM_VAULT.lock() {
        if let Some(db) = guard.take() {
            let _ = db.wal_checkpoint_truncate();
        }
    }
}

#[uniffi::export]
pub fn list_notes(
    category_id: Option<String>,
    query: Option<String>,
) -> Result<Vec<NoteSummaryDto>, VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let notes = db.list_notes(category_id.as_deref(), query.as_deref())?;
    Ok(notes.into_iter().map(Into::into).collect())
}

#[uniffi::export]
pub fn get_note(id: String) -> Result<NoteDetailDto, VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let note = db.get_note(&id)?.ok_or(VaultError::NotFound)?;
    Ok(note.into())
}

#[uniffi::export]
pub fn save_note(
    id: Option<String>,
    title: String,
    body_md: String,
    category_ids: Vec<String>,
) -> Result<NoteDetailDto, VaultError> {
    let mut guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let saved = db.save_note(id.as_deref(), &title, &body_md, &category_ids)?;
    Ok(saved.into())
}

#[uniffi::export]
pub fn delete_note(id: String) -> Result<(), VaultError> {
    let mut guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    db.delete_note(&id)?;
    Ok(())
}

#[uniffi::export]
pub fn update_note_scroll(id: String, scroll_pos: i64) -> Result<(), VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    db.update_scroll_pos(&id, scroll_pos)?;
    Ok(())
}

#[uniffi::export]
pub fn toggle_checklist_item(
    note_id: String,
    item_index: u32,
    expected_hash: String,
) -> Result<NoteDetailDto, VaultError> {
    let mut guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_mut().ok_or(VaultError::VaultNotOpen)?;
    let updated = db.toggle_checklist(&note_id, item_index as usize, &expected_hash)?;
    Ok(updated.into())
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
pub fn list_categories() -> Result<Vec<CategoryInfo>, VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    Ok(db.list_categories()?.into_iter().map(Into::into).collect())
}

#[uniffi::export]
pub fn create_category(name: String, color: Option<String>) -> Result<CategoryInfo, VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    Ok(db.create_category(&name, color.as_deref())?.into())
}

#[uniffi::export]
pub fn delete_category(cat_id: String) -> Result<(), VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    db.delete_category(&cat_id)?;
    Ok(())
}

#[uniffi::export]
pub fn vault_stats() -> Result<VaultStatsDto, VaultError> {
    let guard = UMUM_VAULT.lock().map_err(|_| VaultError::LockPoisoned)?;
    let db = guard.as_ref().ok_or(VaultError::VaultNotOpen)?;
    let stats = db.stats()?;
    Ok(VaultStatsDto {
        note_count: stats.note_count,
        schema_version: stats.schema_version,
        temp_store_mode: stats.temp_store_mode,
    })
}
