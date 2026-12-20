use loka_parser::{extract_plain_text_for_fts, strip_secrets_markdown, toggle_checklist_item_utf8};
use rand_core::{OsRng, RngCore};
use rusqlite::{params, Connection, OpenFlags, OptionalExtension};
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;
use zeroize::Zeroize;

pub const CURRENT_SCHEMA_VERSION: i32 = 2;

#[derive(Debug, Error)]
pub enum DbError {
    #[error("SQLite/SQLCipher error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("Database busy during WAL checkpoint")]
    CheckpointBusy,
    #[error("Note not found: {0}")]
    NoteNotFound(String),
    #[error("Hash mismatch (concurrent edit detected)")]
    HashMismatch,
    #[error("Invalid checklist operation: {0}")]
    ChecklistError(String),
}

#[derive(Debug, Clone)]
pub struct CategoryRecord {
    pub cat_id: String,
    pub name: String,
    pub color: Option<String>,
}

#[derive(Debug, Clone)]
pub struct NoteSummary {
    pub id: String,
    pub title: String,
    pub preview: String,
    pub updated_at: i64,
    pub categories: Vec<CategoryRecord>,
}

#[derive(Debug, Clone)]
pub struct NoteDetail {
    pub id: String,
    pub title: String,
    pub body_md: String,
    pub scroll_pos: i64,
    pub content_hash: String,
    pub updated_at: i64,
    pub copied_to_umum_at: Option<i64>,
    pub categories: Vec<CategoryRecord>,
}

#[derive(Debug, Clone)]
pub struct DbStats {
    pub note_count: i64,
    pub schema_version: i32,
    pub temp_store_mode: i32,
}

pub struct VaultDb {
    conn: Connection,
}

impl VaultDb {
    /// Opens or creates an encrypted SQLCipher database using a 32-byte DEK.
    /// Enforces `PRAGMA temp_store = MEMORY`, `PRAGMA secure_delete = ON`, and `PRAGMA user_version`.
    pub fn open<P: AsRef<Path>>(path: P, dek: &[u8; 32]) -> Result<Self, DbError> {
        let conn = Connection::open_with_flags(
            path,
            OpenFlags::SQLITE_OPEN_READ_WRITE
                | OpenFlags::SQLITE_OPEN_CREATE
                | OpenFlags::SQLITE_OPEN_NO_MUTEX,
        )?;

        let mut hex_key = format!("x'{}'", encode_hex(dek));
        let pragma_key = format!("PRAGMA key = \"{hex_key}\";");
        hex_key.zeroize();

        conn.execute_batch(&pragma_key)?;
        // Verify key works before proceeding
        let _: i64 = conn.query_row("SELECT count(*) FROM sqlite_master;", [], |r| r.get(0))?;

        conn.execute_batch(
            "
            PRAGMA temp_store = MEMORY;
            PRAGMA secure_delete = ON;
            PRAGMA foreign_keys = ON;
            PRAGMA journal_mode = WAL;
            ",
        )?;

        let mut db = Self { conn };
        db.migrate()?;
        Ok(db)
    }

    fn migrate(&mut self) -> Result<(), DbError> {
        let version: i32 = self
            .conn
            .query_row("PRAGMA user_version;", [], |r| r.get(0))?;

        if version < 1 {
            let tx = self.conn.transaction()?;
            tx.execute_batch(
                "
                CREATE TABLE IF NOT EXISTS notes (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    body_md TEXT NOT NULL,
                    frontmatter_json TEXT,
                    scroll_pos INTEGER NOT NULL DEFAULT 0,
                    content_hash TEXT NOT NULL,
                    updated_at INTEGER NOT NULL,
                    deleted_at INTEGER
                );

                CREATE TABLE IF NOT EXISTS note_revisions (
                    id TEXT PRIMARY KEY,
                    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                    patch_diff BLOB NOT NULL,
                    created_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS categories (
                    cat_id TEXT PRIMARY KEY,
                    name TEXT NOT NULL UNIQUE,
                    color TEXT
                );

                CREATE TABLE IF NOT EXISTS note_categories (
                    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                    cat_id TEXT NOT NULL REFERENCES categories(cat_id) ON DELETE CASCADE,
                    PRIMARY KEY (note_id, cat_id)
                );

                CREATE TABLE IF NOT EXISTS note_links (
                    source_note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                    target_title TEXT NOT NULL,
                    target_note_id TEXT,
                    role TEXT,
                    layer_context TEXT,
                    link_nature TEXT
                );

                CREATE TABLE IF NOT EXISTS note_mentions (
                    source_note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                    target_title TEXT NOT NULL,
                    target_note_id TEXT
                );

                CREATE TABLE IF NOT EXISTS attachments (
                    id TEXT PRIMARY KEY,
                    file_name TEXT NOT NULL,
                    mime_type TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    sha256 TEXT NOT NULL,
                    file_key_enc BLOB NOT NULL
                );

                CREATE TABLE IF NOT EXISTS note_attachments (
                    note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                    attachment_id TEXT NOT NULL REFERENCES attachments(id) ON DELETE CASCADE,
                    PRIMARY KEY (note_id, attachment_id)
                );

                CREATE VIRTUAL TABLE IF NOT EXISTS notes_fts USING fts5(
                    note_id UNINDEXED,
                    title,
                    body_plain
                );

                CREATE INDEX IF NOT EXISTS idx_notes_updated_at ON notes(updated_at DESC);

                PRAGMA user_version = 1;
                ",
            )?;
            tx.commit()?;
        }

        if version < 2 {
            let tx = self.conn.transaction()?;
            tx.execute_batch(
                "
                CREATE TABLE IF NOT EXISTS vault_meta (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                ALTER TABLE notes ADD COLUMN copied_to_umum_at INTEGER;
                INSERT OR IGNORE INTO vault_meta (key, value) VALUES ('recycle_retention_days', '30');
                PRAGMA user_version = 2;
                ",
            )?;
            tx.commit()?;
        }

        Ok(())
    }

    pub fn save_note(
        &mut self,
        id: Option<&str>,
        title: &str,
        body_md: &str,
        category_ids: &[String],
    ) -> Result<NoteDetail, DbError> {
        let now = now_unix_secs();
        let clean_title = if title.trim().is_empty() {
            "Tanpa Judul"
        } else {
            title.trim()
        };
        let content_hash = compute_content_hash(clean_title, body_md);
        let fts_plain = extract_plain_text_for_fts(body_md);

        let note_id = match id {
            Some(existing) if !existing.trim().is_empty() => existing.to_string(),
            _ => generate_uuid_v7(),
        };

        let tx = self.conn.transaction()?;
        let existing_scroll: Option<i64> = tx
            .query_row(
                "SELECT scroll_pos FROM notes WHERE id = ?1",
                params![&note_id],
                |r| r.get(0),
            )
            .optional()?;

        let scroll_pos = existing_scroll.unwrap_or(0);

        if existing_scroll.is_some() {
            tx.execute(
                "UPDATE notes SET title = ?1, body_md = ?2, content_hash = ?3, updated_at = ?4, deleted_at = NULL WHERE id = ?5",
                params![clean_title, body_md, &content_hash, now, &note_id],
            )?;
        } else {
            tx.execute(
                "INSERT INTO notes (id, title, body_md, scroll_pos, content_hash, updated_at) VALUES (?1, ?2, ?3, 0, ?4, ?5)",
                params![&note_id, clean_title, body_md, &content_hash, now],
            )?;
        }

        tx.execute(
            "DELETE FROM note_categories WHERE note_id = ?1",
            params![&note_id],
        )?;
        for cat_id in category_ids {
            tx.execute(
                "INSERT OR IGNORE INTO note_categories (note_id, cat_id) VALUES (?1, ?2)",
                params![&note_id, cat_id],
            )?;
        }

        tx.execute("DELETE FROM notes_fts WHERE note_id = ?1", params![&note_id])?;
        tx.execute(
            "INSERT INTO notes_fts (note_id, title, body_plain) VALUES (?1, ?2, ?3)",
            params![&note_id, clean_title, &fts_plain],
        )?;

        tx.commit()?;

        self.get_note(&note_id)?
            .ok_or(DbError::NoteNotFound(note_id))
    }

    pub fn get_note(&self, id: &str) -> Result<Option<NoteDetail>, DbError> {
        let row = self
            .conn
            .query_row(
                "SELECT id, title, body_md, scroll_pos, content_hash, updated_at, copied_to_umum_at FROM notes WHERE id = ?1 AND deleted_at IS NULL",
                params![id],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, i64>(3)?,
                        r.get::<_, String>(4)?,
                        r.get::<_, i64>(5)?,
                        r.get::<_, Option<i64>>(6)?,
                    ))
                },
            )
            .optional()?;

        match row {
            Some((id, title, body_md, scroll_pos, content_hash, updated_at, copied_to_umum_at)) => {
                let categories = self.get_categories_for_note(&id)?;
                Ok(Some(NoteDetail {
                    id,
                    title,
                    body_md,
                    scroll_pos,
                    content_hash,
                    updated_at,
                    copied_to_umum_at,
                    categories,
                }))
            }
            None => Ok(None),
        }
    }

    pub fn list_notes(
        &self,
        category_id: Option<&str>,
        query: Option<&str>,
    ) -> Result<Vec<NoteSummary>, DbError> {
        let mut rows_data: Vec<(String, String, String, i64)> = Vec::new();
        let trimmed_query = query.map(str::trim).filter(|q| !q.is_empty());

        match (category_id.filter(|c| !c.is_empty()), trimmed_query) {
            (None, None) => {
                let mut stmt = self.conn.prepare(
                    "SELECT id, title, body_md, updated_at FROM notes WHERE deleted_at IS NULL ORDER BY updated_at DESC",
                )?;
                let iter = stmt.query_map([], |r| {
                    Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
                })?;
                for item in iter {
                    rows_data.push(item?);
                }
            }
            (Some(cat_id), None) => {
                let mut stmt = self.conn.prepare(
                    "SELECT n.id, n.title, n.body_md, n.updated_at
                     FROM notes n
                     INNER JOIN note_categories nc ON nc.note_id = n.id
                     WHERE n.deleted_at IS NULL AND nc.cat_id = ?1
                     ORDER BY n.updated_at DESC",
                )?;
                let iter = stmt.query_map(params![cat_id], |r| {
                    Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
                })?;
                for item in iter {
                    rows_data.push(item?);
                }
            }
            (None, Some(q)) => {
                let fts_query = build_safe_fts_query(q);
                if !fts_query.is_empty() {
                    let mut stmt = self.conn.prepare(
                        "SELECT n.id, n.title, n.body_md, n.updated_at
                         FROM notes n
                         INNER JOIN notes_fts f ON f.note_id = n.id
                         WHERE n.deleted_at IS NULL AND notes_fts MATCH ?1
                         ORDER BY n.updated_at DESC",
                    )?;
                    let iter = stmt.query_map(params![fts_query], |r| {
                        Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
                    })?;
                    for item in iter {
                        rows_data.push(item?);
                    }
                }
            }
            (Some(cat_id), Some(q)) => {
                let fts_query = build_safe_fts_query(q);
                if !fts_query.is_empty() {
                    let mut stmt = self.conn.prepare(
                        "SELECT n.id, n.title, n.body_md, n.updated_at
                         FROM notes n
                         INNER JOIN note_categories nc ON nc.note_id = n.id
                         INNER JOIN notes_fts f ON f.note_id = n.id
                         WHERE n.deleted_at IS NULL AND nc.cat_id = ?1 AND notes_fts MATCH ?2
                         ORDER BY n.updated_at DESC",
                    )?;
                    let iter = stmt.query_map(params![cat_id, fts_query], |r| {
                        Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
                    })?;
                    for item in iter {
                        rows_data.push(item?);
                    }
                }
            }
        }

        let mut summaries = Vec::with_capacity(rows_data.len());
        for (id, title, body_md, updated_at) in rows_data {
            let categories = self.get_categories_for_note(&id)?;
            let preview = make_preview(&body_md);
            summaries.push(NoteSummary {
                id,
                title,
                preview,
                updated_at,
                categories,
            });
        }
        Ok(summaries)
    }

    pub fn update_scroll_pos(&self, id: &str, scroll_pos: i64) -> Result<(), DbError> {
        self.conn.execute(
            "UPDATE notes SET scroll_pos = ?1 WHERE id = ?2",
            params![scroll_pos, id],
        )?;
        Ok(())
    }

    pub fn delete_note(&mut self, id: &str) -> Result<(), DbError> {
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM notes_fts WHERE note_id = ?1", params![id])?;
        tx.execute("DELETE FROM notes WHERE id = ?1", params![id])?;
        tx.commit()?;
        self.wal_checkpoint_truncate()?;
        Ok(())
    }

    pub fn toggle_checklist(
        &mut self,
        id: &str,
        item_index: usize,
        expected_hash: &str,
    ) -> Result<NoteDetail, DbError> {
        let current = self
            .get_note(id)?
            .ok_or_else(|| DbError::NoteNotFound(id.to_string()))?;
        if current.content_hash != expected_hash {
            return Err(DbError::HashMismatch);
        }

        let updated_md = toggle_checklist_item_utf8(&current.body_md, item_index)
            .map_err(DbError::ChecklistError)?;
        let cat_ids: Vec<String> = current.categories.iter().map(|c| c.cat_id.clone()).collect();
        self.save_note(Some(id), &current.title, &updated_md, &cat_ids)
    }

    pub fn create_category(
        &self,
        name: &str,
        color: Option<&str>,
    ) -> Result<CategoryRecord, DbError> {
        let clean = name.trim();
        if let Some(existing) = self
            .conn
            .query_row(
                "SELECT cat_id, name, color FROM categories WHERE name = ?1",
                params![clean],
                |r| {
                    Ok(CategoryRecord {
                        cat_id: r.get(0)?,
                        name: r.get(1)?,
                        color: r.get(2)?,
                    })
                },
            )
            .optional()?
        {
            return Ok(existing);
        }

        let cat_id = generate_uuid_v7();
        self.conn.execute(
            "INSERT INTO categories (cat_id, name, color) VALUES (?1, ?2, ?3)",
            params![&cat_id, clean, color],
        )?;
        Ok(CategoryRecord {
            cat_id,
            name: clean.to_string(),
            color: color.map(str::to_string),
        })
    }

    pub fn list_categories(&self) -> Result<Vec<CategoryRecord>, DbError> {
        let mut stmt = self
            .conn
            .prepare("SELECT cat_id, name, color FROM categories ORDER BY name ASC")?;
        let iter = stmt.query_map([], |r| {
            Ok(CategoryRecord {
                cat_id: r.get(0)?,
                name: r.get(1)?,
                color: r.get(2)?,
            })
        })?;
        let mut out = Vec::new();
        for item in iter {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn delete_category(&self, cat_id: &str) -> Result<(), DbError> {
        self.conn
            .execute("DELETE FROM categories WHERE cat_id = ?1", params![cat_id])?;
        Ok(())
    }

    fn get_categories_for_note(&self, note_id: &str) -> Result<Vec<CategoryRecord>, DbError> {
        let mut stmt = self.conn.prepare(
            "SELECT c.cat_id, c.name, c.color
             FROM categories c
             INNER JOIN note_categories nc ON nc.cat_id = c.cat_id
             WHERE nc.note_id = ?1
             ORDER BY c.name ASC",
        )?;
        let iter = stmt.query_map(params![note_id], |r| {
            Ok(CategoryRecord {
                cat_id: r.get(0)?,
                name: r.get(1)?,
                color: r.get(2)?,
            })
        })?;
        let mut out = Vec::new();
        for item in iter {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn get_meta(&self, key: &str) -> Result<Option<String>, DbError> {
        Ok(self
            .conn
            .query_row(
                "SELECT value FROM vault_meta WHERE key = ?1",
                params![key],
                |r| r.get(0),
            )
            .optional()?)
    }

    pub fn set_meta(&self, key: &str, value: &str) -> Result<(), DbError> {
        self.conn.execute(
            "INSERT INTO vault_meta (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn mark_copied_to_umum(&self, note_id: &str) -> Result<(), DbError> {
        let now = now_unix_secs();
        self.conn.execute(
            "UPDATE notes SET copied_to_umum_at = ?1 WHERE id = ?2",
            params![now, note_id],
        )?;
        Ok(())
    }

    /// Salin catatan dari ruang ini ke ruang tujuan (mis. Privasi -> Umum: Salin Bersih tanpa note_revisions).
    pub fn copy_note_to(
        &self,
        target: &mut VaultDb,
        note_id: &str,
        strip_secrets: bool,
    ) -> Result<NoteDetail, DbError> {
        let src = self
            .get_note(note_id)?
            .ok_or_else(|| DbError::NoteNotFound(note_id.to_string()))?;

        let body = if strip_secrets {
            strip_secrets_markdown(&src.body_md)
        } else {
            src.body_md.clone()
        };

        let mut target_cat_ids = Vec::with_capacity(src.categories.len());
        for cat in &src.categories {
            let created = target.create_category(&cat.name, cat.color.as_deref())?;
            target_cat_ids.push(created.cat_id);
        }

        let copied = target.save_note(None, &src.title, &body, &target_cat_ids)?;
        Ok(copied)
    }

    /// Pindah transaksional (mis. Umum -> Privasi): salin ke target, verifikasi hash, lalu hapus dari sumber + wal_checkpoint(TRUNCATE).
    pub fn move_note_to(
        &mut self,
        target: &mut VaultDb,
        note_id: &str,
    ) -> Result<NoteDetail, DbError> {
        let copied = self.copy_note_to(target, note_id, false)?;
        let verified = target
            .get_note(&copied.id)?
            .ok_or_else(|| DbError::NoteNotFound(copied.id.clone()))?;
        if verified.content_hash != copied.content_hash {
            return Err(DbError::HashMismatch);
        }
        self.delete_note(note_id)?;
        Ok(verified)
    }

    pub fn stats(&self) -> Result<DbStats, DbError> {
        Ok(DbStats {
            note_count: self.note_count()?,
            schema_version: self.user_version()?,
            temp_store_mode: self.temp_store_mode()?,
        })
    }

    pub fn note_count(&self) -> Result<i64, DbError> {
        Ok(self.conn.query_row(
            "SELECT count(*) FROM notes WHERE deleted_at IS NULL",
            [],
            |r| r.get(0),
        )?)
    }

    pub fn temp_store_mode(&self) -> Result<i32, DbError> {
        Ok(self
            .conn
            .query_row("PRAGMA temp_store;", [], |r| r.get(0))?)
    }

    pub fn user_version(&self) -> Result<i32, DbError> {
        Ok(self
            .conn
            .query_row("PRAGMA user_version;", [], |r| r.get(0))?)
    }

    /// Executes `PRAGMA wal_checkpoint(TRUNCATE)` and verifies `busy == 0`.
    pub fn wal_checkpoint_truncate(&self) -> Result<(), DbError> {
        let busy: i32 = self
            .conn
            .query_row("PRAGMA wal_checkpoint(TRUNCATE);", [], |r| r.get(0))?;
        if busy != 0 {
            return Err(DbError::CheckpointBusy);
        }
        Ok(())
    }
}

pub fn generate_uuid_v7() -> String {
    let millis = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64;
    let mut rand_bytes = [0u8; 10];
    OsRng.fill_bytes(&mut rand_bytes);

    let mut b = [0u8; 16];
    b[0] = ((millis >> 40) & 0xff) as u8;
    b[1] = ((millis >> 32) & 0xff) as u8;
    b[2] = ((millis >> 24) & 0xff) as u8;
    b[3] = ((millis >> 16) & 0xff) as u8;
    b[4] = ((millis >> 8) & 0xff) as u8;
    b[5] = (millis & 0xff) as u8;
    b[6] = (0x70) | (rand_bytes[0] & 0x0f);
    b[7] = rand_bytes[1];
    b[8] = (0x80) | (rand_bytes[2] & 0x3f);
    b[9..16].copy_from_slice(&rand_bytes[3..10]);

    format!(
        "{:02x}{:02x}{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7],
        b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]
    )
}

fn compute_content_hash(title: &str, body_md: &str) -> String {
    let mut hasher = blake3::Hasher::new();
    hasher.update(title.as_bytes());
    hasher.update(b"\n---\n");
    hasher.update(body_md.as_bytes());
    hasher.finalize().to_hex().to_string()
}

fn make_preview(body_md: &str) -> String {
    let plain = extract_plain_text_for_fts(body_md);
    let collapsed: String = plain.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut out = String::new();
    for (idx, ch) in collapsed.chars().enumerate() {
        if idx >= 120 {
            out.push('…');
            break;
        }
        out.push(ch);
    }
    out
}

fn build_safe_fts_query(raw: &str) -> String {
    let tokens: Vec<String> = raw
        .split_whitespace()
        .map(|tok| {
            let clean: String = tok
                .chars()
                .filter(|c| c.is_alphanumeric() || *c == '_')
                .collect();
            clean
        })
        .filter(|t| !t.is_empty())
        .map(|t| format!("\"{t}\"*"))
        .collect();
    tokens.join(" AND ")
}

fn now_unix_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64
}

fn encode_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        s.push(HEX[(b >> 4) as usize] as char);
        s.push(HEX[(b & 0x0f) as usize] as char);
    }
    s
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_full_note_category_fts_and_checklist_workflow() {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let db_path = std::env::temp_dir().join(format!("sandiloka_1a1_{nanos}.db"));
        let dek = [0xA5u8; 32];
        let wrong_dek = [0x5Au8; 32];

        {
            let mut db = VaultDb::open(&db_path, &dek).unwrap();
            assert_eq!(db.temp_store_mode().unwrap(), 2);
            assert_eq!(db.user_version().unwrap(), CURRENT_SCHEMA_VERSION);

            let cat_ai = db.create_category("Riset AI", Some("#3B82F6")).unwrap();
            let cat_harian = db.create_category("Harian", Some("#10B981")).unwrap();

            let note = db
                .save_note(
                    None,
                    "Catatan Eksperimen",
                    "# Rencana\n\n- [ ] Uji SQLCipher\n- [x] Uji 16KB\n\n||rahasia-jangan-terindeks||",
                    &[cat_ai.cat_id.clone(), cat_harian.cat_id.clone()],
                )
                .unwrap();

            assert_eq!(note.categories.len(), 2);

            // Search must find "Rencana", must NOT find secret
            let found = db.list_notes(None, Some("Rencana")).unwrap();
            assert_eq!(found.len(), 1);
            let secret_search = db.list_notes(None, Some("rahasia")).unwrap();
            assert_eq!(secret_search.len(), 0);

            // Category filter
            let by_cat = db.list_notes(Some(&cat_ai.cat_id), None).unwrap();
            assert_eq!(by_cat.len(), 1);

            // Toggle checklist with hash guard
            let toggled = db
                .toggle_checklist(&note.id, 0, &note.content_hash)
                .unwrap();
            assert!(toggled.body_md.contains("- [x] Uji SQLCipher"));
            assert_ne!(toggled.content_hash, note.content_hash);

            // Stale hash must be rejected
            assert!(db
                .toggle_checklist(&note.id, 0, &note.content_hash)
                .is_err());

            db.delete_note(&note.id).unwrap();
            assert_eq!(db.note_count().unwrap(), 0);
        }

        assert!(VaultDb::open(&db_path, &wrong_dek).is_err());

        let _ = std::fs::remove_file(&db_path);
        let _ = std::fs::remove_file(format!("{}-wal", db_path.display()));
        let _ = std::fs::remove_file(format!("{}-shm", db_path.display()));
    }
}
