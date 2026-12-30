use anyhow::{anyhow, bail, Context, Result};
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use hkdf::Hkdf;
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::Zeroize;

const PAIRING_ALPHABET: &[u8] = b"23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

#[derive(Clone)]
pub struct E2eeKeypair {
    secret: StaticSecret,
    public: PublicKey,
}

impl E2eeKeypair {
    pub fn generate() -> Self {
        let secret = StaticSecret::random_from_rng(OsRng);
        let public = PublicKey::from(&secret);
        Self { secret, public }
    }

    pub fn from_secret_hex(hex_str: &str) -> Result<Self> {
        let bytes = hex::decode(hex_str.trim()).context("decoding X25519 secret hex")?;
        if bytes.len() != 32 {
            bail!("X25519 secret key must be 32 bytes");
        }
        let mut arr = [0u8; 32];
        arr.copy_from_slice(&bytes);
        let secret = StaticSecret::from(arr);
        arr.zeroize();
        let public = PublicKey::from(&secret);
        Ok(Self { secret, public })
    }

    pub fn secret_hex(&self) -> String {
        hex::encode(self.secret.to_bytes())
    }

    pub fn public_hex(&self) -> String {
        hex::encode(self.public.as_bytes())
    }

    pub fn public_bytes(&self) -> [u8; 32] {
        *self.public.as_bytes()
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct E2eeEnvelope {
    pub version: u8,
    pub device_id: String,
    pub ephemeral_pubkey_b64: String,
    pub nonce_b64: String,
    pub ciphertext_b64: String,
}

fn derive_aead_key(shared: &[u8], version: u8, device_id: &str, method: &str, path: &str) -> Result<[u8; 32]> {
    let info = format!("pulsebridge-e2ee-v{version}:{device_id}:{method}:{path}");
    let hk = Hkdf::<Sha256>::new(None, shared);
    let mut key = [0u8; 32];
    hk.expand(info.as_bytes(), &mut key)
        .map_err(|_| anyhow!("E2EE HKDF expand failed"))?;
    Ok(key)
}

/// Seals a sender-authenticated v2 E2EE envelope using Noise-IK dual-DH:
/// `IKM = DH(eph_priv, recipient_pub) || DH(sender_static_priv, recipient_pub)`.
/// Neither a compromised relay nor a stolen Bearer token can forge an envelope without `sender`'s static X25519 key.
pub fn seal_authenticated_envelope(
    sender: &E2eeKeypair,
    recipient_pubkey_hex: &str,
    device_id: &str,
    method: &str,
    path: &str,
    plaintext: &[u8],
) -> Result<E2eeEnvelope> {
    let pub_bytes = hex::decode(recipient_pubkey_hex.trim()).context("decoding recipient pubkey")?;
    if pub_bytes.len() != 32 {
        bail!("recipient pubkey must be 32 bytes");
    }
    let mut peer_arr = [0u8; 32];
    peer_arr.copy_from_slice(&pub_bytes);
    let peer_pub = PublicKey::from(peer_arr);

    let eph_secret = StaticSecret::random_from_rng(OsRng);
    let eph_pub = PublicKey::from(&eph_secret);
    let shared_eph = eph_secret.diffie_hellman(&peer_pub);
    let shared_static = sender.secret.diffie_hellman(&peer_pub);

    let mut ikm = [0u8; 64];
    ikm[..32].copy_from_slice(shared_eph.as_bytes());
    ikm[32..].copy_from_slice(shared_static.as_bytes());

    let mut aead_key = derive_aead_key(&ikm, 2, device_id, method, path)?;
    ikm.zeroize();
    let cipher = XChaCha20Poly1305::new((&aead_key).into());
    aead_key.zeroize();

    let mut nonce = [0u8; 24];
    OsRng.fill_bytes(&mut nonce);
    let sender_pub_hex = sender.public_hex();
    let aad = format!("{device_id}|{method}|{path}|{sender_pub_hex}");
    let ciphertext = cipher
        .encrypt(
            XNonce::from_slice(&nonce),
            Payload {
                msg: plaintext,
                aad: aad.as_bytes(),
            },
        )
        .map_err(|_| anyhow!("E2EE v2 seal failed"))?;

    Ok(E2eeEnvelope {
        version: 2,
        device_id: device_id.to_string(),
        ephemeral_pubkey_b64: BASE64.encode(eph_pub.as_bytes()),
        nonce_b64: BASE64.encode(nonce),
        ciphertext_b64: BASE64.encode(ciphertext),
    })
}

/// Opens and authenticates a v2 dual-DH envelope strictly against `expected_sender_pubkey_hex`.
pub fn open_authenticated_envelope(
    recipient: &E2eeKeypair,
    expected_sender_pubkey_hex: &str,
    method: &str,
    path: &str,
    env: &E2eeEnvelope,
) -> Result<Vec<u8>> {
    if env.version != 2 {
        bail!("expected sender-authenticated E2EE envelope v2, got v{}", env.version);
    }
    let sender_bytes = hex::decode(expected_sender_pubkey_hex.trim())
        .context("decoding expected sender pubkey")?;
    if sender_bytes.len() != 32 {
        bail!("expected sender pubkey must be 32 bytes");
    }
    let mut sender_arr = [0u8; 32];
    sender_arr.copy_from_slice(&sender_bytes);
    let sender_pub = PublicKey::from(sender_arr);

    let eph_bytes = BASE64
        .decode(&env.ephemeral_pubkey_b64)
        .context("decoding ephemeral pubkey")?;
    if eph_bytes.len() != 32 {
        bail!("invalid ephemeral pubkey length");
    }
    let mut eph_arr = [0u8; 32];
    eph_arr.copy_from_slice(&eph_bytes);
    let eph_pub = PublicKey::from(eph_arr);

    let nonce_bytes = BASE64.decode(&env.nonce_b64).context("decoding nonce")?;
    if nonce_bytes.len() != 24 {
        bail!("invalid nonce length");
    }
    let ciphertext = BASE64
        .decode(&env.ciphertext_b64)
        .context("decoding ciphertext")?;

    let shared_eph = recipient.secret.diffie_hellman(&eph_pub);
    let shared_static = recipient.secret.diffie_hellman(&sender_pub);
    let mut ikm = [0u8; 64];
    ikm[..32].copy_from_slice(shared_eph.as_bytes());
    ikm[32..].copy_from_slice(shared_static.as_bytes());

    let mut aead_key = derive_aead_key(&ikm, 2, &env.device_id, method, path)?;
    ikm.zeroize();
    let cipher = XChaCha20Poly1305::new((&aead_key).into());
    aead_key.zeroize();

    let norm_sender_hex = hex::encode(sender_arr);
    let aad = format!("{}|{}|{}|{}", env.device_id, method, path, norm_sender_hex);
    let plaintext = cipher
        .decrypt(
            XNonce::from_slice(&nonce_bytes),
            Payload {
                msg: &ciphertext,
                aad: aad.as_bytes(),
            },
        )
        .map_err(|_| anyhow!("E2EE v2 decryption/sender authentication failed"))?;
    Ok(plaintext)
}

pub fn seal_envelope(
    recipient_pubkey_hex: &str,
    device_id: &str,
    method: &str,
    path: &str,
    plaintext: &[u8],
) -> Result<E2eeEnvelope> {
    let pub_bytes = hex::decode(recipient_pubkey_hex.trim()).context("decoding recipient pubkey")?;
    if pub_bytes.len() != 32 {
        bail!("recipient pubkey must be 32 bytes");
    }
    let mut peer_arr = [0u8; 32];
    peer_arr.copy_from_slice(&pub_bytes);
    let peer_pub = PublicKey::from(peer_arr);

    let eph_secret = StaticSecret::random_from_rng(OsRng);
    let eph_pub = PublicKey::from(&eph_secret);
    let shared = eph_secret.diffie_hellman(&peer_pub);

    let mut aead_key = derive_aead_key(shared.as_bytes(), 1, device_id, method, path)?;
    let cipher = XChaCha20Poly1305::new((&aead_key).into());
    aead_key.zeroize();

    let mut nonce = [0u8; 24];
    OsRng.fill_bytes(&mut nonce);
    let aad = format!("{device_id}|{method}|{path}");
    let ciphertext = cipher
        .encrypt(
            XNonce::from_slice(&nonce),
            Payload {
                msg: plaintext,
                aad: aad.as_bytes(),
            },
        )
        .map_err(|_| anyhow!("E2EE seal failed"))?;

    Ok(E2eeEnvelope {
        version: 1,
        device_id: device_id.to_string(),
        ephemeral_pubkey_b64: BASE64.encode(eph_pub.as_bytes()),
        nonce_b64: BASE64.encode(nonce),
        ciphertext_b64: BASE64.encode(ciphertext),
    })
}

pub fn open_envelope(
    recipient: &E2eeKeypair,
    method: &str,
    path: &str,
    env: &E2eeEnvelope,
) -> Result<Vec<u8>> {
    if env.version != 1 {
        bail!("unsupported E2EE envelope version: {}", env.version);
    }
    let eph_bytes = BASE64
        .decode(&env.ephemeral_pubkey_b64)
        .context("decoding ephemeral pubkey")?;
    if eph_bytes.len() != 32 {
        bail!("invalid ephemeral pubkey length");
    }
    let mut eph_arr = [0u8; 32];
    eph_arr.copy_from_slice(&eph_bytes);
    let eph_pub = PublicKey::from(eph_arr);

    let nonce_bytes = BASE64.decode(&env.nonce_b64).context("decoding nonce")?;
    if nonce_bytes.len() != 24 {
        bail!("invalid nonce length");
    }
    let ciphertext = BASE64
        .decode(&env.ciphertext_b64)
        .context("decoding ciphertext")?;

    let shared = recipient.secret.diffie_hellman(&eph_pub);
    let mut aead_key = derive_aead_key(shared.as_bytes(), 1, &env.device_id, method, path)?;
    let cipher = XChaCha20Poly1305::new((&aead_key).into());
    aead_key.zeroize();

    let aad = format!("{}|{}|{}", env.device_id, method, path);
    let plaintext = cipher
        .decrypt(
            XNonce::from_slice(&nonce_bytes),
            Payload {
                msg: &ciphertext,
                aad: aad.as_bytes(),
            },
        )
        .map_err(|_| anyhow!("E2EE decryption/authentication failed"))?;
    Ok(plaintext)
}

pub fn sha256_hex(input: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(input);
    hex::encode(hasher.finalize())
}

pub fn generate_token_hex() -> String {
    let mut bytes = [0u8; 32];
    OsRng.fill_bytes(&mut bytes);
    hex::encode(bytes)
}

pub fn generate_pairing_code() -> String {
    let mut raw = [0u8; 8];
    OsRng.fill_bytes(&mut raw);
    let chars: Vec<char> = raw
        .iter()
        .map(|b| PAIRING_ALPHABET[(*b as usize) % PAIRING_ALPHABET.len()] as char)
        .collect();
    format!(
        "{}{}{}{}-{}{}{}{}",
        chars[0], chars[1], chars[2], chars[3], chars[4], chars[5], chars[6], chars[7]
    )
}

pub fn normalize_pairing_code(raw: &str) -> String {
    raw.chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .collect::<String>()
        .to_ascii_uppercase()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn e2ee_envelope_roundtrip_and_path_binding() {
        let vault = E2eeKeypair::generate();
        let payload = br#"{"batch_id":"b-1","steps":412}"#;
        let env = seal_envelope(
            &vault.public_hex(),
            "iphone_duo",
            "POST",
            "/api/v1/sync/push",
            payload,
        )
        .unwrap();

        let opened = open_envelope(&vault, "POST", "/api/v1/sync/push", &env).unwrap();
        assert_eq!(opened, payload);

        // Wrong path must fail AAD/HKDF binding
        assert!(open_envelope(&vault, "POST", "/api/v1/sync/ack", &env).is_err());

        // Wrong keypair must fail
        let other = E2eeKeypair::generate();
        assert!(open_envelope(&other, "POST", "/api/v1/sync/push", &env).is_err());
    }

    #[test]
    fn pairing_code_format_and_normalization() {
        let code = generate_pairing_code();
        assert_eq!(code.len(), 9);
        assert_eq!(code.as_bytes()[4], b'-');
        assert_eq!(normalize_pairing_code(&code.to_lowercase()).len(), 8);
    }
}
