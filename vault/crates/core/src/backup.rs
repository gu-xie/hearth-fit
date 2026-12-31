//! Encrypted pre-migration backup and fail-closed atomic rollback for Vault SQLCipher databases
//! and phone training/review export snapshots.

use crate::db::{Database, MasterKey};
use anyhow::{bail, Context, Result};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use chrono::Utc;
use hkdf::Hkdf;
use rand::rngs::OsRng;
use rand::RngCore;
use rusqlite::types::ValueRef;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};
use zeroize::{Zeroize, ZeroizeOnDrop};

const BACKUP_FORMAT_VERSION: u32 = 1;
const BACKUP_HKDF_INFO: &[u8] = b"pulsebridge-migration-backup-v1";
const XCHACHA_NONCE_LEN: usize = 24;
const MANIFEST_FILENAME: &str = "backup_manifest.json";
const BACKUP_DB_FILENAME: &str = "pulsebridge.db";

#[derive(Zeroize, ZeroizeOnDrop)]
struct BackupSubkey([u8; 32]);

impl BackupSubkey {
    fn derive(master_key: &MasterKey) -> Result<Self> {
        let hk = Hkdf::<Sha256>::new(None, master_key.as_bytes());
        let mut okm = [0u8; 32];
        hk.expand(BACKUP_HKDF_INFO, &mut okm)
            .map_err(|_| anyhow::anyhow!("HKDF expansion failed for backup subkey"))?;
        Ok(Self(okm))
    }

    fn cipher(&self) -> XChaCha20Poly1305 {
        XChaCha20Poly1305::new((&self.0).into())
    }
}

/// Deterministic structural and field-level digest of a single SQLite table.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TableDigest {
    pub row_count: i64,
    pub rows_sha256: String,
}

/// Deterministic pre-migration snapshot of the Vault SQLCipher database state.
/// Contains only schema metadata, row counts, and SHA-256 digests — never plaintext health data.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct VaultStateSnapshot {
    pub schema_version: i64,
    pub tables: BTreeMap<String, TableDigest>,
}

/// Specification of a phone export snapshot (training log or imported reviews file) to seal
/// into the encrypted migration backup.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PhoneSnapshotSpec {
    pub id: String,
    pub platform: String,
    pub kind: String,
    pub source_path: PathBuf,
}

/// Metadata recorded in `backup_manifest.json` for a single encrypted phone snapshot.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SealedPhoneSnapshot {
    pub id: String,
    pub platform: String,
    pub kind: String,
    pub original_path: PathBuf,
    pub encrypted_rel_path: String,
    pub plaintext_bytes: u64,
    pub plaintext_sha256: String,
    pub ciphertext_sha256: String,
}

/// Manifest stored in `backup_dir/backup_manifest.json`.
/// Never contains plaintext keys or unencrypted health data.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BackupManifest {
    pub format_version: u32,
    pub created_at: String,
    pub db_filename: String,
    pub db_file_sha256: String,
    pub pre_migration_state: VaultStateSnapshot,
    pub phone_snapshots: Vec<SealedPhoneSnapshot>,
}

/// Verification report returned after a successful rollback.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RollbackReport {
    pub restored_schema_version: i64,
    pub verified_tables: usize,
    pub restored_phone_snapshots: usize,
    pub restored_state: VaultStateSnapshot,
}

/// Captures the exact schema version, table inventory, row counts, and deterministic field-level
/// SHA-256 digests of every user table in `db`.
pub fn capture_vault_state_snapshot(db: &Database) -> Result<VaultStateSnapshot> {
    let schema_version = db.schema_version()?;
    let mut table_names: Vec<String> = Vec::new();
    {
        let mut stmt = db.conn().prepare(
            "SELECT name FROM sqlite_master
             WHERE type = 'table' AND name NOT LIKE 'sqlite_%'
             ORDER BY name ASC",
        )?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
        for row in rows {
            table_names.push(row?);
        }
    }

    let mut tables = BTreeMap::new();
    for table in table_names {
        let digest = compute_table_digest(db, &table)?;
        tables.insert(table, digest);
    }

    Ok(VaultStateSnapshot {
        schema_version,
        tables,
    })
}

fn quote_ident(ident: &str) -> String {
    format!("\"{}\"", ident.replace('"', "\"\""))
}

fn compute_table_digest(db: &Database, table: &str) -> Result<TableDigest> {
    let qtable = quote_ident(table);
    let mut columns: Vec<String> = Vec::new();
    {
        let mut stmt = db.conn().prepare(&format!("PRAGMA table_info({qtable})"))?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(1))?;
        for col in rows {
            columns.push(col?);
        }
    }

    let col_list = columns
        .iter()
        .map(|c| quote_ident(c))
        .collect::<Vec<_>>()
        .join(", ");
    let query = format!("SELECT {col_list} FROM {qtable}");
    let mut stmt = db.conn().prepare(&query)?;
    let col_count = columns.len();

    let mut encoded_rows: Vec<Vec<u8>> = Vec::new();
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let mut buf = Vec::new();
        for idx in 0..col_count {
            match row.get_ref(idx)? {
                ValueRef::Null => buf.push(b'N'),
                ValueRef::Integer(i) => {
                    buf.push(b'I');
                    buf.extend_from_slice(&i.to_be_bytes());
                }
                ValueRef::Real(f) => {
                    buf.push(b'R');
                    // Normalize -0.0 to +0.0 for deterministic hashing.
                    let normalized = if f == 0.0 { 0.0f64 } else { f };
                    buf.extend_from_slice(&normalized.to_bits().to_be_bytes());
                }
                ValueRef::Text(t) => {
                    buf.push(b'T');
                    buf.extend_from_slice(&(t.len() as u64).to_be_bytes());
                    buf.extend_from_slice(t);
                }
                ValueRef::Blob(b) => {
                    buf.push(b'B');
                    buf.extend_from_slice(&(b.len() as u64).to_be_bytes());
                    buf.extend_from_slice(b);
                }
            }
            buf.push(0xFF);
        }
        encoded_rows.push(buf);
    }

    // Sort lexicographically so physical SQLite B-tree/VACUUM ordering never alters the digest.
    encoded_rows.sort();

    let mut hasher = Sha256::new();
    hasher.update(b"table:");
    hasher.update(table.as_bytes());
    hasher.update(b"|cols:");
    for col in &columns {
        hasher.update((col.len() as u64).to_be_bytes());
        hasher.update(col.as_bytes());
    }
    hasher.update((encoded_rows.len() as u64).to_be_bytes());
    for row_bytes in &encoded_rows {
        hasher.update((row_bytes.len() as u64).to_be_bytes());
        hasher.update(row_bytes);
    }

    Ok(TableDigest {
        row_count: encoded_rows.len() as i64,
        rows_sha256: hex::encode(hasher.finalize()),
    })
}

fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex::encode(hasher.finalize())
}

fn validate_snapshot_id(id: &str) -> Result<()> {
    if id.is_empty()
        || id.len() > 80
        || !id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
    {
        bail!("invalid backup snapshot id '{id}': must be 1..=80 ASCII [A-Za-z0-9_-] characters");
    }
    Ok(())
}

fn build_snapshot_aad(id: &str, platform: &str, kind: &str, plaintext_sha256: &str) -> Vec<u8> {
    format!("hearthfit-backup-v1|{id}|{platform}|{kind}|{plaintext_sha256}").into_bytes()
}

fn unique_staging_suffix() -> String {
    let mut rand_bytes = [0u8; 8];
    OsRng.fill_bytes(&mut rand_bytes);
    format!("{}-{}", std::process::id(), hex::encode(rand_bytes))
}

fn write_file_atomic(target: &Path, bytes: &[u8], secret_mode: bool) -> Result<()> {
    if let Some(parent) = target.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .with_context(|| format!("creating parent dir {}", parent.display()))?;
        }
    }
    let staged = target.with_file_name(format!(
        "{}.staging-{}",
        target
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("file"),
        unique_staging_suffix()
    ));
    let write_res = (|| -> Result<()> {
        fs::write(&staged, bytes)
            .with_context(|| format!("writing staging file {}", staged.display()))?;
        #[cfg(unix)]
        if secret_mode {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&staged, fs::Permissions::from_mode(0o600))?;
        }
        fs::rename(&staged, target)
            .with_context(|| format!("atomically replacing {}", target.display()))?;
        Ok(())
    })();
    if write_res.is_err() {
        let _ = fs::remove_file(&staged);
    }
    write_res
}

fn verify_sqlite_integrity(db: &Database) -> Result<()> {
    let check: String = db
        .conn()
        .query_row("PRAGMA integrity_check;", [], |r| r.get(0))
        .context("running PRAGMA integrity_check")?;
    if check != "ok" {
        bail!("SQLCipher integrity_check failed: {check}");
    }
    Ok(())
}

/// Creates a verified, encrypted pre-migration backup of the live SQLCipher database (via
/// `VACUUM INTO` + `PRAGMA integrity_check`, without auto-migrating its schema) and seals all
/// provided phone export snapshots using HKDF-SHA256 + XChaCha20-Poly1305 with AAD binding.
///
/// Refuses to write into the live database directory and never copies plaintext keys or
/// unencrypted health data.
pub fn create_encrypted_migration_backup(
    live_db_path: &Path,
    master_key: &MasterKey,
    backup_dir: &Path,
    phone_snapshots: &[PhoneSnapshotSpec],
) -> Result<BackupManifest> {
    if !live_db_path.exists() {
        bail!(
            "live SQLCipher database does not exist at {}",
            live_db_path.display()
        );
    }
    let live_parent = match live_db_path.parent() {
        Some(p) if !p.as_os_str().is_empty() => p,
        _ => Path::new("."),
    };
    fs::create_dir_all(backup_dir)
        .with_context(|| format!("creating backup directory {}", backup_dir.display()))?;

    let canon_live_dir = fs::canonicalize(live_parent)
        .with_context(|| format!("canonicalizing live db dir {}", live_parent.display()))?;
    let canon_backup_dir = fs::canonicalize(backup_dir)
        .with_context(|| format!("canonicalizing backup dir {}", backup_dir.display()))?;
    if canon_live_dir == canon_backup_dir {
        bail!(
            "backup destination {} resolves to the live database directory; refusing to overwrite live database",
            backup_dir.display()
        );
    }

    // Open live DB without applying any schema migrations so pre-migration schema version is preserved.
    let live_db = Database::open_file_up_to_version(live_db_path, master_key, 0)
        .context("opening live SQLCipher database for pre-migration backup")?;
    verify_sqlite_integrity(&live_db)?;
    let pre_migration_state = capture_vault_state_snapshot(&live_db)?;

    // Snapshot SQLCipher DB transactionally via VACUUM INTO.
    let backup_db_path = canon_backup_dir.join(BACKUP_DB_FILENAME);
    let staged_db_path = canon_backup_dir.join(format!(
        "{BACKUP_DB_FILENAME}.staging-{}",
        unique_staging_suffix()
    ));
    let escaped = staged_db_path.to_string_lossy().replace('\'', "''");
    if let Err(err) = live_db
        .conn()
        .execute_batch(&format!("VACUUM INTO '{escaped}';"))
        .context("creating encrypted SQLCipher snapshot via VACUUM INTO")
    {
        let _ = fs::remove_file(&staged_db_path);
        return Err(err);
    }

    // Verify staged SQLCipher snapshot read-only with master_key before moving into place
    // so the backup file is never mutated or given WAL/SHM sidecars.
    let verify_res = (|| -> Result<()> {
        let verify_db = Database::open_file_readonly(&staged_db_path, master_key)
            .context("verifying staged encrypted SQLCipher backup")?;
        verify_sqlite_integrity(&verify_db)?;
        let backup_state = capture_vault_state_snapshot(&verify_db)?;
        if backup_state != pre_migration_state {
            bail!(
                "backup SQLCipher state digest mismatch (expected schema v{}, got v{})",
                pre_migration_state.schema_version,
                backup_state.schema_version
            );
        }
        Ok(())
    })();
    if let Err(err) = verify_res {
        let _ = fs::remove_file(&staged_db_path);
        return Err(err);
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(&staged_db_path, fs::Permissions::from_mode(0o600))?;
    }
    fs::rename(&staged_db_path, &backup_db_path)
        .context("atomically committing encrypted SQLCipher backup")?;

    let db_bytes = fs::read(&backup_db_path)
        .with_context(|| format!("reading committed backup db {}", backup_db_path.display()))?;
    let db_file_sha256 = sha256_hex(&db_bytes);

    // Seal phone export snapshots with HKDF-derived subkey + XChaCha20-Poly1305.
    let subkey = BackupSubkey::derive(master_key)?;
    let cipher = subkey.cipher();
    let snapshots_dir = canon_backup_dir.join("snapshots");
    if !phone_snapshots.is_empty() {
        fs::create_dir_all(&snapshots_dir)?;
    }

    let mut seen_ids = BTreeSet::new();
    let mut sealed_entries = Vec::with_capacity(phone_snapshots.len());
    for spec in phone_snapshots {
        validate_snapshot_id(&spec.id)?;
        if !seen_ids.insert(spec.id.clone()) {
            bail!("duplicate phone snapshot id in backup request: {}", spec.id);
        }
        if !spec.source_path.exists() {
            bail!(
                "phone snapshot source file not found: {}",
                spec.source_path.display()
            );
        }
        let plaintext = fs::read(&spec.source_path).with_context(|| {
            format!(
                "reading phone snapshot source {}",
                spec.source_path.display()
            )
        })?;
        let plaintext_sha256 = sha256_hex(&plaintext);
        let aad = build_snapshot_aad(&spec.id, &spec.platform, &spec.kind, &plaintext_sha256);

        let mut nonce_bytes = [0u8; XCHACHA_NONCE_LEN];
        OsRng.fill_bytes(&mut nonce_bytes);
        let ciphertext = cipher
            .encrypt(
                XNonce::from_slice(&nonce_bytes),
                Payload {
                    msg: &plaintext,
                    aad: &aad,
                },
            )
            .map_err(|_| anyhow::anyhow!("encrypting phone snapshot '{}'", spec.id))?;

        let mut sealed_blob = Vec::with_capacity(XCHACHA_NONCE_LEN + ciphertext.len());
        sealed_blob.extend_from_slice(&nonce_bytes);
        sealed_blob.extend_from_slice(&ciphertext);
        let ciphertext_sha256 = sha256_hex(&sealed_blob);

        let rel_path = format!("snapshots/{}.enc", spec.id);
        let out_path = canon_backup_dir.join(&rel_path);
        write_file_atomic(&out_path, &sealed_blob, true)?;

        sealed_entries.push(SealedPhoneSnapshot {
            id: spec.id.clone(),
            platform: spec.platform.clone(),
            kind: spec.kind.clone(),
            original_path: spec.source_path.clone(),
            encrypted_rel_path: rel_path,
            plaintext_bytes: plaintext.len() as u64,
            plaintext_sha256,
            ciphertext_sha256,
        });
    }

    let manifest = BackupManifest {
        format_version: BACKUP_FORMAT_VERSION,
        created_at: Utc::now().to_rfc3339(),
        db_filename: BACKUP_DB_FILENAME.to_string(),
        db_file_sha256,
        pre_migration_state,
        phone_snapshots: sealed_entries,
    };
    let manifest_json = serde_json::to_vec_pretty(&manifest)?;
    write_file_atomic(
        &canon_backup_dir.join(MANIFEST_FILENAME),
        &manifest_json,
        true,
    )?;

    Ok(manifest)
}

/// Creates a verified, encrypted vault backup (`pulsebridge.db` + `backup_manifest.json` with
/// `0600` permissions on Unix) for clean-vault restore.
///
/// Strictly excludes plaintext keys (`master.key`, `relay.token`) and refuses to write into the
/// live database directory.
pub fn create_encrypted_vault_backup(
    live_db_path: &Path,
    master_key: &MasterKey,
    backup_dir: &Path,
) -> Result<BackupManifest> {
    create_encrypted_migration_backup(live_db_path, master_key, backup_dir, &[])
}

/// Restores an encrypted vault backup created by [`create_encrypted_vault_backup`] onto
/// `target_db_path` (typically a brand-new clean vault directory).
///
/// Strictly fail-closed:
/// - Refuses to overwrite an existing database at `target_db_path` unless `allow_overwrite` is
///   `true`.
/// - Validates `backup_manifest.json`, verifies the encrypted SQLCipher database SHA-256,
///   master key, `PRAGMA integrity_check`, and per-table SHA-256 digests BEFORE creating or
///   modifying `target_db_path`.
/// - Verifies that the restored database opens cleanly with `master_key` and matches every
///   table digest recorded in the manifest.
pub fn restore_encrypted_vault_backup(
    backup_dir: &Path,
    target_db_path: &Path,
    master_key: &MasterKey,
    allow_overwrite: bool,
) -> Result<RollbackReport> {
    if !allow_overwrite && target_db_path.exists() {
        bail!(
            "target vault database already exists at {}; refusing to overwrite without allow_overwrite=true",
            target_db_path.display()
        );
    }

    let report = restore_encrypted_migration_backup(backup_dir, target_db_path, master_key, None)?;

    // Double-check the restored database opens cleanly read-only with master_key and matches the
    // manifest state without leaving extra sidecar files behind.
    let verified_db = Database::open_file_readonly(target_db_path, master_key)
        .context("verifying restored vault SQLCipher database opens cleanly with master key")?;
    verify_sqlite_integrity(&verified_db)?;
    let verified_state = capture_vault_state_snapshot(&verified_db)?;
    if verified_state != report.restored_state {
        bail!("restored vault database state changed during post-restore verification");
    }

    Ok(report)
}

/// Restores a previously created encrypted migration backup back to `live_db_path` and all phone
/// snapshot locations.
///
/// Strictly fail-closed: validates the manifest, verifies the SQLCipher backup's key, integrity,
/// and exact pre-migration state digests, and decrypts/verifies EVERY sealed phone snapshot in
/// memory BEFORE mutating the live database or any phone file. Cleans stale `-wal`/`-shm`
/// sidecars after atomic replacement and verifies the restored state end-to-end.
pub fn restore_encrypted_migration_backup(
    backup_dir: &Path,
    live_db_path: &Path,
    master_key: &MasterKey,
    phone_restore_overrides: Option<&BTreeMap<String, PathBuf>>,
) -> Result<RollbackReport> {
    let manifest_path = backup_dir.join(MANIFEST_FILENAME);
    let manifest_raw = fs::read(&manifest_path)
        .with_context(|| format!("reading backup manifest {}", manifest_path.display()))?;
    let manifest: BackupManifest =
        serde_json::from_slice(&manifest_raw).context("parsing backup_manifest.json")?;
    if manifest.format_version != BACKUP_FORMAT_VERSION {
        bail!(
            "unsupported backup manifest format_version: {}",
            manifest.format_version
        );
    }

    // 1. Validate backup SQLCipher DB file integrity, key, and exact state snapshot BEFORE mutating live files.
    let backup_db_path = backup_dir.join(&manifest.db_filename);
    let backup_db_bytes = fs::read(&backup_db_path)
        .with_context(|| format!("reading backup database {}", backup_db_path.display()))?;
    let actual_db_sha = sha256_hex(&backup_db_bytes);
    if actual_db_sha != manifest.db_file_sha256 {
        bail!(
            "backup SQLCipher database digest mismatch (expected {}, got {})",
            manifest.db_file_sha256,
            actual_db_sha
        );
    }
    {
        let backup_db = Database::open_file_readonly(&backup_db_path, master_key)
            .context("opening encrypted backup SQLCipher database with master key")?;
        verify_sqlite_integrity(&backup_db)?;
        let verified_state = capture_vault_state_snapshot(&backup_db)?;
        if verified_state != manifest.pre_migration_state {
            bail!(
                "backup SQLCipher state mismatch against manifest (expected schema v{}, got v{})",
                manifest.pre_migration_state.schema_version,
                verified_state.schema_version
            );
        }
    }

    // 2. Decrypt and verify ALL sealed phone snapshots in memory BEFORE any live mutation.
    let subkey = BackupSubkey::derive(master_key)?;
    let cipher = subkey.cipher();
    let mut verified_phones: Vec<(PathBuf, Vec<u8>, String)> =
        Vec::with_capacity(manifest.phone_snapshots.len());
    for snap in &manifest.phone_snapshots {
        validate_snapshot_id(&snap.id)?;
        let enc_path = backup_dir.join(&snap.encrypted_rel_path);
        let sealed_blob = fs::read(&enc_path)
            .with_context(|| format!("reading sealed phone snapshot {}", enc_path.display()))?;
        let actual_ct_sha = sha256_hex(&sealed_blob);
        if actual_ct_sha != snap.ciphertext_sha256 {
            bail!(
                "sealed phone snapshot '{}' ciphertext digest mismatch",
                snap.id
            );
        }
        if sealed_blob.len() < XCHACHA_NONCE_LEN {
            bail!("sealed phone snapshot '{}' is truncated", snap.id);
        }
        let (nonce_bytes, ciphertext) = sealed_blob.split_at(XCHACHA_NONCE_LEN);
        let aad = build_snapshot_aad(&snap.id, &snap.platform, &snap.kind, &snap.plaintext_sha256);
        let plaintext = cipher
            .decrypt(
                XNonce::from_slice(nonce_bytes),
                Payload {
                    msg: ciphertext,
                    aad: &aad,
                },
            )
            .map_err(|_| {
                anyhow::anyhow!(
                    "failed to decrypt/authenticate sealed phone snapshot '{}' (wrong key or tampered ciphertext)",
                    snap.id
                )
            })?;
        if plaintext.len() as u64 != snap.plaintext_bytes {
            bail!(
                "decrypted phone snapshot '{}' byte length mismatch (expected {}, got {})",
                snap.id,
                snap.plaintext_bytes,
                plaintext.len()
            );
        }
        let actual_pt_sha = sha256_hex(&plaintext);
        if actual_pt_sha != snap.plaintext_sha256 {
            bail!(
                "decrypted phone snapshot '{}' plaintext digest mismatch",
                snap.id
            );
        }
        let target_path = phone_restore_overrides
            .and_then(|m| m.get(&snap.id))
            .cloned()
            .unwrap_or_else(|| snap.original_path.clone());
        verified_phones.push((target_path, plaintext, snap.plaintext_sha256.clone()));
    }

    // 3. Atomically replace live SQLCipher DB and remove stale WAL/SHM sidecar files.
    write_file_atomic(live_db_path, &backup_db_bytes, true)?;
    remove_sqlite_sidecars(live_db_path)?;

    // 4. Atomically restore every verified phone snapshot.
    for (target_path, plaintext, _) in &verified_phones {
        write_file_atomic(target_path, plaintext, false)?;
    }

    // 5. Re-open live DB at its pre-migration schema version (no auto-migrate) and verify exact restoration.
    let restored_db = Database::open_file_up_to_version(live_db_path, master_key, 0)
        .context("re-opening restored SQLCipher database for post-rollback verification")?;
    verify_sqlite_integrity(&restored_db)?;
    let restored_state = capture_vault_state_snapshot(&restored_db)?;
    if restored_state != manifest.pre_migration_state {
        bail!(
            "post-rollback verification failed: restored state does not match pre-migration manifest"
        );
    }

    for (target_path, _, expected_sha) in &verified_phones {
        let on_disk = fs::read(target_path).with_context(|| {
            format!(
                "verifying restored phone snapshot {}",
                target_path.display()
            )
        })?;
        let actual_sha = sha256_hex(&on_disk);
        if &actual_sha != expected_sha {
            bail!(
                "post-rollback phone snapshot '{}' digest mismatch after restore",
                target_path.display()
            );
        }
    }

    Ok(RollbackReport {
        restored_schema_version: restored_state.schema_version,
        verified_tables: restored_state.tables.len(),
        restored_phone_snapshots: verified_phones.len(),
        restored_state,
    })
}

fn remove_sqlite_sidecars(db_path: &Path) -> Result<()> {
    let base = db_path.as_os_str().to_os_string();
    for suffix in ["-wal", "-shm"] {
        let mut sidecar = base.clone();
        sidecar.push(suffix);
        let sidecar_path = PathBuf::from(sidecar);
        if sidecar_path.exists() {
            fs::remove_file(&sidecar_path).with_context(|| {
                format!("removing stale SQLite sidecar {}", sidecar_path.display())
            })?;
        }
    }
    Ok(())
}
