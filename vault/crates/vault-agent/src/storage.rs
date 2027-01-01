//! Local data directory, agent config, SQLCipher master key & relay token storage
//! (macOS Keychain with `--features keychain`, mode-0600 files otherwise),
//! encrypted-only backups, and LaunchAgent plist helpers.

use anyhow::{Context, Result};
use pulsebridge_core::backup::{
    create_encrypted_vault_backup, restore_encrypted_vault_backup, BackupManifest, RollbackReport,
};
use pulsebridge_core::db::MasterKey;
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use zeroize::Zeroizing;

pub const LAUNCH_AGENT_LABEL: &str = "app.pulsebridge.vault";
#[cfg(feature = "keychain")]
const KEYCHAIN_SERVICE: &str = "app.pulsebridge.vault";
#[cfg(feature = "keychain")]
const KEYCHAIN_MASTER_KEY_USER: &str = "master_key";
#[cfg(feature = "keychain")]
const KEYCHAIN_RELAY_TOKEN_USER: &str = "relay_token";
#[cfg(feature = "keychain")]
const KEYCHAIN_ACCOUNT_LINK_TOKEN_USER: &str = "account_link_token";
#[cfg(feature = "keychain")]
const KEYCHAIN_AI_KEY_USER_PREFIX: &str = "ai_provider_key:";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultConfig {
    pub local_port: u16,
    pub relay_url: Option<String>,
    #[serde(default)]
    pub control_plane_url: Option<String>,
    #[serde(default)]
    pub lan_only: bool,
    pub device_name: String,
    #[serde(default = "default_theme")]
    pub theme: String,
}

fn default_theme() -> String {
    "dark".to_string()
}

impl Default for VaultConfig {
    fn default() -> Self {
        Self {
            local_port: 8787,
            relay_url: None,
            control_plane_url: None,
            lan_only: false,
            device_name: default_device_name(),
            theme: default_theme(),
        }
    }
}

pub fn default_device_name() -> String {
    std::env::var("HOSTNAME")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Hearth Fit Vault".to_string())
}

pub fn default_data_dir() -> PathBuf {
    if cfg!(target_os = "macos") {
        if let Ok(home) = std::env::var("HOME") {
            return PathBuf::from(home)
                .join("Library")
                .join("Application Support")
                .join("PulseBridgeVault");
        }
    } else if let Ok(xdg) = std::env::var("XDG_DATA_HOME") {
        return PathBuf::from(xdg).join("pulsebridge-vault");
    } else if let Ok(home) = std::env::var("HOME") {
        return PathBuf::from(home)
            .join(".local")
            .join("share")
            .join("pulsebridge-vault");
    }
    PathBuf::from(".pulsebridge-vault")
}

pub fn launch_agent_plist_path() -> Option<PathBuf> {
    if !cfg!(target_os = "macos") {
        return None;
    }
    let home = std::env::var_os("HOME")?;
    Some(
        PathBuf::from(home)
            .join("Library")
            .join("LaunchAgents")
            .join(format!("{LAUNCH_AGENT_LABEL}.plist")),
    )
}

fn write_secret_file(path: &Path, content: &str) -> Result<()> {
    write_secret_file_with_options(path, content, true)
}

fn write_secret_file_with_options(path: &Path, content: &str, allow_overwrite: bool) -> Result<()> {
    if !allow_overwrite && fs::symlink_metadata(path).is_ok() {
        anyhow::bail!(
            "Existing secret file found at {}; refusing to overwrite without explicit confirmation (--force)",
            path.display()
        );
    }
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let mut nonce = [0u8; 8];
    OsRng.fill_bytes(&mut nonce);
    let staged = path.with_file_name(format!(
        "{}.staging-{}",
        path.file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("secret"),
        hex::encode(nonce)
    ));
    let res = (|| -> Result<()> {
        let mut opts = OpenOptions::new();
        opts.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut f = opts
            .open(&staged)
            .with_context(|| format!("creating 0600 secret file {}", staged.display()))?;
        f.write_all(content.as_bytes())
            .with_context(|| format!("writing secret file {}", staged.display()))?;
        f.sync_all()
            .with_context(|| format!("syncing secret file {}", staged.display()))?;
        drop(f);
        if allow_overwrite {
            fs::rename(&staged, path)
                .with_context(|| format!("committing secret file {}", path.display()))?;
        } else {
            match fs::hard_link(&staged, path) {
                Ok(()) => {}
                Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists => {
                    anyhow::bail!(
                        "Existing secret file found at {}; refusing to overwrite without explicit confirmation (--force)",
                        path.display()
                    );
                }
                Err(err) => {
                    return Err(err).with_context(|| {
                        format!(
                            "committing secret file {} without overwriting",
                            path.display()
                        )
                    });
                }
            }
            fs::remove_file(&staged)
                .with_context(|| format!("removing staging secret file {}", staged.display()))?;
        }
        Ok(())
    })();
    if res.is_err() {
        let _ = fs::remove_file(&staged);
    }
    res
}

pub fn load_recovery_key_file(path: &Path) -> Result<(MasterKey, Zeroizing<String>)> {
    let raw = fs::read_to_string(path)
        .with_context(|| format!("reading recovery key file {}", path.display()))?;
    let trimmed = Zeroizing::new(raw.trim().to_string());
    let key = MasterKey::from_hex(&trimmed)
        .with_context(|| format!("parsing recovery key from {}", path.display()))?;
    Ok((key, trimmed))
}

#[derive(Debug, Clone)]
pub struct VaultBackupOutcome {
    pub backup_dir: PathBuf,
    pub manifest: BackupManifest,
    pub config_copied: bool,
}

#[derive(Debug, Clone)]
pub struct VaultRestoreOutcome {
    pub report: RollbackReport,
    pub config_restored: bool,
}

#[derive(Debug, Clone)]
pub struct VaultPaths {
    pub root: PathBuf,
    pub db_path: PathBuf,
    pub config_path: PathBuf,
    pub master_key_path: PathBuf,
    pub relay_token_path: PathBuf,
    pub account_link_token_path: PathBuf,
}

impl VaultPaths {
    pub fn new(root: PathBuf) -> Self {
        Self {
            db_path: root.join("pulsebridge.db"),
            config_path: root.join("vault.json"),
            master_key_path: root.join("master.key"),
            relay_token_path: root.join("relay.token"),
            account_link_token_path: root.join("account_link.token"),
            root,
        }
    }

    /// Check before opening SQLCipher, which creates the database on first use.
    /// An unlinked local vault is still an existing vault, even with no phones.
    pub fn needs_first_run(&self) -> std::io::Result<bool> {
        self.db_path.try_exists().map(|exists| !exists)
    }

    pub fn ensure_dir(&self) -> Result<()> {
        fs::create_dir_all(&self.root)
            .with_context(|| format!("creating vault dir {}", self.root.display()))
    }

    pub fn load_config(&self) -> Result<VaultConfig> {
        if !self.config_path.exists() {
            return Ok(VaultConfig::default());
        }
        let raw = fs::read_to_string(&self.config_path)?;
        Ok(serde_json::from_str(&raw)?)
    }

    pub fn save_config(&self, cfg: &VaultConfig) -> Result<()> {
        self.ensure_dir()?;
        fs::write(&self.config_path, serde_json::to_string_pretty(cfg)?)?;
        Ok(())
    }

    #[cfg(feature = "keychain")]
    fn use_keychain(&self) -> bool {
        if std::env::var("PULSEBRIDGE_NO_KEYCHAIN").ok().as_deref() == Some("1") {
            return false;
        }
        let default_dir = default_data_dir();
        if self.root == default_dir {
            return true;
        }
        match (fs::canonicalize(&self.root), fs::canonicalize(&default_dir)) {
            (Ok(a), Ok(b)) => a == b,
            _ => false,
        }
    }

    /// Returns `true` if a master key is already persisted for this vault directory (either in
    /// macOS Keychain when enabled for the default data dir, or in `master.key` on disk).
    pub fn has_stored_master_key(&self) -> Result<bool> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            let entry = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_MASTER_KEY_USER)
                .context("initializing macOS Keychain entry for master key")?;
            match entry.get_password() {
                Ok(_) => return Ok(true),
                Err(keyring::Error::NoEntry) => {}
                Err(other) => {
                    anyhow::bail!(
                        "macOS Keychain lookup failed ({other}); refusing to overwrite stored key"
                    );
                }
            }
        }

        Ok(fs::symlink_metadata(&self.master_key_path).is_ok())
    }

    /// Loads an existing master key from macOS Keychain (when enabled for the default data dir)
    /// or `master.key`. Never generates a replacement key.
    pub fn load_existing_master_key(&self) -> Result<(MasterKey, Zeroizing<String>, bool)> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            let entry = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_MASTER_KEY_USER)
                .context("initializing macOS Keychain entry for master key")?;
            match entry.get_password() {
                Ok(existing_hex) => {
                    let key = MasterKey::from_hex(&existing_hex)
                        .context("invalid master key in macOS Keychain")?;
                    return Ok((key, Zeroizing::new(existing_hex.trim().to_string()), true));
                }
                Err(keyring::Error::NoEntry) => {}
                Err(other) => {
                    anyhow::bail!("macOS Keychain lookup failed ({other}); cannot read master key");
                }
            }
        }

        if self.master_key_path.exists() {
            let hex_key = Zeroizing::new(
                fs::read_to_string(&self.master_key_path)?
                    .trim()
                    .to_string(),
            );
            let key = MasterKey::from_hex(&hex_key).with_context(|| {
                format!("invalid master key in {}", self.master_key_path.display())
            })?;
            return Ok((key, hex_key, false));
        }

        anyhow::bail!(
            "No master key found for vault at {}; provide --recovery-key-file PATH or restore your recovery key first",
            self.root.display()
        );
    }

    /// Persists a verified 64-character hex master key to macOS Keychain (when enabled for the
    /// default data dir) or mode-0600 `master.key`.
    pub fn save_master_key(&self, hex_key: &str) -> Result<bool> {
        self.save_master_key_with_options(hex_key, true)
    }

    /// Persists a verified 64-character hex master key to macOS Keychain (when enabled for the
    /// default data dir) or mode-0600 `master.key`, refusing to overwrite an existing stored key
    /// when `allow_overwrite` is `false`.
    pub fn save_master_key_with_options(
        &self,
        hex_key: &str,
        allow_overwrite: bool,
    ) -> Result<bool> {
        let trimmed = Zeroizing::new(hex_key.trim().to_string());
        let _ = MasterKey::from_hex(&trimmed).context("invalid master recovery key")?;

        if !allow_overwrite && self.has_stored_master_key()? {
            anyhow::bail!(
                "Existing stored master key found at {}; refusing to overwrite stored key without explicit confirmation (--force)",
                self.root.display()
            );
        }

        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_MASTER_KEY_USER) {
                if entry.set_password(&trimmed).is_ok() {
                    return Ok(true);
                }
            }
        }

        self.ensure_dir()?;
        write_secret_file_with_options(&self.master_key_path, &trimmed, allow_overwrite)?;
        Ok(false)
    }

    pub fn load_or_create_master_key(&self) -> Result<(MasterKey, Zeroizing<String>, bool)> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            let entry = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_MASTER_KEY_USER)
                .context("initializing macOS Keychain entry for master key")?;
            match entry.get_password() {
                Ok(existing_hex) => {
                    let key = MasterKey::from_hex(&existing_hex)
                        .context("invalid master key in macOS Keychain")?;
                    return Ok((key, Zeroizing::new(existing_hex.trim().to_string()), true));
                }
                Err(keyring::Error::NoEntry) => {
                    // Truly absent from Keychain; proceed safely below.
                }
                Err(other) => {
                    // Never treat transient/locked Keychain errors as missing key — refuse to overwrite!
                    anyhow::bail!(
                        "macOS Keychain lookup failed ({other}); refusing to generate a replacement master key"
                    );
                }
            }
        }

        if self.master_key_path.exists() {
            let hex_key = Zeroizing::new(
                fs::read_to_string(&self.master_key_path)?
                    .trim()
                    .to_string(),
            );
            let key = MasterKey::from_hex(&hex_key)?;
            return Ok((key, hex_key, false));
        }

        // If an encrypted database already exists on disk without any recoverable key,
        // refuse to generate a new key that could clobber the user's Keychain or hide data.
        if self.db_path.exists() {
            anyhow::bail!(
                "Existing encrypted database found at {} but no master key was found; refusing to generate a replacement key. Restore your recovery key first.",
                self.db_path.display()
            );
        }

        let mut bytes = [0u8; 32];
        OsRng.fill_bytes(&mut bytes);
        let hex_key = Zeroizing::new(hex::encode(bytes));
        let key = MasterKey::from_bytes(bytes);

        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_MASTER_KEY_USER) {
                if entry.set_password(&hex_key).is_ok() {
                    return Ok((key, hex_key, true));
                }
            }
        }

        self.ensure_dir()?;
        write_secret_file(&self.master_key_path, &hex_key)?;
        Ok((key, hex_key, false))
    }

    pub fn load_relay_token(&self) -> Result<Option<Zeroizing<String>>> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_RELAY_TOKEN_USER) {
                if let Ok(tok) = entry.get_password() {
                    let trimmed = tok.trim().to_string();
                    if !trimmed.is_empty() {
                        return Ok(Some(Zeroizing::new(trimmed)));
                    }
                }
            }
        }
        if self.relay_token_path.exists() {
            let trimmed = fs::read_to_string(&self.relay_token_path)?
                .trim()
                .to_string();
            if !trimmed.is_empty() {
                return Ok(Some(Zeroizing::new(trimmed)));
            }
        }
        Ok(None)
    }

    pub fn save_relay_token(&self, token: &str) -> Result<()> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_RELAY_TOKEN_USER) {
                if entry.set_password(token).is_ok() {
                    return Ok(());
                }
            }
        }
        self.ensure_dir()?;
        write_secret_file(&self.relay_token_path, token)
    }

    pub fn load_account_link_token(&self) -> Result<Option<Zeroizing<String>>> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            let entry = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_ACCOUNT_LINK_TOKEN_USER)
                .context("initializing macOS Keychain entry for account link token")?;
            match entry.get_password() {
                Ok(tok) => {
                    let trimmed = tok.trim().to_string();
                    if !trimmed.is_empty() {
                        return Ok(Some(Zeroizing::new(trimmed)));
                    }
                }
                Err(keyring::Error::NoEntry) => {}
                Err(other) => {
                    tracing::warn!(error = %other, "macOS Keychain lookup failed for account link token");
                }
            }
        }
        if self.account_link_token_path.exists() {
            let trimmed = fs::read_to_string(&self.account_link_token_path)?
                .trim()
                .to_string();
            if !trimmed.is_empty() {
                return Ok(Some(Zeroizing::new(trimmed)));
            }
        }
        Ok(None)
    }

    /// Stores the one-time control-plane vault link credential in macOS Keychain when enabled
    /// for the default data dir, or in mode-0600 `account_link.token` otherwise.
    /// Returns `true` if stored in macOS Keychain.
    pub fn save_account_link_token(&self, token: &str) -> Result<bool> {
        let trimmed = Zeroizing::new(token.trim().to_string());
        if trimmed.is_empty() {
            anyhow::bail!("account link token must not be empty");
        }
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) =
                keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_ACCOUNT_LINK_TOKEN_USER)
            {
                if entry.set_password(&trimmed).is_ok() {
                    if self.account_link_token_path.exists() {
                        let _ = fs::remove_file(&self.account_link_token_path);
                    }
                    return Ok(true);
                }
            }
        }
        self.ensure_dir()?;
        write_secret_file(&self.account_link_token_path, &trimmed)?;
        Ok(false)
    }

    pub fn delete_account_link_token(&self) -> Result<()> {
        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) =
                keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_ACCOUNT_LINK_TOKEN_USER)
            {
                match entry.delete_credential() {
                    Ok(()) | Err(keyring::Error::NoEntry) => {}
                    Err(other) => {
                        tracing::warn!(error = %other, "failed to delete account link token from macOS Keychain");
                    }
                }
            }
        }
        if self.account_link_token_path.exists() {
            fs::remove_file(&self.account_link_token_path).with_context(|| {
                format!(
                    "removing account link token file {}",
                    self.account_link_token_path.display()
                )
            })?;
        }
        Ok(())
    }
}

impl pulsebridge_server::account::AccountCredentialStore for VaultPaths {
    fn load_account_link_token(&self) -> Result<Option<Zeroizing<String>>> {
        VaultPaths::load_account_link_token(self)
    }

    fn save_account_link_token(&self, token: &str) -> Result<bool> {
        VaultPaths::save_account_link_token(self, token)
    }

    fn delete_account_link_token(&self) -> Result<()> {
        VaultPaths::delete_account_link_token(self)
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct StoredAiKeyMetaEntry {
    configured: bool,
    #[serde(default)]
    last4: Option<String>,
    #[serde(default)]
    updated_at: Option<String>,
    revision: u64,
    #[serde(default)]
    stored_in_keychain: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct StoredAiKeysManifest {
    revision_seq: u64,
    #[serde(default)]
    providers: std::collections::BTreeMap<String, StoredAiKeyMetaEntry>,
}

/// Persistent AI provider key store backed by macOS Keychain (`--features keychain` on default
/// data dir) or mode-0600 files outside SQLCipher (`<root>/ai_keys/<provider>.key`).
/// Strictly excluded from SQLCipher, encrypted vault backups, JSON exports, and logs.
pub struct VaultAiKeyStore {
    paths: VaultPaths,
    lock: std::sync::Mutex<()>,
}

impl VaultAiKeyStore {
    pub fn new(paths: VaultPaths) -> Self {
        Self {
            paths,
            lock: std::sync::Mutex::new(()),
        }
    }

    fn meta_path(&self) -> PathBuf {
        self.paths.root.join("ai_keys_meta.json")
    }

    fn secret_file_path(&self, provider: &str) -> PathBuf {
        self.paths.root.join("ai_keys").join(format!("{provider}.key"))
    }

    fn load_manifest(&self) -> Result<StoredAiKeysManifest> {
        let path = self.meta_path();
        if !path.exists() {
            return Ok(StoredAiKeysManifest::default());
        }
        let raw = fs::read_to_string(&path)
            .with_context(|| format!("reading AI key metadata {}", path.display()))?;
        Ok(serde_json::from_str(&raw)?)
    }

    fn save_manifest(&self, manifest: &StoredAiKeysManifest) -> Result<()> {
        self.paths.ensure_dir()?;
        let raw = serde_json::to_string_pretty(manifest)?;
        write_secret_file(&self.meta_path(), &raw)
    }

    fn load_secret(&self, provider: &str) -> Result<Option<(Zeroizing<String>, bool)>> {
        #[cfg(feature = "keychain")]
        if self.paths.use_keychain() {
            let user = format!("{KEYCHAIN_AI_KEY_USER_PREFIX}{provider}");
            let entry = keyring::Entry::new(KEYCHAIN_SERVICE, &user)
                .context("initializing macOS Keychain entry for AI provider key")?;
            match entry.get_password() {
                Ok(val) => {
                    let trimmed = val.trim().to_string();
                    if !trimmed.is_empty() {
                        return Ok(Some((Zeroizing::new(trimmed), true)));
                    }
                }
                Err(keyring::Error::NoEntry) => {}
                Err(other) => {
                    anyhow::bail!("macOS Keychain lookup failed for AI provider key ({other})");
                }
            }
        }

        let path = self.secret_file_path(provider);
        if path.exists() {
            let raw = fs::read_to_string(&path)
                .with_context(|| format!("reading AI provider key file {}", path.display()))?;
            let trimmed = raw.trim().to_string();
            if !trimmed.is_empty() {
                return Ok(Some((Zeroizing::new(trimmed), false)));
            }
        }
        Ok(None)
    }

    fn store_secret(&self, provider: &str, api_key: &str) -> Result<bool> {
        #[cfg(feature = "keychain")]
        if self.paths.use_keychain() {
            let user = format!("{KEYCHAIN_AI_KEY_USER_PREFIX}{provider}");
            let entry = keyring::Entry::new(KEYCHAIN_SERVICE, &user)
                .context("initializing macOS Keychain entry for AI provider key")?;
            entry
                .set_password(api_key)
                .context("writing AI provider key to macOS Keychain")?;
            let file_path = self.secret_file_path(provider);
            if file_path.exists() {
                let _ = Self::wipe_and_remove_file(&file_path);
            }
            return Ok(true);
        }

        self.paths.ensure_dir()?;
        let path = self.secret_file_path(provider);
        write_secret_file(&path, api_key)?;
        Ok(false)
    }

    fn delete_secret(&self, provider: &str) -> Result<()> {
        #[cfg(feature = "keychain")]
        if self.paths.use_keychain() {
            let user = format!("{KEYCHAIN_AI_KEY_USER_PREFIX}{provider}");
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, &user) {
                match entry.delete_credential() {
                    Ok(()) | Err(keyring::Error::NoEntry) => {}
                    Err(other) => {
                        tracing::warn!(error = %other, "failed to delete AI provider key from macOS Keychain");
                    }
                }
            }
        }

        let path = self.secret_file_path(provider);
        if path.exists() {
            Self::wipe_and_remove_file(&path)?;
        }
        Ok(())
    }

    fn wipe_and_remove_file(path: &Path) -> Result<()> {
        if let Ok(meta) = fs::metadata(path) {
            let len = (meta.len() as usize).min(64 * 1024);
            if len > 0 {
                if let Ok(mut f) = OpenOptions::new().write(true).open(path) {
                    let _ = f.write_all(&vec![0u8; len]);
                    let _ = f.sync_all();
                }
            }
        }
        fs::remove_file(path)
            .with_context(|| format!("removing AI provider key file {}", path.display()))?;
        Ok(())
    }

    fn build_metadata(
        provider: &str,
        entry: Option<&StoredAiKeyMetaEntry>,
        secret_present: bool,
        in_keychain: bool,
    ) -> pulsebridge_server::ai_keys::AiKeyMetadata {
        match entry {
            Some(e) if e.configured && secret_present => {
                pulsebridge_server::ai_keys::AiKeyMetadata {
                    provider: provider.to_string(),
                    display_name: pulsebridge_server::ai_keys::provider_display_name(provider),
                    configured: true,
                    last4: e.last4.clone(),
                    updated_at: e.updated_at.clone(),
                    revision: e.revision,
                    stored_in_keychain: in_keychain || e.stored_in_keychain,
                }
            }
            Some(e) => pulsebridge_server::ai_keys::AiKeyMetadata::unconfigured(
                provider,
                e.revision,
                e.updated_at.clone(),
            ),
            None => pulsebridge_server::ai_keys::AiKeyMetadata::unconfigured(provider, 0, None),
        }
    }
}

impl pulsebridge_server::ai_keys::AiKeyStore for VaultAiKeyStore {
    fn list_metadata(&self) -> Result<Vec<pulsebridge_server::ai_keys::AiKeyMetadata>> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| anyhow::anyhow!("AI key store lock poisoned"))?;
        let manifest = self.load_manifest()?;
        let mut providers: std::collections::BTreeSet<String> =
            manifest.providers.keys().cloned().collect();
        providers.insert(pulsebridge_server::ai_keys::DEFAULT_AI_PROVIDER.to_string());

        let mut out = Vec::with_capacity(providers.len());
        for provider in providers {
            let entry = manifest.providers.get(&provider);
            let configured = entry.is_some_and(|e| e.configured);
            let meta = if configured {
                let loaded = self.load_secret(&provider)?;
                let (present, in_kc) = match loaded {
                    Some((_, kc)) => (true, kc),
                    None => (false, false),
                };
                Self::build_metadata(&provider, entry, present, in_kc)
            } else {
                Self::build_metadata(&provider, entry, false, false)
            };
            out.push(meta);
        }
        Ok(out)
    }

    fn list_secrets(&self) -> Result<Vec<pulsebridge_server::ai_keys::AiKeySecretRecord>> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| anyhow::anyhow!("AI key store lock poisoned"))?;
        let manifest = self.load_manifest()?;
        let mut providers: std::collections::BTreeSet<String> =
            manifest.providers.keys().cloned().collect();
        providers.insert(pulsebridge_server::ai_keys::DEFAULT_AI_PROVIDER.to_string());

        let mut out = Vec::with_capacity(providers.len());
        for provider in providers {
            let entry = manifest.providers.get(&provider);
            let loaded = if entry.is_some_and(|e| e.configured) {
                self.load_secret(&provider)?
            } else {
                None
            };
            let (api_key, in_kc) = match loaded {
                Some((k, kc)) => (Some(k), kc),
                None => (None, false),
            };
            let metadata = Self::build_metadata(&provider, entry, api_key.is_some(), in_kc);
            out.push(pulsebridge_server::ai_keys::AiKeySecretRecord { metadata, api_key });
        }
        Ok(out)
    }

    fn get_secret(&self, provider: &str) -> Result<pulsebridge_server::ai_keys::AiKeySecretRecord> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| anyhow::anyhow!("AI key store lock poisoned"))?;
        let manifest = self.load_manifest()?;
        let entry = manifest.providers.get(provider);
        let loaded = if entry.is_some_and(|e| e.configured) {
            self.load_secret(provider)?
        } else {
            None
        };
        let (api_key, in_kc) = match loaded {
            Some((k, kc)) => (Some(k), kc),
            None => (None, false),
        };
        let metadata = Self::build_metadata(provider, entry, api_key.is_some(), in_kc);
        Ok(pulsebridge_server::ai_keys::AiKeySecretRecord { metadata, api_key })
    }

    fn save_key(
        &self,
        provider: &str,
        api_key: &str,
        if_absent: bool,
    ) -> Result<pulsebridge_server::ai_keys::AiKeySaveOutcome> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| anyhow::anyhow!("AI key store lock poisoned"))?;
        let mut manifest = self.load_manifest()?;

        if if_absent {
            if let Some(entry) = manifest.providers.get(provider) {
                if entry.configured {
                    if let Some((existing_key, in_kc)) = self.load_secret(provider)? {
                        let metadata = Self::build_metadata(provider, Some(entry), true, in_kc);
                        return Ok(pulsebridge_server::ai_keys::AiKeySaveOutcome::VaultWins(
                            pulsebridge_server::ai_keys::AiKeySecretRecord {
                                metadata,
                                api_key: Some(existing_key),
                            },
                        ));
                    }
                }
            }
        }

        let stored_in_keychain = self.store_secret(provider, api_key)?;
        manifest.revision_seq = manifest.revision_seq.saturating_add(1);
        let rev = manifest.revision_seq;
        let now = chrono::Utc::now().to_rfc3339();
        let last4 = pulsebridge_server::ai_keys::key_last4(api_key);
        let entry = StoredAiKeyMetaEntry {
            configured: true,
            last4: Some(last4.clone()),
            updated_at: Some(now.clone()),
            revision: rev,
            stored_in_keychain,
        };
        manifest.providers.insert(provider.to_string(), entry.clone());
        self.save_manifest(&manifest)?;

        let metadata = Self::build_metadata(provider, Some(&entry), true, stored_in_keychain);
        Ok(pulsebridge_server::ai_keys::AiKeySaveOutcome::Stored(
            pulsebridge_server::ai_keys::AiKeySecretRecord {
                metadata,
                api_key: Some(Zeroizing::new(api_key.to_string())),
            },
        ))
    }

    fn delete_key(&self, provider: &str) -> Result<pulsebridge_server::ai_keys::AiKeyMetadata> {
        let _guard = self
            .lock
            .lock()
            .map_err(|_| anyhow::anyhow!("AI key store lock poisoned"))?;
        self.delete_secret(provider)?;
        let mut manifest = self.load_manifest()?;
        manifest.revision_seq = manifest.revision_seq.saturating_add(1);
        let rev = manifest.revision_seq;
        let now = chrono::Utc::now().to_rfc3339();
        let entry = StoredAiKeyMetaEntry {
            configured: false,
            last4: None,
            updated_at: Some(now.clone()),
            revision: rev,
            stored_in_keychain: false,
        };
        manifest.providers.insert(provider.to_string(), entry);
        self.save_manifest(&manifest)?;
        Ok(pulsebridge_server::ai_keys::AiKeyMetadata::unconfigured(
            provider,
            rev,
            Some(now),
        ))
    }
}

impl VaultPaths {

    /// Creates a verified encrypted vault backup (`pulsebridge.db` + `backup_manifest.json`, plus
    /// optional `vault.json` if present) using `pulsebridge_core::backup::create_encrypted_vault_backup`.
    /// Refuses backing up into the live vault directory and strictly excludes plaintext `master.key`
    /// and `relay.token`.
    pub fn backup_encrypted_vault(&self, dest_dir: &Path) -> Result<VaultBackupOutcome> {
        fs::create_dir_all(dest_dir)?;
        let canon_src = fs::canonicalize(&self.root)
            .with_context(|| format!("canonicalizing source vault dir {}", self.root.display()))?;
        let canon_dst = fs::canonicalize(dest_dir)
            .with_context(|| format!("canonicalizing backup destination {}", dest_dir.display()))?;
        if canon_src == canon_dst {
            anyhow::bail!(
                "Backup destination {} resolves to the live Vault directory; refusing to overwrite live database",
                dest_dir.display()
            );
        }

        let (master_key, _, _) = self.load_existing_master_key()?;
        let manifest = create_encrypted_vault_backup(&self.db_path, &master_key, &canon_dst)?;
        let config_copied = if self.config_path.exists() {
            fs::copy(&self.config_path, canon_dst.join("vault.json"))
                .with_context(|| format!("copying vault.json into {}", canon_dst.display()))?;
            true
        } else {
            false
        };
        Ok(VaultBackupOutcome {
            backup_dir: dest_dir.to_path_buf(),
            manifest,
            config_copied,
        })
    }

    /// Creates a transactionally consistent encrypted SQLCipher backup (`pulsebridge.db` +
    /// `backup_manifest.json` + optional `vault.json`), refusing to write into the live vault
    /// directory and strictly excluding plaintext `master.key` and `relay.token`.
    pub fn backup_encrypted_data(&self, dest_dir: &Path) -> Result<PathBuf> {
        let outcome = self.backup_encrypted_vault(dest_dir)?;
        Ok(outcome.backup_dir)
    }

    /// Restores a verified encrypted vault backup onto `self.root` (creating `--data-dir` if
    /// needed). Fail-closed: validates the backup manifest, SHA-256 digests, master key, and
    /// table digests before creating or overwriting `pulsebridge.db`, `master.key`, or
    /// `vault.json`. Refuses to overwrite an existing database unless `force` is `true`.
    pub fn restore_encrypted_vault(
        &self,
        backup_dir: &Path,
        recovery_key_file: Option<&Path>,
        force: bool,
    ) -> Result<VaultRestoreOutcome> {
        if !backup_dir.exists() {
            anyhow::bail!("Backup directory does not exist: {}", backup_dir.display());
        }
        if self.root.exists() {
            let canon_dst = fs::canonicalize(&self.root).with_context(|| {
                format!("canonicalizing target vault dir {}", self.root.display())
            })?;
            let canon_bak = fs::canonicalize(backup_dir)
                .with_context(|| format!("canonicalizing backup dir {}", backup_dir.display()))?;
            if canon_dst == canon_bak {
                anyhow::bail!(
                    "Restore destination {} resolves to the backup directory; refusing in-place restore",
                    self.root.display()
                );
            }
        }

        let (master_key, hex_key, from_recovery_file) = match recovery_key_file {
            Some(key_file) => {
                let (key, hex) = load_recovery_key_file(key_file)?;
                (key, hex, true)
            }
            None => {
                let (key, hex, _) = self.load_existing_master_key()?;
                (key, hex, false)
            }
        };

        // Never overwrite an existing stored master key on recovery-key restore without explicit
        // confirmation (`force == true`), even if `pulsebridge.db` does not exist yet.
        if from_recovery_file && !force && self.has_stored_master_key()? {
            anyhow::bail!(
                "Existing stored master key found at {}; refusing to overwrite stored key without explicit confirmation (--force)",
                self.root.display()
            );
        }

        let report = restore_encrypted_vault_backup(backup_dir, &self.db_path, &master_key, force)?;

        // Persist the verified recovery key only after the encrypted database has been restored
        // and verified against the manifest.
        if from_recovery_file {
            self.save_master_key_with_options(&hex_key, force)?;
        }

        let backup_config = backup_dir.join("vault.json");
        let config_restored = if backup_config.exists() && (!self.config_path.exists() || force) {
            self.ensure_dir()?;
            fs::copy(&backup_config, &self.config_path).with_context(|| {
                format!(
                    "restoring vault.json from {} to {}",
                    backup_config.display(),
                    self.config_path.display()
                )
            })?;
            true
        } else {
            false
        };

        Ok(VaultRestoreOutcome {
            report,
            config_restored,
        })
    }
}

pub fn render_launch_agent_plist(exe_path: &Path) -> String {
    let escaped = exe_path
        .to_string_lossy()
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;");
    format!(
        r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>{LAUNCH_AGENT_LABEL}</string>
  <key>ProgramArguments</key>
  <array>
    <string>{escaped}</string>
    <string>--gui</string>
  </array>
  <key>RunAtLoad</key>
  <true/>
</dict>
</plist>
"#
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn first_run_is_per_database_and_never_resets_an_existing_vault() {
        let dir = tempfile::tempdir().unwrap();
        let paths = VaultPaths::new(dir.path().to_path_buf());
        paths.ensure_dir().unwrap();
        assert!(paths.needs_first_run().unwrap());
        let key = MasterKey::from_hex(&"aa".repeat(32)).unwrap();
        let db = pulsebridge_core::db::Database::open_file(&paths.db_path, &key).unwrap();
        db.conn()
            .execute(
                "INSERT INTO devices (id, ecosystem, device_tier, display_name, created_at)
                 VALUES ('paired', 'ios', 'phone', 'Test phone', CURRENT_TIMESTAMP)",
                [],
            )
            .unwrap();
        drop(db);
        assert!(!paths.needs_first_run().unwrap());
        let db = pulsebridge_core::db::Database::open_file(&paths.db_path, &key).unwrap();
        let count: i64 = db
            .conn()
            .query_row("SELECT COUNT(*) FROM devices WHERE id = 'paired'", [], |r| r.get(0))
            .unwrap();
        assert_eq!(count, 1);
    }

    #[test]
    fn backup_uses_vacuum_into_excludes_plaintext_keys_and_refuses_key_clobber() {
        let dir = tempfile::tempdir().unwrap();
        let paths = VaultPaths::new(dir.path().to_path_buf());
        paths.ensure_dir().unwrap();
        let hex_key = "aa".repeat(32);
        write_secret_file(&paths.master_key_path, &hex_key).unwrap();
        write_secret_file(&paths.relay_token_path, "secret-token").unwrap();
        paths.save_account_link_token("account-link-secret-token").unwrap();
        let key = MasterKey::from_hex(&hex_key).unwrap();
        {
            let db = pulsebridge_core::db::Database::open_file(&paths.db_path, &key).unwrap();
            db.append_audit("ok", "test", "hello backup").unwrap();
        }
        paths.save_config(&VaultConfig::default()).unwrap();

        let bak = tempfile::tempdir().unwrap();
        paths.backup_encrypted_data(bak.path()).unwrap();
        assert!(bak.path().join("pulsebridge.db").exists());
        assert!(bak.path().join("backup_manifest.json").exists());
        assert!(bak.path().join("vault.json").exists());
        assert!(!bak.path().join("master.key").exists());
        assert!(!bak.path().join("relay.token").exists());
        assert!(!bak.path().join("account_link.token").exists());

        // Backing up into the live Vault directory MUST fail without altering or deleting live DB contents!
        assert!(paths.backup_encrypted_data(dir.path()).is_err());
        assert!(paths.db_path.exists());
        {
            let reopened = pulsebridge_core::db::Database::open_file(&paths.db_path, &key).unwrap();
            let msg: String = reopened
                .conn()
                .query_row(
                    "SELECT message FROM audit_log ORDER BY id DESC LIMIT 1",
                    [],
                    |r| r.get(0),
                )
                .unwrap();
            assert_eq!(msg, "hello backup");
        }

        // Deleting master.key while pulsebridge.db exists MUST fail loudly instead of generating a new key!
        fs::remove_file(&paths.master_key_path).unwrap();
        assert!(paths.load_or_create_master_key().is_err());

        let plist = render_launch_agent_plist(Path::new(
            "/Applications/Hearth Fit Vault.app/Contents/MacOS/pulsebridge-vault",
        ));
        assert!(plist.contains("app.pulsebridge.vault"));
        assert!(plist.contains("--gui"));
    }

    #[test]
    fn preserves_legacy_identifiers_and_data_dir_after_display_rename() {
        assert_eq!(LAUNCH_AGENT_LABEL, "app.pulsebridge.vault");
        #[cfg(feature = "keychain")]
        {
            assert_eq!(KEYCHAIN_SERVICE, "app.pulsebridge.vault");
            assert_eq!(KEYCHAIN_MASTER_KEY_USER, "master_key");
            assert_eq!(KEYCHAIN_RELAY_TOKEN_USER, "relay_token");
        }
        let dir = default_data_dir();
        if cfg!(target_os = "macos") {
            assert_eq!(
                dir.file_name().and_then(|s| s.to_str()),
                Some("PulseBridgeVault")
            );
        }
    }

    #[test]
    fn custom_data_dir_never_uses_global_keychain() {
        let dir = tempfile::tempdir().unwrap();
        let paths = VaultPaths::new(dir.path().to_path_buf());
        let hex_key = "bb".repeat(32);

        let used_keychain = paths.save_master_key(&hex_key).unwrap();
        assert!(!used_keychain);
        assert!(paths.master_key_path.exists());

        let (_, loaded_hex, loaded_from_keychain) = paths.load_existing_master_key().unwrap();
        assert!(!loaded_from_keychain);
        assert_eq!(loaded_hex.as_str(), hex_key);

        let (_, created_hex, created_from_keychain) = paths.load_or_create_master_key().unwrap();
        assert!(!created_from_keychain);
        assert_eq!(created_hex.as_str(), hex_key);

        #[cfg(feature = "keychain")]
        assert!(!paths.use_keychain());
    }

    #[test]
    fn recovery_key_restore_refuses_to_overwrite_existing_stored_key_without_force() {
        let tmp = tempfile::tempdir().unwrap();
        let src_paths = VaultPaths::new(tmp.path().join("src"));
        let bak_dir = tmp.path().join("backup");
        let target_paths = VaultPaths::new(tmp.path().join("target_with_key_only"));
        let recovery_key_file = tmp.path().join("recovery.key");
        let wrong_key_file = tmp.path().join("wrong.key");

        let backup_key_hex = "11".repeat(32);
        let existing_key_hex = "22".repeat(32);
        let wrong_key_hex = "33".repeat(32);

        // Seed source vault and take an encrypted backup.
        src_paths.ensure_dir().unwrap();
        write_secret_file(&src_paths.master_key_path, &backup_key_hex).unwrap();
        let backup_key = MasterKey::from_hex(&backup_key_hex).unwrap();
        {
            let db =
                pulsebridge_core::db::Database::open_file(&src_paths.db_path, &backup_key).unwrap();
            db.append_audit("ok", "test", "synthetic backup marker")
                .unwrap();
        }
        src_paths.backup_encrypted_vault(&bak_dir).unwrap();
        fs::write(&recovery_key_file, format!("{backup_key_hex}\n")).unwrap();
        fs::write(&wrong_key_file, format!("{wrong_key_hex}\n")).unwrap();

        // Prepare target directory containing ONLY an existing stored master.key (no pulsebridge.db).
        target_paths.ensure_dir().unwrap();
        write_secret_file(&target_paths.master_key_path, &existing_key_hex).unwrap();
        assert!(!target_paths.db_path.exists());
        assert!(target_paths.has_stored_master_key().unwrap());

        // 1. Recovery-key restore without `force` MUST fail closed, preserving existing master.key
        //    and NOT creating pulsebridge.db.
        let err = target_paths
            .restore_encrypted_vault(&bak_dir, Some(&recovery_key_file), false)
            .expect_err("must refuse overwriting existing stored key without force");
        assert!(
            err.to_string().contains("Existing stored master key"),
            "unexpected error: {err}"
        );
        assert_eq!(
            fs::read_to_string(&target_paths.master_key_path)
                .unwrap()
                .trim(),
            existing_key_hex
        );
        assert!(!target_paths.db_path.exists());

        // 2. Even when `force == true`, a WRONG recovery key MUST fail closed before overwriting
        //    the stored master.key!
        assert!(target_paths
            .restore_encrypted_vault(&bak_dir, Some(&wrong_key_file), true)
            .is_err());
        assert_eq!(
            fs::read_to_string(&target_paths.master_key_path)
                .unwrap()
                .trim(),
            existing_key_hex
        );
        assert!(!target_paths.db_path.exists());

        // 3. With explicit confirmation (`force == true`) and the valid recovery key, restore
        //    succeeds, updates master.key with 0600 permissions, and unlocks the restored DB.
        target_paths
            .restore_encrypted_vault(&bak_dir, Some(&recovery_key_file), true)
            .expect("forced recovery-key restore should succeed");
        assert!(target_paths.db_path.exists());
        assert_eq!(
            fs::read_to_string(&target_paths.master_key_path)
                .unwrap()
                .trim(),
            backup_key_hex
        );
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&target_paths.master_key_path)
                .unwrap()
                .permissions()
                .mode()
                & 0o777;
            assert_eq!(mode, 0o600);
        }
        let reopened =
            pulsebridge_core::db::Database::open_file(&target_paths.db_path, &backup_key).unwrap();
        let marker: String = reopened
            .conn()
            .query_row(
                "SELECT message FROM audit_log ORDER BY id DESC LIMIT 1",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(marker, "synthetic backup marker");
    }
}
