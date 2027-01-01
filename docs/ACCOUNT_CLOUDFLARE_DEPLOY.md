# Deploying Hearth Fit Account Control Plane (`app.hearthfit.app`)

This runbook deploys:
1. The static legal pages (`/privacy` and `/terms`) on `hearthfit.app` (`site/`).
2. The standalone Hearth Fit Account Control Plane Worker (`cloud/`) on `app.hearthfit.app` backed by Cloudflare D1.

> **Important:** Hearth Fit's account Worker and D1 database are completely separate from Hearth Money and from the existing `vault/cloud` phone relay Worker. Do not share databases, Workers, or secrets across products.

---

## Prerequisites

- Cloudflare account with the active `hearthfit.app` zone and Wrangler authenticated (`npx wrangler whoami`).
- Access to **the existing Hearth Fit Firebase/Google Cloud project** in Google Cloud Console.
- Node.js 20+ and npm.

---

## Step 1: Publish `/privacy` and `/terms` on `hearthfit.app`

Google's OAuth consent screen references `https://hearthfit.app/privacy` and `https://hearthfit.app/terms`. Deploy `site/` first so both URLs return HTTP 200 before configuring the consent screen:

```bash
cd site
npm ci
npm test
npm run deploy:dry-run
npm run deploy
npm run check:live
```

Verify both pages directly:

```bash
curl -sfI https://hearthfit.app/privacy
curl -sfI https://hearthfit.app/terms
```

---

## Step 2: Configure Google OAuth in the Existing Hearth Fit Firebase/Google Cloud Project

Do **not** create a new Google Cloud project. Configure OAuth inside **the existing Hearth Fit Firebase/Google Cloud project** (the project backing Hearth Fit's Android Firebase app):

1. Open Google Cloud Console and select **the existing Hearth Fit Firebase/Google Cloud project**.
2. Go to **APIs & Services > OAuth consent screen**:
   - Audience / User Type: **External**
   - Publishing status: **Testing** (add the owner's chosen Google account under **Test users**)
   - App name: **Hearth Fit**
   - App home page: `https://hearthfit.app`
   - Privacy policy link: `https://hearthfit.app/privacy`
   - Terms of service link: `https://hearthfit.app/terms`
   - Authorized domain: `hearthfit.app`
   - Scopes: add **only** `openid`, `email`, and `profile` (basic non-sensitive identity scopes; do not add Google Fit, Health, or any sensitive/restricted scopes).
3. Go to **APIs & Services > Credentials > Create Credentials > OAuth client ID**:
   - Application type: **Web application**
   - Name: `Hearth Fit Account Control Plane`
   - Authorized JavaScript origins: `https://app.hearthfit.app`
   - Authorized redirect URIs:
     ```
     https://app.hearthfit.app/api/v1/auth/google/callback
     ```
4. Copy the generated **Client ID** and **Client Secret** directly into Step 5 below. Never commit them to git or save them in repo files.

*(After smoke-testing in Step 7, publish the OAuth consent screen from **Testing** to **In Production**; the Worker's `ALLOWED_ACCOUNT_EMAIL` secret remains the real single-account gate.)*

---

## Step 3: Create the Cloudflare D1 Database

```bash
cd cloud
npm ci
npx wrangler d1 create hearth-fit-account-db
```

Copy the returned `database_id` UUID from Wrangler's output and replace the placeholder `"00000000-0000-0000-0000-000000000000"` in `cloud/wrangler.jsonc` (in both the top-level `d1_databases` and `env.production.d1_databases` blocks, or via `--env production` as appropriate). Do not commit any personal emails or secrets into `wrangler.jsonc`.

---

## Step 4: Apply D1 Migrations

Apply both account migrations, including `0002_oauth_states.sql` for single-use OAuth state, before updating the Worker. The `dashboard-v1` Durable Object migration registers the live relay class. It stores no health data.

```bash
cd cloud
npx wrangler d1 migrations apply hearth-fit-account-db --remote --env production
```

Verify the tables and partial unique index were created:

```bash
npx wrangler d1 execute hearth-fit-account-db --remote --env production \
  --command "SELECT name, type FROM sqlite_master WHERE type IN ('table', 'index') ORDER BY type, name;"
```

Expected tables: `users`, `sessions`, `mobile_auth_codes`, `vaults`, `vault_pairing_codes`, `phone_approval_requests`, `account_devices`.
Expected unique index: `idx_vaults_primary_active`.

---

## Step 5: Set the Three Required Worker Secrets

Set all three secrets on the production Worker via `wrangler secret put` (interactive prompt; never pass secrets in shell history or commit them):

```bash
cd cloud
npx wrangler secret put GOOGLE_OAUTH_CLIENT_ID --env production
npx wrangler secret put GOOGLE_OAUTH_CLIENT_SECRET --env production
npx wrangler secret put ALLOWED_ACCOUNT_EMAIL --env production
```

Secret descriptions:
- `GOOGLE_OAUTH_CLIENT_ID`: Web application OAuth Client ID from Step 2.
- `GOOGLE_OAUTH_CLIENT_SECRET`: Web application OAuth Client Secret from Step 2.
- `ALLOWED_ACCOUNT_EMAIL`: The single allowed Google account email address. If omitted, empty, or containing multiple addresses, the Worker fails closed and refuses all sign-ins.

Optional non-secret configuration variable (`cloud/wrangler.jsonc` under `env.production.vars`):
- `PUBLIC_URL`: `"https://app.hearthfit.app"`
- `RELAY_PUBLIC_URL`: Optional default relay HTTPS URL if a vault omits `relay_url` during `/pair/init`.
- `SESSION_TTL_DAYS`: `"14"`

---

## Step 6: Deploy the Worker to `app.hearthfit.app`

Run a local dry run first to verify bundling and configuration:

```bash
cd cloud
npm run typecheck
npm test
npm run check:wrangler
```

Deploy to production (Cloudflare automatically provisions the DNS record and TLS certificate for the `app.hearthfit.app` custom domain declared in `cloud/wrangler.jsonc`):

```bash
cd cloud
npx wrangler deploy --env production
```

---

## Step 7: Smoke-Test Verification

1. **Health & metadata:**
   ```bash
   curl -sf https://app.hearthfit.app/healthz
   curl -sf https://app.hearthfit.app/api/v1/meta
   curl -sf https://app.hearthfit.app/api/v1/auth/status
   ```
   Confirm `healthz` reports `"status": "ok"` and `"db": "ok"`, and `/api/v1/auth/status` reports `"google_configured": true` and `"allowlist_configured": true`.
2. **Allowlist & Google OIDC:**
   - Open `https://app.hearthfit.app/` in a browser and sign in with the allowed Google account. Verify the `__Host-hearthfit_session` cookie is `HttpOnly`, `Secure`, `SameSite=Lax`, and has no `Domain` attribute.
   - Attempt sign-in with a different Google account in a private window and verify it is refused (`account_not_allowed`) without creating a user in D1.
3. **Vault link & phone pairing:**
   - Link the Mac Vault via `POST /api/v1/vaults/pair/init` -> confirm at `https://app.hearthfit.app/vault/pair?code=...` -> verify Mac receives its token once.
   - Sign in on iOS / iPhone Duo / Android via brokered mobile sign-in, verify matching code on both screens, approve on the Mac Vault, and verify E2EE v2 sync continues working.
4. **Publish Google consent screen:**
   - Once smoke tests pass, return to **APIs & Services > OAuth consent screen** in **the existing Hearth Fit Firebase/Google Cloud project** and publish from **Testing** to **In Production**.
