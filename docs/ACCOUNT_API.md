# Hearth Fit Account Control Plane API Contract (`app.hearthfit.app`)

Status: v1 for #131 (shared contract for Mac Vault, iOS/iPhone Duo, Android, and Web Dashboard #66).
Shared TypeScript types: [`cloud/src/contract.ts`](../cloud/src/contract.ts).

---

## 1. Overview & Security Boundaries

The Hearth Fit Account Control Plane is a standalone Cloudflare Worker (`hearth-fit-account`) backed by Cloudflare D1 at `https://app.hearthfit.app`. It handles:

1. Google OIDC sign-in (Authorization Code + PKCE `S256` + `state` + `nonce`, scopes `openid email profile` only) with a strict single-account deploy-time allowlist (`ALLOWED_ACCOUNT_EMAIL`).
2. Server-side hashed sessions (14-day TTL) for browser (`__Host-hearthfit_session` host-only cookie) and mobile (`Authorization: Bearer hfs_...`).
3. Mac Vault account linking (system browser and S256 PKCE) and enforcement of exactly one active primary vault per account.
4. Phone vault discovery, approval-request brokering (with Vault-sealed v2 E2EE enrollment), existing-device attachment, and revocation coordination.
5. Read-only web dashboard summaries from the linked Mac. They travel over TLS (WSS from the Mac, HTTPS to the browser) through Cloudflare and the Hearth relay. Both can read the summaries in transit. The summaries are not end-to-end encrypted. Phone sync stays end-to-end encrypted.

**What the control plane never persists**
- Zero health values, workouts, sleep sessions, HRV, heart rate, or training logs.
- Zero phone private keys or raw phone sync device tokens (enrollment tokens are sealed by the Mac Vault to the phone's X25519 public key before being posted here).
- Zero plaintext session tokens, vault link tokens, or native authorization grants (only SHA-256 hex hashes are stored in D1).

### 1.1 Authentication Mechanisms

| Caller | Mechanism | Token Prefix | Storage |
| --- | --- | --- | --- |
| Web browser (`app.hearthfit.app`) | Cookie `__Host-hearthfit_session` (`HttpOnly; Secure; SameSite=Lax; Path=/`, no `Domain`) | `hfs_` | SHA-256 hash in `sessions` |
| iOS / iPhone Duo / Android | `Authorization: Bearer <session_token>` | `hfs_` | SHA-256 hash in `sessions` (Keychain / Keystore on device) |
| Mac Vault | `Authorization: Bearer <vault_token>` | `hfv_` | SHA-256 hash in `vaults` (macOS Keychain on Mac) |

*Note:* In plain-HTTP local development only (`http://127.0.0.1`), the cookie name falls back to `hearthfit_session` without `Secure`. Production (`https://app.hearthfit.app`) always uses `__Host-hearthfit_session`.

### 1.2 CSRF & Security Headers

Every response sets:
- `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data: https://lh3.googleusercontent.com; connect-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'`
- `X-Content-Type-Options: nosniff`
- `X-Frame-Options: DENY`
- `Referrer-Policy: strict-origin-when-cross-origin`
- `Cache-Control: no-store` on all `/api/v1/*` routes except `/api/v1/meta`.

Every mutating request (`POST`, `PUT`, `PATCH`, `DELETE`) to `/api/v1/*` enforces CSRF origin checking:
- If an `Origin` header is present, it must be a single valid origin matching the request's `Host` or `PUBLIC_URL`. Multiple comma-joined origins, `null`, or mismatched origins return `403 csrf_origin_rejected`.
- Mutations with cookies require `Origin` even when accompanied by an authorization header. Native bearer requests can omit it.

The OAuth state cookie is bound to a one-use SHA-256 digest in `oauth_states`. Both sign-in flows consume it atomically before code exchange, including failed attempts. The digest expires after ten minutes. Apply migration `0002_oauth_states.sql` before switching to this Worker.

### 1.3 Standard Error Envelope

All `4xx` / `5xx` API responses return:
```json
{
  "error": "Human-readable description",
  "code": "machine_readable_code"
}
```

---

## 2. Deterministic Key Fingerprints & Matching Codes

All four platforms (TypeScript Worker, Rust Vault, Swift iOS/Duo, Kotlin Android) MUST implement these two deterministic functions identically.

### 2.1 Public Key Fingerprint (`vault_pubkey_fingerprint` / `device_pubkey_fingerprint`)

Given a 32-byte X25519 public key (`raw_bytes`):
1. Compute `digest = SHA-256(UTF8("hearthfit-pubkey-fp-v1:") || raw_bytes)`.
2. Take the first 4 bytes (`digest[0..4]`) as uppercase hex (8 chars) and insert a hyphen after the 4th char: `XXXX-XXXX`.

**Test vectors:**
- `32 * 0x11` (base64 `ERERERERERERERERERERERERERERERERERERERERERE=`) -> `0230-5F7B`
- `32 * 0x22` (base64 `IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI=`) -> `32AF-5AFE`

### 2.2 Pairing Matching Code (`match_code`)

Derived from the approval request ID, device ID, phone X25519 public key (canonical standard base64), and vault X25519 public key (canonical standard base64):
1. Build UTF-8 string:
   ```
   hearthfit-pair-match-v1\n<request_id>\n<device_id>\n<device_pubkey_x25519>\n<vault_pubkey_x25519>
   ```
2. Compute `digest = SHA-256(utf8_bytes)`.
3. Compute `n = ((digest[0] << 16) | (digest[1] << 8) | digest[2]) % 1_000_000`.
4. Zero-pad `n` to 6 decimal digits and insert a hyphen: `XXX-XXX`.

**Test vector:**
- `request_id = "par-000000000000000000000001"`
- `device_id = "iphone-test-1"`
- `device_pubkey_x25519 = "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI="`
- `vault_pubkey_x25519 = "ERERERERERERERERERERERERERERERERERERERERERE="`
- Expected `match_code`: **`707-216`**

After account linking, the Mac returns `410 manual_pairing_retired` for manual pairing initiation and completion, including codes generated before linking. The account Worker and legacy relay refuse code and QR claims, including `/vault/pair`. A local owner or paired phone cannot manually approve another phone. Existing device credentials continue to sync.

The legacy matching value remains an internal compatibility check. Never display it or ask someone to approve enrollment. The first key is trusted through Google and the account service. Compromise of either could substitute keys on first join. Pin both identities afterwards. A changed key for the same active identity stops sync.

---

## 3. Health & Metadata Endpoints

### `GET /healthz`
Returns `200 OK` (or `503` if D1 fails):
```json
{
  "status": "ok",
  "service": "hearth-fit-account",
  "version": "0.1.0",
  "public_url": "https://app.hearthfit.app",
  "db": "ok"
}
```

### `GET /api/v1/meta`
Public configuration discovery (no secrets):
```json
{
  "name": "Hearth Fit Account",
  "version": "0.1.0",
  "public_url": "https://app.hearthfit.app",
  "auth_mode": "google_oauth",
  "single_account": true,
  "oauth_scopes": ["openid", "email", "profile"],
  "mobile_redirect_uris": [
    "hearthfit://auth/callback",
    "app.hearthfit.ios://auth/callback",
    "app.hearthfit.android://auth/callback"
  ],
  "session_ttl_days": 14,
  "mobile_code_ttl_seconds": 120,
  "vault_pair_code_ttl_seconds": 0,
  "approval_request_ttl_seconds": 600
}
```

---

## 4. Authentication & Sessions (`/api/v1/auth/*`)

### 4.1 `GET /api/v1/auth/status`
Works with browser cookie, mobile bearer token, or unauthenticated.
```json
{
  "auth_mode": "google_oauth",
  "google_configured": true,
  "allowlist_configured": true,
  "public_url": "https://app.hearthfit.app",
  "authenticated": true,
  "session_id": "ses-...",
  "session_kind": "web",
  "current_user": {
    "id": "usr-...",
    "google_sub": "109876543210",
    "email": "user@example.com",
    "display_name": "Hearth User",
    "avatar_url": "https://lh3.googleusercontent.com/...",
    "created_at": "2026-12-31T19:00:00.000Z",
    "updated_at": "2026-12-31T19:00:00.000Z",
    "last_login_at": "2026-12-31T19:00:00.000Z"
  }
}
```

### 4.2 `GET /api/v1/auth/me`
Requires valid session (cookie or bearer). Returns `401 authentication_required` otherwise.

### 4.3 Web Google Sign-In: `GET /api/v1/auth/google/start`
Query parameters:
- `next` (optional): relative path starting with `/` (e.g. `/account`). Rejects `//`, `\`, or external URLs (falls back to `/`).

Behavior:
1. Fails closed (`503 oauth_unconfigured` / `503 allowlist_unconfigured`) if `GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_CLIENT_SECRET`, or `ALLOWED_ACCOUNT_EMAIL` is missing or invalid.
2. Generates random `state`, `nonce`, and PKCE `code_verifier` (`S256`).
3. Sets `__Host-hearthfit_oauth_state` cookie (`HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age=600`).
4. Redirects `302` to `https://accounts.google.com/o/oauth2/v2/auth` with `scope=openid email profile`, `redirect_uri=https://app.hearthfit.app/api/v1/auth/google/callback`, `code_challenge_method=S256`, `prompt=select_account`.

### 4.4 Brokered Mobile Sign-In: `GET /api/v1/auth/mobile/start`
Opened by iOS/iPhone Duo in `ASWebAuthenticationSession` or Android in Chrome Custom Tabs (never an embedded WebView).

Query parameters (all required except `platform` and `device_name`):
- `code_challenge`: Base64url SHA-256 PKCE challenge (43 characters).
- `code_challenge_method`: Must be `S256`.
- `state`: Opaque client CSRF state (16–256 characters).
- `redirect_uri`: Must be an exact match in `mobile_redirect_uris`:
  - `hearthfit://auth/callback`
  - `app.hearthfit.ios://auth/callback`
  - `app.hearthfit.android://auth/callback`
- `platform` (optional): `ios` | `android`.
- `device_name` (optional): Display label (max 80 chars).

Behavior:
1. Validates all parameters (`400` on invalid/unlisted `redirect_uri`, invalid `code_challenge`, or missing `state`; `503` if Google OAuth or `ALLOWED_ACCOUNT_EMAIL` is unconfigured).
2. Starts the same Google OIDC Auth-Code + PKCE `S256` + `state` + `nonce` flow as web sign-in, binding the mobile PKCE challenge, state, and redirect URI in the `__Host-hearthfit_oauth_state` cookie.

### 4.5 OIDC Callback: `GET /api/v1/auth/google/callback`
Google redirects here for both web and brokered mobile flows.

Behavior:
1. Always clears `__Host-hearthfit_oauth_state`.
2. Verifies `state` matches cookie in constant time.
3. Exchanges authorization code with Google using the server's PKCE `code_verifier`.
4. Verifies Google's `id_token`: RS256 signature against Google JWKS (`https://www.googleapis.com/oauth2/v3/certs`), `iss` (`https://accounts.google.com` or `accounts.google.com`), `aud === GOOGLE_OAUTH_CLIENT_ID`, `exp`, `nonce`, and `email_verified === true`.
5. **Single-account allowlist gate:** Checks `ALLOWED_ACCOUNT_EMAIL`. If missing/invalid, or if `normalizeEmail(identity.email) !== allowedEmail`, refuses sign-in **without creating a user row** (`auth_error=account_not_allowed` or `allowlist_unconfigured`).
6. Upserts user keyed by `google_sub`.
7. **Web flow:** Creates a 14-day `web` session (storing only `SHA-256(token)`), sets `__Host-hearthfit_session` cookie, redirects `302` to `${PUBLIC_URL}${next}`.
8. **Mobile flow:** Does NOT set a session cookie and does NOT put any token in the URL. Generates a single-use `code` (valid 120 seconds), stores `SHA-256(code)` with the phone's `code_challenge` and `redirect_uri`, and redirects `302` to `${mobile_redirect_uri}?code=<single_use_code>&state=<mobile_state>`. On error, redirects to `${mobile_redirect_uri}?error=<error_code>&state=<mobile_state>`.

### 4.6 Mobile Code Exchange: `POST /api/v1/auth/mobile/exchange`
Called directly by the native mobile app over HTTPS after receiving the callback URL.

Request:
```json
{
  "code": "<single_use_code_from_callback>",
  "code_verifier": "<phone_pkce_verifier>",
  "redirect_uri": "hearthfit://auth/callback",
  "device_id": "iphone-abc123",
  "platform": "ios",
  "device_name": "iPhone 16 Pro"
}
```
Validation:
- `code` hash must exist in `mobile_auth_codes`, be unconsumed (`consumed_at IS NULL`), and unexpired (`expires_at > now`).
- `redirect_uri` must match the URI bound at `/mobile/start`.
- `BASE64URL(SHA-256(code_verifier))` must match stored `code_challenge` in constant time.
- Atomically marks the code consumed (single-use; replay returns `400 invalid_grant`).

Response (`200 OK`):
```json
{
  "session_token": "hfs_...",
  "session_id": "ses-...",
  "expires_at": "2027-01-14T19:00:00.000Z",
  "user": { ... }
}
```

### 4.7 Session Management & Sign-Out
- `GET /api/v1/auth/sessions` (Session auth): Lists active sessions (metadata only).
- `DELETE /api/v1/auth/sessions/:id` (Session auth, CSRF protected): Revokes one session. A web session can revoke only itself.
- `POST /api/v1/auth/logout` (Cookie or Bearer): Deletes ONLY the caller's current session and clears the browser cookie if present. Leaves phone pairings and vault link intact.
- `POST /api/v1/auth/logout-everywhere` (Mobile session or Vault Bearer auth):
  - Request body: `{ "confirm": true }` (required, else `400 confirmation_required`).
  - Deletes ALL sessions (web + mobile) for the account.
  - Marks all active account-linked phones in `account_devices` as revoked (`revocation_source = "logout_everywhere"`, `vault_revocation_acked_at = NULL`) so the Mac Vault revokes them. Manually paired phones are unaffected.
  - Response: `{ "ok": true, "revoked_sessions": 3, "revoked_devices": 2 }`.

---

## 5. Mac Vault Linking, Replacement & Discovery (`/api/v1/vaults/*`)

### 5.1 Mac browser handoff

The Mac binds an ephemeral loopback port before it opens the system browser. It calls the mobile start endpoint with `platform=macos`, `device_name`, S256 challenge, state and `redirect_uri=http://127.0.0.1:<port>/callback`. The port must be 1024–65535. No custom scheme or manual entry is needed.

A signed-in browser shows the account, Mac name and **Connect**. A same-origin web-cookie POST to `/api/v1/auth/mac/connect` submits the challenge, state and redirect URI and returns a 303 to loopback. A signed-out browser completes Google OIDC first. The Mac checks state and redeems the single-use, 120-second grant with its private verifier. The old claim page redirects to Account. The old claim endpoints are retired. Existing vault credentials and the older schema remain valid.

### 5.2 `POST /api/v1/vaults/register`

Send `code`, `code_verifier`, `redirect_uri`, `device_name`, `app_version` and base64 `vault_pubkey_x25519`. The response contains `status: "linked"`, `vault`, `account` and a one-time `vault_token` for Keychain. The Worker assigns the route. It ignores supplied addresses and repairs missing routes on heartbeat. A same-key login preserves the vault ID and paired phones and rotates the vault credential.

For a different primary, 409 returns `existing_vault` with ID, name and fingerprint. Only after explicit replacement confirmation, repeat sign-in and include that ID as `replace_vault_id`. A stale target fails. Replacement retires the old route and device links atomically. Phones must confirm the switch separately.

### 5.3 Website hub

- `GET /api/v1/vaults/hub` requires the allowlisted web session and returns `{vault,devices}`. An unlinked account gets null and an empty list. Vault fields are `id`, `name`, `version`, `online` (90-second heartbeat window), `last_seen_at` and `capabilities`. Each active device has an opaque row `id`, `name`, `platform` and `linked_at`. Offline Macs retain their device list.
- `POST /api/v1/vaults/hub/devices/:id/revoke` requires the same web cookie and a same-origin request. It accepts only a current primary device row. It invalidates phone sessions and sealed claims, stops the next relay request and queues local enforcement on the Mac. No health records, tokens or keys are returned.

### 5.4 Encrypted phone relay

The Mac opens outbound `wss://<account-host>/api/v1/vaults/self/phone` with its vault bearer. This socket is isolated from web dashboard reads. The Mac publishes `relay_devices: [{device_id,bearer_hash}]` on heartbeat, including previously paired phones. The enrollment response to the Worker also carries `relay_bearer_hash`. The sealed payload contains the device token and vault key, with no address.

Phones derive the sync base from the compiled account origin plus `/phone`. They present `Bearer hex(SHA256("hearthfit-relay-v1:" + hex(SHA256(device_token))))`, using UTF-8 and lowercase hex. Treat this scoped credential as secret. D1 stores only its SHA-256 digest. The Worker resolves that digest to the active primary and checks revocation on every request, including after delivery. A paired device can outlive its Google login. An unknown or offline route returns 503 and preserves the pairing, removal returns 403, replacement returns 409 and unlink returns 410.

Only GET and encrypted POST on `/api/v1/sync/*` and encrypted workout route uploads pass. Strip `/phone` before dispatch and when constructing authenticated v2 paths. The tunnel forwards the existing HTTP frames with opaque v2 bodies, method, path, query and scoped authentication. No owner headers, browser cookies, unencrypted success bodies or error details pass. Apply migration 0003 before rollout and upgrade the Mac before updating existing phones.

### 5.5 Vault Discovery, Heartbeat & Unlink
- `GET /api/v1/vaults/dashboard` without a timezone header (web session only) returns a read-only view of the session owner’s primary vault. An unlinked account receives `state: "unlinked"`. An offline vault returns `state: "offline"` with its name. An online vault returns `state: "online"`, its name, last heartbeat and the names and platforms of active account-linked phones. This endpoint uses the same 90-second window as primary discovery. Responses are never cached and contain no health records, vault IDs, keys or relay URLs.
- `GET /api/v1/vaults/primary` (Session auth): Returns `{ "vault": VaultSummary | null, "reason"?: "no_vault_linked" }`. `online` is `true` when `last_seen_at` is within the last 90 seconds.
- `GET /api/v1/vaults` (Session auth): Lists active and historical vaults for the account page.
- `POST /api/v1/vaults/self/heartbeat` (Vault Bearer auth): Updates `last_seen_at` (and optional `device_name`, `app_version`, `relay_url`) and returns pending approval/revocation counts. Returns `401 vault_revoked` if the vault was replaced or unlinked so the old Mac Vault clears its account link and revokes account-linked phones.
- `POST /api/v1/vaults/self/unlink` (Vault Bearer auth): Unlinks the calling vault from the account, expires pending approval requests, and marks account-linked devices revoked (`vault_unlinked`).
- `DELETE /api/v1/vaults/:id` (Session auth, CSRF protected): Unlinks a vault from the website account page with the same cleanup.

---

### 5.6 Read-only dashboard transport

- `GET /api/v1/vaults/dashboard` with `X-Dashboard-Offset` (local minutes east of UTC, −720 to 840) requests a live report. The Worker resolves the allowlisted browser session and its primary vault before dispatch and again after the reply. No client-supplied identity or vault selector is forwarded.
- `GET /api/v1/vaults/self/web` upgrades to WSS for a linked Mac using its active vault bearer. A vault-scoped Durable Object accepts only a single current connection. There is no storage API use. Each read sends a random correlation ID, the offset and, when requested, a validated night selector. Late, mismatched, superseded and unsolicited replies are discarded. The socket uses the hibernation API. Identical in-flight requests share one read. The relay waits up to 25 seconds and the browser aborts after 32 seconds. Only discovery uses the 90-second heartbeat window. A live dashboard read can still succeed while a phone import delays discovery.
- The Mac checks its link and pause switch before and after computing the report. Its socket has no HTTP dispatcher. It returns `paused` without a report, or `online` with the canonical revision, 90 dated daily readings, device- and method-specific HRV series, source labels, prior 28-day medians and canonical workout summaries. The Mac uses the synced sleep goal when available and the shared default otherwise. Only matching revisions are returned. No GPS, sample streams, review text, provider credentials or owner tokens are part of the schema.
- Sleep on the overview is limited to daily completed main-sleep durations. Use the optional `X-Dashboard-Night` header for Sleep. Never put a selector or reading in the URL. The relay validates separate, closed response shapes for the overview, a single night and Trends. See [the exact sleep fields](../vault/docs/API_SPEC.md#sleep-reports).
- `latest` selects the most recent completed main sleep. A YYYY-MM-DD date selects that day in the same 90-day window. The response includes one nullable `sleep_night`, the selected date, goal in minutes and other completed periods on that date. Only a Night read can return stages or comparisons. A time-and-stage-only reply from an older vault still works.
- `trends` requests 90 daily schedule summaries aligned with `days` and the goal. Only send it after receiving a new-format night. Legacy vaults use the existing duration series. Deploy the relay allowlist before upgrading the Mac. Neither projection includes overnight vitals, raw sleep sources or identifiers. No database migration is needed.
- The Worker rejects unknown fields. It returns `offline` when no live response is available and `unlinked` when there is no primary. The browser keeps one report in IndexedDB for the current session and linked vault. It shows the report’s age during an interruption. It never uploads the saved copy or stores credentials with it. Sign-out clears it, as does detection of session expiry, account change, revocation or unlink. The relay stores no reports. A fresh tab needs a matching opaque X-Dashboard-Scope response header before it can restore the saved report. X-Dashboard-Expires limits the open view to the current session. The browser revalidates on subscription, notification, visibility restoration, network recovery or a manual request. Neither successful nor failed reads start polling. A 90-second grace period covers three missed 25-second pings and a reconnect. A paused vault or restored snapshot is labeled immediately. The dashboard and vault heartbeat may include progress (completed, total and finished) from an unfinished linked phone transfer. No device identifier accompanies those counts.
- `GET /api/v1/vaults/dashboard/events` upgrades a same-origin HTTPS web session to a read-only invalidation socket. The primary vault is resolved server-side. The relay sends only the fixed string `changed` after a linked Mac signals a change, connectivity changes, unlink or revocation. A new authenticated HTTP read is required for all report data. The Mac never forwards an event payload.
- The relay advertises `X-Analytics-Canonical: 1` on the Mac upgrade. A supporting vault uses the [canonical v1](sync/canonical-v1.md) revision independently of the old dedupe sequence. The browser offset remains for old versions. The canonical overview supplies the reporting zone, Today and source counts. Workout pages and details include HR sample count and source categories. Device and source record IDs, raw titles, review IDs and cursors stay off the relay. An unchanged revision reuses the authenticated complete report. A changed revision replaces it only after all pages agree.
- Browser access to `/api/v1/devices/*` and global sign-out is forbidden. Use the dedicated hub actions for device management. The previous relay refuses owner APIs and the static dashboard. Its encrypted phone path remains available. The local owner dashboard remains accessible over LAN or Tailscale.

## 6. Phone Approval Requests, Sealing & Revocation (`/api/v1/devices/*` & `/api/v1/vaults/self/*`)

### 6.1 `POST /api/v1/devices/approval-requests` (Phone Bearer auth)
Phone discovers the primary vault via `GET /api/v1/vaults/primary`. If not already paired with that pinned `vault_pubkey_x25519`, the phone submits:
```json
{
  "vault_id": "vault-...",
  "device_id": "iphone-abc123",
  "ecosystem": "ios",
  "display_name": "iPhone 16 Pro",
  "device_pubkey_x25519": "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI="
}
```
Response (`201 Created`):
```json
{
  "request_id": "par-...",
  "vault_id": "vault-...",
  "vault_pubkey_x25519": "ERERERERERERERERERERERERERERERERERERERERERE=",
  "status": "pending",
  "match_code": "707-216",
  "expires_at": "2026-12-31T19:10:00.000Z",
  "poll_interval_seconds": 2
}
```
- TTL: 10 minutes. Returns NO device token and NO health data.
- Rejects with `409 no_vault_linked` or `409 vault_mismatch` if `vault_id` is not the active primary vault.

### 6.2 `GET /api/v1/devices/approval-requests/:requestId` (Phone Bearer auth)
Polled by the requesting phone:
- While `pending`, `denied`, or `expired`: `sealed_enrollment` is `null` (no device token).
- Once `approved` by the vault: returns `sealed_enrollment` (the vault-sealed v2 E2EE envelope). Retryable by the original mobile session until `ack` is called or the 5-minute claim window elapses (handles dropped phone connections during enrollment).
- After `ack` or claim expiry: `sealed_enrollment` is scrubbed (`null`) and `status` is `completed`.

### 6.3 `POST /api/v1/devices/approval-requests/:requestId/ack` (Phone Bearer auth)
Called by the phone after it decrypts `sealed_enrollment`, verifies `vault_pubkey_x25519` matches discovery and the pinned key, and stores `device_token` in Keychain/Keystore. Scrubs `sealed_enrollment` from D1 and sets `status = "completed"`.

### 6.4 Vault Approval Endpoints (Vault Bearer auth ONLY)
Only the active Mac bearer may complete enrollment. The Worker checks the phone platform, device ID and account against its authenticated mobile session, limits attempts to 12 per account per minute and rechecks the live session at approval.
- `GET /api/v1/vaults/self/approval-requests` returns unexpired requests with `account_sub`, `session_id` and `auto_approve: true`. The Mac checks the account subject against its local link before it seals credentials.

- `POST /api/v1/vaults/self/approval-requests/:requestId/approve`:
  ```json
  {
    "approved_by": "vault",
    "approving_device_id": null,
    "sealed_enrollment": {
      "version": 2,
      "vault_pubkey_x25519": "ERERERERERERERERERERERERERERERERERERERERERE=",
      "ephemeral_pubkey_b64": "...",
      "nonce_b64": "...",
      "ciphertext_b64": "..."
    }
  }
  ```
  Rejects any payload containing a raw `device_token` field (`400 raw_token_forbidden`) or mismatched `vault_pubkey_x25519` (`400 vault_pubkey_mismatch`).
- `POST /api/v1/vaults/self/approval-requests/:requestId/deny`: Transitions pending request to `denied`; enrolls nothing.

### 6.5 Existing Paired Phone Attachment: `POST /api/v1/devices/attach` (Phone Bearer auth)
When an already manually-paired phone signs in with Google and verifies that `vault.vault_pubkey_x25519` matches its locally pinned vault key, it calls `POST /api/v1/devices/attach` with `{ vault_id, device_id, ecosystem, display_name, device_pubkey_x25519 }`.
- Idempotent by `(user_id, vault_id, device_id)` (0 duplicate devices).
- Refuses to overwrite an active device with a different `device_pubkey_x25519` (`409 device_pubkey_conflict`).
- Issues no device token; the phone continues syncing with its existing Keychain/Keystore device token and pinned E2EE v2 keys.

### 6.6 Device Listing & Revocation
- `GET /api/v1/devices` (Session auth): Lists account-linked devices and revocation states. Each enrollment’s nullable `last_seen_at` is the UTC minute of its latest successful phone relay response. It stays null until observed. Clients must also handle the field being absent on older servers.
- `POST /api/v1/devices/:deviceId/revoke` (Mobile session only): Used by phone sign-out (`{ "reason": "phone_sign_out" }`). Marks device revoked, deletes that device's account session(s), and queues a pending revocation for the Mac Vault.
- `POST /api/v1/vaults/self/devices/:deviceId/revoked` (Vault Bearer auth): Called by the Mac Vault immediately (or retried when back online) after locally revoking a device. Marks device revoked (`vault_revocation_acked_at = now`) and deletes that device's account session(s) so signing in again requires a fresh approval. Idempotent.
- `GET /api/v1/vaults/self/revocations` (Vault Bearer auth): Lists unacknowledged revocations (`logout_everywhere`, `phone_sign_out`, `account_session`) for the Mac Vault to enforce locally.
- `POST /api/v1/vaults/self/revocations/:deviceId/ack` (Vault Bearer auth): Acknowledges that the Mac Vault has locally revoked `device_id`.

---

### 6.7 Mac updates (#131)

The Mac opens a separate authenticated WebSocket at
`/api/v1/vaults/self/updates` with its vault bearer, no browser Origin.
At connect and on changes it sends a single text object with type
`update_status`, `channel` (stable or pre-release), `current_version` and
`available_version` (strict X.Y.Z or null). Only a newer version is eligible.
State lives in the current socket's Durable Object and expires on disconnect.
A new registration rotates the credential and isolates stale connections.

The web hub's `vault.update` is null without a live report, otherwise it has
the three status fields plus a nullable, short-lived opaque `offer`.
`vault.capabilities.start_update` indicates whether the hub may present the
action. The channel is selected on the Mac.

### POST /api/v1/vaults/:id/update

An allowlisted authenticated web session may request an update for its
current primary only. Send the configured same-origin Origin, the current
offer as the If-Match header, no query and an empty body. No mobile session,
target version, channel, URL or arbitrary command is accepted. A successful
request returns 202 with `{"status":"requested"}` and consumes the offer.
A missing or changed offer returns 409. A disconnected Mac returns 503.
Requests are never queued. Refresh the hub to see the installed version
after restart.

The only command forwarded is `{"type":"trigger_update"}`. The Mac independently
rechecks the release, signature, installed version, channel, active account
link and macOS trust requirements before installation. See
[vault release and recovery](../vault/docs/MAC_UPDATES.md).

## 7. Setup order

An offline install makes no account requests. Google sign-in remains available from Settings with existing data. With no vault, poll while foregrounded and rediscover on resume. With an offline Mac, retain local writes and retry. Keep the original phone identity through upgrades and drop any legacy address. A revoked device stays offline until the person chooses **Connect again**. See the permanent A–E checks in `scripts/qa`.

## Full history and device progress (#131)

The mobile client sends consented data using the v2 sync routes through
`/phone`. It persists a separate source cursor after the authenticated
acknowledgement for each batch. The Vault deduplicates by origin and returns
the canonical winners. The encrypted feed adds `earliest_history_date`
(YYYY-MM-DD in the requested offset, absent or null for no history). A
reader pages trends and sleep in windows of up to 90 days back to that
date and uses the feed's canonical workouts. The encrypted daily cache is
scoped to the paired identity and cleared on sign-out or removal.

### Phone import ownership and progress

New phones open one authenticated WSS connection to `/phone/history-progress`
per import pass. The existing scoped relay bearer selects the enrollment.
Each text message is an aggregate such as
`{"completed":12,"total":51,"finished":false}`. Apple counts records and
Android counts days. Optional window estimates contain `phase`, `percent`
and optionally `etaSeconds`. The same 256-byte schema applies to the legacy
HTTP POST. Neither transport accepts health values, dates or record IDs.
Encrypted data and acknowledgements stay on the existing HTTPS sync routes.

The relay assigns the run identity. The first valid report establishes
ownership. Only the current run can update its counters. A phone sends
`finished:true` after its acknowledged scan and final queue work. Equal
counts alone are insufficient. A late close or report cannot overwrite a
newer run. D1 keeps the latest aggregate, state, run identity, server update
time, end reason and error code per enrollment. Replacing a run archives
its reason, error code and end time in `transfer_endings` without copying
counters. Deleting the enrollment cascades to those outcomes.

The hub returns `paused:true` for inactive incomplete history, `endReason`
for terminal runs and `errorCode` only on error. Native sync details show
the phone's local result. The hub shows the outcome observed by the Worker.
Neither close-frame text nor exception messages are retained.

| Signal | End reason | Error code |
| --- | --- | --- |
| Valid finished receipt | `finished` | |
| Close 4001 | `cancelled` | |
| Close 4002, replacement stream or removed route | `superseded` | |
| Heartbeat confirms the owner disappeared | `lost_owner` | |
| Close 4100–4110, in order | `error` | `incomplete`, `network`, `revoked`, `vault_unavailable`, `permission`, `rejected`, `invalid_data`, `too_large`, `protocol`, `import_failed`, `report_failed` |
| Close 4400–4599 | `error` | `http_` plus the three-digit status |
| Invalid report, write failure, socket error or other close before completion | `error` | `invalid_report`, `storage_error`, `stream_error` or `stream_closed` |

The vault heartbeat checks the current link, device roster, enrollment,
relay credential and live run. An in-flight encrypted history upload also
holds the gate for older phones. A legacy POST alone is a checkpoint.
A full heartbeat reconciles every unfinished aggregate without an end reason,
including checkpoints from before migration 0007. A matching pending upload
protects a checkpoint without a run ID. With no owner, the Worker records
`lost_owner`, keeps the counters and clears the ETA. Removal, credential
replacement or revocation records `superseded`. Neither implies completion.

Migration 0008 adds a report revision. Reconciliation matches the enrollment,
nullable run ID and observed revision so even a repeated counter invalidates
a stale decision. A returning phone can resume by POST or start a stream.
D1 archives the prior outcome on replacement, assigning an archive key to
legacy outcomes only. For historical completions with no recorded timestamp,
the archive time is the observation time. Imported data stays on the vault.

Only a full roster and conclusive ownership evidence authorize heartbeat
reconciliation. A failed activity query (including a previous relay version
that lacks the endpoint during rollout) fails the heartbeat, preserving the
previous gate on 0.2.4.
A successful idle reply omits `progress` so 0.2.4 clears it. The vault
independently enforces its upload, quiet-period, indexing and writer checks.
