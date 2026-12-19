use rusqlite::{Connection, OpenFlags};
use std::path::Path;
use thiserror::Error;
use zeroize::Zeroize;

pub const CURRENT_SCHEMA_VERSION: i32 = 1;

#[derive(Debug, Error)]
pub enum DbError {
    #[error("SQLite/SQLCipher error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("Database busy during WAL checkpoint")]
    CheckpointBusy,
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
                    title,
                    body_plain,
                    content=''
                );

                PRAGMA user_version = 1;
                ",
            )?;
            tx.commit()?;
        }

        Ok(())
    }

    pub fn insert_note(&self, id: &str, title: &str, body_md: &str, hash: &str, ts: i64) -> Result<(), DbError> {
        self.conn.execute(
            "INSERT INTO notes (id, title, body_md, content_hash, updated_at) VALUES (?1, ?2, ?3, ?4, ?5)",
            rusqlite::params![id, title, body_md, hash, ts],
        )?;
        Ok(())
    }

    pub fn note_count(&self) -> Result<i64, DbError> {
        Ok(self.conn.query_row("SELECT count(*) FROM notes WHERE deleted_at IS NULL", [], |r| r.get(0))?)
    }

    pub fn temp_store_mode(&self) -> Result<i32, DbError> {
        Ok(self.conn.query_row("PRAGMA temp_store;", [], |r| r.get(0))?)
    }

    pub fn user_version(&self) -> Result<i32, DbError> {
        Ok(self.conn.query_row("PRAGMA user_version;", [], |r| r.get(0))?)
    }

    /// Executes `PRAGMA wal_checkpoint(TRUNCATE)` and verifies `busy == 0`.
    pub fn wal_checkpoint_truncate(&self) -> Result<(), DbError> {
        let busy: i32 = self.conn.query_row(
            "PRAGMA wal_checkpoint(TRUNCATE);",
            [],
            |r| r.get(0),
        )?;
        if busy != 0 {
            return Err(DbError::CheckpointBusy);
        }
        Ok(())
    }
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
    use std::time::{SystemTime, UNIX_EPOCH};

    #[test]
    fn test_sqlcipher_encrypt_open_and_wrong_key_rejected() {
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos();
        let db_path = std::env::temp_dir().join(format!("sandiloka_test_{nanos}.db"));
        let dek = [0xA5u8; 32];
        let wrong_dek = [0x5Au8; 32];

        {
            let db = VaultDb::open(&db_path, &dek).unwrap();
            assert_eq!(db.temp_store_mode().unwrap(), 2, "temp_store must be MEMORY (2)");
            assert_eq!(db.user_version().unwrap(), CURRENT_SCHEMA_VERSION);
            db.insert_note("01900000-0000-7000-8000-000000000001", "Catatan Uji", "# Halo SandiLoka", "abc123", 1700000000).unwrap();
            assert_eq!(db.note_count().unwrap(), 1);
            db.wal_checkpoint_truncate().unwrap();
        }

        // Opening with wrong key must fail
        assert!(VaultDb::open(&db_path, &wrong_dek).is_err());

        // Re-opening with correct key succeeds
        {
            let db = VaultDb::open(&db_path, &dek).unwrap();
            assert_eq!(db.note_count().unwrap(), 1);
        }

        let _ = std::fs::remove_file(&db_path);
        let _ = std::fs::remove_file(format!("{}-wal", db_path.display()));
        let _ = std::fs::remove_file(format!("{}-shm", db_path.display()));
    }
}
