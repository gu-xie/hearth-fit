import { newer, version } from "../vaultVersion";
import { connectRelay } from "../relaySocket";
import { analyticsHeader, parseSelector } from "../analyticsReport";
import type { Context } from "hono";
import { Hono } from "hono";
import {
  base64Decode,
  computePublicKeyFingerprint,
  pkceS256Challenge,
  timingSafeEqual,
  parseX25519PublicKey,
  randomHex,
  sha256Hex,
} from "../crypto";
import {
  DevicePubkeyConflictError,
  toAccountDeviceView,
  toVaultSummary,
} from "../store";
import type { SealedEnrollmentEnvelope, VaultHubResponse, VaultUpdate, VaultSummary } from "../types";
import type { AppEnv } from "./auth";
import { isMacRedirect, isValidPkceVerifier, publicBaseUrl, resolveSessionFromRequest, requireSession, requireVaultBearer, VAULT_TOKEN_PREFIX } from "./auth";

const ANALYTICS_MIN_VERSION = "0.2.5";

export const APPROVAL_CLAIM_WINDOW_SECONDS = 5 * 60; // 5 minutes retry window

// An unfinished counter is resumable, but only a live importer or a
// pending encrypted upload on this exact vault link can hold the update.
function transfers(c: Context<AppEnv>, id: string, devices?: string[], heartbeat = false) {
  return c.get("store").transfers.snapshot(id, async route => {
    const ns = c.env.WEB_RELAY;
    try {
      if (!ns) throw new Error("Relay unavailable");
      const response = await ns.get(ns.idFromName("phone:" + route)).fetch("https://internal/phone/activity");
      if (!response.ok) throw new Error("Relay unavailable");
      return await response.json<import("../transfers").Activity[]>();
    } catch (error) {
      if (heartbeat) throw error;
      return []; // Keep account management available during a relay outage.
    }
  }, devices);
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
  router.post("/register", async (c) => {
    const body = await c.req.json<Record<string, unknown>>().catch(() => null);
    const key = parseX25519PublicKey(body?.vault_pubkey_x25519);
    if (!body || !key || typeof body.device_name !== "string" || !body.device_name.trim() ||
        typeof body.app_version !== "string" || typeof body.redirect_uri !== "string" ||
        !isMacRedirect(body.redirect_uri) || typeof body.code !== "string" ||
        typeof body.code_verifier !== "string" || !isValidPkceVerifier(body.code_verifier)) {
      return c.json({ code: "invalid_request" }, 400);
    }
    const store = c.get("store");
    const now = c.get("now")();
    const iso = new Date(now).toISOString();
    const grant = await store.findValidMobileAuthCode(await sha256Hex(body.code), iso);
    if (!grant || grant.redirect_uri !== body.redirect_uri ||
        !timingSafeEqual(grant.code_challenge, await pkceS256Challenge(body.code_verifier)) ||
        !(await store.consumeMobileAuthCode(grant.id, iso))) {
      return c.json({ code: "invalid_grant" }, 400);
    }
    const user = await store.findUserById(grant.user_id);
    if (!user) return c.json({ code: "account_not_found" }, 404);
    const raw = VAULT_TOKEN_PREFIX + randomHex(32);
    const vault = await store.registerVault({
      userId: user.id, publicKey: key.canonicalBase64, now: iso,
      deviceName: body.device_name.trim().slice(0, 80), appVersion: body.app_version.trim().slice(0, 32),
      tokenHash: await sha256Hex(raw), origin: publicBaseUrl(c.env),
      replaceId: typeof body.replace_vault_id === "string" ? body.replace_vault_id : undefined,
    });
    if (!vault) {
      const prior = await store.findPrimaryVaultForUser(user.id);
      return c.json({ code: "existing_primary_vault", error: "Your account already has a vault",
        existing_vault: prior && { id: prior.id, device_name: prior.device_name,
          vault_pubkey_fingerprint: await computePublicKeyFingerprint(prior.vault_pubkey_x25519) } }, 409);
    }
    return c.json({ status: "linked", vault_token: raw, vault: await toVaultSummary(vault, now),
      account: { user_id: user.id, google_sub: user.google_sub, email: user.email, display_name: user.display_name } });
  });

  async function currentUpdate(c: Context<AppEnv>, v: VaultSummary) {
    const ns = c.env.WEB_RELAY;
    let update: VaultUpdate | null = null;
    if (ns && v.online) {
      try {
        const route = await c.get("store").activeRoute(v.id);
        if (route) {
          const response = await ns.get(ns.idFromName("updates:" + route)).fetch("https://internal/updates/status");
          if (response.ok) update = await response.json<VaultUpdate | null>();
        }
      } catch { /* Device management remains available during an updater outage. */ }
    }
    return update?.offer
      ? { update, capabilities: { start_update: true as const } }
      : { update, capabilities: { start_update: false as const } };
  }

  router.get("/hub", requireSession, async (c) => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web") return c.json({ code: "web_session_required" }, 403);
    const store = c.get("store");
    const primary = await store.findPrimaryVaultForUser(user.id);
    if (!primary) return c.json({ vault: null, devices: [] });
    c.header("X-Dashboard-Scope", await sha256Hex(session.id + ":" + primary.id));
    const v = await toVaultSummary(primary, c.get("now")());
    const {history} = await transfers(c, v.id);
    const devices = (await store.listDevicesForUser(user.id))
      .filter(d => d.vault_id === v.id && !d.revoked_at)
      .map(d => ({ id: d.id, name: d.display_name, platform: d.ecosystem, linked_at: d.created_at,
        history: history.get(d.id) ?? null }));
    return c.json({ vault: { id: v.id, name: v.device_name, version: v.app_version, online: v.online,
      last_seen_at: v.last_seen_at, ...await currentUpdate(c, v) }, devices } satisfies VaultHubResponse);
  });

  router.post("/:id/update", requireSession, async (c) => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web" || c.req.header("origin") !== publicBaseUrl(c.env)) {
      return c.json({code:"owner_session_required"}, 403);
    }
    if (new URL(c.req.url).search || (await c.req.text()).length !== 0) {
      return c.json({code:"empty_request_required"}, 400);
    }
    const store = c.get("store");
    const primary = await store.findPrimaryVaultForUser(user.id);
    if (!primary || primary.id !== c.req.param("id")) return c.json({code:"vault_not_found"}, 404);
    const ns = c.env.WEB_RELAY;
    const route = await store.activeRoute(primary.id);
    const offline = () => c.json({code:"vault_offline"}, 503);
    if (!ns || !route || !(await toVaultSummary(primary, c.get("now")())).online) return offline();
    try {
      const result = await ns.get(ns.idFromName("updates:" + route)).fetch("https://internal/updates/start", {
        method:"POST", headers:{"If-Match":c.req.header("If-Match") ?? ""},
      });
      if (result.status === 409) return c.json({code:"offer_changed"}, 409);
      if (result.status !== 202) return offline();
      return c.json({status:"requested"}, 202);
    } catch { return offline(); }
  });

  router.post("/hub/devices/:id/revoke", requireSession, async (c) => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web") return c.json({ code: "web_session_required" }, 403);
    const store = c.get("store");
    const primary = await store.findPrimaryVaultForUser(user.id);
    const target = (await store.listDevicesForUser(user.id))
      .find(d => d.id === c.req.param("id") && d.vault_id === primary?.id && !d.revoked_at);
    if (!target) return c.json({ code: "device_not_found" }, 404);
    await store.revokeDeviceFromAccount({ userId: user.id, deviceId: target.device_id,
      nowIso: new Date(c.get("now")()).toISOString(), source: "account_session" });
    return c.json({ ok: true });
  });

  // Account-authenticated Vault Discovery & Unlink
  // --------------------------------------------------------------------------

  // Invalidation only. All data still passes through an authenticated HTTP
  // read, including the post-read check for session or link replacement.
  router.get("/dashboard/events", requireSession, async (c) => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web" || !c.req.url.startsWith("https://") ||
        c.req.header("Origin") !== publicBaseUrl(c.env) || c.req.header("Upgrade")?.toLowerCase() !== "websocket") {
      return c.json({ code: "web_socket_required" }, 403);
    }
    const vault = await c.get("store").findPrimaryVaultForUser(user.id);
    if (!vault) return c.json({ state: "unlinked" }, 404);
    const ns = c.env.WEB_RELAY;
    if (!ns) return c.json({ code: "relay_unavailable" }, 503);
    return ns.get(ns.idFromName(vault.id)).fetch("https://internal/watch", {
      headers: { Upgrade: "websocket", "X-Dashboard-Expires": session.expires_at },
    });
  });

  // Authenticated read-only entry. Resolve the primary server-side, never from
  // a browser-supplied ID. No owner credentials, keys or relay URLs go to the UI.
  router.get("/dashboard", requireSession, async (c) => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web") return c.json({ code: "web_session_required" }, 403);
    const store = c.get("store");
    const vault = await store.findPrimaryVaultForUser(user.id);
    if (!vault) return c.json({ state: "unlinked" });

    const offset = c.req.header("X-Dashboard-Offset");
    const selector = c.req.header(analyticsHeader);
    const analytics = selector === undefined ? undefined : parseSelector(selector);
    if (selector !== undefined && (!analytics || offset === undefined || c.req.header("X-Dashboard-Night") !== undefined)) {
      return c.json({ code: "invalid_analytics" }, 400);
    }
    if (offset !== undefined) {
      if (!c.req.url.startsWith("https://")) return c.json({ code: "https_required" }, 403);
      if (!/^-?\d{1,3}$/.test(offset) || +offset < -720 || +offset > 840) {
        return c.json({ code: "invalid_offset" }, 400);
      }
      const night = c.req.header("X-Dashboard-Night");
      if (night !== undefined && night !== "latest" && night !== "trends") {
        const date = Date.parse(night);
        const today = Math.floor((c.get("now")() + Number(offset) * 60000) / 86400000);
        const age = today - date / 86400000;
        if (!/^\d{4}-\d{2}-\d{2}$/.test(night) || !Number.isFinite(date)
            || new Date(date).toISOString().slice(0,10) !== night || age < 0 || age >= 90) {
          return c.json({ code: "invalid_night" }, 400);
        }
      }
      // A live, authenticated socket can answer even if the independent
      // discovery heartbeat was delayed. Scope the snapshot to this link/session.
      c.header("X-Dashboard-Scope", await sha256Hex(session.id + ":" + vault.id));
      c.header("X-Dashboard-Expires", session.expires_at);
      const progress = await transfers(c, vault.id).then(t => t.progress).catch(() => undefined);
      const offline = () => c.json({ state: "offline", name: vault.device_name, progress });
      const ns = c.env.WEB_RELAY;
      if (!ns) return offline();
      c.header("X-Dashboard-Events", "1");
      const preferAnalytics = c.req.header("X-Dashboard-Prefer") === "analytics-v2";
      let data: { state: string; report?: unknown } | undefined;
      try {
        const response = await ns.get(ns.idFromName(vault.id)).fetch("https://internal/read", {
          headers: { "X-Dashboard-Offset": offset, ...(night ? { "X-Dashboard-Night": night } : {}),
            ...(preferAnalytics ? { "X-Dashboard-Prefer": "analytics-v2" } : {}),
            ...(analytics ? { [analyticsHeader]: JSON.stringify(analytics) } : {}) },
        });
        data = await response.json<{ state: string; report?: unknown }>();
      } catch { /* Still recheck authorization before permitting a snapshot. */ }
      // A sign-out, unlink or replacement can race a slow Mac.
      const current = await resolveSessionFromRequest(c);
      if (current?.session.id !== session.id) return c.json({ code: "session_ended" }, 401);
      const linked = await store.findPrimaryVaultForUser(user.id);
      if (linked?.id !== vault.id) {
        return c.json({ state: "unlinked" });
      }
      if (data?.state === "paused") return c.json({ state: "paused" });
      if (data?.state !== "online" || !data.report) return offline();
      // A working v2 response wins over a heartbeat that predates the Mac update.
      const installed = linked.app_version;
      const analyticsUpdate = preferAnalytics && !night && !analytics &&
        typeof data.report === "object" && !("kind" in data.report) &&
        version.test(installed) && newer(ANALYTICS_MIN_VERSION, installed)
        ? { installed, required: ANALYTICS_MIN_VERSION } : undefined;
      return c.json({ state: "online", name: vault.device_name, report: data.report, progress, analyticsUpdate });

    }

    const { online } = await toVaultSummary(vault, c.get("now")());
    if (!online) return c.json({ state: "offline", name: vault.device_name });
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
    const summary = await toVaultSummary(primary, nowMs);
    return c.json({ vault: { ...summary, relay_url: null } });
  });

  router.get("/", requireSession, async (c) => {
    const session = c.get("session")!;
    const nowMs = c.get("now")();
    const vaults = await c.get("store").listVaultsForUser(session.user.id);
    const summaries = await Promise.all(
      vaults.map((v) => toVaultSummary(v, nowMs, c.env?.RELAY_PUBLIC_URL)),
    );
    return c.json({ vaults: summaries.map(v => ({ ...v, relay_url: null })) });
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
    const ns = c.env.WEB_RELAY;
    if (ns) await ns.get(ns.idFromName(vaultId)).fetch("https://internal/unlinked").catch(() => undefined);
    return c.json({
      ok: true,
      unlinked_vault_id: vaultId,
      revoked_devices: revokedDevices,
    });
  });

  // --------------------------------------------------------------------------
  // Vault-authenticated Self Routes (Bearer hfv_... ONLY)
  // --------------------------------------------------------------------------

  router.get("/self/updates", requireVaultBearer, async (c) => {
    if (!c.req.url.startsWith("https://") || c.req.header("Origin") !== undefined ||
        c.req.header("Upgrade")?.toLowerCase() !== "websocket") return c.json({ code: "vault_socket_required" }, 403);
    const ns = c.env.WEB_RELAY;
    if (!ns) return c.json({ code: "relay_unavailable" }, 503);
    const digest = await sha256Hex(c.req.header("authorization")!.replace(/^Bearer\s+/i, "").trim());
    return connectRelay(ns, "updates", digest);
  });

  router.get("/self/phone", requireVaultBearer, async (c) => {
    if (!c.req.url.startsWith("https://") || c.req.header("Origin") !== undefined ||
        c.req.header("Upgrade")?.toLowerCase() !== "websocket") return c.json({ code: "vault_socket_required" }, 403);
    const ns = c.env.WEB_RELAY;
    if (!ns) return c.json({ code: "relay_unavailable" }, 503);
    const digest = await sha256Hex(c.req.header("authorization")!.replace(/^Bearer\s+/i, "").trim());
    return connectRelay(ns, "phone", digest);
  });

  router.get("/self/web", requireVaultBearer, async (c) => {
    if (!c.req.url.startsWith("https://") || c.req.header("Origin") !== undefined ||
        c.req.header("Upgrade")?.toLowerCase() !== "websocket") {
      return c.json({ code: "vault_socket_required" }, 403);
    }
    const ns = c.env.WEB_RELAY;
    if (!ns) return c.json({ code: "relay_unavailable" }, 503);
    const id = ns.idFromName(c.get("vaultAuth")!.vault.id);
    return ns.get(id).fetch("https://internal/connect", { headers: {
      Upgrade: "websocket", ...(c.req.header("X-Analytics-Version") === "2" ? { "X-Analytics-Version": "2" } : {}),
    } });
  });

  router.post("/self/heartbeat", requireVaultBearer, async (c) => {
    const auth = c.get("vaultAuth")!;
    let body: { device_name?: unknown; app_version?: unknown; relay_devices?: unknown } = {};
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

    const relayUrl = publicBaseUrl(c.env) + "/phone/" + auth.vault.id;
    if (body.relay_devices !== undefined) {
      if (!Array.isArray(body.relay_devices) || body.relay_devices.length > 64 ||
          body.relay_devices.some(d => !d || typeof d.device_id !== "string" || !d.device_id ||
            typeof d.bearer_hash !== "string" || !/^[a-f0-9]{64}$/.test(d.bearer_hash))) {
        return c.json({ code: "invalid_relay_devices" }, 400);
      }
      await c.get("store").publishRoutes(auth.vault.id, body.relay_devices);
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

    let progress;
    try {
      progress = (await transfers(c, auth.vault.id, body.relay_devices?.map(d => d.device_id), true)).progress;
    } catch {
      // A successful empty reply clears build 6's safety gate. On an
      // inconclusive read preserve its last observation instead.
      return c.json({code:"relay_unavailable"}, 503);
    }
    return c.json({
      ok: true,
      vault_id: auth.vault.id,
      account: {
        user_id: auth.user.id,
        google_sub: auth.user.google_sub,
        email: auth.user.email,
      },
      progress,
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
    const ns = c.env.WEB_RELAY;
    if (ns) await ns.get(ns.idFromName(auth.vault.id)).fetch("https://internal/unlinked").catch(() => undefined);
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

    if (body.approved_by === "paired_device") {
      return c.json({
        code: "manual_pairing_retired",
        error: "Sign in with the same Google account on your phone and Mac to link automatically.",
      }, 410);
    }
    if (body.approved_by !== "vault" || body.approving_device_id != null) {
      return c.json({ error: "Only the vault can approve enrollment", code: "invalid_request" }, 400);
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
        approvedBy: "vault",
        approvingDeviceId: null,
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

    if (typeof body.relay_bearer_hash === "string" && /^[a-f0-9]{64}$/.test(body.relay_bearer_hash)) {
      await c.get("store").publishRoutes(auth.vault.id, [
        { device_id: result.device.device_id, bearer_hash: body.relay_bearer_hash },
      ]);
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
