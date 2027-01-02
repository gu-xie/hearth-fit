use crate::account::{AccountCredentialStore, AccountLinkService, InMemoryCredentialStore};
use crate::ai_keys::{AiKeyService, AiKeyStore, InMemoryAiKeyStore};
use crate::control_plane::DEFAULT_CONTROL_PLANE_URL;
use crate::reports::Reports;
use anyhow::Result;
use pulsebridge_core::db::{Database, MasterKey};
use pulsebridge_core::e2ee::{generate_token_hex, sha256_hex, E2eeKeypair};
use pulsebridge_core::vault::EncryptedSqlVault;
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use tokio::sync::broadcast;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SseEvent {
    pub event: String,
    pub data: serde_json::Value,
    pub timestamp: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RelayRuntimeStatus {
    pub mode: String, // "local" | "connected" | "connecting" | "reconnecting" | "paused"
    pub relay_url: Option<String>,
    pub latency_ms: Option<u64>,
}

impl Default for RelayRuntimeStatus {
    fn default() -> Self {
        Self {
            mode: "local".to_string(),
            relay_url: None,
            latency_ms: Some(18),
        }
    }
}

/// The write permit excludes new uploads only during the final bundle exchange.
/// During normal operation uploads share the read side and never serialize here.
pub(crate) struct SyncActivity {
    gate: tokio::sync::RwLock<()>,
    last_write: Mutex<tokio::time::Instant>,
}

impl SyncActivity {
    fn new() -> Self {
        Self {
            gate: tokio::sync::RwLock::new(()),
            last_write: Mutex::new(tokio::time::Instant::now()),
        }
    }

    pub(crate) async fn upload(&self) -> Upload<'_> {
        Upload {
            activity: self,
            _permit: self.gate.read().await,
        }
    }

    fn idle(&self) -> Option<tokio::sync::RwLockWriteGuard<'_, ()>> {
        let permit = self.gate.try_write().ok()?;
        let elapsed = self.last_write.lock().ok()?.elapsed();
        (elapsed >= std::time::Duration::from_secs(60)).then_some(permit)
    }
}

pub(crate) struct Upload<'a> {
    activity: &'a SyncActivity,
    _permit: tokio::sync::RwLockReadGuard<'a, ()>,
}

impl Drop for Upload<'_> {
    fn drop(&mut self) {
        if let Ok(mut last) = self.activity.last_write.lock() {
            *last = tokio::time::Instant::now();
        }
    }
}

#[derive(Clone)]
pub struct AppState {
    pub(crate) sync_activity: Arc<SyncActivity>,
    pub(crate) phone_relay: bool,
    pub(crate) index_writer: Option<Arc<tokio::sync::Mutex<Database>>>,
    uploads_since_start: Arc<AtomicUsize>,
    pub(crate) indexing: Arc<AtomicBool>,
    pub db: Arc<Mutex<Database>>,
    pub(crate) replication_db: Arc<Mutex<Database>>,
    pub(crate) cursor_key: crate::replication::CursorKey,
    pub(crate) auth_db: Arc<Mutex<Database>>,
    pub(crate) status_db: Arc<Mutex<Database>>,
    pub(crate) phone_reports: Arc<Reports>,
    pub(crate) trends_reports: Arc<Reports>,
    pub(crate) owner_reports: Arc<Reports>,
    // The web analytics cache tracks PRAGMA data_version on this connection.
    pub dashboard_db: Arc<Mutex<Database>>,
    pub(crate) ingest_gate: Arc<tokio::sync::Semaphore>,
    pub(crate) decode_slots: Arc<tokio::sync::Semaphore>,
    pub vault: Arc<EncryptedSqlVault>,
    pub e2ee: E2eeKeypair,
    pub account: AccountLinkService,
    pub ai_keys: AiKeyService,
    pub owner_token: String,
    owner_token_hash: String,
    pub db_path: Option<PathBuf>,
    pub static_dir: Option<PathBuf>,
    pub events_tx: broadcast::Sender<SseEvent>,
    pub sync_paused: Arc<AtomicBool>,
    pub relay_status: Arc<RwLock<RelayRuntimeStatus>>,
    pub keychain_active: bool,
    pub debug_health_inventory_enabled: bool,
    pub version: String,
}

impl AppState {
    pub(crate) fn checkpoint_after_upload(&self) {
        let Some(writer) = &self.index_writer else {
            return;
        };
        if self.uploads_since_start.fetch_add(1, Ordering::Relaxed) % 4 != 3 {
            return;
        }
        // Take the slot before spawning. Never queue a checkpoint behind the
        // bulk index build or let slow storage accumulate maintenance jobs.
        let Ok(db) = writer.clone().try_lock_owned() else {
            return;
        };
        tokio::task::spawn_blocking(move || {
            // PASSIVE copies only committed frames that active readers no
            // longer need. Busy or incomplete work can wait for another pass.
            let _ = db
                .conn()
                .query_row("PRAGMA wal_checkpoint(PASSIVE)", [], |_| Ok(()));
        });
    }

    pub fn try_update(&self) -> Option<tokio::sync::RwLockWriteGuard<'_, ()>> {
        let permit = self.sync_activity.idle()?;
        if self.indexing.load(Ordering::Acquire)
            || self
                .index_writer
                .as_ref()
                .is_some_and(|writer| writer.try_lock().is_err())
            || self.account.import_in_progress()
        {
            return None;
        }
        Some(permit)
    }

    pub fn new(
        db: Database,
        master_key: &MasterKey,
        db_path: Option<PathBuf>,
        static_dir: Option<PathBuf>,
        keychain_active: bool,
    ) -> Result<Self> {
        let control_plane_url = std::env::var("HEARTHFIT_CONTROL_PLANE_URL")
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| DEFAULT_CONTROL_PLANE_URL.to_string());
        Self::with_account_config(
            db,
            master_key,
            db_path,
            static_dir,
            keychain_active,
            Arc::new(InMemoryCredentialStore::new()),
            control_plane_url,
            "Hearth Fit Vault".to_string(),
            false,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn with_account_config(
        mut db: Database,
        master_key: &MasterKey,
        db_path: Option<PathBuf>,
        static_dir: Option<PathBuf>,
        keychain_active: bool,
        credential_store: Arc<dyn AccountCredentialStore>,
        control_plane_url: String,
        vault_name: String,
        lan_only: bool,
    ) -> Result<Self> {
        let cutover = pulsebridge_reconcile::cutover::enforce_readonly_cutover(&mut db)?;
        if cutover.newly_blocked_outbox_ops > 0 {
            let _ = db.append_audit(
                "info",
                "cutover",
                &format!(
                    "Read-only cutover enforced: blocked {} legacy outbox ops, preserved {} mirror components",
                    cutover.newly_blocked_outbox_ops, cutover.preserved_mirror_components
                ),
            );
        }
        pulsebridge_reconcile::dedupe_bridge::sync_vault_to_dedupe_engine(&mut db)?;

        let index_writer = db
            .index_writer(master_key)?
            .map(|writer| Arc::new(tokio::sync::Mutex::new(writer)));
        if index_writer.is_some() {
            // Keep SQLite's automatic checkpoint as a fallback at 64 MiB
            // with 4 KiB pages. Normal bulk checkpoints use the maintenance
            // connection so the phone doesn't wait for old WAL frames.
            // Neither synchronous mode nor transaction boundaries change.
            db.conn()
                .pragma_update(None, "wal_autocheckpoint", 16_384)?;
        }
        let file = db
            .conn()
            .path()
            .filter(|p| !p.is_empty())
            .map(PathBuf::from);
        let db_arc = Arc::new(Mutex::new(db));
        // File databases already use WAL. Separate, strictly read-only
        // connections let status and dashboard queries see committed data
        // while a phone holds the writer. In-memory demos have no second handle.
        let reader = || -> Result<Arc<Mutex<Database>>> {
            match file.as_deref() {
                Some(path) => Ok(Arc::new(Mutex::new(Database::open_file_readonly(
                    path, master_key,
                )?))),
                None => Ok(db_arc.clone()),
            }
        };
        let auth_db = reader()?;
        let replication_db = reader()?;
        let status_db = reader()?;
        let phone_reports = Reports::new(reader()?);
        // A long feed or sleep read must not occupy the Trends reader.
        let trends_reports = Reports::new(reader()?);
        let owner_reports = Reports::new(reader()?);
        let dashboard_db = reader()?;
        let account_db = reader()?;
        let vault = Arc::new(EncryptedSqlVault::new(db_arc.clone(), master_key)?);

        // Load or create persistent X25519 identity keypair in SQLCipher secret vault.
        let e2ee = if let Some(hex_priv) = vault.get("vault.x25519_priv")? {
            E2eeKeypair::from_secret_hex(hex_priv.as_str())?
        } else {
            let kp = E2eeKeypair::generate();
            vault.set("vault.x25519_priv", &kp.secret_hex())?;
            kp
        };

        // Load or create persistent 256-bit owner admin token (or honor PULSEBRIDGE_OWNER_TOKEN override).
        let owner_token = if let Ok(env_tok) = std::env::var("PULSEBRIDGE_OWNER_TOKEN") {
            let trimmed = env_tok.trim().to_string();
            if !trimmed.is_empty() {
                trimmed
            } else {
                Self::load_or_create_owner_token(&vault)?
            }
        } else {
            Self::load_or_create_owner_token(&vault)?
        };
        let owner_token_hash = sha256_hex(owner_token.as_bytes());
        let version = env!("CARGO_PKG_VERSION").to_string();
        let account = AccountLinkService::new(
            db_arc.clone(),
            vault.clone(),
            e2ee.clone(),
            credential_store,
            control_plane_url,
            vault_name,
            lan_only,
            version.clone(),
        )
        .with_reader(account_db);

        let debug_health_inventory_enabled = match std::env::var("PULSEBRIDGE_DEBUG_HEALTH_VIEW") {
            Ok(raw) => matches!(
                raw.trim().to_ascii_lowercase().as_str(),
                "1" | "true" | "yes" | "on"
            ),
            Err(_) => cfg!(debug_assertions),
        };

        let (events_tx, _) = broadcast::channel(128);
        let ai_keys = AiKeyService::new(Arc::new(InMemoryAiKeyStore::new()));
        Ok(Self {
            sync_activity: Arc::new(SyncActivity::new()),
            phone_relay: false,
            index_writer,
            uploads_since_start: Arc::new(AtomicUsize::new(0)),
            indexing: Arc::new(AtomicBool::new(false)),
            db: db_arc,
            replication_db,
            cursor_key: crate::replication::CursorKey::new(master_key, &e2ee),
            auth_db,
            status_db,
            phone_reports,
            trends_reports,
            owner_reports,
            dashboard_db,
            ingest_gate: Arc::new(tokio::sync::Semaphore::new(1)),
            decode_slots: Arc::new(tokio::sync::Semaphore::new(4)),
            vault,
            e2ee,
            account,
            ai_keys,
            owner_token,
            owner_token_hash,
            db_path,
            static_dir,
            events_tx,
            sync_paused: Arc::new(AtomicBool::new(false)),
            relay_status: Arc::new(RwLock::new(RelayRuntimeStatus::default())),
            keychain_active,
            debug_health_inventory_enabled,
            version,
        })
    }

    pub fn with_debug_health_inventory(mut self, enabled: bool) -> Self {
        self.debug_health_inventory_enabled = enabled;
        self
    }

    pub fn with_ai_key_store(mut self, store: Arc<dyn AiKeyStore>) -> Self {
        self.ai_keys = AiKeyService::new(store);
        self
    }

    fn load_or_create_owner_token(vault: &EncryptedSqlVault) -> Result<String> {
        if let Some(existing) = vault.get("vault.owner_token")? {
            let s = existing.as_str().trim().to_string();
            if !s.is_empty() {
                return Ok(s);
            }
        }
        let fresh = generate_token_hex();
        vault.set("vault.owner_token", &fresh)?;
        Ok(fresh)
    }

    /// Constant-time comparison against the owner token hash.
    pub fn verify_owner_token(&self, candidate: &str) -> bool {
        let cand_hash = sha256_hex(candidate.trim().as_bytes());
        let a = cand_hash.as_bytes();
        let b = self.owner_token_hash.as_bytes();
        if a.len() != b.len() {
            return false;
        }
        let mut diff = 0u8;
        for (&x, &y) in a.iter().zip(b.iter()) {
            diff |= x ^ y;
        }
        diff == 0
    }

    pub fn is_paused(&self) -> bool {
        self.sync_paused.load(Ordering::SeqCst)
    }

    pub fn set_paused(&self, paused: bool) {
        self.sync_paused.store(paused, Ordering::SeqCst);
        self.emit_event(
            "vault_pause_changed",
            serde_json::json!({ "paused": paused }),
        );
    }

    pub fn emit_event(&self, event: &str, data: serde_json::Value) {
        let _ = self.events_tx.send(SseEvent {
            event: event.to_string(),
            data,
            timestamp: chrono::Utc::now().to_rfc3339(),
        });
    }

    pub fn db_size_bytes(&self) -> u64 {
        let Some(ref p) = self.db_path else {
            return 0;
        };
        let base = p.to_string_lossy();
        let mut total = 0u64;
        for candidate in [
            p.clone(),
            PathBuf::from(format!("{base}-wal")),
            PathBuf::from(format!("{base}-shm")),
        ] {
            if let Ok(meta) = std::fs::metadata(candidate) {
                total = total.saturating_add(meta.len());
            }
        }
        total
    }
}

#[cfg(test)]
mod update_tests {
    use super::*;

    #[tokio::test(start_paused = true)]
    async fn maintenance_cannot_block_uploads_or_race_install() {
        let key = MasterKey::from_bytes([84; 32]);
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("synthetic.db");
        let db = Database::open_file(&path, &key).unwrap();
        let state = AppState::new(db, &key, Some(path), None, false).unwrap();
        let writer = state.index_writer.as_ref().unwrap();
        let maintenance = writer.lock().await;
        tokio::time::advance(std::time::Duration::from_secs(61)).await;
        assert!(state.try_update().is_none());
        for _ in 0..8 {
            state.checkpoint_after_upload();
        }
        {
            let db = state.db.try_lock().unwrap();
            db.append_audit("info", "test", "committed").unwrap();
            let fallback: i64 = db
                .conn()
                .query_row("PRAGMA wal_autocheckpoint", [], |r| r.get(0))
                .unwrap();
            assert_eq!(fallback, 16_384);
        }
        drop(maintenance);
        assert!(state.try_update().is_some());
        for _ in 0..4 {
            state.checkpoint_after_upload();
        }
        let reader = writer.lock().await;
        let visible: bool = reader.conn().query_row(
            "SELECT EXISTS(SELECT 1 FROM audit_log WHERE category='test' AND message='committed')",
            [],
            |r| r.get(0),
        ).unwrap();
        assert!(visible);
    }

    #[tokio::test(start_paused = true)]
    async fn updates_wait_for_completed_uploads_and_exclude_new_writes_during_exchange() {
        use tokio::time::{advance, Duration};
        let key = MasterKey::from_bytes([43; 32]);
        let state = AppState::new(
            Database::open_in_memory(&key).unwrap(),
            &key,
            None,
            None,
            false,
        )
        .unwrap();
        let minute = Duration::from_secs(60);
        assert!(state.try_update().is_none());
        advance(minute).await;
        assert!(state.try_update().is_some());
        let upload = state.sync_activity.upload().await;
        advance(minute).await;
        assert!(state.try_update().is_none());
        drop(upload);
        advance(Duration::from_secs(59)).await;
        assert!(state.try_update().is_none());
        advance(Duration::from_secs(1)).await;
        state.indexing.store(true, Ordering::Release);
        assert!(state.try_update().is_none());
        state.indexing.store(false, Ordering::Release);
        let exchange = state.try_update().unwrap();
        assert!(state.sync_activity.gate.try_read().is_err());
        drop(exchange);
        assert!(state.sync_activity.gate.try_read().is_ok());
    }
}
