//! GitHub supplies a list of candidates. Only the pinned key can authorize
//! a version, channel, architecture and archive digest.
use super::{Channel, CURRENT};
use anyhow::{ensure, Context, Result};
use ring::{digest, signature};
use serde::Deserialize;
use std::{
    io::Read,
    process::{Command, Stdio},
};

const API: &str = "https://api.github.com/repos/gu-xie/hearth-fit/releases";
const BASE: &str = "https://github.com/gu-xie/hearth-fit/releases/download";
const LIMIT: usize = 128 * 1024 * 1024;
const NAME: &str = if cfg!(target_arch = "aarch64") {
    "macos-arm64.update"
} else {
    "macos-x86_64.update"
};

#[derive(Deserialize)]
struct Release {
    tag_name: String,
    draft: bool,
    prerelease: bool,
    assets: Vec<Asset>,
}

#[derive(Deserialize)]
struct Asset {
    name: String,
    size: usize,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Update {
    pub version: String,
    digest: [u8; 32],
}

fn version(s: &str) -> Result<[u64; 3]> {
    let mut parts = s.split('.');
    let mut result = [0; 3];
    for value in &mut result {
        let part = parts.next().context("missing version component")?;
        *value = part.parse()?;
        ensure!(part == value.to_string(), "invalid version");
    }
    ensure!(parts.next().is_none(), "invalid version");
    Ok(result)
}

// A detached 96-byte descriptor allows daily checks without downloading the app.
fn verify(
    key: &[u8],
    tag: &str,
    name: &str,
    prerelease: bool,
    descriptor: &[u8],
) -> Result<[u8; 32]> {
    ensure!(descriptor.len() == 96, "invalid update descriptor");
    let (sig, hash) = descriptor.split_at(64);
    let channel = if prerelease { "pre-release" } else { "stable" };
    let mut message = format!("{tag}/{name}\n{channel}\n").into_bytes();
    message.extend_from_slice(hash);
    signature::UnparsedPublicKey::new(&signature::ED25519, key)
        .verify(&message, sig)
        .map_err(|_| anyhow::anyhow!("invalid update signature"))?;
    Ok(hash.try_into()?)
}

fn get(url: &str, limit: usize) -> Result<Vec<u8>> {
    // Use the system TLS stack. Ignore curlrc and restrict even redirected
    // downloads to HTTPS. Enforce the cap independently of Content-Length.
    let mut child = Command::new("/usr/bin/curl")
        .args([
            "-q",
            "--fail",
            "--silent",
            "--location",
            "--proto",
            "=https",
            "--proto-redir",
            "=https",
            "--connect-timeout",
            "10",
            "--max-time",
            if limit == LIMIT { "120" } else { "15" },
            "--user-agent",
            "Hearth-Fit-Vault",
            url,
        ])
        .stdout(Stdio::piped())
        .spawn()?;
    let mut bytes = Vec::new();
    let read = child
        .stdout
        .take()
        .unwrap()
        .take(limit as u64 + 1)
        .read_to_end(&mut bytes);
    if read.is_err() || bytes.len() > limit {
        let _ = child.kill();
    }
    let status = child.wait()?;
    read?;
    ensure!(
        status.success() && !bytes.is_empty() && bytes.len() <= limit,
        "update download failed"
    );
    Ok(bytes)
}

pub(super) fn check(channel: Channel) -> Result<Option<Update>> {
    let mut releases = Vec::new();
    // Include older stable releases even when several pages of tests are newer.
    for page in 1..=10 {
        let batch: Vec<Release> = serde_json::from_slice(&get(
            &format!("{API}?per_page=100&page={page}"),
            8 * 1024 * 1024,
        )?)?;
        let last = batch.len() < 100;
        releases.extend(batch);
        if last {
            break;
        }
    }
    select(
        releases,
        channel,
        &hex::decode(include_str!("../../update.pub").trim())?,
        |tag| get(&format!("{BASE}/{tag}/{NAME}.sig"), 96),
    )
}

fn select(
    releases: Vec<Release>,
    channel: Channel,
    key: &[u8],
    fetch: impl Fn(&str) -> Result<Vec<u8>>,
) -> Result<Option<Update>> {
    let current = version(CURRENT)?;
    let mut candidates = releases
        .into_iter()
        .filter_map(|r| {
            let v = version(r.tag_name.strip_prefix("vault-v")?).ok()?;
            (v > current
                && !r.draft
                && (!r.prerelease || channel == Channel::PreRelease)
                && r.assets
                    .iter()
                    .any(|a| a.name == NAME && (1..=LIMIT).contains(&a.size))
                && r.assets
                    .iter()
                    .any(|a| a.name == format!("{NAME}.sig") && a.size == 96))
            .then_some((v, r))
        })
        .collect::<Vec<_>>();
    candidates.sort_unstable_by_key(|(v, _)| std::cmp::Reverse(*v));
    let mut invalid = false;
    for (_, r) in candidates {
        let descriptor = fetch(&r.tag_name)?;
        if let Ok(digest) = verify(key, &r.tag_name, NAME, r.prerelease, &descriptor) {
            return Ok(Some(Update {
                version: r.tag_name["vault-v".len()..].to_owned(),
                digest,
            }));
        }
        invalid = true;
    }
    ensure!(!invalid, "no verified update");
    Ok(None)
}

impl Update {
    pub fn download(&self) -> Result<Vec<u8>> {
        ensure!(version(&self.version)? > version(CURRENT)?);
        let data = get(&format!("{BASE}/vault-v{}/{NAME}", self.version), LIMIT)?;
        self.validate(&data)?;
        Ok(data)
    }

    fn validate(&self, data: &[u8]) -> Result<()> {
        ensure!(
            digest::digest(&digest::SHA256, data).as_ref() == self.digest,
            "update archive changed"
        );
        Ok(())
    }
}

#[cfg(test)]
pub(super) mod tests {
    use super::*;
    use ring::signature::{Ed25519KeyPair, KeyPair};

    fn release(v: &str, prerelease: bool) -> Release {
        Release {
            tag_name: format!("vault-v{v}"),
            prerelease,
            draft: false,
            assets: vec![
                Asset {
                    name: NAME.into(),
                    size: 123,
                },
                Asset {
                    name: format!("{NAME}.sig"),
                    size: 96,
                },
            ],
        }
    }

    // Local release metadata only. Never authorize a test release with the
    // distribution key. Exercise the same selector and digest check as download.
    pub(in crate::update) fn signed_offer(version: &str, bytes: &[u8]) -> Result<Update> {
        let key = |seed: [u8; 32]| Ed25519KeyPair::from_seed_unchecked(&seed).unwrap();
        let trusted = key(rand::random());
        let other = key(rand::random());
        let hash = digest::digest(&digest::SHA256, bytes);
        let select_signed = |signer: &Ed25519KeyPair| {
            let mut candidate = release(version, true);
            candidate.assets[0].size = bytes.len();
            select(
                vec![candidate],
                Channel::PreRelease,
                trusted.public_key().as_ref(),
                |tag| {
                    let mut message = format!("{tag}/{NAME}\npre-release\n").into_bytes();
                    message.extend_from_slice(hash.as_ref());
                    Ok([signer.sign(&message).as_ref(), hash.as_ref()].concat())
                },
            )
        };
        assert!(select_signed(&other).is_err(), "wrong signer accepted");
        let offer = select_signed(&trusted)?.context("missing signed update")?;
        offer.validate(bytes)?;
        Ok(offer)
    }

    #[test]
    fn signed_archive_requires_the_expected_signer() {
        let offer = signed_offer("9.1.0", b"fixture").unwrap();
        assert!(offer.validate(b"changed").is_err());
    }

    #[test]
    fn only_newer_canonical_vault_releases_in_channel() {
        for bad in [
            "01.2.3",
            "1.2",
            "1.2.3-beta",
            "1.2.3.4",
            "1.2.3/other",
            "+1.2.3",
        ] {
            assert!(version(bad).is_err());
        }
        let pair = Ed25519KeyPair::from_seed_unchecked(&[4; 32]).unwrap();
        for (channel, want) in [(Channel::Stable, "8.9.0"), (Channel::PreRelease, "8.10.0")] {
            let mut draft = release("9.1.0", false);
            draft.draft = true;
            let mut missing = release("9.2.0", false);
            missing.assets.pop();
            let mut oversized = release("9.3.0", false);
            oversized.assets[0].size = LIMIT + 1;
            let results = vec![
                release("8.9.0", false),
                draft,
                missing,
                oversized,
                release("8.10.0", true),
                release("8.7.0", false),
            ];
            let update = select(results, channel, pair.public_key().as_ref(), |tag| {
                assert_eq!(tag, format!("vault-v{want}"));
                let kind = if tag.ends_with("10.0") {
                    "pre-release"
                } else {
                    "stable"
                };
                let mut msg = format!("{tag}/{NAME}\n{kind}\n").into_bytes();
                msg.extend([1; 32]);
                Ok([pair.sign(&msg).as_ref(), &[1; 32]].concat())
            })
            .unwrap()
            .unwrap();
            assert_eq!(update.version, want);
            assert!(select(
                vec![release("0.0.1", false), release(CURRENT, false)],
                channel,
                &[],
                |_| panic!("downgrade")
            )
            .unwrap()
            .is_none());
        }
    }

    #[test]
    fn node_signer_and_rust_verifier_agree_on_all_bound_fields() {
        let result=Command::new("node").args(["--input-type=module","-e",r#"
            import { descriptor } from "../../scripts/sign-vault-update.mjs";
            import { generateKeyPairSync } from "node:crypto";
            import { strict as assert } from "node:assert";
            const {privateKey,publicKey}=generateKeyPairSync("ed25519");
            const seed=Buffer.from(privateKey.export({format:"jwk"}).d,"base64url").toString("base64");
            const pin=publicKey.export({format:"der",type:"spki"}).subarray(-32);
            const sign=expected=>descriptor(seed,expected,"vault-v1.2.3",process.argv[1],"stable",Buffer.from("app"));
            assert.throws(()=>sign("00".repeat(32)),/Wrong update signing identity/);
            process.stdout.write(Buffer.concat([pin,sign(pin.toString("hex"))]));
        "#,NAME]).output().unwrap();
        assert!(
            result.status.success(),
            "{}",
            String::from_utf8_lossy(&result.stderr)
        );
        let (key, sig) = result.stdout.split_at(32);
        let tag = "vault-v1.2.3";
        let hash = verify(key, tag, NAME, false, sig).unwrap();
        let update = Update {
            version: "1.2.3".into(),
            digest: hash,
        };
        update.validate(b"app").unwrap();
        assert!(update.validate(b"apq").is_err());
        let pin = hex::decode(include_str!("../../update.pub").trim()).unwrap();
        assert_eq!(pin.len(), 32);
        assert!(verify(&pin, tag, NAME, false, sig).is_err());
        assert!(verify(key, tag, "other", false, sig).is_err());
        assert!(verify(key, "vault-v1.2.4", NAME, false, sig).is_err());
        assert!(verify(key, tag, NAME, true, sig).is_err());
        assert!(verify(key, tag, NAME, false, &sig[..95]).is_err());
        let mut changed = sig.to_vec();
        changed[0] ^= 1;
        assert!(verify(key, tag, NAME, false, &changed).is_err());
    }
}
