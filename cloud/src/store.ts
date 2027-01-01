import {
  computePairingMatchCode,
  computePublicKeyFingerprint,
  normalizeEmail,
  randomHex,
} from "./crypto";
import type {
  AccountDeviceRecord,
  AccountDeviceView,
  AccountUserView,
  ApprovalActor,
  ApprovalRequestStatus,
  DeviceEnrollmentMode,
  MobileAuthCodeRecord,
  PhoneApprovalRequestRecord,
  PhoneEcosystem,
  RevocationSource,
  SealedEnrollmentEnvelope,
  SessionContext,
  SessionKind,
  SessionRecord,
  SessionSummary,
  VaultAuthContext,
  VaultOs,
  VaultPairingCodePreview,
  VaultPendingApprovalRequest,
  VaultPendingRevocation,
  VaultRecord,
  VaultSummary,
} from "./types";

export const VAULT_ONLINE_WINDOW_MS = 90 * 1000;

export class ExistingPrimaryVaultError extends Error {
  readonly code: "existing_primary_vault" | "primary_vault_changed";
  readonly existingVault: {
    id: string;
    device_name: string;
    vault_pubkey_x25519: string;
  } | null;

  constructor(
    code: "existing_primary_vault" | "primary_vault_changed",
    message: string,
    existingVault: { id: string; device_name: string; vault_pubkey_x25519: string } | null = null,
  ) {
    super(message);
    this.name = "ExistingPrimaryVaultError";
    this.code = code;
    this.existingVault = existingVault;
  }
}

export class DevicePubkeyConflictError extends Error {
  constructor() {
    super("An active device with this device_id is already registered with a different public key.");
    this.name = "DevicePubkeyConflictError";
  }
}

function makeId(prefix: string): string {
  return `${prefix}-${randomHex(12)}`;
}

function isSqliteUniqueConstraintError(err: unknown): boolean {
  const msg = err instanceof Error ? err.message : String(err);
  return msg.toLowerCase().includes("unique constraint failed");
}

function mapUser(r: Record<string, unknown>): AccountUserView {
  return {
    id: String(r.id),
    google_sub: String(r.google_sub),
    email: String(r.email),
    display_name: String(r.display_name),
    avatar_url: r.avatar_url == null ? null : String(r.avatar_url),
    created_at: String(r.created_at),
    updated_at: String(r.updated_at),
    last_login_at: r.last_login_at == null ? null : String(r.last_login_at),
  };
}

function mapSession(r: Record<string, unknown>): SessionRecord {
  return {
    id: String(r.id),
    user_id: String(r.user_id),
    kind: r.kind === "mobile" ? "mobile" : "web",
    platform: r.platform == null ? null : String(r.platform),
    device_id: r.device_id == null ? null : String(r.device_id),
    device_name: r.device_name == null ? null : String(r.device_name),
    expires_at: String(r.expires_at),
    created_at: String(r.created_at),
  };
}

function mapVault(r: Record<string, unknown>): VaultRecord {
  const os: VaultOs =
    r.os === "linux" ? "linux" : r.os === "windows" ? "windows" : "macos";
  return {
    id: String(r.id),
    user_id: String(r.user_id),
    device_name: String(r.device_name),
    os,
    app_version: String(r.app_version ?? ""),
    vault_pubkey_x25519: String(r.vault_pubkey_x25519),
    relay_url: r.relay_url == null ? null : String(r.relay_url),
    is_primary: Number(r.is_primary) === 1,
    last_seen_at: r.last_seen_at == null ? null : String(r.last_seen_at),
    revoked_at: r.revoked_at == null ? null : String(r.revoked_at),
    created_at: String(r.created_at),
  };
}

function mapDevice(r: Record<string, unknown>): AccountDeviceRecord {
  return {
    id: String(r.id),
    user_id: String(r.user_id),
    vault_id: String(r.vault_id),
    session_id: r.session_id == null ? null : String(r.session_id),
    device_id: String(r.device_id),
    ecosystem: r.ecosystem === "android" ? "android" : "ios",
    display_name: String(r.display_name),
    device_pubkey_x25519: String(r.device_pubkey_x25519),
    enrollment_mode:
      r.enrollment_mode === "attached_existing" ? "attached_existing" : "account_approved",
    created_at: String(r.created_at),
    revoked_at: r.revoked_at == null ? null : String(r.revoked_at),
    revocation_source:
      r.revocation_source == null ? null : (String(r.revocation_source) as RevocationSource),
    vault_revocation_acked_at:
      r.vault_revocation_acked_at == null ? null : String(r.vault_revocation_acked_at),
  };
}

export async function toVaultSummary(
  vault: VaultRecord,
  nowMs: number,
  fallbackRelayUrl?: string | null,
): Promise<VaultSummary> {
  const fingerprint = await computePublicKeyFingerprint(vault.vault_pubkey_x25519);
  const lastSeenMs = vault.last_seen_at ? Date.parse(vault.last_seen_at) : Number.NaN;
  const online =
    vault.revoked_at === null &&
    Number.isFinite(lastSeenMs) &&
    nowMs - lastSeenMs <= VAULT_ONLINE_WINDOW_MS;
  return {
    id: vault.id,
    device_name: vault.device_name,
    os: vault.os,
    app_version: vault.app_version,
    vault_pubkey_x25519: vault.vault_pubkey_x25519,
    vault_pubkey_fingerprint: fingerprint,
    relay_url: vault.relay_url ?? (fallbackRelayUrl?.trim() || null),
    is_primary: vault.is_primary,
    online,
    last_seen_at: vault.last_seen_at,
    revoked_at: vault.revoked_at,
    created_at: vault.created_at,
  };
}

export async function toAccountDeviceView(device: AccountDeviceRecord): Promise<AccountDeviceView> {
  const fingerprint = await computePublicKeyFingerprint(device.device_pubkey_x25519);
  return {
    id: device.id,
    vault_id: device.vault_id,
    device_id: device.device_id,
    ecosystem: device.ecosystem,
    display_name: device.display_name,
    device_pubkey_x25519: device.device_pubkey_x25519,
    device_pubkey_fingerprint: fingerprint,
    enrollment_mode: device.enrollment_mode,
    status: device.revoked_at ? "revoked" : "active",
    created_at: device.created_at,
    revoked_at: device.revoked_at,
    revocation_source: device.revocation_source,
    vault_revocation_acked_at: device.vault_revocation_acked_at,
  };
}

export interface AccountControlPlaneStore {
  registerOAuthState(digest: string, now: number, expires: number): Promise<void>;
  consumeOAuthState(digest: string, now: number): Promise<boolean>;
  probe(): Promise<void>;

  // Users (keyed by Google `sub`)
  upsertUserByGoogleSub(params: {
    googleSub: string;
    email: string;
    displayName: string;
    avatarUrl: string | null;
    nowIso: string;
  }): Promise<AccountUserView>;
  findUserById(userId: string): Promise<AccountUserView | null>;

  // Sessions
  createSession(params: {
    userId: string;
    kind: SessionKind;
    tokenHash: string;
    platform: string | null;
    deviceId: string | null;
    deviceName: string | null;
    expiresAt: string;
    nowIso: string;
  }): Promise<SessionRecord>;
  findSessionByTokenHash(tokenHash: string, nowIso: string): Promise<SessionContext | null>;
  listActiveSessions(userId: string, nowIso: string, currentSessionId: string): Promise<SessionSummary[]>;
  deleteSessionByTokenHash(tokenHash: string): Promise<boolean>;
  deleteSessionById(userId: string, sessionId: string): Promise<boolean>;
  logoutEverywhere(
    userId: string,
    nowIso: string,
  ): Promise<{ revokedSessions: number; revokedDevices: number }>;

  // Brokered mobile OAuth single-use codes
  createMobileAuthCode(params: {
    codeHash: string;
    userId: string;
    codeChallenge: string;
    redirectUri: string;
    platform: PhoneEcosystem | null;
    deviceName: string | null;
    expiresAt: string;
    nowIso: string;
  }): Promise<string>;
  findValidMobileAuthCode(codeHash: string, nowIso: string): Promise<MobileAuthCodeRecord | null>;
  consumeMobileAuthCode(id: string, nowIso: string): Promise<boolean>;

  // Mac Vault pairing & registry
  createVaultPairingCode(params: {
    codeHash: string;
    tempSecretHash: string;
    deviceName: string;
    os: VaultOs;
    appVersion: string;
    vaultPubkeyX25519: string;
    relayUrl: string | null;
    expiresAt: string;
    nowIso: string;
  }): Promise<string>;
  previewVaultPairingCode(
    codeHash: string,
    nowIso: string,
  ): Promise<VaultPairingCodePreview | null>;
  confirmVaultPairingCode(params: {
    codeHash: string;
    userId: string;
    deviceNameOverride?: string;
    replacePrimary: boolean;
    expectedPrimaryVaultId?: string;
    nowIso: string;
  }): Promise<{ vault: VaultRecord; replacedVaultId: string | null } | null>;
  pollAndConsumeVaultPairingCode(params: {
    tempSecretHash: string;
    newTokenHash: string;
    nowIso: string;
  }): Promise<
    | { status: "not_found" }
    | { status: "pending" }
    | { status: "linked"; vault: VaultRecord; user: AccountUserView }
  >;

  findActiveVaultByTokenHash(tokenHash: string): Promise<VaultAuthContext | null>;
  findPrimaryVaultForUser(userId: string): Promise<VaultRecord | null>;
  listVaultsForUser(userId: string): Promise<VaultRecord[]>;
  heartbeatVault(params: {
    vaultId: string;
    nowIso: string;
    deviceName?: string;
    appVersion?: string;
    relayUrl?: string | null;
  }): Promise<{ pendingApprovalCount: number; pendingRevocationCount: number }>;
  unlinkVault(
    userId: string,
    vaultId: string,
    nowIso: string,
  ): Promise<{ unlinked: boolean; revokedDevices: number }>;

  // Phone approval requests
  createPhoneApprovalRequest(params: {
    userId: string;
    vaultId: string;
    sessionId: string | null;
    deviceId: string;
    ecosystem: PhoneEcosystem;
    displayName: string;
    devicePubkeyX25519: string;
    vaultPubkeyX25519: string;
    expiresAt: string;
    nowIso: string;
  }): Promise<PhoneApprovalRequestRecord>;
  getPhoneApprovalRequestForUser(
    userId: string,
    requestId: string,
    nowIso: string,
  ): Promise<PhoneApprovalRequestRecord | null>;
  ackPhoneApprovalRequest(userId: string, requestId: string): Promise<boolean>;
  listPendingApprovalRequestsForVault(
    vaultId: string,
    vaultPubkeyX25519: string,
    nowIso: string,
  ): Promise<VaultPendingApprovalRequest[]>;
  approvePhoneApprovalRequest(params: {
    vaultId: string;
    userId: string;
    requestId: string;
    approvedBy: ApprovalActor;
    approvingDeviceId: string | null;
    sealedEnrollment: SealedEnrollmentEnvelope;
    claimExpiresAt: string;
    nowIso: string;
  }): Promise<{ device: AccountDeviceRecord } | null>;
  denyPhoneApprovalRequest(
    vaultId: string,
    requestId: string,
    nowIso: string,
  ): Promise<boolean>;

  // Account-linked devices & revocations
  attachExistingDevice(params: {
    userId: string;
    vaultId: string;
    sessionId: string | null;
    deviceId: string;
    ecosystem: PhoneEcosystem;
    displayName: string;
    devicePubkeyX25519: string;
    nowIso: string;
  }): Promise<AccountDeviceRecord>;
  listDevicesForUser(userId: string): Promise<AccountDeviceRecord[]>;
  revokeDeviceFromAccount(params: {
    userId: string;
    deviceId: string;
    source: "account_session" | "phone_sign_out";
    nowIso: string;
  }): Promise<{ found: boolean; revokedSessions: number }>;
  reportDeviceRevokedByVault(params: {
    userId: string;
    vaultId: string;
    deviceId: string;
    nowIso: string;
  }): Promise<{ revokedSessions: number }>;
  listPendingRevocationsForVault(vaultId: string): Promise<VaultPendingRevocation[]>;
  ackRevocationForVault(vaultId: string, deviceId: string, nowIso: string): Promise<boolean>;
}

export class D1AccountStore implements AccountControlPlaneStore {
  constructor(private readonly db: D1Database) {}

  async registerOAuthState(digest: string, now: number, expires: number): Promise<void> {
    await this.db.batch([
      this.db.prepare("DELETE FROM oauth_states WHERE expires_at <= ?").bind(now),
      this.db.prepare("INSERT INTO oauth_states (digest, expires_at) VALUES (?, ?)").bind(digest, expires),
    ]);
  }

  async consumeOAuthState(digest: string, now: number): Promise<boolean> {
    const result = await this.db.prepare("DELETE FROM oauth_states WHERE digest = ? AND expires_at > ?")
      .bind(digest, now).run();
    return result.meta.changes === 1;
  }

  async probe(): Promise<void> {
    await this.db.prepare("SELECT 1 AS ok").first();
  }

  async upsertUserByGoogleSub(params: {
    googleSub: string;
    email: string;
    displayName: string;
    avatarUrl: string | null;
    nowIso: string;
  }): Promise<AccountUserView> {
    const email = normalizeEmail(params.email);
    const existing = await this.db
      .prepare("SELECT * FROM users WHERE google_sub = ?")
      .bind(params.googleSub)
      .first<Record<string, unknown>>();

    if (existing) {
      await this.db
        .prepare(
          `UPDATE users
           SET email = ?, display_name = ?, avatar_url = ?, updated_at = ?, last_login_at = ?
           WHERE id = ?`,
        )
        .bind(
          email,
          params.displayName,
          params.avatarUrl,
          params.nowIso,
          params.nowIso,
          String(existing.id),
        )
        .run();
      const updated = await this.db
        .prepare("SELECT * FROM users WHERE id = ?")
        .bind(String(existing.id))
        .first<Record<string, unknown>>();
      return mapUser(updated!);
    }

    const id = makeId("usr");
    await this.db
      .prepare(
        `INSERT INTO users (id, google_sub, email, display_name, avatar_url, created_at, updated_at, last_login_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
      )
      .bind(
        id,
        params.googleSub,
        email,
        params.displayName,
        params.avatarUrl,
        params.nowIso,
        params.nowIso,
        params.nowIso,
      )
      .run();
    const created = await this.db
      .prepare("SELECT * FROM users WHERE id = ?")
      .bind(id)
      .first<Record<string, unknown>>();
    return mapUser(created!);
  }

  async findUserById(userId: string): Promise<AccountUserView | null> {
    const row = await this.db
      .prepare("SELECT * FROM users WHERE id = ?")
      .bind(userId)
      .first<Record<string, unknown>>();
    return row ? mapUser(row) : null;
  }

  async createSession(params: {
    userId: string;
    kind: SessionKind;
    tokenHash: string;
    platform: string | null;
    deviceId: string | null;
    deviceName: string | null;
    expiresAt: string;
    nowIso: string;
  }): Promise<SessionRecord> {
    const id = makeId("ses");
    await this.db
      .prepare(
        `INSERT INTO sessions (id, user_id, kind, token_hash, platform, device_id, device_name, expires_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      )
      .bind(
        id,
        params.userId,
        params.kind,
        params.tokenHash,
        params.platform,
        params.deviceId,
        params.deviceName,
        params.expiresAt,
        params.nowIso,
      )
      .run();
    return {
      id,
      user_id: params.userId,
      kind: params.kind,
      platform: params.platform,
      device_id: params.deviceId,
      device_name: params.deviceName,
      expires_at: params.expiresAt,
      created_at: params.nowIso,
    };
  }

  async findSessionByTokenHash(tokenHash: string, nowIso: string): Promise<SessionContext | null> {
    const row = await this.db
      .prepare(
        `SELECT
           s.id AS s_id,
           s.user_id AS s_user_id,
           s.kind AS s_kind,
           s.platform AS s_platform,
           s.device_id AS s_device_id,
           s.device_name AS s_device_name,
           s.expires_at AS s_expires_at,
           s.created_at AS s_created_at,
           u.id AS u_id,
           u.google_sub AS u_google_sub,
           u.email AS u_email,
           u.display_name AS u_display_name,
           u.avatar_url AS u_avatar_url,
           u.created_at AS u_created_at,
           u.updated_at AS u_updated_at,
           u.last_login_at AS u_last_login_at
         FROM sessions s
         JOIN users u ON u.id = s.user_id
         WHERE s.token_hash = ? AND s.expires_at > ?`,
      )
      .bind(tokenHash, nowIso)
      .first<Record<string, unknown>>();

    if (!row) return null;
    return {
      session: {
        id: String(row.s_id),
        user_id: String(row.s_user_id),
        kind: row.s_kind === "mobile" ? "mobile" : "web",
        platform: row.s_platform == null ? null : String(row.s_platform),
        device_id: row.s_device_id == null ? null : String(row.s_device_id),
        device_name: row.s_device_name == null ? null : String(row.s_device_name),
        expires_at: String(row.s_expires_at),
        created_at: String(row.s_created_at),
      },
      user: {
        id: String(row.u_id),
        google_sub: String(row.u_google_sub),
        email: String(row.u_email),
        display_name: String(row.u_display_name),
        avatar_url: row.u_avatar_url == null ? null : String(row.u_avatar_url),
        created_at: String(row.u_created_at),
        updated_at: String(row.u_updated_at),
        last_login_at: row.u_last_login_at == null ? null : String(row.u_last_login_at),
      },
    };
  }

  async listActiveSessions(
    userId: string,
    nowIso: string,
    currentSessionId: string,
  ): Promise<SessionSummary[]> {
    const res = await this.db
      .prepare(
        `SELECT id, user_id, kind, platform, device_id, device_name, expires_at, created_at
         FROM sessions
         WHERE user_id = ? AND expires_at > ?
         ORDER BY created_at DESC`,
      )
      .bind(userId, nowIso)
      .all<Record<string, unknown>>();

    return (res.results ?? []).map((r) => {
      const s = mapSession(r);
      return {
        id: s.id,
        kind: s.kind,
        platform: s.platform,
        device_id: s.device_id,
        device_name: s.device_name,
        created_at: s.created_at,
        expires_at: s.expires_at,
        is_current: s.id === currentSessionId,
      };
    });
  }

  async deleteSessionByTokenHash(tokenHash: string): Promise<boolean> {
    const res = await this.db
      .prepare("DELETE FROM sessions WHERE token_hash = ?")
      .bind(tokenHash)
      .run();
    return (res.meta?.changes ?? 0) > 0;
  }

  async deleteSessionById(userId: string, sessionId: string): Promise<boolean> {
    const res = await this.db
      .prepare("DELETE FROM sessions WHERE id = ? AND user_id = ?")
      .bind(sessionId, userId)
      .run();
    return (res.meta?.changes ?? 0) > 0;
  }

  async logoutEverywhere(
    userId: string,
    nowIso: string,
  ): Promise<{ revokedSessions: number; revokedDevices: number }> {
    const results = await this.db.batch([
      this.db
        .prepare(
          `UPDATE phone_approval_requests
           SET status = 'expired', sealed_enrollment_json = NULL
           WHERE user_id = ? AND status IN ('pending', 'approved')`,
        )
        .bind(userId),
      this.db
        .prepare(
          `UPDATE account_devices
           SET revoked_at = ?, revocation_source = 'logout_everywhere', vault_revocation_acked_at = NULL
           WHERE user_id = ? AND revoked_at IS NULL
           RETURNING id`,
        )
        .bind(nowIso, userId),
      this.db.prepare("DELETE FROM mobile_auth_codes WHERE user_id = ?").bind(userId),
      this.db.prepare("DELETE FROM sessions WHERE user_id = ? RETURNING id").bind(userId),
    ]);

    return {
      revokedDevices: results[1]?.results?.length ?? 0,
      revokedSessions: results[3]?.results?.length ?? 0,
    };
  }

  async createMobileAuthCode(params: {
    codeHash: string;
    userId: string;
    codeChallenge: string;
    redirectUri: string;
    platform: PhoneEcosystem | null;
    deviceName: string | null;
    expiresAt: string;
    nowIso: string;
  }): Promise<string> {
    const id = makeId("mac");
    await this.db
      .prepare(
        `INSERT INTO mobile_auth_codes (id, code_hash, user_id, code_challenge, redirect_uri, platform, device_name, expires_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      )
      .bind(
        id,
        params.codeHash,
        params.userId,
        params.codeChallenge,
        params.redirectUri,
        params.platform,
        params.deviceName,
        params.expiresAt,
        params.nowIso,
      )
      .run();
    return id;
  }

  async findValidMobileAuthCode(
    codeHash: string,
    nowIso: string,
  ): Promise<MobileAuthCodeRecord | null> {
    const row = await this.db
      .prepare(
        `SELECT * FROM mobile_auth_codes
         WHERE code_hash = ? AND consumed_at IS NULL AND expires_at > ?`,
      )
      .bind(codeHash, nowIso)
      .first<Record<string, unknown>>();
    if (!row) return null;
    return {
      id: String(row.id),
      user_id: String(row.user_id),
      code_challenge: String(row.code_challenge),
      redirect_uri: String(row.redirect_uri),
      platform:
        row.platform === "ios" || row.platform === "android"
          ? (row.platform as PhoneEcosystem)
          : null,
      device_name: row.device_name == null ? null : String(row.device_name),
      expires_at: String(row.expires_at),
      consumed_at: row.consumed_at == null ? null : String(row.consumed_at),
      created_at: String(row.created_at),
    };
  }

  async consumeMobileAuthCode(id: string, nowIso: string): Promise<boolean> {
    const res = await this.db
      .prepare(
        `UPDATE mobile_auth_codes
         SET consumed_at = ?
         WHERE id = ? AND consumed_at IS NULL AND expires_at > ?`,
      )
      .bind(nowIso, id, nowIso)
      .run();
    return (res.meta?.changes ?? 0) === 1;
  }

  async createVaultPairingCode(params: {
    codeHash: string;
    tempSecretHash: string;
    deviceName: string;
    os: VaultOs;
    appVersion: string;
    vaultPubkeyX25519: string;
    relayUrl: string | null;
    expiresAt: string;
    nowIso: string;
  }): Promise<string> {
    const id = makeId("vpair");
    await this.db
      .prepare(
        `INSERT INTO vault_pairing_codes
           (id, code_hash, temp_secret_hash, device_name, os, app_version, vault_pubkey_x25519, relay_url, expires_at, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      )
      .bind(
        id,
        params.codeHash,
        params.tempSecretHash,
        params.deviceName,
        params.os,
        params.appVersion,
        params.vaultPubkeyX25519,
        params.relayUrl,
        params.expiresAt,
        params.nowIso,
      )
      .run();
    return id;
  }

  async previewVaultPairingCode(
    codeHash: string,
    nowIso: string,
  ): Promise<VaultPairingCodePreview | null> {
    const row = await this.db
      .prepare(
        `SELECT id, device_name, os, app_version, vault_pubkey_x25519, relay_url, expires_at
         FROM vault_pairing_codes
         WHERE code_hash = ? AND issued_vault_id IS NULL AND expires_at > ?`,
      )
      .bind(codeHash, nowIso)
      .first<Record<string, unknown>>();
    if (!row) return null;
    const os: VaultOs =
      row.os === "linux" ? "linux" : row.os === "windows" ? "windows" : "macos";
    return {
      id: String(row.id),
      device_name: String(row.device_name),
      os,
      app_version: String(row.app_version ?? ""),
      vault_pubkey_x25519: String(row.vault_pubkey_x25519),
      relay_url: row.relay_url == null ? null : String(row.relay_url),
      expires_at: String(row.expires_at),
    };
  }

  async confirmVaultPairingCode(params: {
    codeHash: string;
    userId: string;
    deviceNameOverride?: string;
    replacePrimary: boolean;
    expectedPrimaryVaultId?: string;
    nowIso: string;
  }): Promise<{ vault: VaultRecord; replacedVaultId: string | null } | null> {
    const codeRow = await this.db
      .prepare(
        `SELECT * FROM vault_pairing_codes
         WHERE code_hash = ? AND issued_vault_id IS NULL AND expires_at > ?`,
      )
      .bind(params.codeHash, params.nowIso)
      .first<Record<string, unknown>>();
    if (!codeRow) {
      return null;
    }

    const existingPrimary = await this.findPrimaryVaultForUser(params.userId);
    if (existingPrimary) {
      if (!params.replacePrimary) {
        throw new ExistingPrimaryVaultError(
          "existing_primary_vault",
          `A primary vault (${existingPrimary.device_name}) is already linked. Explicitly confirm replacement to switch vaults.`,
          {
            id: existingPrimary.id,
            device_name: existingPrimary.device_name,
            vault_pubkey_x25519: existingPrimary.vault_pubkey_x25519,
          },
        );
      }
      if (
        !params.expectedPrimaryVaultId ||
        params.expectedPrimaryVaultId !== existingPrimary.id
      ) {
        throw new ExistingPrimaryVaultError(
          "primary_vault_changed",
          `The active primary vault (${existingPrimary.device_name}) does not match expected_primary_vault_id. Refresh and confirm replacement again.`,
          {
            id: existingPrimary.id,
            device_name: existingPrimary.device_name,
            vault_pubkey_x25519: existingPrimary.vault_pubkey_x25519,
          },
        );
      }
    } else if (params.expectedPrimaryVaultId) {
      throw new ExistingPrimaryVaultError(
        "primary_vault_changed",
        "The previously linked primary vault is no longer active. Refresh and confirm linking again.",
        null,
      );
    }

    const vaultId = makeId("vault");
    const deviceName = params.deviceNameOverride?.trim() || String(codeRow.device_name);
    const pendingTokenHash = `pending:${vaultId}`;
    const codeId = String(codeRow.id);

    try {
      if (existingPrimary && params.replacePrimary) {
        const results = await this.db.batch([
          this.db
            .prepare(
              `UPDATE vaults
               SET revoked_at = ?, is_primary = 0
               WHERE id = ? AND user_id = ? AND is_primary = 1 AND revoked_at IS NULL`,
            )
            .bind(params.nowIso, existingPrimary.id, params.userId),
          this.db
            .prepare(
              `UPDATE phone_approval_requests
               SET status = 'expired', sealed_enrollment_json = NULL
               WHERE vault_id = ? AND status IN ('pending', 'approved')`,
            )
            .bind(existingPrimary.id),
          this.db
            .prepare(
              `UPDATE account_devices
               SET revoked_at = ?, revocation_source = 'vault_replaced'
               WHERE vault_id = ? AND revoked_at IS NULL`,
            )
            .bind(params.nowIso, existingPrimary.id),
          this.db
            .prepare(
              `INSERT INTO vaults
                 (id, user_id, pairing_code_id, device_name, os, app_version, vault_pubkey_x25519, relay_url, token_hash, is_primary, last_seen_at, revoked_at, created_at)
               SELECT ?, ?, id, ?, os, app_version, vault_pubkey_x25519, relay_url, ?, 1, NULL, NULL, ?
               FROM vault_pairing_codes
               WHERE id = ? AND issued_vault_id IS NULL AND expires_at > ?
                 AND EXISTS (SELECT 1 FROM vaults WHERE id = ? AND user_id = ? AND revoked_at = ?)`,
            )
            .bind(
              vaultId,
              params.userId,
              deviceName,
              pendingTokenHash,
              params.nowIso,
              codeId,
              params.nowIso,
              existingPrimary.id,
              params.userId,
              params.nowIso,
            ),
          this.db
            .prepare(
              `UPDATE vault_pairing_codes
               SET claimed_by_user_id = ?, issued_vault_id = ?
               WHERE id = ? AND issued_vault_id IS NULL AND expires_at > ?
                 AND EXISTS (SELECT 1 FROM vaults WHERE id = ?)`,
            )
            .bind(params.userId, vaultId, codeId, params.nowIso, vaultId),
        ]);

        const revokedOld = results[0]?.meta?.changes ?? 0;
        const insertedNew = results[3]?.meta?.changes ?? 0;
        if (revokedOld !== 1) {
          const latestPrimary = await this.findPrimaryVaultForUser(params.userId);
          throw new ExistingPrimaryVaultError(
            "primary_vault_changed",
            "The active primary vault changed before confirmation. Refresh and confirm replacement again.",
            latestPrimary
              ? {
                  id: latestPrimary.id,
                  device_name: latestPrimary.device_name,
                  vault_pubkey_x25519: latestPrimary.vault_pubkey_x25519,
                }
              : null,
          );
        }
        if (insertedNew !== 1) {
          return null;
        }
      } else {
        const results = await this.db.batch([
          this.db
            .prepare(
              `INSERT INTO vaults
                 (id, user_id, pairing_code_id, device_name, os, app_version, vault_pubkey_x25519, relay_url, token_hash, is_primary, last_seen_at, revoked_at, created_at)
               SELECT ?, ?, id, ?, os, app_version, vault_pubkey_x25519, relay_url, ?, 1, NULL, NULL, ?
               FROM vault_pairing_codes
               WHERE id = ? AND issued_vault_id IS NULL AND expires_at > ?`,
            )
            .bind(
              vaultId,
              params.userId,
              deviceName,
              pendingTokenHash,
              params.nowIso,
              codeId,
              params.nowIso,
            ),
          this.db
            .prepare(
              `UPDATE vault_pairing_codes
               SET claimed_by_user_id = ?, issued_vault_id = ?
               WHERE id = ? AND issued_vault_id IS NULL AND expires_at > ?
                 AND EXISTS (SELECT 1 FROM vaults WHERE id = ?)`,
            )
            .bind(params.userId, vaultId, codeId, params.nowIso, vaultId),
        ]);

        const insertedNew = results[0]?.meta?.changes ?? 0;
        if (insertedNew !== 1) {
          return null;
        }
      }
    } catch (err) {
      if (isSqliteUniqueConstraintError(err)) {
        const currentPrimary = await this.findPrimaryVaultForUser(params.userId);
        if (currentPrimary && (!existingPrimary || currentPrimary.id !== existingPrimary.id)) {
          throw new ExistingPrimaryVaultError(
            params.replacePrimary ? "primary_vault_changed" : "existing_primary_vault",
            `A primary vault (${currentPrimary.device_name}) is already linked.`,
            {
              id: currentPrimary.id,
              device_name: currentPrimary.device_name,
              vault_pubkey_x25519: currentPrimary.vault_pubkey_x25519,
            },
          );
        }
        return null;
      }
      throw err;
    }

    const inserted = await this.db
      .prepare("SELECT * FROM vaults WHERE id = ?")
      .bind(vaultId)
      .first<Record<string, unknown>>();
    if (!inserted) return null;

    return {
      vault: mapVault(inserted),
      replacedVaultId: existingPrimary ? existingPrimary.id : null,
    };
  }

  async pollAndConsumeVaultPairingCode(params: {
    tempSecretHash: string;
    newTokenHash: string;
    nowIso: string;
  }): Promise<
    | { status: "not_found" }
    | { status: "pending" }
    | { status: "linked"; vault: VaultRecord; user: AccountUserView }
  > {
    const row = await this.db
      .prepare(
        `SELECT id, issued_vault_id, claimed_by_user_id
         FROM vault_pairing_codes
         WHERE temp_secret_hash = ? AND expires_at > ?`,
      )
      .bind(params.tempSecretHash, params.nowIso)
      .first<Record<string, unknown>>();

    if (!row) {
      return { status: "not_found" };
    }
    if (!row.issued_vault_id || !row.claimed_by_user_id) {
      return { status: "pending" };
    }

    const codeId = String(row.id);
    const vaultId = String(row.issued_vault_id);
    const userId = String(row.claimed_by_user_id);
    const expectedPendingHash = `pending:${vaultId}`;

    const results = await this.db.batch([
      this.db
        .prepare(
          `UPDATE vaults
           SET token_hash = ?, last_seen_at = ?
           WHERE id = ? AND token_hash = ? AND revoked_at IS NULL`,
        )
        .bind(params.newTokenHash, params.nowIso, vaultId, expectedPendingHash),
      this.db.prepare("DELETE FROM vault_pairing_codes WHERE id = ?").bind(codeId),
    ]);

    if ((results[0]?.meta?.changes ?? 0) !== 1) {
      return { status: "not_found" };
    }

    const [vaultRow, userRow] = await Promise.all([
      this.db.prepare("SELECT * FROM vaults WHERE id = ?").bind(vaultId).first<Record<string, unknown>>(),
      this.db.prepare("SELECT * FROM users WHERE id = ?").bind(userId).first<Record<string, unknown>>(),
    ]);

    if (!vaultRow || !userRow) {
      return { status: "not_found" };
    }

    return {
      status: "linked",
      vault: mapVault(vaultRow),
      user: mapUser(userRow),
    };
  }

  async findActiveVaultByTokenHash(tokenHash: string): Promise<VaultAuthContext | null> {
    if (tokenHash.startsWith("pending:")) return null;
    const row = await this.db
      .prepare(
        `SELECT
           v.id AS v_id,
           v.user_id AS v_user_id,
           v.device_name AS v_device_name,
           v.os AS v_os,
           v.app_version AS v_app_version,
           v.vault_pubkey_x25519 AS v_pubkey,
           v.relay_url AS v_relay_url,
           v.is_primary AS v_is_primary,
           v.last_seen_at AS v_last_seen_at,
           v.revoked_at AS v_revoked_at,
           v.created_at AS v_created_at,
           u.id AS u_id,
           u.google_sub AS u_google_sub,
           u.email AS u_email,
           u.display_name AS u_display_name,
           u.avatar_url AS u_avatar_url,
           u.created_at AS u_created_at,
           u.updated_at AS u_updated_at,
           u.last_login_at AS u_last_login_at
         FROM vaults v
         JOIN users u ON u.id = v.user_id
         WHERE v.token_hash = ? AND v.revoked_at IS NULL AND v.is_primary = 1`,
      )
      .bind(tokenHash)
      .first<Record<string, unknown>>();

    if (!row) return null;
    const os: VaultOs =
      row.v_os === "linux" ? "linux" : row.v_os === "windows" ? "windows" : "macos";
    return {
      vault: {
        id: String(row.v_id),
        user_id: String(row.v_user_id),
        device_name: String(row.v_device_name),
        os,
        app_version: String(row.v_app_version ?? ""),
        vault_pubkey_x25519: String(row.v_pubkey),
        relay_url: row.v_relay_url == null ? null : String(row.v_relay_url),
        is_primary: Number(row.v_is_primary) === 1,
        last_seen_at: row.v_last_seen_at == null ? null : String(row.v_last_seen_at),
        revoked_at: row.v_revoked_at == null ? null : String(row.v_revoked_at),
        created_at: String(row.v_created_at),
      },
      user: {
        id: String(row.u_id),
        google_sub: String(row.u_google_sub),
        email: String(row.u_email),
        display_name: String(row.u_display_name),
        avatar_url: row.u_avatar_url == null ? null : String(row.u_avatar_url),
        created_at: String(row.u_created_at),
        updated_at: String(row.u_updated_at),
        last_login_at: row.u_last_login_at == null ? null : String(row.u_last_login_at),
      },
    };
  }

  async findPrimaryVaultForUser(userId: string): Promise<VaultRecord | null> {
    const row = await this.db
      .prepare(
        `SELECT * FROM vaults
         WHERE user_id = ? AND is_primary = 1 AND revoked_at IS NULL
         LIMIT 1`,
      )
      .bind(userId)
      .first<Record<string, unknown>>();
    return row ? mapVault(row) : null;
  }

  async listVaultsForUser(userId: string): Promise<VaultRecord[]> {
    const res = await this.db
      .prepare("SELECT * FROM vaults WHERE user_id = ? ORDER BY created_at DESC")
      .bind(userId)
      .all<Record<string, unknown>>();
    return (res.results ?? []).map(mapVault);
  }

  async heartbeatVault(params: {
    vaultId: string;
    nowIso: string;
    deviceName?: string;
    appVersion?: string;
    relayUrl?: string | null;
  }): Promise<{ pendingApprovalCount: number; pendingRevocationCount: number }> {
    const sets: string[] = ["last_seen_at = ?"];
    const binds: unknown[] = [params.nowIso];
    if (params.deviceName !== undefined) {
      sets.push("device_name = ?");
      binds.push(params.deviceName);
    }
    if (params.appVersion !== undefined) {
      sets.push("app_version = ?");
      binds.push(params.appVersion);
    }
    if (params.relayUrl !== undefined) {
      sets.push("relay_url = ?");
      binds.push(params.relayUrl);
    }
    binds.push(params.vaultId);

    await this.db
      .prepare(`UPDATE vaults SET ${sets.join(", ")} WHERE id = ? AND revoked_at IS NULL`)
      .bind(...binds)
      .run();

    const [approvalsRow, revocationsRow] = await Promise.all([
      this.db
        .prepare(
          `SELECT COUNT(*) AS cnt FROM phone_approval_requests
           WHERE vault_id = ? AND status = 'pending' AND expires_at > ?`,
        )
        .bind(params.vaultId, params.nowIso)
        .first<Record<string, unknown>>(),
      this.db
        .prepare(
          `SELECT COUNT(*) AS cnt FROM account_devices
           WHERE vault_id = ? AND revoked_at IS NOT NULL AND vault_revocation_acked_at IS NULL`,
        )
        .bind(params.vaultId)
        .first<Record<string, unknown>>(),
    ]);

    return {
      pendingApprovalCount: Number(approvalsRow?.cnt ?? 0),
      pendingRevocationCount: Number(revocationsRow?.cnt ?? 0),
    };
  }

  async unlinkVault(
    userId: string,
    vaultId: string,
    nowIso: string,
  ): Promise<{ unlinked: boolean; revokedDevices: number }> {
    const results = await this.db.batch([
      this.db
        .prepare(
          `UPDATE vaults
           SET revoked_at = ?, is_primary = 0
           WHERE id = ? AND user_id = ? AND revoked_at IS NULL`,
        )
        .bind(nowIso, vaultId, userId),
      this.db
        .prepare(
          `UPDATE phone_approval_requests
           SET status = 'expired', sealed_enrollment_json = NULL
           WHERE vault_id = ? AND user_id = ? AND status IN ('pending', 'approved')`,
        )
        .bind(vaultId, userId),
      this.db
        .prepare(
          `UPDATE account_devices
           SET revoked_at = ?, revocation_source = 'vault_unlinked'
           WHERE vault_id = ? AND user_id = ? AND revoked_at IS NULL`,
        )
        .bind(nowIso, vaultId, userId),
    ]);

    return {
      unlinked: (results[0]?.meta?.changes ?? 0) === 1,
      revokedDevices: results[2]?.meta?.changes ?? 0,
    };
  }

  async createPhoneApprovalRequest(params: {
    userId: string;
    vaultId: string;
    sessionId: string | null;
    deviceId: string;
    ecosystem: PhoneEcosystem;
    displayName: string;
    devicePubkeyX25519: string;
    vaultPubkeyX25519: string;
    expiresAt: string;
    nowIso: string;
  }): Promise<PhoneApprovalRequestRecord> {
    const id = makeId("par");
    // Expire any stale pending request from the same device_id for this vault before opening a new one.
    await this.db.batch([
      this.db
        .prepare(
          `UPDATE phone_approval_requests
           SET status = 'expired', sealed_enrollment_json = NULL
           WHERE user_id = ? AND vault_id = ? AND device_id = ? AND status = 'pending'`,
        )
        .bind(params.userId, params.vaultId, params.deviceId),
      this.db
        .prepare(
          `INSERT INTO phone_approval_requests
             (id, user_id, vault_id, session_id, device_id, ecosystem, display_name, device_pubkey_x25519, status, expires_at, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)`,
        )
        .bind(
          id,
          params.userId,
          params.vaultId,
          params.sessionId,
          params.deviceId,
          params.ecosystem,
          params.displayName,
          params.devicePubkeyX25519,
          params.expiresAt,
          params.nowIso,
        ),
    ]);

    return {
      id,
      user_id: params.userId,
      vault_id: params.vaultId,
      session_id: params.sessionId,
      device_id: params.deviceId,
      ecosystem: params.ecosystem,
      display_name: params.displayName,
      device_pubkey_x25519: params.devicePubkeyX25519,
      vault_pubkey_x25519: params.vaultPubkeyX25519,
      status: "pending",
      approved_by: null,
      approving_device_id: null,
      sealed_enrollment: null,
      approved_at: null,
      claim_expires_at: null,
      expires_at: params.expiresAt,
      created_at: params.nowIso,
    };
  }

  async getPhoneApprovalRequestForUser(
    userId: string,
    requestId: string,
    nowIso: string,
  ): Promise<PhoneApprovalRequestRecord | null> {
    const row = await this.db
      .prepare(
        `SELECT r.*, v.vault_pubkey_x25519 AS v_pubkey
         FROM phone_approval_requests r
         JOIN vaults v ON v.id = r.vault_id
         WHERE r.id = ? AND r.user_id = ?`,
      )
      .bind(requestId, userId)
      .first<Record<string, unknown>>();

    if (!row) return null;

    let status = String(row.status) as ApprovalRequestStatus;
    let sealedEnrollment: SealedEnrollmentEnvelope | null = null;
    const expiresAt = String(row.expires_at);
    const claimExpiresAt = row.claim_expires_at == null ? null : String(row.claim_expires_at);

    if (status === "pending" && expiresAt <= nowIso) {
      status = "expired";
      await this.db
        .prepare(
          "UPDATE phone_approval_requests SET status = 'expired' WHERE id = ? AND status = 'pending'",
        )
        .bind(requestId)
        .run();
    } else if (status === "approved") {
      if (claimExpiresAt && claimExpiresAt <= nowIso) {
        status = "completed";
        await this.db
          .prepare(
            `UPDATE phone_approval_requests
             SET status = 'completed', sealed_enrollment_json = NULL
             WHERE id = ? AND status = 'approved'`,
          )
          .bind(requestId)
          .run();
      } else if (row.sealed_enrollment_json != null) {
        sealedEnrollment = JSON.parse(
          String(row.sealed_enrollment_json),
        ) as SealedEnrollmentEnvelope;
      }
    }

    return {
      id: String(row.id),
      user_id: String(row.user_id),
      vault_id: String(row.vault_id),
      session_id: row.session_id == null ? null : String(row.session_id),
      device_id: String(row.device_id),
      ecosystem: row.ecosystem === "android" ? "android" : "ios",
      display_name: String(row.display_name),
      device_pubkey_x25519: String(row.device_pubkey_x25519),
      vault_pubkey_x25519: String(row.v_pubkey),
      status,
      approved_by: row.approved_by == null ? null : (String(row.approved_by) as ApprovalActor),
      approving_device_id:
        row.approving_device_id == null ? null : String(row.approving_device_id),
      sealed_enrollment: sealedEnrollment,
      approved_at: row.approved_at == null ? null : String(row.approved_at),
      claim_expires_at: claimExpiresAt,
      expires_at: expiresAt,
      created_at: String(row.created_at),
    };
  }

  async ackPhoneApprovalRequest(userId: string, requestId: string): Promise<boolean> {
    const res = await this.db
      .prepare(
        `UPDATE phone_approval_requests
         SET status = 'completed', sealed_enrollment_json = NULL
         WHERE id = ? AND user_id = ? AND status IN ('approved', 'completed')`,
      )
      .bind(requestId, userId)
      .run();
    return (res.meta?.changes ?? 0) > 0;
  }

  async listPendingApprovalRequestsForVault(
    vaultId: string,
    vaultPubkeyX25519: string,
    nowIso: string,
  ): Promise<VaultPendingApprovalRequest[]> {
    const res = await this.db
      .prepare(
        `SELECT * FROM phone_approval_requests
         WHERE vault_id = ? AND status = 'pending' AND expires_at > ?
         ORDER BY created_at ASC`,
      )
      .bind(vaultId, nowIso)
      .all<Record<string, unknown>>();

    const rows = res.results ?? [];
    return Promise.all(
      rows.map(async (r) => {
        const requestId = String(r.id);
        const deviceId = String(r.device_id);
        const devicePubkey = String(r.device_pubkey_x25519);
        const [fingerprint, matchCode] = await Promise.all([
          computePublicKeyFingerprint(devicePubkey),
          computePairingMatchCode({
            requestId,
            deviceId,
            devicePubkeyB64: devicePubkey,
            vaultPubkeyB64: vaultPubkeyX25519,
          }),
        ]);
        return {
          request_id: requestId,
          device_id: deviceId,
          ecosystem: r.ecosystem === "android" ? "android" : "ios",
          display_name: String(r.display_name),
          device_pubkey_x25519: devicePubkey,
          device_pubkey_fingerprint: fingerprint,
          match_code: matchCode,
          created_at: String(r.created_at),
          expires_at: String(r.expires_at),
        };
      }),
    );
  }

  async approvePhoneApprovalRequest(params: {
    vaultId: string;
    userId: string;
    requestId: string;
    approvedBy: ApprovalActor;
    approvingDeviceId: string | null;
    sealedEnrollment: SealedEnrollmentEnvelope;
    claimExpiresAt: string;
    nowIso: string;
  }): Promise<{ device: AccountDeviceRecord } | null> {
    const reqRow = await this.db
      .prepare(
        `SELECT * FROM phone_approval_requests
         WHERE id = ? AND vault_id = ? AND status = 'pending' AND expires_at > ?`,
      )
      .bind(params.requestId, params.vaultId, params.nowIso)
      .first<Record<string, unknown>>();

    if (!reqRow) {
      return null;
    }

    const deviceRowId = makeId("dev");
    const deviceId = String(reqRow.device_id);
    const ecosystem: PhoneEcosystem = reqRow.ecosystem === "android" ? "android" : "ios";
    const displayName = String(reqRow.display_name);
    const devicePubkey = String(reqRow.device_pubkey_x25519);
    const sessionId = reqRow.session_id == null ? null : String(reqRow.session_id);

    // Ensure no active duplicate row exists for the same (user_id, vault_id, device_id).
    const existingActive = await this.db
      .prepare(
        `SELECT * FROM account_devices
         WHERE user_id = ? AND vault_id = ? AND device_id = ? AND revoked_at IS NULL`,
      )
      .bind(params.userId, params.vaultId, deviceId)
      .first<Record<string, unknown>>();

    if (existingActive) {
      throw new DevicePubkeyConflictError();
    }

    const results = await this.db.batch([
      this.db
        .prepare(
          `UPDATE phone_approval_requests
           SET status = 'approved',
               approved_by = ?,
               approving_device_id = ?,
               sealed_enrollment_json = ?,
               approved_at = ?,
               claim_expires_at = ?
           WHERE id = ? AND vault_id = ? AND status = 'pending' AND expires_at > ?`,
        )
        .bind(
          params.approvedBy,
          params.approvingDeviceId,
          JSON.stringify(params.sealedEnrollment),
          params.nowIso,
          params.claimExpiresAt,
          params.requestId,
          params.vaultId,
          params.nowIso,
        ),
      this.db
        .prepare(
          `INSERT INTO account_devices
             (id, user_id, vault_id, session_id, device_id, ecosystem, display_name, device_pubkey_x25519, enrollment_mode, created_at)
           SELECT ?, ?, ?, ?, ?, ?, ?, ?, 'account_approved', ?
           WHERE EXISTS (
             SELECT 1 FROM phone_approval_requests
             WHERE id = ? AND status = 'approved' AND approved_at = ?
           )`,
        )
        .bind(
          deviceRowId,
          params.userId,
          params.vaultId,
          sessionId,
          deviceId,
          ecosystem,
          displayName,
          devicePubkey,
          params.nowIso,
          params.requestId,
          params.nowIso,
        ),
      ...(sessionId
        ? [
            this.db
              .prepare(
                "UPDATE sessions SET device_id = COALESCE(device_id, ?), device_name = COALESCE(device_name, ?) WHERE id = ?",
              )
              .bind(deviceId, displayName, sessionId),
          ]
        : []),
    ]);

    if ((results[0]?.meta?.changes ?? 0) !== 1) {
      return null;
    }

    const created = await this.db
      .prepare("SELECT * FROM account_devices WHERE id = ?")
      .bind(deviceRowId)
      .first<Record<string, unknown>>();
    if (!created) return null;

    return { device: mapDevice(created) };
  }

  async denyPhoneApprovalRequest(
    vaultId: string,
    requestId: string,
    nowIso: string,
  ): Promise<boolean> {
    const res = await this.db
      .prepare(
        `UPDATE phone_approval_requests
         SET status = 'denied', sealed_enrollment_json = NULL
         WHERE id = ? AND vault_id = ? AND status = 'pending' AND expires_at > ?`,
      )
      .bind(requestId, vaultId, nowIso)
      .run();
    return (res.meta?.changes ?? 0) === 1;
  }

  async attachExistingDevice(params: {
    userId: string;
    vaultId: string;
    sessionId: string | null;
    deviceId: string;
    ecosystem: PhoneEcosystem;
    displayName: string;
    devicePubkeyX25519: string;
    nowIso: string;
  }): Promise<AccountDeviceRecord> {
    const existing = await this.db
      .prepare(
        `SELECT * FROM account_devices
         WHERE user_id = ? AND vault_id = ? AND device_id = ? AND revoked_at IS NULL`,
      )
      .bind(params.userId, params.vaultId, params.deviceId)
      .first<Record<string, unknown>>();

    if (existing) {
      if (String(existing.device_pubkey_x25519) !== params.devicePubkeyX25519) {
        throw new DevicePubkeyConflictError();
      }
      await this.db.batch([
        this.db
          .prepare(
            `UPDATE account_devices
             SET session_id = COALESCE(?, session_id), display_name = ?
             WHERE id = ?`,
          )
          .bind(params.sessionId, params.displayName, String(existing.id)),
        ...(params.sessionId
          ? [
              this.db
                .prepare(
                  "UPDATE sessions SET device_id = COALESCE(device_id, ?), device_name = COALESCE(device_name, ?) WHERE id = ?",
                )
                .bind(params.deviceId, params.displayName, params.sessionId),
            ]
          : []),
      ]);
      const refreshed = await this.db
        .prepare("SELECT * FROM account_devices WHERE id = ?")
        .bind(String(existing.id))
        .first<Record<string, unknown>>();
      return mapDevice(refreshed!);
    }

    const id = makeId("dev");
    const enrollmentMode: DeviceEnrollmentMode = "attached_existing";
    await this.db.batch([
      this.db
        .prepare(
          `INSERT INTO account_devices
             (id, user_id, vault_id, session_id, device_id, ecosystem, display_name, device_pubkey_x25519, enrollment_mode, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .bind(
          id,
          params.userId,
          params.vaultId,
          params.sessionId,
          params.deviceId,
          params.ecosystem,
          params.displayName,
          params.devicePubkeyX25519,
          enrollmentMode,
          params.nowIso,
        ),
      ...(params.sessionId
        ? [
            this.db
              .prepare(
                "UPDATE sessions SET device_id = COALESCE(device_id, ?), device_name = COALESCE(device_name, ?) WHERE id = ?",
              )
              .bind(params.deviceId, params.displayName, params.sessionId),
          ]
        : []),
    ]);

    const created = await this.db
      .prepare("SELECT * FROM account_devices WHERE id = ?")
      .bind(id)
      .first<Record<string, unknown>>();
    return mapDevice(created!);
  }

  async listDevicesForUser(userId: string): Promise<AccountDeviceRecord[]> {
    const res = await this.db
      .prepare("SELECT * FROM account_devices WHERE user_id = ? ORDER BY created_at DESC")
      .bind(userId)
      .all<Record<string, unknown>>();
    return (res.results ?? []).map(mapDevice);
  }

  async revokeDeviceFromAccount(params: {
    userId: string;
    deviceId: string;
    source: "account_session" | "phone_sign_out";
    nowIso: string;
  }): Promise<{ found: boolean; revokedSessions: number }> {
    const active = await this.db
      .prepare(
        `SELECT id, session_id FROM account_devices
         WHERE user_id = ? AND device_id = ? AND revoked_at IS NULL`,
      )
      .bind(params.userId, params.deviceId)
      .all<Record<string, unknown>>();

    const rows = active.results ?? [];
    const sessionIds = rows
      .map((r) => (r.session_id == null ? null : String(r.session_id)))
      .filter((id): id is string => Boolean(id));

    const statements: D1PreparedStatement[] = [
      this.db
        .prepare(
          `UPDATE phone_approval_requests
           SET status = 'expired', sealed_enrollment_json = NULL
           WHERE user_id = ? AND device_id = ? AND status IN ('pending', 'approved')`,
        )
        .bind(params.userId, params.deviceId),
      this.db
        .prepare(
          `UPDATE account_devices
           SET revoked_at = ?, revocation_source = ?, vault_revocation_acked_at = NULL
           WHERE user_id = ? AND device_id = ? AND revoked_at IS NULL
           RETURNING id`,
        )
        .bind(params.nowIso, params.source, params.userId, params.deviceId),
      this.db
        .prepare("DELETE FROM sessions WHERE user_id = ? AND device_id = ? RETURNING id")
        .bind(params.userId, params.deviceId),
    ];

    for (const sid of sessionIds) {
      statements.push(
        this.db
          .prepare("DELETE FROM sessions WHERE id = ? AND user_id = ? RETURNING id")
          .bind(sid, params.userId),
      );
    }

    const results = await this.db.batch(statements);
    const updatedDevices = results[1]?.results?.length ?? 0;
    let deletedSessions = results[2]?.results?.length ?? 0;
    for (let i = 3; i < results.length; i++) {
      deletedSessions += results[i]?.results?.length ?? 0;
    }

    return {
      found: updatedDevices > 0 || deletedSessions > 0,
      revokedSessions: deletedSessions,
    };
  }

  async reportDeviceRevokedByVault(params: {
    userId: string;
    vaultId: string;
    deviceId: string;
    nowIso: string;
  }): Promise<{ revokedSessions: number }> {
    const matching = await this.db
      .prepare(
        `SELECT id, session_id FROM account_devices
         WHERE user_id = ? AND vault_id = ? AND device_id = ?`,
      )
      .bind(params.userId, params.vaultId, params.deviceId)
      .all<Record<string, unknown>>();

    const sessionIds = (matching.results ?? [])
      .map((r) => (r.session_id == null ? null : String(r.session_id)))
      .filter((id): id is string => Boolean(id));

    const statements: D1PreparedStatement[] = [
      this.db
        .prepare(
          `UPDATE phone_approval_requests
           SET status = 'expired', sealed_enrollment_json = NULL
           WHERE vault_id = ? AND device_id = ? AND status IN ('pending', 'approved')`,
        )
        .bind(params.vaultId, params.deviceId),
      this.db
        .prepare(
          `UPDATE account_devices
           SET revoked_at = COALESCE(revoked_at, ?),
               revocation_source = COALESCE(revocation_source, 'vault'),
               vault_revocation_acked_at = COALESCE(vault_revocation_acked_at, ?)
           WHERE user_id = ? AND vault_id = ? AND device_id = ?`,
        )
        .bind(params.nowIso, params.nowIso, params.userId, params.vaultId, params.deviceId),
      this.db
        .prepare("DELETE FROM sessions WHERE user_id = ? AND device_id = ? RETURNING id")
        .bind(params.userId, params.deviceId),
    ];

    for (const sid of sessionIds) {
      statements.push(
        this.db
          .prepare("DELETE FROM sessions WHERE id = ? AND user_id = ? RETURNING id")
          .bind(sid, params.userId),
      );
    }

    const results = await this.db.batch(statements);
    let deletedSessions = results[2]?.results?.length ?? 0;
    for (let i = 3; i < results.length; i++) {
      deletedSessions += results[i]?.results?.length ?? 0;
    }

    return { revokedSessions: deletedSessions };
  }

  async listPendingRevocationsForVault(vaultId: string): Promise<VaultPendingRevocation[]> {
    const res = await this.db
      .prepare(
        `SELECT device_id, revoked_at, revocation_source
         FROM account_devices
         WHERE vault_id = ? AND revoked_at IS NOT NULL AND vault_revocation_acked_at IS NULL
         ORDER BY revoked_at ASC`,
      )
      .bind(vaultId)
      .all<Record<string, unknown>>();

    return (res.results ?? []).map((r) => ({
      device_id: String(r.device_id),
      revoked_at: String(r.revoked_at),
      revocation_source: (r.revocation_source
        ? String(r.revocation_source)
        : "account_session") as RevocationSource,
    }));
  }

  async ackRevocationForVault(
    vaultId: string,
    deviceId: string,
    nowIso: string,
  ): Promise<boolean> {
    const res = await this.db
      .prepare(
        `UPDATE account_devices
         SET vault_revocation_acked_at = ?
         WHERE vault_id = ? AND device_id = ? AND revoked_at IS NOT NULL AND vault_revocation_acked_at IS NULL`,
      )
      .bind(nowIso, vaultId, deviceId)
      .run();
    return (res.meta?.changes ?? 0) > 0;
  }
}
