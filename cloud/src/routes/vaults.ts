import { Hono } from "hono";
import {
  base64Decode,
  computePublicKeyFingerprint,
  generatePairingCode,
  normalizePairingCode,
  parseX25519PublicKey,
  randomHex,
  sha256Hex,
} from "../crypto";
import {
  DevicePubkeyConflictError,
  ExistingPrimaryVaultError,
  toAccountDeviceView,
  toVaultSummary,
} from "../store";
import type { ApprovalActor, SealedEnrollmentEnvelope, VaultOs } from "../types";
import type { AppEnv } from "./auth";
import { publicBaseUrl, resolveSessionFromRequest, requireSession, requireVaultBearer, VAULT_TOKEN_PREFIX } from "./auth";

export const VAULT_PAIR_TTL_SECONDS = 10 * 60; // 10 minutes
export const APPROVAL_CLAIM_WINDOW_SECONDS = 5 * 60; // 5 minutes retry window

function parseVaultOs(raw: unknown): VaultOs {
  if (raw === "linux") return "linux";
  if (raw === "windows") return "windows";
  return "macos";
}

function parseOptionalHttpsUrl(raw: unknown): { ok: true; value: string | null } | { ok: false } {
  if (raw === undefined || raw === null || raw === "") {
    return { ok: true, value: null };
  }
  if (typeof raw !== "string") return { ok: false };
  const trimmed = raw.trim();
  if (!trimmed) return { ok: true, value: null };
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:") return { ok: false };
    if (parsed.username || parsed.password) return { ok: false };
    return { ok: true, value: trimmed.replace(/\/+$/, "") };
  } catch {
    return { ok: false };
  }
}

function validateSealedEnrollment(
  raw: unknown,
  expectedVaultPubkey: string,
): { ok: true; envelope: SealedEnrollmentEnvelope } | { ok: false; code: string; error: string } {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return { ok: false, code: "invalid_sealed_enrollment", error: "sealed_enrollment object is required" };
  }
  const obj = raw as Record<string, unknown>;
  if ("device_token" in obj) {
    return {
      ok: false,
      code: "raw_token_forbidden",
      error: "raw device_token must never be sent to the control plane; seal it inside ciphertext_b64",
    };
  }
  if (obj.version !== 2) {
    return {
      ok: false,
      code: "invalid_sealed_enrollment",
      error: "sealed_enrollment.version must be 2",
    };
  }
  const parsedPubkey = parseX25519PublicKey(obj.vault_pubkey_x25519);
  if (!parsedPubkey || parsedPubkey.canonicalBase64 !== expectedVaultPubkey) {
    return {
      ok: false,
      code: "vault_pubkey_mismatch",
      error: "sealed_enrollment.vault_pubkey_x25519 must match the authenticated vault's public key",
    };
  }
  const eph = parseX25519PublicKey(obj.ephemeral_pubkey_b64);
  if (!eph) {
    return {
      ok: false,
      code: "invalid_sealed_enrollment",
      error: "sealed_enrollment.ephemeral_pubkey_b64 must be a valid base64 32-byte X25519 key",
    };
  }
  const nonceBytes = typeof obj.nonce_b64 === "string" ? base64Decode(obj.nonce_b64) : null;
  if (!nonceBytes || nonceBytes.byteLength !== 24) {
    return {
      ok: false,
      code: "invalid_sealed_enrollment",
      error: "sealed_enrollment.nonce_b64 must be a valid base64 24-byte XChaCha20-Poly1305 nonce",
    };
  }
  const cipherBytes =
    typeof obj.ciphertext_b64 === "string" ? base64Decode(obj.ciphertext_b64) : null;
  if (!cipherBytes || cipherBytes.byteLength < 16) {
    return {
      ok: false,
      code: "invalid_sealed_enrollment",
      error: "sealed_enrollment.ciphertext_b64 must be non-empty base64 ciphertext",
    };
  }

  return {
    ok: true,
    envelope: {
      version: 2,
      vault_pubkey_x25519: parsedPubkey.canonicalBase64,
      ephemeral_pubkey_b64: eph.canonicalBase64,
      nonce_b64: (obj.nonce_b64 as string).trim(),
      ciphertext_b64: (obj.ciphertext_b64 as string).trim(),
    },
  };
}

export function createVaultsRouter() {
  const router = new Hono<AppEnv>();

  // --------------------------------------------------------------------------
  // Mac Vault Linking: /pair/init, /pair/preview, /pair/confirm, /pair/poll
  // --------------------------------------------------------------------------

  router.post("/pair/init", async (c) => {
    let body: {
      device_name?: unknown;
      vault_pubkey_x25519?: unknown;
      relay_url?: unknown;
      os?: unknown;
      app_version?: unknown;
    };
    try {
      body = (await c.req.json()) as typeof body;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const parsedPubkey = parseX25519PublicKey(body.vault_pubkey_x25519);
    if (!parsedPubkey) {
      return c.json(
        {
          error: "vault_pubkey_x25519 must be a valid base64-encoded 32-byte X25519 public key",
          code: "invalid_vault_pubkey",
        },
        400,
      );
    }

    const relayResult = parseOptionalHttpsUrl(body.relay_url);
    if (!relayResult.ok) {
      return c.json(
        { error: "relay_url must be a valid https:// URL when provided", code: "invalid_relay_url" },
        400,
      );
    }

    const deviceName =
      typeof body.device_name === "string" && body.device_name.trim()
        ? body.device_name.trim().slice(0, 80)
        : "Hearth Fit Mac Vault";
    const os = parseVaultOs(body.os);
    const appVersion =
      typeof body.app_version === "string" ? body.app_version.trim().slice(0, 32) : "";

    const code = generatePairingCode();
    const pollToken = randomHex(32);
    const [codeHash, tempSecretHash, fingerprint] = await Promise.all([
      sha256Hex(code),
      sha256Hex(pollToken),
      computePublicKeyFingerprint(parsedPubkey.canonicalBase64),
    ]);

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    const expiresAt = new Date(nowMs + VAULT_PAIR_TTL_SECONDS * 1000).toISOString();

    await c.get("store").createVaultPairingCode({
      codeHash,
      tempSecretHash,
      deviceName,
      os,
      appVersion,
      vaultPubkeyX25519: parsedPubkey.canonicalBase64,
      relayUrl: relayResult.value,
      expiresAt,
      nowIso,
    });

    const base = publicBaseUrl(c.env);
    return c.json(
      {
        code,
        poll_token: pollToken,
        verification_url: `${base}/vault/pair?code=${encodeURIComponent(code)}`,
        vault_pubkey_fingerprint: fingerprint,
        expires_at: expiresAt,
        poll_interval_seconds: 2,
      },
      201,
    );
  });

  router.get("/pair/preview", requireSession, async (c) => {
    const session = c.get("session")!;
    const rawCode = c.req.query("code") ?? "";
    const normalized = normalizePairingCode(rawCode);
    if (!normalized) {
      return c.json(
        { error: "valid pairing code (XXXX-XXXX) is required", code: "invalid_pairing_code" },
        400,
      );
    }

    const nowIso = new Date(c.get("now")()).toISOString();
    const codeHash = await sha256Hex(normalized);
    const [preview, existingPrimary] = await Promise.all([
      c.get("store").previewVaultPairingCode(codeHash, nowIso),
      c.get("store").findPrimaryVaultForUser(session.user.id),
    ]);

    if (!preview) {
      return c.json(
        { error: "pairing code is invalid, expired, or already claimed", code: "pairing_code_not_found" },
        404,
      );
    }

    const [fingerprint, existingFp] = await Promise.all([
      computePublicKeyFingerprint(preview.vault_pubkey_x25519),
      existingPrimary
        ? computePublicKeyFingerprint(existingPrimary.vault_pubkey_x25519)
        : Promise.resolve(null),
    ]);

    return c.json({
      code_normalized: normalized,
      device_name: preview.device_name,
      os: preview.os,
      app_version: preview.app_version,
      vault_pubkey_x25519: preview.vault_pubkey_x25519,
      vault_pubkey_fingerprint: fingerprint,
      relay_url: preview.relay_url,
      expires_at: preview.expires_at,
      existing_primary_vault: existingPrimary
        ? {
            id: existingPrimary.id,
            device_name: existingPrimary.device_name,
            vault_pubkey_fingerprint: existingFp!,
            created_at: existingPrimary.created_at,
          }
        : null,
    });
  });

  router.post("/pair/confirm", requireSession, async (c) => {
    const session = c.get("session")!;
    let body: {
      code?: unknown;
      device_name?: unknown;
      replace_primary?: unknown;
      expected_primary_vault_id?: unknown;
    };
    try {
      body = (await c.req.json()) as typeof body;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const normalized = typeof body.code === "string" ? normalizePairingCode(body.code) : "";
    if (!normalized) {
      return c.json(
        { error: "valid pairing code (XXXX-XXXX) is required", code: "invalid_pairing_code" },
        400,
      );
    }
    const deviceNameOverride =
      typeof body.device_name === "string" && body.device_name.trim()
        ? body.device_name.trim().slice(0, 80)
        : undefined;
    const replacePrimary = body.replace_primary === true;
    const expectedPrimaryVaultId =
      typeof body.expected_primary_vault_id === "string" && body.expected_primary_vault_id.trim()
        ? body.expected_primary_vault_id.trim()
        : undefined;

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    const codeHash = await sha256Hex(normalized);

    let confirmed;
    try {
      confirmed = await c.get("store").confirmVaultPairingCode({
        codeHash,
        userId: session.user.id,
        deviceNameOverride,
        replacePrimary,
        expectedPrimaryVaultId,
        nowIso,
      });
    } catch (err) {
      if (err instanceof ExistingPrimaryVaultError) {
        const existingFp = err.existingVault
          ? await computePublicKeyFingerprint(err.existingVault.vault_pubkey_x25519)
          : null;
        return c.json(
          {
            error: err.message,
            code: err.code,
            ...(err.existingVault
              ? {
                  existing_vault: {
                    id: err.existingVault.id,
                    device_name: err.existingVault.device_name,
                    vault_pubkey_fingerprint: existingFp!,
                  },
                }
              : {}),
          },
          409,
        );
      }
      throw err;
    }

    if (!confirmed) {
      return c.json(
        { error: "pairing code is invalid, expired, or already claimed", code: "pairing_code_not_found" },
        404,
      );
    }

    const summary = await toVaultSummary(confirmed.vault, nowMs, c.env?.RELAY_PUBLIC_URL);
    return c.json({
      ok: true,
      vault: summary,
      replaced_vault_id: confirmed.replacedVaultId,
    });
  });

  router.post("/pair/poll", async (c) => {
    let body: { poll_token?: unknown };
    try {
      body = (await c.req.json()) as typeof body;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const pollToken = typeof body.poll_token === "string" ? body.poll_token.trim() : "";
    if (!pollToken) {
      return c.json({ error: "poll_token is required", code: "invalid_request" }, 400);
    }

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    const tempSecretHash = await sha256Hex(pollToken);
    const rawVaultToken = `${VAULT_TOKEN_PREFIX}${randomHex(32)}`;
    const newTokenHash = await sha256Hex(rawVaultToken);

    const result = await c.get("store").pollAndConsumeVaultPairingCode({
      tempSecretHash,
      newTokenHash,
      nowIso,
    });

    if (result.status === "not_found") {
      return c.json({ error: "pairing code expired or not found", code: "not_found" }, 404);
    }
    if (result.status === "pending") {
      return c.json({ status: "pending" }, 200);
    }

    const summary = await toVaultSummary(result.vault, nowMs, c.env?.RELAY_PUBLIC_URL);
    return c.json({
      status: "linked",
      vault_token: rawVaultToken,
      vault: summary,
      account: {
        user_id: result.user.id,
        google_sub: result.user.google_sub,
        email: result.user.email,
        display_name: result.user.display_name,
      },
    });
  });

  // --------------------------------------------------------------------------
  // Account-authenticated Vault Discovery & Unlink
  // --------------------------------------------------------------------------

  // Authenticated read-only entry. Resolve the primary server-side, never from
  // a browser-supplied ID. No owner credentials, keys or relay URLs go to the UI.
  router.get("/dashboard", requireSession, async (c) => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web") return c.json({ code: "web_session_required" }, 403);
    const store = c.get("store");
    const vault = await store.findPrimaryVaultForUser(user.id);
    if (!vault) return c.json({ state: "unlinked" });
    const { online } = await toVaultSummary(vault, c.get("now")());
    if (!online) return c.json({ state: "offline", name: vault.device_name });

    const offset = c.req.header("X-Dashboard-Offset");
    if (offset !== undefined) {
      if (!c.req.url.startsWith("https://")) return c.json({ code: "https_required" }, 403);
      if (!/^-?\d{1,3}$/.test(offset) || +offset < -720 || +offset > 840) {
        return c.json({ code: "invalid_offset" }, 400);
      }
      const offline = () => c.json({ state: "offline", name: vault.device_name });
      const ns = c.env.WEB_RELAY;
      if (!ns) return offline();
      try {
        const response = await ns.get(ns.idFromName(vault.id)).fetch("https://internal/read", {
          headers: { "X-Dashboard-Offset": offset },
        });
        const data = await response.json<{ state: string; report?: unknown }>();
        // A sign-out, unlink or replacement can race a slow Mac.
        const current = await resolveSessionFromRequest(c);
        if (current?.session.id !== session.id) return c.json({ code: "session_ended" }, 401);
        if ((await store.findPrimaryVaultForUser(user.id))?.id !== vault.id) {
          return c.json({ state: "unlinked" });
        }
        if (data.state === "paused") return c.json({ state: "paused" });
        if (data.state !== "online" || !data.report) return offline();
        return c.json({ state: "online", name: vault.device_name, report: data.report });
      } catch {
        return offline();
      }
    }

    const devices = await store.listDevicesForUser(user.id);
    return c.json({
      state: "online",
      name: vault.device_name,
      lastSeen: vault.last_seen_at,
      phones: devices
        .filter((d) => d.vault_id === vault.id && !d.revoked_at)
        .map((d) => ({ name: d.display_name, platform: d.ecosystem })),
    });
  });

  router.get("/primary", requireSession, async (c) => {
    const session = c.get("session")!;
    const nowMs = c.get("now")();
    const primary = await c.get("store").findPrimaryVaultForUser(session.user.id);
    if (!primary) {
      return c.json({ vault: null, reason: "no_vault_linked" as const });
    }
    const summary = await toVaultSummary(primary, nowMs, c.env?.RELAY_PUBLIC_URL);
    return c.json({ vault: summary });
  });

  router.get("/", requireSession, async (c) => {
    const session = c.get("session")!;
    const nowMs = c.get("now")();
    const vaults = await c.get("store").listVaultsForUser(session.user.id);
    const summaries = await Promise.all(
      vaults.map((v) => toVaultSummary(v, nowMs, c.env?.RELAY_PUBLIC_URL)),
    );
    return c.json({ vaults: summaries });
  });

  router.delete("/:id", requireSession, async (c) => {
    const session = c.get("session")!;
    const vaultId = c.req.param("id");
    const nowIso = new Date(c.get("now")()).toISOString();
    const { unlinked, revokedDevices } = await c
      .get("store")
      .unlinkVault(session.user.id, vaultId, nowIso);
    if (!unlinked) {
      return c.json({ error: "active vault not found", code: "vault_not_found" }, 404);
    }
    return c.json({
      ok: true,
      unlinked_vault_id: vaultId,
      revoked_devices: revokedDevices,
    });
  });

  // --------------------------------------------------------------------------
  // Vault-authenticated Self Routes (Bearer hfv_... ONLY)
  // --------------------------------------------------------------------------

  router.get("/self/web", requireVaultBearer, async (c) => {
    if (!c.req.url.startsWith("https://") || c.req.header("Origin") !== undefined ||
        c.req.header("Upgrade")?.toLowerCase() !== "websocket") {
      return c.json({ code: "vault_socket_required" }, 403);
    }
    const ns = c.env.WEB_RELAY;
    if (!ns) return c.json({ code: "relay_unavailable" }, 503);
    const id = ns.idFromName(c.get("vaultAuth")!.vault.id);
    return ns.get(id).fetch("https://internal/connect", { headers: { Upgrade: "websocket" } });
  });

  router.post("/self/heartbeat", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    let body: { device_name?: unknown; app_version?: unknown; relay_url?: unknown } = {};
    const contentLength = c.req.header("content-length");
    if (contentLength !== "0") {
      try {
        const text = await c.req.text();
        if (text.trim()) {
          body = JSON.parse(text) as typeof body;
        }
      } catch {
        return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
      }
    }

    let relayUrl: string | null | undefined;
    if ("relay_url" in body) {
      const parsed = parseOptionalHttpsUrl(body.relay_url);
      if (!parsed.ok) {
        return c.json(
          { error: "relay_url must be a valid https:// URL when provided", code: "invalid_relay_url" },
          400,
        );
      }
      relayUrl = parsed.value;
    }

    const deviceName =
      typeof body.device_name === "string" && body.device_name.trim()
        ? body.device_name.trim().slice(0, 80)
        : undefined;
    const appVersion =
      typeof body.app_version === "string" ? body.app_version.trim().slice(0, 32) : undefined;

    const nowIso = new Date(c.get("now")()).toISOString();
    const counts = await c.get("store").heartbeatVault({
      vaultId: auth.vault.id,
      nowIso,
      deviceName,
      appVersion,
      relayUrl,
    });

    return c.json({
      ok: true,
      vault_id: auth.vault.id,
      account: {
        user_id: auth.user.id,
        google_sub: auth.user.google_sub,
        email: auth.user.email,
      },
      pending_approval_count: counts.pendingApprovalCount,
      pending_revocation_count: counts.pendingRevocationCount,
    });
  });

  router.post("/self/unlink", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const nowIso = new Date(c.get("now")()).toISOString();
    const { revokedDevices } = await c
      .get("store")
      .unlinkVault(auth.user.id, auth.vault.id, nowIso);
    return c.json({
      ok: true,
      unlinked_vault_id: auth.vault.id,
      revoked_devices: revokedDevices,
    });
  });

  router.get("/self/approval-requests", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const nowIso = new Date(c.get("now")()).toISOString();
    const requests = await c
      .get("store")
      .listPendingApprovalRequestsForVault(auth.vault.id, auth.vault.vault_pubkey_x25519, nowIso);
    return c.json({ requests });
  });

  router.post("/self/approval-requests/:requestId/approve", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const requestId = c.req.param("requestId");

    let body: Record<string, unknown>;
    try {
      body = (await c.req.json()) as Record<string, unknown>;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    if ("device_token" in body) {
      return c.json(
        {
          error: "raw device_token must never be sent to the control plane; seal it inside sealed_enrollment",
          code: "raw_token_forbidden",
        },
        400,
      );
    }

    const approvedBy: ApprovalActor | null =
      body.approved_by === "vault" || body.approved_by === "paired_device"
        ? body.approved_by
        : null;
    if (!approvedBy) {
      return c.json(
        { error: "approved_by must be 'vault' or 'paired_device'", code: "invalid_request" },
        400,
      );
    }

    const approvingDeviceId =
      typeof body.approving_device_id === "string" && body.approving_device_id.trim()
        ? body.approving_device_id.trim().slice(0, 128)
        : null;
    if (approvedBy === "paired_device" && !approvingDeviceId) {
      return c.json(
        {
          error: "approving_device_id is required when approved_by is 'paired_device'",
          code: "invalid_request",
        },
        400,
      );
    }

    const sealed = validateSealedEnrollment(body.sealed_enrollment, auth.vault.vault_pubkey_x25519);
    if (!sealed.ok) {
      return c.json({ error: sealed.error, code: sealed.code }, 400);
    }

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    const claimExpiresAt = new Date(nowMs + APPROVAL_CLAIM_WINDOW_SECONDS * 1000).toISOString();

    let result;
    try {
      result = await c.get("store").approvePhoneApprovalRequest({
        vaultId: auth.vault.id,
        userId: auth.user.id,
        requestId,
        approvedBy,
        approvingDeviceId,
        sealedEnrollment: sealed.envelope,
        claimExpiresAt,
        nowIso,
      });
    } catch (err) {
      if (err instanceof DevicePubkeyConflictError) {
        return c.json({ error: err.message, code: "device_already_active" }, 409);
      }
      throw err;
    }

    if (!result) {
      return c.json(
        { error: "pending approval request not found or expired", code: "approval_request_not_found" },
        404,
      );
    }

    const deviceView = await toAccountDeviceView(result.device);
    return c.json({
      ok: true,
      request_id: requestId,
      status: "approved" as const,
      device: deviceView,
    });
  });

  router.post("/self/approval-requests/:requestId/deny", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const requestId = c.req.param("requestId");
    const nowIso = new Date(c.get("now")()).toISOString();
    const denied = await c.get("store").denyPhoneApprovalRequest(auth.vault.id, requestId, nowIso);
    if (!denied) {
      return c.json(
        { error: "pending approval request not found or expired", code: "approval_request_not_found" },
        404,
      );
    }
    return c.json({
      ok: true,
      request_id: requestId,
      status: "denied" as const,
    });
  });

  router.post("/self/devices/:deviceId/revoked", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const deviceId = c.req.param("deviceId").trim();
    if (!deviceId) {
      return c.json({ error: "deviceId is required", code: "invalid_request" }, 400);
    }
    const nowIso = new Date(c.get("now")()).toISOString();
    const { revokedSessions } = await c.get("store").reportDeviceRevokedByVault({
      userId: auth.user.id,
      vaultId: auth.vault.id,
      deviceId,
      nowIso,
    });
    return c.json({
      ok: true,
      device_id: deviceId,
      revoked_sessions: revokedSessions,
    });
  });

  router.get("/self/revocations", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const revocations = await c.get("store").listPendingRevocationsForVault(auth.vault.id);
    return c.json({ revocations });
  });

  router.post("/self/revocations/:deviceId/ack", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    const deviceId = c.req.param("deviceId").trim();
    const nowIso = new Date(c.get("now")()).toISOString();
    const acked = await c.get("store").ackRevocationForVault(auth.vault.id, deviceId, nowIso);
    if (!acked) {
      return c.json(
        { error: "pending revocation not found for device", code: "revocation_not_found" },
        404,
      );
    }
    return c.json({ ok: true, device_id: deviceId });
  });

  return router;
}
