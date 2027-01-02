use anyhow::{bail, Context, Result};
use chrono::Utc;
use rusqlite::{Connection, OpenFlags, OptionalExtension};
use std::path::Path;
use zeroize::{Zeroize, ZeroizeOnDrop};

const SLEEP_REPORT_SCHEMA_VERSION: i64 = 10;
const FIELD_EDIT_SCHEMA_VERSION: i64 = 11;
const REPORT_RANGE_SCHEMA_VERSION: i64 = 12;
const CANONICAL_V1_SCHEMA_VERSION: i64 = 13;
const SOURCE_METRICS_SCHEMA_VERSION: i64 = 14;
const ARCHIVE_SCHEMA_VERSION: i64 = 15;
pub const LATEST_SCHEMA_VERSION: i64 = ARCHIVE_SCHEMA_VERSION;

const MIGRATION_0001: &str = include_str!("../migrations/0001_initial.sql");
const MIGRATION_0003: &str = include_str!("../migrations/0003_hearthfit_training.sql");
const MIGRATION_0004: &str = include_str!("../migrations/0004_sync_conflicts.sql");
const MIGRATION_0005: &str = include_str!("../migrations/0005_dedupe_canonical.sql");
const MIGRATION_0006: &str = include_str!("../migrations/0006_health_sample_revisions.sql");
const MIGRATION_0007: &str = include_str!("../migrations/0007_day_plan_override.sql");
const MIGRATION_0008: &str = include_str!("../migrations/0008_health_read_set.sql");
const MIGRATION_0009: &str = include_str!("../migrations/0009_cardio_workout_backfill.sql");

#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct MasterKey([u8; 32]);

impl MasterKey {
    pub fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    pub fn from_hex(hex_str: &str) -> Result<Self> {
        let trimmed = hex_str.trim();
        let bytes = hex::decode(trimmed).context("decoding 64-character hex master key")?;
        if bytes.len() != 32 {
            bail!(
                "master key must be exactly 32 bytes (64 hex chars), got {} bytes",
                bytes.len()
            );
        }
        let mut arr = [0u8; 32];
        arr.copy_from_slice(&bytes);
        Ok(Self(arr))
    }

    pub fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }

    pub fn to_hex(&self) -> String {
        hex::encode(self.0)
    }
}

pub struct Database {
    conn: Connection,
}

impl Database {
    pub fn open_file(path: &Path, master_key: &MasterKey) -> Result<Self> {
        Self::open_file_up_to_version(path, master_key, LATEST_SCHEMA_VERSION)
    }

    /// Opens a file-backed SQLCipher database and applies schema migrations only up to
    /// `max_version`. Passing `0` opens an existing database without applying any migrations,
    /// which allows inspecting pre-migration or rolled-back databases without auto-upgrading.
    pub fn open_file_up_to_version(
        path: &Path,
        master_key: &MasterKey,
        max_version: i64,
    ) -> Result<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)
                .with_context(|| format!("creating db directory {}", parent.display()))?;
        }
        let conn = Connection::open(path)
            .with_context(|| format!("opening SQLCipher database {}", path.display()))?;
        Self::configure_and_migrate(conn, master_key, true, max_version)
    }

    /// Opens an existing file-backed SQLCipher database strictly read-only without mutating
    /// journal mode, creating WAL/SHM sidecars, or applying schema migrations.
    pub fn open_file_readonly(path: &Path, master_key: &MasterKey) -> Result<Self> {
        let conn = Connection::open_with_flags(
            path,
            OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
        )
        .with_context(|| format!("opening read-only SQLCipher database {}", path.display()))?;
        crate::canonical_v1::archive::register(&conn)?;
        let hex_key = master_key.to_hex();
        conn.pragma_update(None, "key", format!("x'{hex_key}'"))
            .context("setting SQLCipher PRAGMA key")?;
        conn.pragma_update(None, "busy_timeout", 5000)?;
        let _: i64 = conn
            .query_row("SELECT count(*) FROM sqlite_master", [], |r| r.get(0))
            .context("verifying SQLCipher database key")?;
        Ok(Self { conn })
    }

    /// Dedicated maintenance writer. Never creates, migrates or changes the
    /// journal mode of a database. In-memory tests share their one connection.
    pub fn index_writer(&self, master_key: &MasterKey) -> Result<Option<Self>> {
        let Some(path) = self.conn.path().filter(|s| !s.is_empty()) else {
            return Ok(None);
        };
        let conn = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_WRITE)?;
        crate::canonical_v1::archive::register(&conn)?;
        conn.pragma_update(None, "key", format!("x'{}'", master_key.to_hex()))?;
        conn.pragma_update(None, "busy_timeout", 5000)?;
        conn.query_row("SELECT count(*) FROM sqlite_master", [], |_| Ok(()))?;
        Ok(Some(Self { conn }))
    }

    pub fn bulk_index_pending(&self) -> Result<bool> {
        crate::bulk_index::pending(&self.conn)
    }

    pub fn finish_bulk_index(&mut self) -> Result<()> {
        let tx = self.conn.transaction()?;
        crate::bulk_index::prepare(&tx, false, 0, false)?;
        tx.commit()?;
        Ok(())
    }

    pub fn open_in_memory(master_key: &MasterKey) -> Result<Self> {
        Self::open_in_memory_up_to_version(master_key, LATEST_SCHEMA_VERSION)
    }

    pub fn open_in_memory_up_to_version(master_key: &MasterKey, max_version: i64) -> Result<Self> {
        let conn = Connection::open_in_memory().context("opening in-memory SQLCipher database")?;
        Self::configure_and_migrate(conn, master_key, false, max_version)
    }

    fn configure_and_migrate(
        conn: Connection,
        master_key: &MasterKey,
        file_backed: bool,
        max_version: i64,
    ) -> Result<Self> {
        crate::canonical_v1::archive::register(&conn)?;
        let hex_key = master_key.to_hex();
        conn.pragma_update(None, "key", format!("x'{hex_key}'"))
            .context("setting SQLCipher PRAGMA key")?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        conn.pragma_update(None, "busy_timeout", 5000)?;
        if file_backed {
            // Upper bound in KiB, allocated on demand. Keep the hot index
            // pages resident across receipts, without changing durability.
            conn.pragma_update(None, "cache_size", -131072)?;
            let _: String = conn.pragma_update_and_check(None, "journal_mode", "WAL", |row| {
                row.get(0)
            })?;
        }
        // Verify key validity on existing database by reading sqlite_master.
        let _: i64 = conn
            .query_row("SELECT count(*) FROM sqlite_master", [], |r| r.get(0))
            .context("verifying SQLCipher database key")?;

        let db = Self { conn };
        db.apply_migrations_up_to(max_version)?;
        Ok(db)
    }

    pub fn schema_version(&self) -> Result<i64> {
        let has_table: bool = self.conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'schema_migrations')",
            [],
            |r| r.get(0),
        )?;
        if !has_table {
            return Ok(0);
        }
        let version: i64 = self.conn.query_row(
            "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
            [],
            |r| r.get(0),
        )?;
        Ok(version)
    }

    pub fn apply_migrations_up_to(&self, max_version: i64) -> Result<()> {
        if max_version <= 0 {
            return Ok(());
        }
        self.conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL);",
        )?;
        if max_version >= 1 {
            let applied: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 1",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied.is_none() {
                self.conn
                    .execute_batch(MIGRATION_0001)
                    .context("applying 0001_initial.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (1, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 2 {
            let applied_v2: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 2",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v2.is_none() {
                // Track external source_route_revision separately from internal monotonic route_revision.
                self.conn.execute_batch(
                    "ALTER TABLE raw_workouts ADD COLUMN source_route_revision INTEGER NOT NULL DEFAULT 0;
                     UPDATE raw_workouts SET source_route_revision = route_revision;",
                )?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (2, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 3 {
            let applied_v3: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 3",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v3.is_none() {
                self.conn
                    .execute_batch(MIGRATION_0003)
                    .context("applying 0003_hearthfit_training.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (3, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 4 {
            let applied_v4: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 4",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v4.is_none() {
                self.conn
                    .execute_batch(MIGRATION_0004)
                    .context("applying 0004_sync_conflicts.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (4, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 5 {
            let applied_v5: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 5",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v5.is_none() {
                self.ensure_column_exists("raw_workouts", "originating_app", "TEXT")?;
                self.ensure_column_exists(
                    "raw_workouts",
                    "device_kind",
                    "TEXT NOT NULL DEFAULT 'unknown'",
                )?;
                self.conn
                    .execute_batch(MIGRATION_0005)
                    .context("applying 0005_dedupe_canonical.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (5, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 6 {
            let applied_v6: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 6",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v6.is_none() {
                self.ensure_column_exists(
                    "raw_hrv_samples",
                    "source_revision",
                    "INTEGER NOT NULL DEFAULT 1",
                )?;
                self.ensure_column_exists(
                    "raw_rhr_samples",
                    "source_revision",
                    "INTEGER NOT NULL DEFAULT 1",
                )?;
                self.conn
                    .execute_batch(MIGRATION_0006)
                    .context("applying 0006_health_sample_revisions.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (6, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 7 {
            let applied_v7: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 7",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v7.is_none() {
                self.conn
                    .execute_batch(MIGRATION_0007)
                    .context("applying 0007_day_plan_override.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (7, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 8 {
            let applied_v8: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 8",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v8.is_none() {
                self.ensure_column_exists("raw_activity_samples", "originating_app", "TEXT")?;
                self.ensure_column_exists(
                    "raw_activity_samples",
                    "device_kind",
                    "TEXT NOT NULL DEFAULT 'unknown'",
                )?;
                self.ensure_column_exists("raw_activity_samples", "unit", "TEXT")?;
                self.ensure_column_exists(
                    "raw_activity_samples",
                    "metadata_json",
                    "TEXT NOT NULL DEFAULT '{}'",
                )?;
                self.ensure_column_exists("raw_activity_samples", "updated_at", "TEXT")?;

                self.ensure_column_exists(
                    "raw_sleep_sessions",
                    "start_zone_offset_sec",
                    "INTEGER NOT NULL DEFAULT 0",
                )?;
                self.ensure_column_exists(
                    "raw_sleep_sessions",
                    "end_zone_offset_sec",
                    "INTEGER NOT NULL DEFAULT 0",
                )?;
                self.ensure_column_exists("raw_sleep_sessions", "tz_name", "TEXT")?;

                self.ensure_column_exists(
                    "raw_hr_samples",
                    "device_kind",
                    "TEXT NOT NULL DEFAULT 'unknown'",
                )?;
                self.ensure_column_exists("raw_hr_samples", "originating_app", "TEXT")?;
                self.ensure_column_exists(
                    "raw_hr_samples",
                    "zone_offset_sec",
                    "INTEGER NOT NULL DEFAULT 0",
                )?;
                self.ensure_column_exists("raw_hr_samples", "tz_name", "TEXT")?;
                self.ensure_column_exists(
                    "raw_hr_samples",
                    "metadata_json",
                    "TEXT NOT NULL DEFAULT '{}'",
                )?;
                self.ensure_column_exists(
                    "raw_hr_samples",
                    "source_revision",
                    "INTEGER NOT NULL DEFAULT 1",
                )?;
                self.ensure_column_exists("raw_hr_samples", "updated_at", "TEXT")?;

                self.conn
                    .execute_batch(MIGRATION_0008)
                    .context("applying 0008_health_read_set.sql")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (8, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= 9 {
            let applied_v9: Option<i64> = self
                .conn
                .query_row(
                    "SELECT version FROM schema_migrations WHERE version = 9",
                    [],
                    |r| r.get(0),
                )
                .optional()?;
            if applied_v9.is_none() {
                self.ensure_column_exists("raw_workouts", "source_display_name", "TEXT")?;
                self.ensure_column_exists("raw_workouts", "resolved_calories_kcal", "REAL")?;
                self.ensure_column_exists("raw_workouts", "calories_kind", "TEXT")?;
                self.ensure_column_exists("raw_workouts", "calories_label", "TEXT")?;
                self.ensure_column_exists("raw_workouts", "hr_zones_json", "TEXT")?;
                self.ensure_column_exists(
                    "raw_workouts",
                    "user_edited_fields_json",
                    "TEXT NOT NULL DEFAULT '[]'",
                )?;
                self.ensure_column_exists(
                    "raw_workouts",
                    "cardio_backfill_version",
                    "INTEGER NOT NULL DEFAULT 0",
                )?;
                self.conn
                    .execute_batch(MIGRATION_0009)
                    .context("applying 0009_cardio_workout_backfill.sql")?;
                crate::cardio_backfill::run_cardio_workout_backfill_on_conn(&self.conn)
                    .context("running one-time cardio workout backfill during schema v9 migration")?;
                self.conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (9, ?1)",
                    [Utc::now().to_rfc3339()],
                )?;
            }
        }
        if max_version >= SLEEP_REPORT_SCHEMA_VERSION
            && self.schema_version()? < SLEEP_REPORT_SCHEMA_VERSION
        {
            let tx = self.conn.unchecked_transaction()?;
            // NULL preserves the ambiguity of legacy zero offsets. New rows explicitly
            // distinguish an omitted endpoint from a recorded UTC offset.
            for column in ["start_offset_supplied", "end_offset_supplied"] {
                self.ensure_column_exists("raw_sleep_sessions", column, "INTEGER")?;
            }
            tx.execute_batch(include_str!("../migrations/0010_sleep_report.sql"))?;
            tx.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![SLEEP_REPORT_SCHEMA_VERSION, Utc::now().to_rfc3339()],
            )?;
            tx.commit()?;
        }
        if max_version >= FIELD_EDIT_SCHEMA_VERSION
            && self.schema_version()? < FIELD_EDIT_SCHEMA_VERSION
        {
            let tx = self.conn.unchecked_transaction()?;
            tx.execute_batch(include_str!("../migrations/0011_field_edits.sql"))?;
            crate::sync_conflicts::migrate_legacy_fields(&tx, Utc::now().to_rfc3339())?;
            tx.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![FIELD_EDIT_SCHEMA_VERSION, Utc::now().to_rfc3339()],
            )?;
            tx.commit()?;
        }
        if max_version >= REPORT_RANGE_SCHEMA_VERSION
            && self.schema_version()? < REPORT_RANGE_SCHEMA_VERSION
        {
            let tx = self.conn.unchecked_transaction()?;
            tx.execute_batch(include_str!("../migrations/0012_report_ranges.sql"))?;
            tx.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![REPORT_RANGE_SCHEMA_VERSION, Utc::now().to_rfc3339()],
            )?;
            tx.commit()?;
        }
        if max_version >= CANONICAL_V1_SCHEMA_VERSION
            && self.schema_version()? < CANONICAL_V1_SCHEMA_VERSION
        {
            let tx = self.conn.unchecked_transaction()?;
            crate::canonical_v1::install(&tx)?;
            tx.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![CANONICAL_V1_SCHEMA_VERSION, Utc::now().to_rfc3339()],
            )?;
            tx.commit()?;
        }
        if max_version >= SOURCE_METRICS_SCHEMA_VERSION
            && self.schema_version()? < SOURCE_METRICS_SCHEMA_VERSION
        {
            let tx = self.conn.unchecked_transaction()?;
            crate::canonical_v1::install_source_metrics(&tx)?;
            tx.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![SOURCE_METRICS_SCHEMA_VERSION, Utc::now().to_rfc3339()],
            )?;
            tx.commit()?;
        }
        if max_version >= ARCHIVE_SCHEMA_VERSION && self.schema_version()? < ARCHIVE_SCHEMA_VERSION {
            let tx = self.conn.unchecked_transaction()?;
            tx.execute_batch(include_str!("../migrations/0015_archive.sql"))?;
            crate::canonical_v1::install_archives(&tx)?;
            tx.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
                rusqlite::params![ARCHIVE_SCHEMA_VERSION, Utc::now().to_rfc3339()],
            )?;
            tx.commit()?;
        }
        Ok(())
    }

    fn ensure_column_exists(&self, table: &str, column: &str, definition: &str) -> Result<()> {
        let query = format!("SELECT EXISTS(SELECT 1 FROM pragma_table_info('{table}') WHERE name = ?1)");
        let exists: bool = self.conn.query_row(&query, [column], |r| r.get(0))?;
        if !exists {
            self.conn
                .execute_batch(&format!(
                    "ALTER TABLE {table} ADD COLUMN {column} {definition};"
                ))
                .with_context(|| format!("adding column {table}.{column}"))?;
        }
        Ok(())
    }

    pub fn conn(&self) -> &Connection {
        &self.conn
    }

    pub fn conn_mut(&mut self) -> &mut Connection {
        &mut self.conn
    }

    pub fn append_audit(&self, level: &str, category: &str, message: &str) -> Result<()> {
        self.conn.execute(
            "INSERT INTO audit_log (level, category, message, created_at) VALUES (?1, ?2, ?3, ?4)",
            rusqlite::params![level, category, message, Utc::now().to_rfc3339()],
        )?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sqlcipher_file_rejects_wrong_key_and_enforces_partial_pair_uniqueness() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("vault.db");
        let key1 = MasterKey::from_bytes([7u8; 32]);
        let key2 = MasterKey::from_bytes([9u8; 32]);

        {
            let db = Database::open_file(&db_path, &key1).unwrap();
            let now = Utc::now().to_rfc3339();
            db.conn()
                .execute(
                    "INSERT INTO raw_workouts (id, ecosystem, origin_record_id, device_id, raw_activity_type, canonical_subtype, title, start_time, end_time, elapsed_duration_sec, active_duration_sec, route_status, ingested_at)
                     VALUES ('w_ios_1','ios','hk-1','apple_watch_ultra_3','running','running','Run','2026-12-30T07:12:00Z','2026-12-30T07:54:15Z',2535,2535,'complete',?1),
                            ('w_and_1','android','hc-1','fitbit_air','running','running','Run','2026-12-30T07:12:00Z','2026-12-30T07:54:15Z',2535,2535,'complete',?1),
                            ('w_and_2','android','hc-2','fitbit_air','walking','walking','Walk','2026-12-30T07:40:00Z','2026-12-30T07:54:00Z',840,840,'none',?1)",
                    [&now],
                )
                .unwrap();

            // Active pair succeeds
            db.conn()
                .execute(
                    "INSERT INTO workout_pairs (id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio, overlap_b_ratio, created_at, updated_at)
                     VALUES ('p1','w_ios_1','w_and_1','auto_matched',0.98,0.98,?1,?1)",
                    [&now],
                )
                .unwrap();

            // Second active pair for same iOS workout must fail partial unique index
            let dup = db.conn().execute(
                "INSERT INTO workout_pairs (id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio, overlap_b_ratio, created_at, updated_at)
                 VALUES ('p2','w_ios_1','w_and_2','manual_paired',0.3,0.9,?1,?1)",
                [&now],
            );
            assert!(dup.is_err());

            // Non-active 'needs_review' candidate can coexist without violating active uniqueness
            db.conn()
                .execute(
                    "INSERT INTO workout_pairs (id, ios_workout_id, android_workout_id, match_status, overlap_a_ratio, overlap_b_ratio, created_at, updated_at)
                     VALUES ('p3','w_ios_1','w_and_2','needs_review',0.3,0.9,?1,?1)",
                    [&now],
                )
                .unwrap();
        }

        // Opening with wrong key must fail
        assert!(Database::open_file(&db_path, &key2).is_err());
        // Opening with original key succeeds
        let db = Database::open_file(&db_path, &key1).unwrap();
        let cnt: i64 = db
            .conn()
            .query_row("SELECT count(*) FROM workout_pairs", [], |r| r.get(0))
            .unwrap();
        assert_eq!(cnt, 2);
    }
}
