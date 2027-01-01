import type {
  AccountDeviceView,
  AccountUserView,
  ApprovalActor,
  ApprovalRequestStatus,
  DeviceEnrollmentMode,
  PhoneEcosystem,
  RevocationSource,
  SealedEnrollmentEnvelope,
  SessionKind,
  VaultOs,
  VaultPendingApprovalRequest,
  VaultPendingRevocation,
  VaultSummary,
} from "./contract";

export * from "./contract";

export interface VerifiedGoogleIdentity {
  sub: string;
  email: string;
  email_verified: boolean;
  name: string;
  picture: string | null;
}

export interface GoogleOAuthClient {
  exchangeAndVerify(params: {
    code: string;
    codeVerifier: string;
    redirectUri: string;
    expectedNonce: string;
    clientId: string;
    clientSecret: string;
  }): Promise<VerifiedGoogleIdentity>;
}

export interface SessionRecord {
  id: string;
  user_id: string;
  kind: SessionKind;
  platform: string | null;
  device_id: string | null;
  device_name: string | null;
  expires_at: string;
  created_at: string;
}

export interface SessionContext {
  session: SessionRecord;
  user: AccountUserView;
}

export interface VaultRecord {
  id: string;
  user_id: string;
  device_name: string;
  os: VaultOs;
  app_version: string;
  vault_pubkey_x25519: string;
  relay_url: string | null;
  is_primary: boolean;
  last_seen_at: string | null;
  revoked_at: string | null;
  created_at: string;
}

export interface VaultAuthContext {
  vault: VaultRecord;
  user: AccountUserView;
}

export interface VaultPairingCodePreview {
  id: string;
  device_name: string;
  os: VaultOs;
  app_version: string;
  vault_pubkey_x25519: string;
  relay_url: string | null;
  expires_at: string;
}

export interface MobileAuthCodeRecord {
  id: string;
  user_id: string;
  code_challenge: string;
  redirect_uri: string;
  platform: PhoneEcosystem | null;
  device_name: string | null;
  expires_at: string;
  consumed_at: string | null;
  created_at: string;
}

export interface PhoneApprovalRequestRecord {
  id: string;
  user_id: string;
  vault_id: string;
  session_id: string | null;
  device_id: string;
  ecosystem: PhoneEcosystem;
  display_name: string;
  device_pubkey_x25519: string;
  vault_pubkey_x25519: string;
  status: ApprovalRequestStatus;
  approved_by: ApprovalActor | null;
  approving_device_id: string | null;
  sealed_enrollment: SealedEnrollmentEnvelope | null;
  approved_at: string | null;
  claim_expires_at: string | null;
  expires_at: string;
  created_at: string;
}

export interface AccountDeviceRecord {
  id: string;
  user_id: string;
  vault_id: string;
  session_id: string | null;
  device_id: string;
  ecosystem: PhoneEcosystem;
  display_name: string;
  device_pubkey_x25519: string;
  enrollment_mode: DeviceEnrollmentMode;
  created_at: string;
  revoked_at: string | null;
  revocation_source: RevocationSource | null;
  vault_revocation_acked_at: string | null;
}

export interface Env {
  WEB_RELAY?: DurableObjectNamespace;
  DB?: D1Database;
  ASSETS?: Fetcher;
  PUBLIC_URL?: string;
  RELAY_PUBLIC_URL?: string;
  SESSION_TTL_DAYS?: string;
  /** Deploy-time secrets set via `wrangler secret put`. */
  GOOGLE_OAUTH_CLIENT_ID?: string;
  GOOGLE_OAUTH_CLIENT_SECRET?: string;
  ALLOWED_ACCOUNT_EMAIL?: string;
}

export type ClockFn = () => number;

export type {
  AccountDeviceView,
  AccountUserView,
  ApprovalActor,
  ApprovalRequestStatus,
  DeviceEnrollmentMode,
  PhoneEcosystem,
  RevocationSource,
  SealedEnrollmentEnvelope,
  SessionKind,
  VaultOs,
  VaultPendingApprovalRequest,
  VaultPendingRevocation,
  VaultSummary,
};
