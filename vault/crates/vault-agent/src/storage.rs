//! Local data directory, agent config, SQLCipher master key & relay token storage
//! (macOS Keychain with `--features keychain`, mode-0600 files otherwise),
//! encrypted-only backups, and LaunchAgent plist helpers.

use anyhow::{Context, Result};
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
    fn use_keychain() -> bool {
        std::env::var("PULSEBRIDGE_NO_KEYCHAIN").ok().as_deref() != Some("1")
    }

    pub fn load_or_create_master_key(&self) -> Result<(MasterKey, Zeroizing<String>, bool)> {
        #[cfg(feature = "keychain")]
        if Self::use_keychain() {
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
            let hex_key =
                Zeroizing::new(fs::read_to_string(&self.master_key_path)?.trim().to_string());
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
        if Self::use_keychain() {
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
        if Self::use_keychain() {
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
            let trimmed = fs::read_to_string(&self.relay_token_path)?.trim().to_string();
            if !trimmed.is_empty() {
                return Ok(Some(Zeroizing::new(trimmed)));
            }
        }
        Ok(None)
    }

    pub fn save_relay_token(&self, token: &str) -> Result<()> {
        #[cfg(feature = "keychain")]
        if Self::use_keychain() {
            if let Ok(entry) = keyring::Entry::new(KEYCHAIN_SERVICE, KEYCHAIN_RELAY_TOKEN_USER) {
                if entry.set_password(token).is_ok() {
                    return Ok(());
                }
            }
        }
        self.ensure_dir()?;
        write_secret_file(&self.relay_token_path, token)
    }

    /// Creates a transactionally consistent encrypted SQLCipher snapshot via `VACUUM INTO`
    /// (safe even while WAL transactions are active, H10), refuses backing up into the live vault directory,
    /// writes to a staging file, verifies `PRAGMA integrity_check` with `master_key`, and atomically renames into place.
    /// Never copies plaintext `master.key` or `relay.token`.
    pub fn backup_encrypted_data(&self, dest_dir: &Path) -> Result<PathBuf> {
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

        let (master_key, _, _) = self.load_or_create_master_key()?;
        let backup_db = canon_dst.join("pulsebridge.db");
        if self.db_path.exists() {
            let db = pulsebridge_core::db::Database::open_file(&self.db_path, &master_key)
                .context("opening source SQLCipher database for consistent backup")?;
            let staged_db = canon_dst.join(format!("pulsebridge.db.staging-{}", std::process::id()));
            if staged_db.exists() {
                fs::remove_file(&staged_db)?;
            }
            let escaped = staged_db.to_string_lossy().replace('\'', "''");
            if let Err(e) = db
                .conn()
                .execute_batch(&format!("VACUUM INTO '{escaped}';"))
                .context("creating transactionally consistent SQLCipher snapshot via VACUUM INTO")
            {
                let _ = fs::remove_file(&staged_db);
                return Err(e);
            }
            // Verify restoration immediately using the master key before replacing any existing backup
            let verify_res = (|| -> Result<()> {
                let verify = pulsebridge_core::db::Database::open_file(&staged_db, &master_key)
                    .context("verifying encrypted backup integrity")?;
                let check: String = verify
                    .conn()
                    .query_row("PRAGMA integrity_check;", [], |r| r.get(0))?;
                if check != "ok" {
                    anyhow::bail!("backup SQLCipher integrity_check failed: {check}");
                }
                Ok(())
            })();
            if let Err(e) = verify_res {
                let _ = fs::remove_file(&staged_db);
                return Err(e);
            }
            fs::rename(&staged_db, &backup_db)
                .context("atomically replacing destination backup after verification")?;
        }
        if self.config_path.exists() {
            fs::copy(&self.config_path, canon_dst.join("vault.json"))?;
        }
        Ok(dest_dir.to_path_buf())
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
                .query_row("SELECT message FROM audit_log ORDER BY id DESC LIMIT 1", [], |r| r.get(0))
                .unwrap();
            assert_eq!(msg, "hello backup");
        }

        // Deleting master.key while pulsebridge.db exists MUST fail loudly instead of generating a new key!
        fs::remove_file(&paths.master_key_path).unwrap();
        assert!(paths.load_or_create_master_key().is_err());

        let plist = render_launch_agent_plist(Path::new("/Applications/PulseBridge Vault.app/Contents/MacOS/pulsebridge-vault"));
        assert!(plist.contains("app.pulsebridge.vault"));
        assert!(plist.contains("--gui"));
    }
}
