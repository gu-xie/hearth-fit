# PulseBridge v2 — Sync, E2EE & Dashboard API Specification

Base paths:
- **Local / Tailscale Direct:** `http://127.0.0.1:8787/api/v1` (or `https://pulsebridge.<tailnet>.ts.net/api/v1`)
- **Cloudflare Relay:** `https://pulsebridge.<account>.workers.dev/api/v1` (forwarded over `VaultRelayDO` persistent WebSocket directly into the Mac mini Vault's in-process Axum router)

All responses send `Cache-Control: no-store`. Health payloads and credentials are never written to HTTP logs.

---

## 1. Authentication & Application-Layer E2EE

### 1.1 Device Pairing (`POST /api/v1/devices/pair/init` & `/complete`)
1. Mac Vault generates an ephemeral 8-character code (`XXXX-XXXX`, 5-minute TTL) and displays a QR payload `{ relay_url, code, vault_pubkey_x25519 }`.
2. Phone submits `{ code, device_id, ecosystem, display_name, device_pubkey_x25519 }` to `POST /api/v1/devices/pair/complete`.
3. Vault verifies the hashed code (single-use, constant-time), mints a 256-bit bearer token (storing only its SHA-256 hash), binds `(device_id, ecosystem, device_pubkey_x25519)` server-side, and returns `{ device_token, vault_pubkey_x25519 }`.

### 1.2 E2EE Sync Envelope (Phone Agents ↔ Mac Vault)
Phone sync endpoints accept either direct JSON over localhost/LAN or an authenticated **E2EE Envelope** (`Content-Type: application/vnd.pulsebridge.e2ee+json`):
```json
{
  "version": 1,
  "device_id": "iphone_duo",
  "ephemeral_pubkey_b64": "...",
  "nonce_b64": "...",
  "ciphertext_b64": "..."
}
```
- Key agreement: `X25519(ephemeral_priv, vault_pub)` → `HKDF-SHA256(info = "pulsebridge-e2ee-v1:" + device_id + ":" + endpoint)` → 32-byte key.
- Cipher: `XChaCha20-Poly1305` with 24-byte random nonce and AAD = `device_id|method|path`.
- Responses are symmetrically encrypted back to the phone's `X25519` public key. Cloudflare `VaultRelayDO` sees only authenticated ciphertext.

---

## 2. Crash-Safe Phone Sync Endpoints

Every phone request requires `Authorization: Bearer <device_token>`. The server resolves `(device_id, ecosystem)` exclusively from the token and rejects contradictory body fields (`403`).

### 2.1 `POST /api/v1/sync/push`
Idempotent by `batch_id` and `(ecosystem, origin_record_id)`:
- Accepts `batch_id`, `pushed_at`, `activity_samples[]`, `hr_samples[]`, `workouts[]`, and `deletions[]` (with explicit provenance hints when known).
- Runs read-only ingestion, legacy mirror collapse (`collapsed_mirrors`), interval reconciliation, and dual-workout pairing in **one serialized SQLite transaction**. Emits zero outbound `sync_outbox` operations (`has_outbound_changes` is always `false`).
- Returns `{ batch_id, duplicate_batch, accepted_samples, accepted_workouts, processed_deletions, collapsed_mirrors, active_pairs, needs_review_count, has_outbound_changes }`.

### 2.2 `POST /api/v1/workouts/{origin_record_id}/route`
Stage-2 Android foreground GPS route attachment (Vault-only under read-only cutover):
- Validates against `tombstones` (rejects with `409 workout_deleted` if the workout was deleted) and `route_revision` (rejects stale revisions with `409 stale_route`).
- Stores the route stream in the Vault, increments `route_revision`, invalidates cached `comparison_reports`, and emits zero outbound iOS/HealthKit write operations (`emitted_route_outbox_seq: null`).

### 2.3 `GET /api/v1/sync/pull?after_seq={seq}&max_items=100&max_bytes=2097152` (Disabled by Read-Only Cutover)
- Retained for backward compatibility with older phone clients.
- Because outbound health writes are permanently disabled (`outbound_health_writes = "disabled"`), this endpoint always returns `{ next_seq: after_seq, has_more: false, operations: [] }` regardless of any legacy rows in `sync_outbox` (which are marked `acked_at = 'blocked:readonly_cutover'`).

### 2.4 `POST /api/v1/sync/ack` (No-Op Under Read-Only Cutover)
- Retained for backward compatibility with older phone clients sending legacy ACKs:
```json
{
  "acks": [
    {
      "outbox_seq": 412,
      "target_id": "tgt-workout-1",
      "applied_revision": 2,
      "status": "synced",
      "components": [
        { "component_kind": "workout", "sync_identifier": "pb:w:1:workout", "destination_local_id": "hk-uuid-9a4e..." }
      ]
    }
  ]
}
```
- Safely ignores all incoming legacy/stale ACKs (`{ applied: 0, ignored_stale: acks.length }`) without mutating `sync_targets`, `mirror_components`, or `sync_outbox`.

---

## 3. Unified Web Dashboard & Vault Control Endpoints

- `GET /api/v1/healthz` — Vault liveness, version, SQLCipher size, relay latency, Keychain status, and read-only cutover counters (`outbound_health_writes: "disabled"`, `outbox_pending: 0`, `blocked_legacy_outbox_ops`, `preserved_mirror_components`).
- `GET /api/v1/overview?date=YYYY-MM-DD` — Unified daily totals (steps, distance, active kcal + partial-coverage scope), watch-first timeline segments, device health cards, and recent workouts.
- `GET /api/v1/triage` — Workout ledger with counts (`needs_review`, `paired`, `queued`, `gps_pending`, `synced`).
- `POST /api/v1/triage/{id}/decision` — `{ decision: "keep_separate" | "pair" | "undo", partner_workout_id? }` (non-destructive, updates Vault pairing and canonical reconciliation transactionally without queuing outbound OS health writes).
- `GET /api/v1/comparisons` & `GET /api/v1/comparisons/{pair_id}` — Cached deterministic comparison report (scorecard, 1 Hz HR series + lag/bias/MAE/coverage, dual GPS tracks + drift, per-km splits).
- `POST /api/v1/comparisons/{pair_id}/unpair` & `/restore` — Unpairs dual-recorded workout inside the Vault (zero outbound writes to Apple Health or Health Connect) and supports Undo.
- `GET /api/v1/audit?date=YYYY-MM-DD&window=walk|sprint|afternoon&metric=steps|hr|distance|energy` — Multi-lane reconciliation timeline, policy history, coverage audit decisions, and minute-by-minute side-by-side comparison rows.
- `GET /api/v1/policy` & `POST /api/v1/policy` — Reads immutable `policy_versions` history; appends a new version (`Policy vN`) on primary-watch switch without rewriting history.
- `GET /api/v1/devices`, `POST /api/v1/devices/{id}/revoke`, `POST /api/v1/vault/pause` — Device lifecycle & sync pause controls.
- `GET /api/v1/diagnostics` — Sanitized operational audit log (zero secrets or raw coordinates) plus read-only cutover status (`outbound_health_writes`, `outbox_pending`, `blocked_legacy_outbox_ops`, `preserved_mirror_components`).
- `GET /api/v1/events` — Server-Sent Events stream (`sync_completed`, `triage_updated`, `policy_updated`, `relay_status`).
- `POST /api/v1/export/full` — User-initiated full vault export (owner-authenticated local/admin only, explicit and separate from training-only exports). Requires owner auth, returns `Cache-Control: no-store`, and writes a counts-only audit event with zero health values or GPS coordinates.

### 3.1 Full Vault Export Scope & Credential Exclusion
Both `POST /api/v1/export/full` and the local CLI `pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--json]` (atomic `0600` JSON) emit all vault data types:
- Canonical workouts, reconciled passive intervals, and reconciled sleep sessions.
- Raw workouts, workout streams, activity/HR samples, sleep sessions, HRV, and RHR.
- Hearth Fit gyms, routines, workouts, sets, exercise preferences, reviews, and workout links.
- Dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policy history, tombstones, and `training_tombstones`.

Plaintext exports strictly omit `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.

---

## 4. Local Encrypted Backup & Clean-Vault Restore (CLI)

- `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` — Produces a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` with SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
- `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` — Verifies manifest integrity, SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refuses to overwrite an existing database unless `--force` is specified), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
