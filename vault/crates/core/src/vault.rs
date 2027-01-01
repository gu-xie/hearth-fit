use crate::db::{Database, MasterKey};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use chrono::Utc;
use hkdf::Hkdf;
use rand::rngs::OsRng;
use rand::RngCore;
use rusqlite::OptionalExtension;
use sha2::Sha256;
use std::sync::{Arc, Mutex};
use thiserror::Error;
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

const VAULT_HKDF_INFO: &[u8] = b"pulsebridge-vault-v1";
const XCHACHA_NONCE_LEN: usize = 24;

#[derive(Debug, Error)]
pub enum VaultError {
    #[error("vault encryption failed")]
    Encrypt,
    #[error("vault decryption failed")]
    Decrypt,
    #[error("invalid nonce length")]
    InvalidNonce,
    #[error("key derivation failed")]
    Kdf,
    #[error("database error: {0}")]
    Database(#[from] rusqlite::Error),
    #[error("lock poisoned")]
    LockPoisoned,
    #[error("secret key must not be empty")]
    EmptyKey,
}

#[derive(Zeroize, ZeroizeOnDrop)]
struct VaultSubkey([u8; 32]);

impl VaultSubkey {
    fn derive(master_key: &MasterKey) -> Result<Self, VaultError> {
        let hk = Hkdf::<Sha256>::new(None, master_key.as_bytes());
        let mut okm = [0u8; 32];
        hk.expand(VAULT_HKDF_INFO, &mut okm)
            .map_err(|_| VaultError::Kdf)?;
        Ok(Self(okm))
    }
}

pub struct EncryptedSqlVault {
    db: Arc<Mutex<Database>>,
    subkey: VaultSubkey,
}

impl EncryptedSqlVault {
    pub fn new(db: Arc<Mutex<Database>>, master_key: &MasterKey) -> Result<Self, VaultError> {
        let subkey = VaultSubkey::derive(master_key)?;
        Ok(Self { db, subkey })
    }

    fn cipher(&self) -> XChaCha20Poly1305 {
        XChaCha20Poly1305::new((&self.subkey.0).into())
    }

    pub fn set(&self, key: &str, value: &str) -> Result<(), VaultError> {
        if key.is_empty() {
            return Err(VaultError::EmptyKey);
        }
        let mut nonce_bytes = [0u8; XCHACHA_NONCE_LEN];
        OsRng.fill_bytes(&mut nonce_bytes);
        let nonce = XNonce::from_slice(&nonce_bytes);
        let ciphertext = self
            .cipher()
            .encrypt(
                nonce,
                Payload {
                    msg: value.as_bytes(),
                    aad: key.as_bytes(),
                },
            )
            .map_err(|_| VaultError::Encrypt)?;

        let db = self.db.lock().map_err(|_| VaultError::LockPoisoned)?;
        db.conn().execute(
            "INSERT INTO secrets (key, nonce, ciphertext, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(key) DO UPDATE SET nonce = excluded.nonce, ciphertext = excluded.ciphertext, updated_at = excluded.updated_at",
            rusqlite::params![key, nonce_bytes.as_slice(), ciphertext, Utc::now().to_rfc3339()],
        )?;
        Ok(())
    }

    pub fn get(&self, key: &str) -> Result<Option<Zeroizing<String>>, VaultError> {
        let db = self.db.lock().map_err(|_| VaultError::LockPoisoned)?;
        self.get_with_db(&db, key)
    }

    /// Read under the caller's database lock when a write depends on this secret.
    pub fn get_with_db(
        &self,
        db: &Database,
        key: &str,
    ) -> Result<Option<Zeroizing<String>>, VaultError> {
        if key.is_empty() {
            return Err(VaultError::EmptyKey);
        }
        let row: Option<(Vec<u8>, Vec<u8>)> = db
            .conn()
            .query_row(
                "SELECT nonce, ciphertext FROM secrets WHERE key = ?1",
                [key],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let Some((nonce_bytes, ciphertext)) = row else {
            return Ok(None);
        };
        if nonce_bytes.len() != XCHACHA_NONCE_LEN {
            return Err(VaultError::InvalidNonce);
        }
        let plaintext = self
            .cipher()
            .decrypt(
                XNonce::from_slice(&nonce_bytes),
                Payload {
                    msg: &ciphertext,
                    aad: key.as_bytes(),
                },
            )
            .map_err(|_| VaultError::Decrypt)?;
        let s = String::from_utf8(plaintext).map_err(|_| VaultError::Decrypt)?;
        Ok(Some(Zeroizing::new(s)))
    }

    pub fn delete(&self, key: &str) -> Result<bool, VaultError> {
        if key.is_empty() {
            return Err(VaultError::EmptyKey);
        }
        let db = self.db.lock().map_err(|_| VaultError::LockPoisoned)?;
        let rows = db
            .conn()
            .execute("DELETE FROM secrets WHERE key = ?1", [key])?;
        Ok(rows > 0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn secret_roundtrip_and_aad_binding() {
        let key = MasterKey::from_bytes([11u8; 32]);
        let db = Arc::new(Mutex::new(Database::open_in_memory(&key).unwrap()));
        let vault = EncryptedSqlVault::new(db.clone(), &key).unwrap();

        let orig_name = "vault.x25519_priv";
        let moved_name = "tampered.key";

        vault.set(orig_name, "super-secret-hex").unwrap();
        assert_eq!(
            vault.get(orig_name).unwrap().unwrap().as_str(),
            "super-secret-hex"
        );

        // Moving ciphertext to another key name must fail AAD check
        {
            let guard = db.lock().unwrap();
            guard
                .conn()
                .execute(
                    "UPDATE secrets SET key = ?1 WHERE key = ?2",
                    [moved_name, orig_name],
                )
                .unwrap();
        }
        assert!(matches!(
            vault.get(moved_name),
            Err(VaultError::Decrypt)
        ));
    }
}
