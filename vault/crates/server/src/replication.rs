//! Paired canonical v1 replication. Core owns publication and keeps every
//! version. A cursor pins a logical read, never a connection or WAL snapshot.
use crate::{
    routes::{authenticate_read_e2ee_device, json_err, seal_phone_report, AuthedDevice},
    AppState,
};
use axum::{
    extract::{Query, State},
    http::{HeaderMap, StatusCode},
    response::Response,
    routing::get,
    Router,
};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use chacha20poly1305::{
    aead::{Aead, AeadCore, KeyInit, OsRng, Payload},
    XChaCha20Poly1305, XNonce,
};
use pulsebridge_core::{canonical_v1, db::MasterKey, e2ee::E2eeKeypair};
use rusqlite::{params, Connection};
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;
use zeroize::Zeroizing;

const SNAPSHOT: &str = "/api/v1/sync/canonical/v1/snapshot";
const CHANGES: &str = "/api/v1/sync/canonical/v1/changes";
// Page by payload size to leave space for both layers of relay encoding.
// Large records travel alone. Never truncate a record or a transfer.
const PAGE_BYTES: usize = 1024 * 1024;

pub(crate) fn routes() -> Router<AppState> {
    Router::new()
        .route(SNAPSHOT, get(|s, h, q| serve(s, h, q, SNAPSHOT)))
        .route(CHANGES, get(|s, h, q| serve(s, h, q, CHANGES)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Request {
    cursor: Option<String>,
    encoding: Option<Encoding>,
}

#[derive(Deserialize)]
enum Encoding {
    #[serde(rename = "zlib")]
    Zlib,
}

#[derive(Clone, Serialize, Deserialize)]
struct Head {
    revision: i64,
    reporting_time_zone: String,
}

#[derive(Clone, Serialize, Deserialize)]
struct Key {
    revision: i64,
    kind: String,
    id: String,
}

#[derive(Clone, Serialize, Deserialize)]
enum Cursor {
    Snapshot { head: Head, after: Key },
    Changes { since: i64, head: Head, after: Key },
    Checkpoint(i64),
}

#[derive(Clone)]
pub(crate) struct CursorKey(Zeroizing<[u8; 32]>);

impl CursorKey {
    pub(crate) fn new(master: &MasterKey, vault: &E2eeKeypair) -> Self {
        let mut key = Zeroizing::new([0; 32]);
        hkdf::Hkdf::<sha2::Sha256>::new(Some(&vault.public_bytes()), master.as_bytes())
            .expand(b"hearthfit-canonical-v1-cursor", key.as_mut())
            .expect("32-byte HKDF output");
        Self(key)
    }

    // LAN and relay authenticate against the same token digest. Re-pairing
    // rotates it even when both the device ID and public key are reused.
    fn scope(device: &AuthedDevice) -> Vec<u8> {
        serde_json::to_vec(&(
            &device.device_id,
            &device.e2ee_pubkey_hex,
            &device.pairing_digest,
        ))
        .expect("string tuple")
    }

    fn seal(&self, device: &AuthedDevice, cursor: Cursor) -> Result<String, Error> {
        let nonce = XChaCha20Poly1305::generate_nonce(&mut OsRng);
        let ciphertext = XChaCha20Poly1305::new((&*self.0).into())
            .encrypt(
                &nonce,
                Payload {
                    msg: &serde_json::to_vec(&cursor)?,
                    aad: &Self::scope(device),
                },
            )
            .map_err(|_| Error::Unavailable)?;
        Ok(URL_SAFE_NO_PAD.encode([nonce.as_slice(), &ciphertext].concat()))
    }

    fn open(&self, device: &AuthedDevice, token: &str) -> Result<Cursor, Error> {
        let bytes = URL_SAFE_NO_PAD.decode(token).map_err(|_| Error::Invalid)?;
        let (nonce, ciphertext) = bytes.split_at_checked(24).ok_or(Error::Invalid)?;
        let plain = XChaCha20Poly1305::new((&*self.0).into())
            .decrypt(
                XNonce::from_slice(nonce),
                Payload {
                    msg: ciphertext,
                    aad: &Self::scope(device),
                },
            )
            .map_err(|_| Error::Invalid)?;
        serde_json::from_slice(&plain).map_err(|_| Error::Invalid)
    }
}

#[derive(Debug)]
enum Error {
    Invalid,
    Gone,
    Unavailable,
}

impl From<rusqlite::Error> for Error {
    fn from(_: rusqlite::Error) -> Self {
        Self::Unavailable
    }
}
impl From<serde_json::Error> for Error {
    fn from(_: serde_json::Error) -> Self {
        Self::Unavailable
    }
}

async fn serve(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(request): Query<Request>,
    path: &'static str,
) -> Response {
    let result = tokio::task::spawn_blocking(move || {
        if state.is_paused() {
            return Err(json_err(
                StatusCode::SERVICE_UNAVAILABLE,
                "vault_paused",
                "Vault sync is paused",
            ));
        }
        let (device, _) = authenticate_read_e2ee_device(&state, &headers)?;
        let bytes = page(
            &state,
            &device,
            path,
            request.cursor.as_deref(),
            PAGE_BYTES,
            || chrono::Utc::now().timestamp_millis(),
        )
        .map_err(|e| match e {
            Error::Invalid => json_err(
                StatusCode::BAD_REQUEST,
                "invalid_cursor",
                "Invalid replication cursor",
            ),
            Error::Gone => json_err(
                StatusCode::GONE,
                "history_unavailable",
                "Start a new snapshot",
            ),
            Error::Unavailable => unavailable(),
        })?;
        let wire = canonical_v1::encode_page(bytes, request.encoding.is_some());
        Ok((state, headers, device, wire))
    })
    .await;
    match result {
        Ok(Ok((state, headers, device, bytes))) => {
            seal_phone_report(state, headers, device, path, bytes.into()).await
        }
        Ok(Err(response)) => response,
        Err(_) => unavailable(),
    }
}

fn unavailable() -> Response {
    json_err(
        StatusCode::INTERNAL_SERVER_ERROR,
        "replication_failed",
        "Canonical data unavailable",
    )
}

fn current(conn: &Connection) -> rusqlite::Result<Head> {
    conn.query_row(
        "SELECT revision, reporting_time_zone FROM canonical_v1_meta WHERE id=1",
        [],
        |row| {
            Ok(Head {
                revision: row.get(0)?,
                reporting_time_zone: row.get(1)?,
            })
        },
    )
}

fn start(state: &AppState, now: fn() -> i64) -> Result<Head, Error> {
    let mut writer = state.db.lock().map_err(|_| Error::Unavailable)?;
    canonical_v1::refresh(&mut writer, now()).map_err(|_| Error::Unavailable)?;
    Ok(current(writer.conn())?)
}

#[derive(Serialize)]
struct Page {
    version: u8,
    #[serde(flatten)]
    head: Head,
    records: Vec<Record>,
    next_cursor: Option<String>,
    changes_cursor: Option<String>,
}

#[derive(Serialize)]
struct Record {
    #[serde(flatten)]
    key: Key,
    data: Option<Box<RawValue>>,
    replaced_by: Option<String>,
}

// On the current head, seek only through the partial index of live keys.
// Once a newer write lands, use the version intervals at the frozen head.
const CURRENT: &str = "SELECT revision,kind,id,data_json,replaced_by FROM canonical_v1_records INDEXED BY canonical_v1_live
    WHERE (kind,id) > (?1,?2) AND revision <= ?3 AND valid_to IS NULL
      AND data_json IS NOT NULL ORDER BY kind,id";
const LIVE: &str =
    "SELECT revision,kind,id,vault_unpack(data_json),replaced_by FROM canonical_v1_records
    WHERE (kind,id) > (?1,?2) AND revision <= ?3 AND (valid_to IS NULL OR valid_to > ?3)
      AND data_json IS NOT NULL ORDER BY kind,id";
const EVENTS: &str =
    "SELECT revision,kind,id,vault_unpack(data_json),replaced_by FROM canonical_v1_records
    WHERE (revision,kind,id) > (?1,?2,?3) AND revision <= ?4 ORDER BY revision,kind,id";

fn page(
    state: &AppState,
    device: &AuthedDevice,
    path: &str,
    token: Option<&str>,
    target: usize,
    now: fn() -> i64,
) -> Result<Vec<u8>, Error> {
    let cursor = token
        .map(|t| state.cursor_key.open(device, t))
        .transpose()?;
    let (head, since, after) = match (path, cursor) {
        (SNAPSHOT, None) => (start(state, now)?, None, None),
        (SNAPSHOT, Some(Cursor::Snapshot { head, after })) => (head, None, Some(after)),
        (CHANGES, Some(Cursor::Checkpoint(since))) => (start(state, now)?, Some(since), None),
        (CHANGES, Some(Cursor::Changes { since, head, after })) => (head, Some(since), Some(after)),
        _ => return Err(Error::Invalid),
    };
    if since.is_some_and(|rev| rev > head.revision) {
        return Err(Error::Gone);
    }
    let (records, more) = if since == Some(head.revision) {
        // Unchanged relaunch needs only the writer's metadata, no record query.
        (Vec::new(), false)
    } else {
        let db = state
            .replication_db
            .lock()
            .map_err(|_| Error::Unavailable)?;
        let tx = db.conn().unchecked_transaction()?;
        let latest = current(&tx)?.revision;
        if latest < head.revision {
            return Err(Error::Gone);
        }
        read(&tx, head.revision, latest, since, after, target)?
    };
    let mut page = Page {
        version: 1,
        head,
        records,
        next_cursor: None,
        changes_cursor: None,
    };
    if more {
        let after = &page.records.last().ok_or(Error::Unavailable)?.key;
        let cursor = match since {
            Some(since) => Cursor::Changes {
                since,
                head: page.head.clone(),
                after: after.clone(),
            },
            None => Cursor::Snapshot {
                head: page.head.clone(),
                after: after.clone(),
            },
        };
        page.next_cursor = Some(state.cursor_key.seal(device, cursor)?);
    } else if since == Some(page.head.revision) {
        // The caller already holds an authenticated checkpoint at this head.
        // Resealing it with a new nonce would force a durable metadata write.
        page.changes_cursor = token.map(str::to_owned);
    } else {
        page.changes_cursor = Some(
            state
                .cursor_key
                .seal(device, Cursor::Checkpoint(page.head.revision))?,
        );
    }
    Ok(serde_json::to_vec(&page)?)
}

fn read(
    conn: &Connection,
    upper: i64,
    latest: i64,
    since: Option<i64>,
    after: Option<Key>,
    target: usize,
) -> Result<(Vec<Record>, bool), Error> {
    let mut statement;
    let mut rows = match since {
        None => {
            statement = conn.prepare(if upper == latest { CURRENT } else { LIVE })?;
            let (kind, id) = after.map(|k| (k.kind, k.id)).unwrap_or_default();
            statement.query(params![kind, id, upper])?
        }
        Some(lower) => {
            statement = conn.prepare(EVENTS)?;
            // Kind is nonempty. Start immediately before the first possible
            // event, even if the previous revision contained millions of rows.
            let key = after.unwrap_or(Key {
                revision: lower + 1,
                kind: String::new(),
                id: String::new(),
            });
            statement.query(params![key.revision, key.kind, key.id, upper])?
        }
    };
    let mut records = Vec::new();
    let mut bytes = 0;
    while let Some(row) = rows.next()? {
        let key = Key {
            revision: row.get(0)?,
            kind: row.get(1)?,
            id: row.get(2)?,
        };
        let data = row
            .get::<_, Option<String>>(3)?
            .map(RawValue::from_string)
            .transpose()?;
        let replaced_by: Option<String> = row.get(4)?;
        let size = 80
            + key.kind.len()
            + key.id.len()
            + data.as_ref().map_or(0, |v| v.get().len())
            + replaced_by.as_ref().map_or(0, String::len);
        if bytes + size > target && !records.is_empty() {
            return Ok((records, true));
        }
        bytes += size;
        records.push(Record {
            key,
            data,
            replaced_by,
        });
    }
    Ok((records, false))
}

#[cfg(test)]
mod tests;
