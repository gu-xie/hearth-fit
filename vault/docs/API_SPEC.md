# PulseBridge v2 — Sync, E2EE & Dashboard API Specification

Base paths:
- **Account phone relay:** `https://app.hearthfit.app/phone/api/v1` routes to the account’s primary vault over its outbound WebSocket. The two paths below remain for local administration and installed clients.
- **Local / Tailscale Direct:** `http://127.0.0.1:8787/api/v1` (or `https://pulsebridge.<tailnet>.ts.net/api/v1`)
- **Cloudflare Relay:** `https://pulsebridge.<account>.workers.dev/api/v1` (forwarded over `VaultRelayDO` persistent WebSocket directly into the Mac mini Vault's in-process Axum router)

All responses send `Cache-Control: no-store`. Health payloads and credentials are never written to HTTP logs.

---

## 1. Authentication & Application-Layer E2EE

### 1.1 Google account linking

The Mac starts a system browser session via the local owner-authenticated `POST /api/v1/account/google/start` endpoint. Its response contains the browser URL. The Mac binds a temporary loopback callback and keeps the PKCE verifier in memory. A successful callback redeems the single-use grant at the [account Worker](../../docs/ACCOUNT_API.md), stores the vault credential and activates the outbound connection. A different existing primary vault requires explicit confirmation and a fresh grant. The Mac exposes progress in `GET /api/v1/account/status` under `google_sign_in`. Use `POST /api/v1/account/google/cancel` to abandon a pending sign-in.

The Worker verifies the mobile session and supplies its subject and session ID on the vault’s authenticated poll. The vault checks the subject, active link, expiry and device key before sealing the enrollment to the phone. The sealed response omits the relay address. Active device keys cannot be overwritten. The legacy device pairing routes remain for compatibility with previously installed clients. The Mac UI offers only Google linking.

The account relay uses a separate device-scoped bearer. With `H` denoting lowercase SHA-256 hex over UTF-8 bytes, a phone sends `H("hearthfit-relay-v1:" + H(device_token))`. The Mac sends only its hash to the Worker when publishing a route. A dedicated in-process router resolves the scoped bearer against local token hashes. Direct and legacy transports retain the original bearer scheme. The relay strips `/phone` before dispatch, so E2EE authentication binds the canonical `/api/v1/…` path. Heartbeats publish routes for previously paired devices without rotating credentials.

### 1.2 Authenticated v2 E2EE Sync Envelope (Phone Agents ↔ Mac Vault)
Phone sync endpoints over the Cloudflare relay—and **all** training sync/conflict endpoints (`/api/v1/sync/training/*`, `/api/v1/sync/conflicts*`) and canonical phone feed endpoints (`/api/v1/sync/canonical/*`) on every transport (LAN and relay)—require a sender-authenticated **v2 E2EE Envelope** (`Content-Type: application/vnd.pulsebridge.e2ee+json`):
```json
{
  "version": 2,
  "device_id": "iphone_duo",
  "ephemeral_pubkey_b64": "...",
  "nonce_b64": "...",
  "ciphertext_b64": "..."
}
```
- Key agreement (Noise-IK dual-DH): `IKM = X25519(ephemeral_priv, recipient_pub) || X25519(sender_static_priv, recipient_pub)` → `HKDF-SHA256(info = "pulsebridge-e2ee-v2:" + device_id + ":" + method + ":" + path)` → 32-byte key.
- Cipher: `XChaCha20-Poly1305` with 24-byte random nonce and AAD = `device_id|method|path|sender_pubkey_hex`.
- Responses are symmetrically sealed back to the enrolled phone's verified `X25519` public key. Neither a compromised relay nor a stolen Bearer token can decrypt payloads or forge envelopes without the sender's static X25519 key. Cloudflare `VaultRelayDO` sees only authenticated ciphertext.

---

## 2. Read-Only Health & Training Phone Sync Endpoints

Every phone request requires the appropriate `Authorization: Bearer` credential from §1.1. The server resolves `(device_id, ecosystem)` exclusively from the token and rejects contradictory body fields (`403`). Phones operate in **read-only health mode**: they ingest opt-in health observations into the Mac mini Vault and perform **zero writes, updates, or deletions** in Apple Health or Health Connect.

### 2.1 `POST /api/v1/sync/push`
Idempotent by `batch_id` and `(ecosystem, origin_record_id)`:
- Accepts `batch_id`, `pushed_at`, `activity_samples[]`, `hr_samples[]`, `workouts[]` (including `originating_app` and `device_kind`), and `deletions[]` (with explicit provenance hints when known).
- Runs read-only ingestion, legacy mirror collapse (`collapsed_mirrors`), `hearth-dedupe` / interval reconciliation, and canonical state updates in **one serialized SQLite transaction**. Emits zero outbound `sync_outbox` operations (`has_outbound_changes` is always `false`).
- Returns `{ batch_id, duplicate_batch, accepted_samples, accepted_workouts, processed_deletions, collapsed_mirrors, active_pairs, needs_review_count, has_outbound_changes }`.

### 2.2 `POST /api/v1/workouts/{origin_record_id}/route`
Stage-2 Android foreground GPS route attachment (Vault-only under read-only cutover):
- Validates against `tombstones` (rejects with `409 workout_deleted` if the workout was deleted) and `route_revision` (rejects stale revisions with `409 stale_route`).
- Stores the route stream in the Vault, increments `route_revision`, invalidates cached `comparison_reports`, and emits zero outbound iOS/HealthKit write operations (`emitted_route_outbox_seq: null`).

### 2.3 Training Log & Sync Conflict Endpoints (`/api/v1/sync/training/*` & `/api/v1/sync/conflicts*`)
All four device-authenticated training sync and conflict endpoints enforce mandatory sender-authenticated **v2 E2EE** on both LAN and relay (rejecting plaintext POST requests and explicit plaintext GET opt-outs with `415 e2ee_required`, non-v2 envelopes with `400 e2ee_v2_required`, devices lacking an enrolled X25519 pubkey with `403 missing_device_pubkey`, and owner/dashboard credentials with `403 dashboard_path_forbidden`, while always sealing responses as v2 E2EE envelopes):
- `POST /api/v1/sync/training/push` — Revision-checked Hearth Fit training mutations (gyms, routines, workouts, sets, preferences, reviews, triage decisions, day plan overrides) with per-field conflict detection. Supports `upsert_day_plan_override` (`{ date: "YYYY-MM-DD", day_plan_kind: "cardio" | "rest" }`) and `delete_day_plan_override` (`{ date: "YYYY-MM-DD" }`).
- `GET /api/v1/sync/training/pull` — Delta pull of training entities (including `day_plan_overrides`, `triage_decisions`) and tombstones since a Vault revision.
- `GET /api/v1/sync/conflicts` and `POST /api/v1/sync/conflicts/{conflict_id}/resolve` supply history and support older clients. Same-field conflicts with known edit times are resolved in the push transaction. Only ambiguous recording decisions need user input.

Inside the encrypted push body, optional `field_edits` maps mutation IDs to field names and RFC 3339 edit times. A creation may use `*` as its default time. The phone refreshes `client_clock` on each transmission and preserves edit times, batch ID and mutation IDs across retries. The vault corrects clock offsets over two minutes using that sample. Concurrent writes compare normalized time in milliseconds, then device ID and mutation ID in lexical order. Both values remain in resolved history. Legacy concurrent edits without a reliable order preserve the accepted value. The open list in a pull is a snapshot. Resolved history is incremental.

### 2.4 `GET /api/v1/sync/pull?after_seq={seq}&max_items=100&max_bytes=2097152` (Disabled by Read-Only Cutover)
- Retained for backward compatibility with older phone clients.
- Because outbound health writes are permanently disabled (`outbound_health_writes = "disabled"`), this endpoint always returns `{ next_seq: after_seq, has_more: false, operations: [] }` regardless of any legacy rows in `sync_outbox` (which are marked `acked_at = 'blocked:readonly_cutover'`).

### 2.5 `POST /api/v1/sync/ack` (No-Op Under Read-Only Cutover)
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

## 3. End-to-End Encrypted Canonical Phone Feed (`/api/v1/sync/canonical/*`)

The canonical phone feed delivers the Vault's unified deduplicated workouts, local health summaries, triage queue, and conflict state directly to enrolled iOS and Android phones.

### 3.1 Mandatory E2EE & Relay Isolation Rules
- **Phone sync path only:** All `/api/v1/sync/canonical/*` routes live strictly under the phone E2EE sync path (`isPhoneSyncRoute` in `vault/cloud/src/index.ts` and the device-authenticated router in `vault/crates/server`).
- **Never routed through the Cloudflare dashboard path:**
  - Any attempt to reach `/api/v1/canonical*` or `/api/v1/dashboard/canonical*` is blocked at the Cloudflare relay edge with `403 dashboard_path_forbidden` (even if `DASHBOARD_ACCESS_TOKEN` is configured and presented).
  - Any request to `/api/v1/sync/canonical/*` carrying `x-pulsebridge-owner-token` or reusing `DASHBOARD_ACCESS_TOKEN` as Bearer auth is rejected with `403 dashboard_path_forbidden`.
  - Requests lacking a device `Authorization: Bearer <device_token>` header fail closed with `401 device_auth_required`.
- **Mandatory v2 E2EE on every request and response:**
  - `POST` requests to `/api/v1/sync/canonical/*` without `Content-Type: application/vnd.pulsebridge.e2ee+json` are rejected with `415 e2ee_required` at both the Cloudflare relay edge and the Vault.
  - All responses from `/api/v1/sync/canonical/*` are sealed as v2 authenticated E2EE envelopes to the caller's enrolled `X25519` public key (failing closed if no verified public key is enrolled).

### 3.2 `GET /api/v1/sync/canonical/feed`
Returns an E2EE-encrypted canonical snapshot/delta for the authenticated phone:
- **Canonical workouts:** Multi-source deduplicated workouts produced by `hearth-dedupe` (any number of distinct sources when every pair matches within the 15-minute window, fixed richness score and tie-breakers), preserving full source attribution without deleting raw records.
- **Local health summaries (all labeled `is_estimate: true`):**
  - **Readiness** (`health_summary.readiness`): sleep (main overnight session only), HRV, resting HR weighted estimate against preceding 28-day baselines requiring at least `7` valid prior baseline days for every component (`hrv_baseline_days`, `rhr_baseline_days`, and `sleep_baseline_days`); returns `null` + `not_enough_data` when any component lacks today's reading or `< 7` prior baseline days.
  - **Precomputed Readiness Components** (`health_summary.readiness_components`): nested directly under `health_summary` (zero payload duplication) for phone readiness cards and cross-platform parity:
    ```json
    {
      "hrv_scores": [
        {
          "device_id": "watch_ios_1",
          "method": "sdnn",
          "score": 85,
          "raw_score": 85.0,
          "baseline_days": 28,
          "baseline_ms": 60.0,
          "last_night_ms": 66.0
        }
      ],
      "resting_score": 85,
      "resting_raw_score": 85.0,
      "resting_baseline_days": 28,
      "resting_source_device_id": "watch_ios_1",
      "sleep_score": 90,
      "sleep_raw_score": 90.0,
      "sleep_baseline_days": 7,
      "is_estimate": true
    }
    ```
    - `hrv_scores`: Computed independently for every `(device_id, method)` series with both a current-day reading and at least `7` valid baseline days in the preceding 28 days (`score` = rounded `0..=100` clamped `75 + 100 * (last_night_ms - baseline_ms) / baseline_ms`; `raw_score` = clamped floating-point score). Strictly separated by `(device_id, method)` with normalized lowercase `method` (e.g. `rmssd`, `sdnn`) and sorted deterministically by `(device_id, method)`. Series with `< 7` baseline days are never emitted.
    - `resting_score` / `resting_raw_score`: Rounded `0..=100` integer and clamped floating-point resting HR component score (`75 - 200 * (last_night - baseline) / baseline`) emitted independently only when the selected RHR source has both a current-day reading and at least `7` valid baseline days in the preceding 28 days; otherwise `null` (with `resting_baseline_days` and `resting_source_device_id` still reported honestly).
    - `sleep_score` / `sleep_raw_score`: Rounded `0..=100` integer and clamped floating-point sleep component score (`100 * min(hours_asleep / sleep_goal_hours, 1.0)`) computed strictly from the single main overnight sleep session and emitted only when both today's main overnight sleep duration is present and `sleep_baseline_days >= 7` (valid main overnight sleep days in `[target_date - 28, target_date - 1]`); otherwise `null` (with `sleep_baseline_days` always reported honestly).
    - `is_estimate`: Always `true`.
  - **Sleep** (`health_summary.sleep`): `last_night` holds the single main overnight sleep session (longest asleep duration on the wake date, never summing naps), `sleep_baseline_days` reports valid prior baseline days in the preceding 28 days, `naps` (`sleep.naps`) preserves separate non-main daytime nap sessions on `target_date` without adding them to `last_night` or readiness sleep, efficiency is computed only when both asleep and in-bed exist and `in_bed > 0`, plus stages and 7-day history.
  - **Strain & daily activity** (`health_summary.strain`, `health_summary.daily_activity`):
    - Workout load uses active minutes from `raw_workouts.active_duration_sec` (excluding pause time, falling back to canonical elapsed duration only when no `raw_workouts` active duration exists, such as pure local Hearth Fit sessions).
    - `strain.workout_load` reports canonical workout load sum (when workouts exist, else `null`).
    - `strain.daily_load` (`workout_load + steps / 1000`) is returned only when daily steps are present; when steps are missing, `daily_load` is `null`, `strain.missing_reason` is `"Steps missing"`, and `workout_load` + workout `contributors` are still returned alone.
    - `strain.seven_day_average` is the mean of valid `daily_load` values over the previous 7 days `[target_date - 7, target_date - 1]`, excluding `target_date` (today).
    - Watch-first deduplicated steps, distance, active energy, plus `may_include_duplicates` flag when unresolved triage items exist.
  - **Honest missingness & HRV separation:** Missing metrics are returned as `null`, never `0`; HRV baselines and `readiness_components.hrv_scores` are tracked and returned strictly per `(device_id, method)` (e.g. `rmssd` vs. `sdnn` are never combined).
- **Triage queue & open conflicts:** Unresolved ambiguous workout overlaps plus any open `canonical_triage_conflicts` showing both competing offline proposals to both phones.

### 3.3 `POST /api/v1/sync/canonical/triage`
Mandatory v2 E2EE request + response for non-destructive triage decisions (`base_revision`, `mutation_id`, decision proposal):
- **Idempotent:** Replaying the same `mutation_id` returns the previously recorded outcome via `canonical_triage_mutations`.
- **Ambiguous overlaps.** Canonical proposals concern the identity of distinct source recordings. When the match is ambiguous, both phones can review the proposals. The original workouts remain intact.

### 3.4 `POST /api/v1/sync/canonical/triage/conflicts/{conflict_id}/resolve`
Mandatory v2 E2EE request + response to explicitly resolve an open offline triage conflict (choosing one of the competing proposals, keeping unresolved, or applying an explicit decision). Updates `canonical_triage_decisions`, marks the conflict resolved in `canonical_triage_conflicts`, and advances the Vault revision so all phones converge on the resolved canonical view.

### 3.5 `POST /api/v1/sync/canonical/health`
Mandatory v2 E2EE request + response for read-only ingest of opt-in phone health metrics into Schema v6 tables:
- Accepts sleep sessions (`raw_sleep_sessions`), HRV samples with explicit measurement method and device provenance (`raw_hrv_samples`), and resting heart rate samples (`raw_rhr_samples`), each carrying optional `source_revision` (defaults to `1`) and `is_deleted`.
- **Revision & tombstone enforcement:**
  - Delayed stale uploads (`incoming_revision < existing_revision`) do not overwrite newer active rows and increment `ignored_stale`.
  - Deletions (`is_deleted: true`) record durable tombstones in `health_sample_tombstones` (and in `hearth-dedupe` for sleep), including delete-before-ingest, and soft-delete any existing row.
  - Any subsequent non-deleted upload for a tombstoned `(ecosystem, entity_type, origin_record_id)` is blocked (never resurrected, even at higher `source_revision`) and increments `blocked_tombstoned`.
- Returns `{ vault_revision, read_only_health, accepted_sleep, accepted_hrv, accepted_rhr, ignored_stale, blocked_tombstoned }`.
- Missing optional fields remain `null` and are never coerced to zero.

### 3.6 `GET /api/v1/sync/canonical/trends`
Mandatory v2 E2EE response (sealed with `method = "GET"`, `path = "/api/v1/sync/canonical/trends"`, canonical path without query string) returning up to 90 inclusive calendar days (oldest-first) of Vault-stored daily health aggregates for paired iOS and Android clients:
- **Authentication & E2EE enforcement:** Requires paired device `Authorization: Bearer <device_token>` (rejects owner/dashboard tokens with `403 dashboard_path_forbidden`, revoked devices with `403 device_revoked`, devices without an enrolled X25519 pubkey with `403 missing_device_pubkey`, and explicit plaintext opt-outs via `x-pulsebridge-e2ee` or `Accept` with `415 e2ee_required`).
- **Query parameters (all optional):**
  - `through=YYYY-MM-DD` — inclusive end calendar date in `tz_offset_minutes` (defaults to current calendar date in `tz_offset_minutes`).
  - `from=YYYY-MM-DD` — inclusive start calendar date (`from <= through`, inclusive span `1..=90`; invalid dates return `400 invalid_date`, invalid spans return `400 invalid_date_range`).
  - `days=1..90` — inclusive day count (defaults to `90` when `from` is omitted, setting `from = through - (days - 1)`; if supplied alongside `from`, must equal `(through - from) + 1` or returns `400 invalid_date_range`).
  - `tz_offset_minutes=-840..840` — minutes east of UTC (default `0`; out-of-range returns `400 invalid_tz_offset`).
  - `sleep_goal_hours` — finite positive sleep goal in hours (default `8.0`; non-finite or `<= 0` returns `400 invalid_sleep_goal`).
- **Decrypted response payload:**
  ```json
  {
    "vault_revision": 42,
    "read_only_health": true,
    "from": "2026-10-02",
    "through": "2026-12-30",
    "tz_offset_minutes": -360,
    "sleep_goal_hours": 8.0,
    "is_estimate": true,
    "days": [
      {
        "date": "2026-10-02",
        "readiness": 81,
        "sleep_minutes": 452,
        "strain": 74.25,
        "hrv": [
          {
            "device_id": "apple_watch_ultra_3",
            "method": "sdnn",
            "value_ms": 62.5,
            "source_label": "Apple Watch Ultra 3"
          }
        ],
        "resting_bpm": 52.0,
        "steps": 8420,
        "distance_km": 6.31,
        "active_kcal": 540.0
      }
    ],
    "baselines": {
      "window_days": 28,
      "min_days": 7,
      "from": "2026-12-02",
      "through": "2026-12-29",
      "readiness": { "median": 82.5, "days_count": 14, "min_days": 7, "days_needed": 0 },
      "sleep_minutes": { "median": 456.0, "days_count": 21, "min_days": 7, "days_needed": 0 },
      "strain": { "median": 64.25, "days_count": 18, "min_days": 7, "days_needed": 0 },
      "resting_bpm": { "median": 53.0, "days_count": 28, "min_days": 7, "days_needed": 0 },
      "hrv": [
        {
          "device_id": "apple_watch_ultra_3",
          "method": "sdnn",
          "source_label": "Apple Watch Ultra 3",
          "median_ms": 60.0,
          "days_count": 28,
          "min_days": 7,
          "days_needed": 0
        }
      ]
    }
  }
  ```
- **Semantics:**
  - `days` always contains `(through - from) + 1` inclusive calendar slots strictly oldest-first (`from..=through`).
  - Empty vaults return `200 OK` (E2EE-sealed) with all requested calendar slots having scalar fields `null` and `hrv: []`, and `baselines` having `median: null`, `days_count: 0`, `min_days: 7`, `days_needed: 7`, and `hrv: []`.
  - Sparse/gap days preserve `null` and `hrv: []`; measured `0` remains `0` / `0.0`.
  - Each day is computed via the exact §11 `compute_health_summary` pipeline (loading 28 preceding baseline days prior to `min(from, through - 28)` so every day in both `[from, through]` and `[through - 28, through - 1]` has its full 28-day baseline): `readiness` is `null` unless `status == "ready"` (`>= 7` prior baseline days for sleep, HRV, and RHR), `sleep_minutes` reflects only the main overnight sleep session (never summing naps), `strain` is full-precision `daily_load` (`null` if steps are missing), and `hrv` is strictly separated and sorted by `(device_id, method)`.
  - **`baselines` (§11 28-day median baselines, strictly excluding `through` / today):**
    - Anchored strictly to `[through - 28, through - 1]` (`window_days: 28`, `min_days: 7`, `from: through - 28`, `through: through - 1`) and invariant to the requested `from` / `days` span. Mutating `through` (today) never changes `baselines`.
    - §11 defines only the 28-day median (no IQR / usual-range band is fabricated).
    - When `days_count < 7`, `median` / `median_ms` is always `null` and `days_needed == 7 - days_count`. When `days_count >= 7`, `days_needed == 0` and `median` / `median_ms` is the exact §11 28-day median over `[through - 28, through - 1]`.
    - `readiness` summarizes prior `Ready` readiness scores (`0..=100`); `sleep_minutes` summarizes prior qualifying main overnight sleep durations in minutes (never summing naps; `days_count` matches `health_summary.sleep.sleep_baseline_days`); `strain` summarizes prior valid §11 `daily_load` days (steps present); `resting_bpm` matches `health_summary.resting_hr.baseline_median_bpm` and `baseline_days`; and `hrv` matches `health_summary.hrv.baselines` strictly separated and deterministically sorted by `(device_id, method)`.

### 3.5 Extended Health Read-Set Ingest, Phase A Debug Inventory & Phase B Health Detail Endpoints (Schema v8)
All routes below are mounted under `/api/v1/sync/canonical/*` with device Bearer auth, dashboard/owner token rejection (`403 dashboard_path_forbidden`), and mandatory v2 authenticated E2EE:

- `POST /api/v1/sync/canonical/health` (extended backward-compatible request):
  - Keeps `batch_id`, `sleep_sessions` (adding optional `start_zone_offset_sec`, `end_zone_offset_sec`, `tz_name`), `hrv_samples`, `rhr_samples`, and adds `#[serde(default)]` arrays `heart_rate_samples`, `vital_samples`, `body_samples`, `activity_samples`.
  - Pre-validates every item before mutating SQLCipher: deferred v1.1 metrics (nutrition, hydration/water, caffeine, blood glucose, height, body water/bone mass, basal metabolic rate, mindfulness, cycle, clinical records) fail with `400 deferred_metric_excluded`, and unknown/mismatched metrics fail with `400 invalid_metric_type`.
  - Supports idempotent upserts, monotonic `source_revision` guards (`ignored_stale`), and durable deletion tombstones (`is_deleted: true` -> `health_sample_tombstones`, blocking resurrection via `blocked_tombstoned`) across all 7 families.
  - Response adds `accepted_heart_rate`, `accepted_vitals`, `accepted_body`, `accepted_activity`. Audit logs and SSE events record counts, `device_id`, and `vault_revision` only—zero raw health values.
- `GET /api/v1/sync/canonical/debug/health-inventory` (Phase A debug-only):
  - Fail-closed in release (`404 debug_endpoint_disabled` unless `debug_health_inventory_enabled` is true via debug builds or `PULSEBRIDGE_DEBUG_HEALTH_VIEW=1`).
  - Returns E2EE-sealed counts, tombstone counts, `first_recorded_at`/`last_recorded_at` (`null` when 0, never `0`), and `per_device` (`device_id`, `ecosystem`, `device_kind`, `originating_app`, `method`) for all 29 canonical types in `vault/contracts/health-read-set.json`. Zero raw measurements returned or logged.
- `GET /api/v1/sync/canonical/health/sleep`, `GET /api/v1/sync/canonical/health/hrv`, `GET /api/v1/sync/canonical/health/rhr` (Phase B):
  - Accept `from`, `through`, `days` (`1..=90`), `tz_offset_minutes` (`-840..=840`), and `sleep_goal_hours` (on `/sleep`).
  - `/health/sleep` returns reconciled nightly sleep sessions, separate naps, stages, stage totals, efficiency, zone offsets, provenance, and the unchanged §11 28-day sleep baseline.
  - `/health/hrv` returns daily/raw HRV strictly partitioned by `(device_id, method)` (`sdnn` vs. `rmssd`, never merged) with independent §11 28-day median baselines (`min_days = 7`).
  - `/health/rhr` returns daily selected RHR with watch-priority provenance, raw samples, and the unchanged §11 28-day median baseline (`min_days = 7`).

---

## 4. Unified Web Dashboard & Vault Control Endpoints

Owner-authenticated (`DASHBOARD_ACCESS_TOKEN` on the Cloudflare edge when remote, plus Vault owner token). **Never serves the `/api/v1/sync/canonical/*` phone feed.**

- `GET /api/v1/healthz` — Vault liveness, version, SQLCipher size, relay latency, Keychain status, and read-only cutover counters (`outbound_health_writes: "disabled"`, `outbox_pending: 0`, `blocked_legacy_outbox_ops`, `preserved_mirror_components`).
- `GET /api/v1/overview?date=YYYY-MM-DD` — Unified daily totals (steps, distance, active kcal + partial-coverage scope), watch-first timeline segments, device health cards, and recent workouts.
- `GET /api/v1/triage` — Workout ledger with counts (`needs_review`, `paired`, `queued`, `gps_pending`, `synced`).
- `POST /api/v1/triage/{id}/decision` — `{ decision: "keep_separate" | "pair" | "undo", partner_workout_id? }` (non-destructive, updates Vault pairing and canonical triage state transactionally without queuing outbound OS health writes).
- `GET /api/v1/comparisons` & `GET /api/v1/comparisons/{pair_id}` — Cached deterministic comparison report (scorecard, 1 Hz HR series + lag/bias/MAE/coverage, dual GPS tracks + drift, per-km splits).
- `POST /api/v1/comparisons/{pair_id}/unpair` & `/restore` — Unpairs dual-recorded workout non-destructively inside the Vault (zero outbound writes to Apple Health or Health Connect) and supports Undo.
- `GET /api/v1/audit?date=YYYY-MM-DD` — Returns all canonical `intervals` for export decisions, the reporting `date` (older clients that omit it retain the Overview default of 2026-12-30), and `raw_dual_minutes`. These are undeleted step samples lasting at most one minute, selected by start time from 06:00 UTC inclusive to the next 06:00 UTC exclusive. The dashboard groups them by start minute and ecosystem.
- `GET /api/v1/policy` & `POST /api/v1/policy` — Reads immutable `policy_versions` history; appends a new version (`Policy vN`) on primary-watch switch without rewriting history.
- `GET /api/v1/devices`, `POST /api/v1/devices/{id}/revoke`, `POST /api/v1/vault/pause` — Device lifecycle & sync pause controls.
- `GET /api/v1/diagnostics` — Sanitized operational audit log (zero secrets or raw coordinates) plus read-only cutover status (`outbound_health_writes`, `outbox_pending`, `blocked_legacy_outbox_ops`, `preserved_mirror_components`).
- `GET /api/v1/events` — Server-Sent Events stream (`sync_completed`, `triage_updated`, `policy_updated`, `relay_status`).
- `POST /api/v1/export/full` — User-initiated full vault export (owner-authenticated local/admin only, explicit and separate from training-only exports). Requires owner auth, returns `Cache-Control: no-store`, and writes a counts-only audit event with zero health values or GPS coordinates.

### 4.1 Full Vault Export Scope & Credential Exclusion
Both `POST /api/v1/export/full` and the local CLI `pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` (atomic JSON created with `0600` permissions before writing plaintext; refuses to overwrite an existing export unless `--force` is passed) emit all vault data types:
- Canonical workouts, reconciled passive intervals, and reconciled sleep sessions.
- Raw workouts, workout streams, activity/HR samples, sleep sessions, HRV, RHR, vitals (`raw_vital_samples`), and body measurements (`raw_body_samples`) including Schema v6/v8 `source_revision` and provenance/timezone columns.
- Hearth Fit gyms, routines, workouts, sets, exercise preferences, reviews, and workout links.
- Dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policy history, tombstones, `training_tombstones`, and `health_sample_tombstones`.

Plaintext exports strictly omit `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.

---

## 5. Local Encrypted Backup & Clean-Vault Restore (CLI)

- `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` — Produces a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` with SHA-256 database and per-table digests, and optional `vault.json`), strictly excluding plaintext keys (`master.key`, `relay.token`).
- `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` — Verifies manifest integrity, SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refuses to overwrite an existing database or stored master key unless `--force` is specified), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.

### Canonical history lower bound (#131)

The encrypted canonical feed includes an optional `earliest_history_date`
in the request's UTC offset. It spans the merged data sources, independent
of the selected day. Clients use it to page the existing trends and sleep
reads in windows up to 90 days, newest first. Use canonical workouts once
across the whole timeline. Refresh a mixed-revision snapshot on the next
read. The phone retains encrypted summaries for offline browsing.

### Sleep reports

The encrypted canonical sleep response adds `latest_completed` within the requested range, `schedule`, a daily `headline` and an optional session `report`. See [the synthetic example](../contracts/sleep-v2-night.json). Use `report.timeline` for the clipped display partition. Durations are elapsed milliseconds, percentages are on a 0–100 scale and absent stage keys mean unrecorded. Awake time is outside the asleep percentage denominator. Missing reports indicate an older vault. The existing duration and raw stage fields remain available.

The 30-day comparisons exclude the selected date and other sleep. Each metric has an independent count and needs seven observations for its mean and interpolated quartiles. The existing readiness baseline stays separate. The main report includes private overnight vital readings by metric with source, fallback status, and reasons for missing rows. Heart-rate bins use the same absolute axis as stages. A split period carries `split_gap_ms` on the corresponding other session.

The [authenticated, read-only dashboard GET](../../docs/ACCOUNT_API.md#56-read-only-dashboard-transport) carries the selection in `X-Dashboard-Night`, never the URL. Without it, sleep is limited to daily durations. Dashboard reads skip overnight vital collection. Never serialize a phone report, record identifier, device name or raw source.

- `latest` or an in-range YYYY-MM-DD adds `sleep_date`, `sleep_goal_minutes`, `sleep_naps` and a nullable `sleep_night`. Each interval has `start_ms`, `end_ms`, `asleep_ms` and nullable `start_zone_offset_sec` and `end_zone_offset_sec`. Each nap also has nullable `split_gap_ms`.
- The selected night adds `stages` (only `start_ms`, `end_ms`, `stage` in the contiguous display partition), `headline`, `partial`, `source`, `other_recordings` (friendly `source`, `asleep_ms`, `selection_reason`), `awakenings` (count), `continuity_percent`, `in_bed_ms`, `different_source_majority` and `comparisons`. Stage values are awake, rem, core, deep, unspecified and unknown. The relay also accepts the legacy shape with only `sleep_night` containing times, offsets and stages or null.
- Each comparison has `count`, `mean`, `p25` and `p75` for one of `asleep_ms`, `awake_ms`, `rem_ms`, `core_ms`, `deep_ms`, `unspecified_ms`, `awakenings`, `continuity_percent` and `efficiency_percent`. Use D−30 through D−1. Missing nights and naps never contribute. The three statistics are null below seven eligible observations.
- `trends` adds only `sleep_goal_minutes` and `sleep_trends`, aligned with the 90 daily readings. Each row has `nap_ms` and, for completed main sleep, `onset` and `wake` in local minutes since midnight, `zone_changed`, a friendly `source` and `headline`. No stage intervals, comparisons or other recording details are returned.
