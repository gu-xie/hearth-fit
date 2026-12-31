-- Hearth Fit Account Control Plane — Cloudflare D1 (SQLite) Schema (v0001)
-- Stores ONLY Google account identity metadata, hashed sessions, Mac vault
-- link metadata, and phone approval/device link state.
-- Zero health values, workouts, raw tokens, or private keys ever enter D1.

-- ============================================================================
-- Users (keyed by Google `sub`, single-account allowlist enforced in Worker)
-- ============================================================================

CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,
    google_sub TEXT NOT NULL UNIQUE,
    email TEXT NOT NULL UNIQUE CHECK (email = LOWER(email)),
    display_name TEXT NOT NULL,
    avatar_url TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    last_login_at TEXT
);

-- ============================================================================
-- Sessions (web cookies & mobile bearer tokens; SHA-256 hashes only)
-- ============================================================================

CREATE TABLE IF NOT EXISTS sessions (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('web', 'mobile')),
    token_hash TEXT NOT NULL UNIQUE,
    platform TEXT CHECK (platform IS NULL OR platform IN ('ios', 'android', 'web')),
    device_id TEXT,
    device_name TEXT,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions(expires_at);
CREATE INDEX IF NOT EXISTS idx_sessions_user_device ON sessions(user_id, device_id);

-- ============================================================================
-- Brokered Mobile OAuth Single-Use Codes (<= 2 min TTL, PKCE S256 bound)
-- ============================================================================

CREATE TABLE IF NOT EXISTS mobile_auth_codes (
    id TEXT PRIMARY KEY,
    code_hash TEXT NOT NULL UNIQUE,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code_challenge TEXT NOT NULL,
    redirect_uri TEXT NOT NULL,
    platform TEXT CHECK (platform IS NULL OR platform IN ('ios', 'android')),
    device_name TEXT,
    expires_at TEXT NOT NULL,
    consumed_at TEXT,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_mobile_auth_codes_expires ON mobile_auth_codes(expires_at);

-- ============================================================================
-- Mac Vault Registry & 8-Char Single-Use Vault Link Codes
-- ============================================================================

CREATE TABLE IF NOT EXISTS vault_pairing_codes (
    id TEXT PRIMARY KEY,
    code_hash TEXT NOT NULL UNIQUE,
    temp_secret_hash TEXT NOT NULL UNIQUE,
    device_name TEXT NOT NULL,
    os TEXT NOT NULL CHECK (os IN ('macos', 'linux', 'windows')),
    app_version TEXT NOT NULL DEFAULT '',
    vault_pubkey_x25519 TEXT NOT NULL,
    relay_url TEXT,
    expires_at TEXT NOT NULL,
    claimed_by_user_id TEXT REFERENCES users(id) ON DELETE CASCADE,
    issued_vault_id TEXT UNIQUE,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_vault_pairing_expires ON vault_pairing_codes(expires_at);

CREATE TABLE IF NOT EXISTS vaults (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    pairing_code_id TEXT UNIQUE REFERENCES vault_pairing_codes(id) ON DELETE SET NULL,
    device_name TEXT NOT NULL,
    os TEXT NOT NULL CHECK (os IN ('macos', 'linux', 'windows')),
    app_version TEXT NOT NULL DEFAULT '',
    vault_pubkey_x25519 TEXT NOT NULL,
    relay_url TEXT,
    token_hash TEXT NOT NULL UNIQUE,
    is_primary INTEGER NOT NULL DEFAULT 1 CHECK (is_primary IN (0, 1)),
    last_seen_at TEXT,
    revoked_at TEXT,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_vaults_user ON vaults(user_id);

-- Enforce strictly one active primary vault per account at the database level.
CREATE UNIQUE INDEX IF NOT EXISTS idx_vaults_primary_active
    ON vaults(user_id)
    WHERE is_primary = 1 AND revoked_at IS NULL;

-- ============================================================================
-- Phone Approval Requests (10-min TTL, Vault-Sealed v2 E2EE Enrollment Only)
-- ============================================================================

CREATE TABLE IF NOT EXISTS phone_approval_requests (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    vault_id TEXT NOT NULL REFERENCES vaults(id) ON DELETE CASCADE,
    session_id TEXT REFERENCES sessions(id) ON DELETE SET NULL,
    device_id TEXT NOT NULL,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    display_name TEXT NOT NULL,
    device_pubkey_x25519 TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'approved', 'denied', 'expired', 'completed')),
    approved_by TEXT CHECK (approved_by IS NULL OR approved_by IN ('vault', 'paired_device')),
    approving_device_id TEXT,
    sealed_enrollment_json TEXT,
    approved_at TEXT,
    claim_expires_at TEXT,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_phone_approval_vault_status
    ON phone_approval_requests(vault_id, status, expires_at);
CREATE INDEX IF NOT EXISTS idx_phone_approval_user
    ON phone_approval_requests(user_id, created_at);

-- ============================================================================
-- Account-Linked Phones & Revocation Sync Queue
-- ============================================================================

CREATE TABLE IF NOT EXISTS account_devices (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    vault_id TEXT NOT NULL REFERENCES vaults(id) ON DELETE CASCADE,
    session_id TEXT REFERENCES sessions(id) ON DELETE SET NULL,
    device_id TEXT NOT NULL,
    ecosystem TEXT NOT NULL CHECK (ecosystem IN ('ios', 'android')),
    display_name TEXT NOT NULL,
    device_pubkey_x25519 TEXT NOT NULL,
    enrollment_mode TEXT NOT NULL
        CHECK (enrollment_mode IN ('account_approved', 'attached_existing')),
    created_at TEXT NOT NULL,
    revoked_at TEXT,
    revocation_source TEXT CHECK (
        revocation_source IS NULL OR revocation_source IN (
            'vault',
            'account_session',
            'phone_sign_out',
            'logout_everywhere',
            'vault_replaced',
            'vault_unlinked'
        )
    ),
    vault_revocation_acked_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_account_devices_user ON account_devices(user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_account_devices_vault_revocations
    ON account_devices(vault_id, revoked_at, vault_revocation_acked_at);

CREATE UNIQUE INDEX IF NOT EXISTS idx_account_devices_active_unique
    ON account_devices(user_id, vault_id, device_id)
    WHERE revoked_at IS NULL;
