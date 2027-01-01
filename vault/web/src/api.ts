import type {
  AccountStatusResponse,
  AiKeyMetadata,
  AiKeysResponse,
  AuditResponse,
  ComparisonDetail,
  ComparisonSummary,
  DevicesResponse,
  DiagnosticsResponse,
  OverviewResponse,
  PolicyResponse,
  PollLinkOutcome,
  RevokeDeviceOutcome,
  StartLinkResult,
  TriageResponse,
  VaultHealth,
} from "./types";

const OWNER_TOKEN_KEY = "pulsebridge_owner_token";

export function bootstrapOwnerTokenFromHash(): string | null {
  if (typeof window === "undefined") return null;
  const hash = window.location.hash;
  if (hash && hash.includes("token=")) {
    const params = new URLSearchParams(hash.replace(/^#/, ""));
    const tok = params.get("token");
    if (tok && tok.trim().length > 0) {
      try {
        sessionStorage.setItem(OWNER_TOKEN_KEY, tok.trim());
      } catch {
        // ignore storage restrictions
      }
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
      return tok.trim();
    }
  }
  return getOwnerToken();
}

export function getOwnerToken(): string | null {
  if (typeof window === "undefined") return null;
  try {
    return sessionStorage.getItem(OWNER_TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setOwnerToken(token: string): void {
  if (typeof window === "undefined") return;
  try {
    sessionStorage.setItem(OWNER_TOKEN_KEY, token.trim());
  } catch {
    // ignore
  }
}

export function clearOwnerToken(): void {
  if (typeof window === "undefined") return;
  try {
    sessionStorage.removeItem(OWNER_TOKEN_KEY);
  } catch {
    // ignore
  }
}

export class UnauthorizedError extends Error {
  constructor() {
    super("Owner authentication required");
    this.name = "UnauthorizedError";
  }
}

async function req<T>(path: string, init?: RequestInit): Promise<T> {
  const token = getOwnerToken();
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    ...(token ? { "X-PulseBridge-Owner-Token": token, Authorization: `Bearer ${token}` } : {}),
  };
  if (init?.headers) {
    Object.assign(headers, init.headers);
  }

  const res = await fetch(path, {
    ...init,
    headers,
  });
  if (res.status === 401) {
    throw new UnauthorizedError();
  }
  if (!res.ok) {
    const text = await res.text().catch(() => res.statusText);
    throw new Error(`HTTP ${res.status}: ${text}`);
  }
  return res.json() as Promise<T>;
}

export const api = {
  getHealth: () => req<VaultHealth>("/api/v1/healthz"),
  getOverview: (date = "2026-12-30") =>
    req<OverviewResponse>(`/api/v1/overview?date=${encodeURIComponent(date)}`),
  getTriage: () => req<TriageResponse>("/api/v1/triage"),
  postTriageDecision: (ios_workout_id: string, android_workout_id: string, decision: string) =>
    req<{ ok: boolean; decision: string }>("/api/v1/triage/decision", {
      method: "POST",
      body: JSON.stringify({ ios_workout_id, android_workout_id, decision }),
    }),
  getComparisons: () => req<{ comparisons: ComparisonSummary[] }>("/api/v1/comparisons"),
  getComparisonDetail: (pairId: string) =>
    req<ComparisonDetail>(`/api/v1/comparisons/${encodeURIComponent(pairId)}`),
  unpairComparison: (pairId: string) =>
    req<{ ok: boolean; unpaired: boolean }>(
      `/api/v1/comparisons/${encodeURIComponent(pairId)}/unpair`,
      { method: "POST", body: "{}" },
    ),
  restoreComparisonPair: (ios_workout_id: string, android_workout_id: string) =>
    req<{ ok: boolean; pair_id: string }>("/api/v1/comparisons/restore", {
      method: "POST",
      body: JSON.stringify({ ios_workout_id, android_workout_id }),
    }),
  getAudit: () => req<AuditResponse>("/api/v1/audit"),
  getPolicy: () => req<PolicyResponse>("/api/v1/policy"),
  appendPolicy: (primary_watch_id: string, note: string) =>
    req<{ version: number; primary_watch_id: string; effective_from: string }>("/api/v1/policy", {
      method: "POST",
      body: JSON.stringify({ primary_watch_id, note }),
    }),
  getDevices: () => req<DevicesResponse>("/api/v1/devices"),
  initPairing: () =>
    req<{
      code: string;
      expires_at: string;
      expires_in_sec: number;
      vault_pubkey_x25519: string;
    }>("/api/v1/devices/pair/init", { method: "POST", body: "{}" }),
  revokeDevice: (deviceId: string) =>
    req<RevokeDeviceOutcome>(
      `/api/v1/devices/${encodeURIComponent(deviceId)}/revoke`,
      { method: "POST", body: "{}" },
    ),
  getAccountStatus: () => req<AccountStatusResponse>("/api/v1/account/status"),
  startAccountLink: () =>
    req<StartLinkResult>("/api/v1/account/link/init", { method: "POST", body: "{}" }),
  pollAccountLink: () =>
    req<PollLinkOutcome>("/api/v1/account/link/poll", { method: "POST", body: "{}" }),
  cancelAccountLink: () =>
    req<{ ok: boolean }>("/api/v1/account/link/cancel", { method: "POST", body: "{}" }),
  confirmAccountLink: (expected_google_sub?: string, expected_email?: string) =>
    req<{ ok: boolean }>("/api/v1/account/confirm", {
      method: "POST",
      body: JSON.stringify({ expected_google_sub, expected_email }),
    }),
  approveEnrollment: (requestId: string, matching_code?: string) =>
    req<{ request_id: string; device_id: string; matching_code: string; control_plane_notified: boolean }>(
      `/api/v1/account/enrollments/${encodeURIComponent(requestId)}/approve`,
      { method: "POST", body: JSON.stringify({ matching_code }) },
    ),
  denyEnrollment: (requestId: string, reason?: string) =>
    req<{ request_id: string; device_id: string; control_plane_notified: boolean }>(
      `/api/v1/account/enrollments/${encodeURIComponent(requestId)}/deny`,
      { method: "POST", body: JSON.stringify({ reason }) },
    ),
  unlinkAccount: () =>
    req<{ ok: boolean; revoked_account_devices: string[] }>("/api/v1/account/unlink", {
      method: "POST",
      body: JSON.stringify({ confirm: true }),
    }),
  signOutEverywhere: () =>
    req<{ ok: boolean; revoked_account_devices: string[] }>(
      "/api/v1/account/sign-out-everywhere",
      { method: "POST", body: JSON.stringify({ confirm: true }) },
    ),
  drainPendingRevocations: () =>
    req<{ ok: boolean; delivered: number }>("/api/v1/account/revocations/drain", {
      method: "POST",
      body: "{}",
    }),
  setVaultPaused: (paused: boolean) =>
    req<{ paused: boolean }>("/api/v1/vault/pause", {
      method: "POST",
      body: JSON.stringify({ paused }),
    }),
  getAiKeys: () => req<AiKeysResponse>("/api/v1/ai-keys"),
  saveAiKey: (provider: string, api_key: string) =>
    req<{ ok: boolean; provider: AiKeyMetadata }>(
      `/api/v1/ai-keys/${encodeURIComponent(provider)}`,
      {
        method: "POST",
        body: JSON.stringify({ api_key }),
      },
    ),
  deleteAiKey: (provider: string) =>
    req<{ ok: boolean; provider: AiKeyMetadata }>(
      `/api/v1/ai-keys/${encodeURIComponent(provider)}/delete`,
      {
        method: "POST",
        body: "{}",
      },
    ),
  getDiagnostics: () => req<DiagnosticsResponse>("/api/v1/diagnostics"),
};
