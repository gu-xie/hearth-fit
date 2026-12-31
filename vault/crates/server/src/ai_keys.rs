//! Mac Vault AI provider credential storage and validation (issue #90).
//!
//! Source of truth for AI provider keys (Gemini now; schema supports additional
//! providers). Keys live strictly in the macOS Keychain (or mode-0600 files when
//! Keychain is disabled in custom `--data-dir` / test runs) and NEVER enter the
//! SQLCipher database, encrypted backups, JSON exports, account control plane, or logs.

use anyhow::{anyhow, Result};
use chrono::Utc;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fmt;
use std::sync::{Arc, RwLock};
use thiserror::Error;
use zeroize::Zeroizing;

pub const DEFAULT_AI_PROVIDER: &str = "gemini";
pub const MIN_AI_API_KEY_BYTES: usize = 20;
pub const MAX_AI_API_KEY_BYTES: usize = 512;

#[derive(Debug, Error)]
pub enum AiKeyError {
    #[error("Invalid AI provider identifier: {0}")]
    InvalidProvider(String),
    #[error("Invalid AI API key: must be {MIN_AI_API_KEY_BYTES}-{MAX_AI_API_KEY_BYTES} printable non-whitespace ASCII characters")]
    InvalidApiKey,
    #[error("AI key store error: {0}")]
    Store(#[from] anyhow::Error),
}

/// Safe public display metadata for an AI provider credential.
/// NEVER contains the raw API key. Safe for the Mac Vault UI, web dashboard,
/// phones, and SSE change notifications.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AiKeyMetadata {
    pub provider: String,
    pub display_name: String,
    pub configured: bool,
    #[serde(default)]
    pub last4: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    pub revision: u64,
    #[serde(default)]
    pub stored_in_keychain: bool,
}

impl AiKeyMetadata {
    pub fn unconfigured(provider: &str, revision: u64, updated_at: Option<String>) -> Self {
        Self {
            provider: provider.to_string(),
            display_name: provider_display_name(provider),
            configured: false,
            last4: None,
            updated_at,
            revision,
            stored_in_keychain: false,
        }
    }
}

/// Full provider record including optional secret key material.
/// Used ONLY inside the mandatory sender-authenticated E2EE v2 device sync channel.
/// Custom `Debug` always redacts `api_key`.
#[derive(Clone)]
pub struct AiKeySecretRecord {
    pub metadata: AiKeyMetadata,
    pub api_key: Option<Zeroizing<String>>,
}

impl fmt::Debug for AiKeySecretRecord {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("AiKeySecretRecord")
            .field("metadata", &self.metadata)
            .field(
                "api_key",
                &self.api_key.as_ref().map(|_| "[REDACTED]"),
            )
            .finish()
    }
}

/// Outcome of `save_key(..., if_absent)`:
/// - `Stored`: vault stored the provided key (either overwrite or vault had none).
/// - `VaultWins`: `if_absent` was true and vault already had a key, so the vault's existing
///   key is returned untouched and the phone should replace/delete its local copy.
#[derive(Debug, Clone)]
pub enum AiKeySaveOutcome {
    Stored(AiKeySecretRecord),
    VaultWins(AiKeySecretRecord),
}

pub fn normalize_provider(raw: &str) -> std::result::Result<String, AiKeyError> {
    let normalized = raw.trim().to_ascii_lowercase();
    if normalized.is_empty() || normalized.len() > 32 {
        return Err(AiKeyError::InvalidProvider(raw.to_string()));
    }
    let bytes = normalized.as_bytes();
    if !bytes[0].is_ascii_alphanumeric() {
        return Err(AiKeyError::InvalidProvider(raw.to_string()));
    }
    if !bytes
        .iter()
        .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || *b == b'_' || *b == b'-')
    {
        return Err(AiKeyError::InvalidProvider(raw.to_string()));
    }
    Ok(normalized)
}

pub fn validate_api_key(raw: &str) -> std::result::Result<Zeroizing<String>, AiKeyError> {
    let trimmed = Zeroizing::new(raw.trim().to_string());
    let len = trimmed.len();
    if !(MIN_AI_API_KEY_BYTES..=MAX_AI_API_KEY_BYTES).contains(&len) {
        return Err(AiKeyError::InvalidApiKey);
    }
    if !trimmed.bytes().all(|b| (33..=126).contains(&b)) {
        return Err(AiKeyError::InvalidApiKey);
    }
    Ok(trimmed)
}

pub fn key_last4(validated_key: &str) -> String {
    let len = validated_key.len();
    validated_key[len.saturating_sub(4)..].to_string()
}

pub fn provider_display_name(provider: &str) -> String {
    match provider {
        "gemini" => "Google Gemini".to_string(),
        "openai" => "OpenAI".to_string(),
        "anthropic" => "Anthropic".to_string(),
        other => other.to_string(),
    }
}

/// Persistence abstraction for AI provider keys.
/// Production Mac Vault implements this via macOS Keychain (`VaultAiKeyStore`);
/// unit/integration tests use `InMemoryAiKeyStore` or a temp-dir `VaultAiKeyStore`.
pub trait AiKeyStore: Send + Sync {
    fn list_metadata(&self) -> Result<Vec<AiKeyMetadata>>;
    fn list_secrets(&self) -> Result<Vec<AiKeySecretRecord>>;
    fn get_secret(&self, provider: &str) -> Result<AiKeySecretRecord>;
    fn save_key(
        &self,
        provider: &str,
        api_key: &str,
        if_absent: bool,
    ) -> Result<AiKeySaveOutcome>;
    fn delete_key(&self, provider: &str) -> Result<AiKeyMetadata>;
}

#[derive(Default)]
struct InMemoryState {
    revision_seq: u64,
    entries: BTreeMap<String, AiKeySecretRecord>,
}

/// In-memory `AiKeyStore` for tests and ephemeral demo vaults.
#[derive(Default)]
pub struct InMemoryAiKeyStore {
    inner: RwLock<InMemoryState>,
}

impl InMemoryAiKeyStore {
    pub fn new() -> Self {
        Self::default()
    }
}

impl AiKeyStore for InMemoryAiKeyStore {
    fn list_metadata(&self) -> Result<Vec<AiKeyMetadata>> {
        let guard = self
            .inner
            .read()
            .map_err(|_| anyhow!("AI key store lock poisoned"))?;
        let mut out = Vec::new();
        if !guard.entries.contains_key(DEFAULT_AI_PROVIDER) {
            out.push(AiKeyMetadata::unconfigured(DEFAULT_AI_PROVIDER, 0, None));
        }
        for rec in guard.entries.values() {
            out.push(rec.metadata.clone());
        }
        out.sort_by(|a, b| a.provider.cmp(&b.provider));
        Ok(out)
    }

    fn list_secrets(&self) -> Result<Vec<AiKeySecretRecord>> {
        let guard = self
            .inner
            .read()
            .map_err(|_| anyhow!("AI key store lock poisoned"))?;
        let mut out = Vec::new();
        if !guard.entries.contains_key(DEFAULT_AI_PROVIDER) {
            out.push(AiKeySecretRecord {
                metadata: AiKeyMetadata::unconfigured(DEFAULT_AI_PROVIDER, 0, None),
                api_key: None,
            });
        }
        for rec in guard.entries.values() {
            out.push(rec.clone());
        }
        out.sort_by(|a, b| a.metadata.provider.cmp(&b.metadata.provider));
        Ok(out)
    }

    fn get_secret(&self, provider: &str) -> Result<AiKeySecretRecord> {
        let guard = self
            .inner
            .read()
            .map_err(|_| anyhow!("AI key store lock poisoned"))?;
        if let Some(existing) = guard.entries.get(provider) {
            return Ok(existing.clone());
        }
        Ok(AiKeySecretRecord {
            metadata: AiKeyMetadata::unconfigured(provider, 0, None),
            api_key: None,
        })
    }

    fn save_key(
        &self,
        provider: &str,
        api_key: &str,
        if_absent: bool,
    ) -> Result<AiKeySaveOutcome> {
        let mut guard = self
            .inner
            .write()
            .map_err(|_| anyhow!("AI key store lock poisoned"))?;

        if if_absent {
            if let Some(existing) = guard.entries.get(provider) {
                if existing.metadata.configured && existing.api_key.is_some() {
                    return Ok(AiKeySaveOutcome::VaultWins(existing.clone()));
                }
            }
        }

        guard.revision_seq = guard.revision_seq.saturating_add(1);
        let rev = guard.revision_seq;
        let now = Utc::now().to_rfc3339();
        let last4 = key_last4(api_key);
        let record = AiKeySecretRecord {
            metadata: AiKeyMetadata {
                provider: provider.to_string(),
                display_name: provider_display_name(provider),
                configured: true,
                last4: Some(last4),
                updated_at: Some(now),
                revision: rev,
                stored_in_keychain: false,
            },
            api_key: Some(Zeroizing::new(api_key.to_string())),
        };
        guard.entries.insert(provider.to_string(), record.clone());
        Ok(AiKeySaveOutcome::Stored(record))
    }

    fn delete_key(&self, provider: &str) -> Result<AiKeyMetadata> {
        let mut guard = self
            .inner
            .write()
            .map_err(|_| anyhow!("AI key store lock poisoned"))?;
        guard.revision_seq = guard.revision_seq.saturating_add(1);
        let rev = guard.revision_seq;
        let now = Utc::now().to_rfc3339();
        let meta = AiKeyMetadata::unconfigured(provider, rev, Some(now));
        guard.entries.insert(
            provider.to_string(),
            AiKeySecretRecord {
                metadata: meta.clone(),
                api_key: None,
            },
        );
        Ok(meta)
    }
}

#[derive(Clone)]
pub struct AiKeyService {
    store: Arc<dyn AiKeyStore>,
}

impl AiKeyService {
    pub fn new(store: Arc<dyn AiKeyStore>) -> Self {
        Self { store }
    }

    pub fn list_metadata(&self) -> std::result::Result<Vec<AiKeyMetadata>, AiKeyError> {
        Ok(self.store.list_metadata()?)
    }

    pub fn list_secrets(&self) -> std::result::Result<Vec<AiKeySecretRecord>, AiKeyError> {
        Ok(self.store.list_secrets()?)
    }

    pub fn get_secret(&self, provider: &str) -> std::result::Result<AiKeySecretRecord, AiKeyError> {
        let norm = normalize_provider(provider)?;
        Ok(self.store.get_secret(&norm)?)
    }

    pub fn save_key(
        &self,
        provider: &str,
        raw_api_key: &str,
        if_absent: bool,
    ) -> std::result::Result<AiKeySaveOutcome, AiKeyError> {
        let norm = normalize_provider(provider)?;
        let validated = validate_api_key(raw_api_key)?;
        Ok(self.store.save_key(&norm, validated.as_str(), if_absent)?)
    }

    pub fn delete_key(&self, provider: &str) -> std::result::Result<AiKeyMetadata, AiKeyError> {
        let norm = normalize_provider(provider)?;
        Ok(self.store.delete_key(&norm)?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_provider_and_api_key_and_redacts_debug() {
        assert_eq!(normalize_provider(" Gemini ").unwrap(), "gemini");
        assert_eq!(normalize_provider("open_ai-2").unwrap(), "open_ai-2");
        assert!(normalize_provider("").is_err());
        assert!(normalize_provider("../etc").is_err());
        assert!(normalize_provider("gemini key").is_err());

        assert!(validate_api_key("short").is_err());
        assert!(validate_api_key("has space in the middle of key 123456").is_err());
        let ok = validate_api_key("  FAKE_TEST_GEMINI_KEY_000000001234  ").unwrap();
        assert_eq!(ok.as_str(), "FAKE_TEST_GEMINI_KEY_000000001234");
        assert_eq!(key_last4(ok.as_str()), "1234");

        let rec = AiKeySecretRecord {
            metadata: AiKeyMetadata {
                provider: "gemini".to_string(),
                display_name: "Google Gemini".to_string(),
                configured: true,
                last4: Some("1234".to_string()),
                updated_at: Some("2026-12-31T00:00:00Z".to_string()),
                revision: 1,
                stored_in_keychain: true,
            },
            api_key: Some(ok),
        };
        let debug_str = format!("{rec:?}");
        assert!(!debug_str.contains("FAKE_TEST_GEMINI_KEY"));
        assert!(debug_str.contains("[REDACTED]"));
    }

    #[test]
    fn in_memory_store_enforces_if_absent_vault_wins_and_deletion() {
        let svc = AiKeyService::new(Arc::new(InMemoryAiKeyStore::new()));
        let initial = svc.list_metadata().unwrap();
        assert_eq!(initial.len(), 1);
        assert_eq!(initial[0].provider, "gemini");
        assert!(!initial[0].configured);

        let key1 = "FAKE_TEST_GEMINI_KEY_PHONE_FIRST_1111";
        let key2 = "FAKE_TEST_GEMINI_KEY_PHONE_SECOND_2222";
        let key3 = "FAKE_TEST_GEMINI_KEY_VAULT_ROTATED_3333";

        // Case 1: vault empty, phone uploads with if_absent=true -> Stored
        match svc.save_key("gemini", key1, true).unwrap() {
            AiKeySaveOutcome::Stored(rec) => {
                assert_eq!(rec.metadata.last4.as_deref(), Some("1111"));
                assert_eq!(rec.api_key.as_deref().map(String::as_str), Some(key1));
            }
            AiKeySaveOutcome::VaultWins(_) => panic!("expected Stored"),
        }

        // Case 2: vault already has key, second phone uploads with if_absent=true -> VaultWins
        match svc.save_key("gemini", key2, true).unwrap() {
            AiKeySaveOutcome::VaultWins(rec) => {
                assert_eq!(rec.metadata.last4.as_deref(), Some("1111"));
                assert_eq!(rec.api_key.as_deref().map(String::as_str), Some(key1));
            }
            AiKeySaveOutcome::Stored(_) => panic!("expected VaultWins"),
        }

        // Rotation with if_absent=false overwrites
        match svc.save_key("gemini", key3, false).unwrap() {
            AiKeySaveOutcome::Stored(rec) => {
                assert_eq!(rec.metadata.last4.as_deref(), Some("3333"));
                assert_eq!(rec.api_key.as_deref().map(String::as_str), Some(key3));
                assert!(rec.metadata.revision >= 2);
            }
            AiKeySaveOutcome::VaultWins(_) => panic!("expected Stored on rotation"),
        }

        // Deletion clears secret and bumps revision
        let deleted = svc.delete_key("gemini").unwrap();
        assert!(!deleted.configured);
        assert!(deleted.last4.is_none());
        assert!(deleted.updated_at.is_some());
        assert!(deleted.revision >= 3);
        assert!(svc.get_secret("gemini").unwrap().api_key.is_none());
    }
}
