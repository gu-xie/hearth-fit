import { Hono } from "hono";
import { computePairingMatchCode, parseX25519PublicKey } from "../crypto";
import { DevicePubkeyConflictError, toAccountDeviceView } from "../store";
import type { PhoneEcosystem } from "../types";
import type { AppEnv } from "./auth";
import { requireSession } from "./auth";

export const APPROVAL_REQUEST_TTL_SECONDS = 10 * 60; // 10 minutes (spec §8.3 step 4)

function parseEcosystem(raw: unknown): PhoneEcosystem | null {
  if (raw === "ios" || raw === "android") return raw;
  return null;
}

export function createDevicesRouter() {
  const router = new Hono<AppEnv>();

  router.use("*", requireSession, async (c, next) => {
    if (c.get("session")!.session.kind === "web") return c.json({ code: "read_only" }, 403);
    return next();
  });

  // Create a pending phone approval request for the user's active primary vault.
  // Returns NO device token and NO health data.
  router.post("/approval-requests", async (c) => {
    const session = c.get("session")!;
    let body: {
      vault_id?: unknown;
      device_id?: unknown;
      ecosystem?: unknown;
      display_name?: unknown;
      device_pubkey_x25519?: unknown;
    };
    try {
      body = (await c.req.json()) as typeof body;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const vaultId = typeof body.vault_id === "string" ? body.vault_id.trim() : "";
    const deviceId = typeof body.device_id === "string" ? body.device_id.trim().slice(0, 128) : "";
    const ecosystem = parseEcosystem(body.ecosystem);
    const displayName =
      typeof body.display_name === "string" ? body.display_name.trim().slice(0, 80) : "";
    const parsedPubkey = parseX25519PublicKey(body.device_pubkey_x25519);

    if (!vaultId || !deviceId || !ecosystem || !displayName || !parsedPubkey) {
      return c.json(
        {
          error:
            "vault_id, device_id, ecosystem ('ios'|'android'), display_name, and valid base64 32-byte device_pubkey_x25519 are required",
          code: "invalid_request",
        },
        400,
      );
    }

    if (session.session.device_id !== deviceId || session.session.platform !== ecosystem) {
      return c.json({ code: "session_device_mismatch" }, 403);
    }
    const primaryVault = await c.get("store").findPrimaryVaultForUser(session.user.id);
    if (!primaryVault) {
      return c.json(
        { error: "Link your Mac vault first", code: "no_vault_linked" },
        409,
      );
    }
    if (primaryVault.id !== vaultId) {
      return c.json(
        {
          error: "Requested vault_id does not match the account's active primary vault",
          code: "vault_mismatch",
        },
        409,
      );
    }

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    if (!await c.get("store").enrollmentAllowed(session.user.id, new Date(nowMs - 60_000).toISOString())) {
      return c.json({ code: "rate_limited" }, 429);
    }
    const expiresAt = new Date(nowMs + APPROVAL_REQUEST_TTL_SECONDS * 1000).toISOString();

    const created = await c.get("store").createPhoneApprovalRequest({
      userId: session.user.id,
      vaultId: primaryVault.id,
      sessionId: session.session.id,
      deviceId,
      ecosystem,
      displayName,
      devicePubkeyX25519: parsedPubkey.canonicalBase64,
      vaultPubkeyX25519: primaryVault.vault_pubkey_x25519,
      expiresAt,
      nowIso,
    });

    const matchCode = await computePairingMatchCode({
      requestId: created.id,
      deviceId: created.device_id,
      devicePubkeyB64: created.device_pubkey_x25519,
      vaultPubkeyB64: created.vault_pubkey_x25519,
    });

    return c.json(
      {
        request_id: created.id,
        vault_id: created.vault_id,
        vault_pubkey_x25519: created.vault_pubkey_x25519,
        status: "pending" as const,
        match_code: matchCode,
        expires_at: created.expires_at,
        poll_interval_seconds: 2,
      },
      201,
    );
  });

  // Poll approval status. Returns sealed_enrollment ONLY after the vault approves.
  router.get("/approval-requests/:requestId", async (c) => {
    const session = c.get("session")!;
    const requestId = c.req.param("requestId");
    const nowIso = new Date(c.get("now")()).toISOString();

    const record = await c
      .get("store")
      .getPhoneApprovalRequestForUser(session.user.id, requestId, nowIso);
    if (!record || record.session_id !== session.session.id) {
      return c.json(
        { error: "approval request not found", code: "approval_request_not_found" },
        404,
      );
    }

    const matchCode = await computePairingMatchCode({
      requestId: record.id,
      deviceId: record.device_id,
      devicePubkeyB64: record.device_pubkey_x25519,
      vaultPubkeyB64: record.vault_pubkey_x25519,
    });

    return c.json({
      request_id: record.id,
      vault_id: record.vault_id,
      status: record.status,
      match_code: matchCode,
      expires_at: record.expires_at,
      approved_at: record.approved_at,
      approved_by: record.approved_by,
      sealed_enrollment: record.status === "approved" ? record.sealed_enrollment : null,
    });
  });

  // Acknowledge receipt of sealed enrollment and scrub ciphertext from D1.
  router.post("/approval-requests/:requestId/ack", async (c) => {
    const session = c.get("session")!;
    const requestId = c.req.param("requestId");
    const record = await c.get("store").getPhoneApprovalRequestForUser(session.user.id, requestId, new Date(c.get("now")()).toISOString());
    if (!record || record.session_id !== session.session.id) return c.json({ code: "approval_request_not_found" }, 404);
    const acked = await c.get("store").ackPhoneApprovalRequest(session.user.id, requestId);
    if (!acked) {
      return c.json(
        { error: "approved request not found", code: "approval_request_not_found" },
        404,
      );
    }
    return c.json({
      ok: true,
      request_id: requestId,
      status: "completed" as const,
    });
  });

  // Attach an already manually-paired phone whose pinned vault key matches the primary vault.
  router.post("/attach", async (c) => {
    const session = c.get("session")!;
    let body: {
      vault_id?: unknown;
      device_id?: unknown;
      ecosystem?: unknown;
      display_name?: unknown;
      device_pubkey_x25519?: unknown;
    };
    try {
      body = (await c.req.json()) as typeof body;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const vaultId = typeof body.vault_id === "string" ? body.vault_id.trim() : "";
    const deviceId = typeof body.device_id === "string" ? body.device_id.trim().slice(0, 128) : "";
    const ecosystem = parseEcosystem(body.ecosystem);
    const displayName =
      typeof body.display_name === "string" ? body.display_name.trim().slice(0, 80) : "";
    const parsedPubkey = parseX25519PublicKey(body.device_pubkey_x25519);

    if (!vaultId || !deviceId || !ecosystem || !displayName || !parsedPubkey) {
      return c.json(
        {
          error:
            "vault_id, device_id, ecosystem ('ios'|'android'), display_name, and valid base64 32-byte device_pubkey_x25519 are required",
          code: "invalid_request",
        },
        400,
      );
    }

    if (session.session.device_id !== deviceId || session.session.platform !== ecosystem) {
      return c.json({ code: "session_device_mismatch" }, 403);
    }
    const previous = (await c.get("store").listDevicesForUser(session.user.id))
      .filter(d => d.vault_id === vaultId && d.device_id === deviceId);
    if (previous.length && previous.every(d => d.revoked_at)) {
      return c.json({ code: "device_revoked" }, 403);
    }
    const primaryVault = await c.get("store").findPrimaryVaultForUser(session.user.id);
    if (!primaryVault) {
      return c.json({ error: "Link your Mac vault first", code: "no_vault_linked" }, 409);
    }
    if (primaryVault.id !== vaultId) {
      return c.json(
        { error: "vault_id does not match the account's active primary vault", code: "vault_mismatch" },
        409,
      );
    }

    const nowIso = new Date(c.get("now")()).toISOString();
    try {
      const device = await c.get("store").attachExistingDevice({
        userId: session.user.id,
        vaultId: primaryVault.id,
        sessionId: session.session.id,
        deviceId,
        ecosystem,
        displayName,
        devicePubkeyX25519: parsedPubkey.canonicalBase64,
        nowIso,
      });
      return c.json({ ok: true, device: await toAccountDeviceView(device) });
    } catch (err) {
      if (err instanceof DevicePubkeyConflictError) {
        return c.json({ error: err.message, code: "device_pubkey_conflict" }, 409);
      }
      throw err;
    }
  });

  router.get("/", async (c) => {
    const session = c.get("session")!;
    const devices = await c.get("store").listDevicesForUser(session.user.id);
    const views = await Promise.all(devices.map((d) => toAccountDeviceView(d)));
    return c.json({ devices: views });
  });

  router.post("/:deviceId/revoke", async (c) => {
    const session = c.get("session")!;
    const deviceId = c.req.param("deviceId").trim();
    if (!deviceId) {
      return c.json({ error: "deviceId is required", code: "invalid_request" }, 400);
    }

    let reason: "account_session" | "phone_sign_out" = "account_session";
    try {
      const text = await c.req.text();
      if (text.trim()) {
        const body = JSON.parse(text) as { reason?: unknown };
        if (body.reason === "phone_sign_out") {
          reason = "phone_sign_out";
        }
      }
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const nowIso = new Date(c.get("now")()).toISOString();
    const { found, revokedSessions } = await c.get("store").revokeDeviceFromAccount({
      userId: session.user.id,
      deviceId,
      source: reason,
      nowIso,
    });
    if (!found) {
      return c.json({ error: "active account-linked device not found", code: "device_not_found" }, 404);
    }

    return c.json({
      ok: true,
      device_id: deviceId,
      revoked_sessions: revokedSessions,
    });
  });

  return router;
}
