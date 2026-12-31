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
use std::fs;
use std::path::{Path, PathBuf};
use zeroize::Zeroizing;

pub const LAUNCH_AGENT_LABEL: &str = "app.pulsebridge.vault";
#[cfg(feature = "keychain")]
const KEYCHAIN_SERVICE: &str = "app.pulsebridge.vault";
#[cfg(feature = "keychain")]
const KEYCHAIN_MASTER_KEY_USER: &str = "master_key";
#[cfg(feature = "keychain")]
const KEYCHAIN_RELAY_TOKEN_USER: &str = "relay_token";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultConfig {
    pub local_port: u16,
    pub relay_url: Option<String>,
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
        .unwrap_or_else(|| "Mac mini · PulseBridge Vault".to_string())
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
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    fs::write(path, content).with_context(|| format!("writing secret file {}", path.display()))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o600))?;
    }
    Ok(())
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
}

impl VaultPaths {
    pub fn new(root: PathBuf) -> Self {
        Self {
            db_path: root.join("pulsebridge.db"),
            config_path: root.join("vault.json"),
            master_key_path: root.join("master.key"),
            relay_token_path: root.join("relay.token"),
            root,
        }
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
        let trimmed = Zeroizing::new(hex_key.trim().to_string());
        let _ = MasterKey::from_hex(&trimmed).context("invalid master recovery key")?;

        #[cfg(feature = "keychain")]
        if self.use_keychain() {
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_MASTER_KEY_USER) {
                if entry.set_password(&trimmed).is_ok() {
                    return Ok(true);
                }
            }
        }

        self.ensure_dir()?;
        write_secret_file(&self.master_key_path, &trimmed)?;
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

        let report = restore_encrypted_vault_backup(backup_dir, &self.db_path, &master_key, force)?;

        // Persist the verified recovery key only after the encrypted database has been restored
        // and verified against the manifest.
        if from_recovery_file {
            self.save_master_key(&hex_key)?;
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
    fn backup_uses_vacuum_into_excludes_plaintext_keys_and_refuses_key_clobber() {
        let dir = tempfile::tempdir().unwrap();
        let paths = VaultPaths::new(dir.path().to_path_buf());
        paths.ensure_dir().unwrap();
        let hex_key = "aa".repeat(32);
        write_secret_file(&paths.master_key_path, &hex_key).unwrap();
        write_secret_file(&paths.relay_token_path, "secret-token").unwrap();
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
            "/Applications/PulseBridge Vault.app/Contents/MacOS/pulsebridge-vault",
        ));
        assert!(plist.contains("app.pulsebridge.vault"));
        assert!(plist.contains("--gui"));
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
}
