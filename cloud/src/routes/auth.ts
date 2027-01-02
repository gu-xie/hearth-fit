import { html } from "hono/html";
import type { Context, MiddlewareHandler } from "hono";
import { Hono } from "hono";
import {
  base64UrlDecode,
  base64UrlEncode,
  normalizeEmail,
  parseSingleAllowedEmail,
  pkceS256Challenge,
  randomBase64Url,
  randomHex,
  sha256Hex,
  timingSafeEqual,
} from "../crypto";
import type { AccountControlPlaneStore } from "../store";
import type {
  ClockFn,
  Env,
  GoogleOAuthClient,
  PhoneEcosystem,
  SessionContext,
  VaultAuthContext,
} from "../types";

export const SECURE_SESSION_COOKIE_NAME = "__Host-hearthfit_session";
export const DEV_SESSION_COOKIE_NAME = "hearthfit_session";
export const SECURE_OAUTH_STATE_COOKIE_NAME = "__Host-hearthfit_oauth_state";
export const DEV_OAUTH_STATE_COOKIE_NAME = "hearthfit_oauth_state";

export const SESSION_TOKEN_PREFIX = "hfs_";
export const VAULT_TOKEN_PREFIX = "hfv_";

const GOOGLE_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
export const OAUTH_SCOPES = ["openid", "email", "profile"] as const;
export const DEFAULT_SESSION_TTL_DAYS = 14;
export const OAUTH_STATE_TTL_SECONDS = 10 * 60; // 10 minutes
export const MOBILE_CODE_TTL_SECONDS = 2 * 60; // 2 minutes (spec §8.2 & criterion 4)

export const MOBILE_REDIRECT_URIS = [
  "hearthfit://auth/callback",
  "app.hearthfit.ios://auth/callback",
  "app.hearthfit.android://auth/callback",
] as const;

const MOBILE_REDIRECT_URI_SET = new Set<string>(MOBILE_REDIRECT_URIS);

// Native Mac clients use a short-lived listener bound only to IPv4 loopback.
// No arbitrary hosts, paths, credentials, query parameters or fragments.
export function isMacRedirect(uri: string): boolean {
  const port = /^http:\/\/127\.0\.0\.1:([1-9]\d{3,4})\/callback$/.exec(uri)?.[1];
  return !!port && Number(port) >= 1024 && Number(port) <= 65535;
}

function validNativeRedirect(uri: string): boolean {
  return MOBILE_REDIRECT_URI_SET.has(uri) || isMacRedirect(uri);
}

export interface AppVariables {
  session?: SessionContext;
  vaultAuth?: VaultAuthContext;
  store: AccountControlPlaneStore;
  now: ClockFn;
}

export type AppEnv = {
  Bindings: Env;
  Variables: AppVariables;
};

interface WebOAuthStatePayload {
  flow: "web";
  state: string;
  nonce: string;
  code_verifier: string;
  next: string;
}

interface MobileOAuthStatePayload {
  flow: "mobile";
  state: string;
  nonce: string;
  code_verifier: string;
  mobile_redirect_uri: string;
  mobile_state: string;
  mobile_code_challenge: string;
  platform: PhoneEcosystem | null;
  device_name: string | null;
}

type OAuthStatePayload = WebOAuthStatePayload | MobileOAuthStatePayload;

export function extractBearerToken(req: Request): string | null {
  const auth = req.headers.get("authorization");
  if (!auth) return null;
  const match = auth.match(/^Bearer\s+(.+)$/i);
  const token = match?.[1]?.trim();
  return token || null;
}

export function getCookie(req: Request, name: string): string | null {
  const raw = req.headers.get("cookie");
  if (!raw) return null;
  for (const part of raw.split(";")) {
    const trimmed = part.trim();
    const prefix = `${name}=`;
    if (trimmed.startsWith(prefix)) {
      const val = trimmed.slice(prefix.length).trim();
      return val || null;
    }
  }
  return null;
}

export function isSecureCookie(env: Env, req: Request): boolean {
  const pub = env.PUBLIC_URL?.trim();
  if (pub) return pub.startsWith("https://");
  return req.url.startsWith("https://");
}

export function sessionCookieName(secure: boolean): string {
  return secure ? SECURE_SESSION_COOKIE_NAME : DEV_SESSION_COOKIE_NAME;
}

export function oauthStateCookieName(secure: boolean): string {
  return secure ? SECURE_OAUTH_STATE_COOKIE_NAME : DEV_OAUTH_STATE_COOKIE_NAME;
}

export function formatCookie(
  name: string,
  value: string,
  maxAgeSeconds: number,
  secure: boolean,
  sameSite: "Lax" | "Strict" = "Lax",
): string {
  // Omitting Domain makes the cookie strictly host-only (and __Host- enforces it in browsers).
  const parts = [
    `${name}=${value}`,
    "HttpOnly",
    `SameSite=${sameSite}`,
    "Path=/",
    `Max-Age=${maxAgeSeconds}`,
  ];
  if (secure) parts.push("Secure");
  return parts.join("; ");
}

export function sanitizeNextPath(raw: string | undefined): string {
  if (!raw || !raw.startsWith("/") || raw.startsWith("//") || raw.includes("\\")) {
    return "/";
  }
  return raw;
}

export function publicBaseUrl(env?: Env): string {
  return (env?.PUBLIC_URL?.trim() || "https://app.hearthfit.app").replace(/\/+$/, "");
}

export function sessionTtlSeconds(env?: Env): number {
  const raw = Number(env?.SESSION_TTL_DAYS ?? String(DEFAULT_SESSION_TTL_DAYS));
  const days = Number.isFinite(raw) && raw >= 1 && raw <= 90 ? raw : DEFAULT_SESSION_TTL_DAYS;
  return Math.floor(days * 24 * 60 * 60);
}

function getRawSessionTokenFromRequest(c: Context<AppEnv>): {
  token: string;
  via: "cookie" | "bearer";
} | null {
  const bearer = extractBearerToken(c.req.raw);
  if (bearer && !bearer.startsWith(VAULT_TOKEN_PREFIX)) {
    return { token: bearer, via: "bearer" };
  }
  const secure = isSecureCookie(c.env ?? {}, c.req.raw);
  const cookieVal =
    getCookie(c.req.raw, sessionCookieName(secure)) ??
    (!secure ? getCookie(c.req.raw, SECURE_SESSION_COOKIE_NAME) : null);
  if (cookieVal) {
    return { token: cookieVal, via: "cookie" };
  }
  return null;
}

export async function resolveSessionFromRequest(
  c: Context<AppEnv>,
): Promise<SessionContext | null> {
  const extracted = getRawSessionTokenFromRequest(c);
  if (!extracted) return null;
  const tokenHash = await sha256Hex(extracted.token);
  const nowIso = new Date(c.get("now")()).toISOString();
  const result = await c.get("store").findSessionByTokenHash(tokenHash, nowIso);
  if (result?.session.kind === "web" && (extracted.via !== "cookie" ||
      normalizeEmail(result.user.email) !== parseSingleAllowedEmail(c.env.ALLOWED_ACCOUNT_EMAIL))) {
    return null;
  }
  return result;
}

// A remote revocation must clear an open dashboard even if health data
// never changes again. The notification carries no session identifier.
async function reauthorizeDashboards(c: Context<AppEnv>, userId: string) {
  const ns = c.env.WEB_RELAY;
  if (!ns) return;
  const vault = await c.get("store").findPrimaryVaultForUser(userId);
  if (vault) await ns.get(ns.idFromName(vault.id)).fetch("https://internal/reauthorize");
}

export const requireSession: MiddlewareHandler<AppEnv> = async (c, next) => {
  const session = await resolveSessionFromRequest(c);
  if (!session) {
    return c.json({ error: "authentication required", code: "authentication_required" }, 401);
  }
  c.set("session", session);
  return next();
};

export async function authenticateVaultBearer(
  c: Context<AppEnv>,
): Promise<VaultAuthContext | null> {
  const token = extractBearerToken(c.req.raw);
  if (!token || !token.startsWith(VAULT_TOKEN_PREFIX)) return null;
  const tokenHash = await sha256Hex(token);
  return c.get("store").findActiveVaultByTokenHash(tokenHash);
}

export const requireVaultBearer: MiddlewareHandler<AppEnv> = async (c, next) => {
  const auth = await authenticateVaultBearer(c);
  if (!auth) {
    return c.json(
      { error: "invalid or revoked vault bearer token", code: "vault_auth_required" },
      401,
    );
  }
  c.set("vaultAuth", auth);
  return next();
};

function parseOptionalEcosystem(raw: unknown): PhoneEcosystem | null {
  if (raw === "ios" || raw === "android") return raw;
  return null;
}

function isValidPkceChallenge(raw: string): boolean {
  // RFC 7636 S256 challenge is base64url(SHA-256) = 43 characters.
  return /^[A-Za-z0-9_-]{43}$/.test(raw);
}

export function isValidPkceVerifier(raw: string): boolean {
  // RFC 7636 verifier: 43..128 unreserved characters.
  return /^[A-Za-z0-9._~-]{43,128}$/.test(raw);
}

function redirectMobileError(redirectUri: string, errorCode: string, mobileState: string): string {
  const sep = redirectUri.includes("?") ? "&" : "?";
  return `${redirectUri}${sep}error=${encodeURIComponent(errorCode)}&state=${encodeURIComponent(mobileState)}`;
}

export function createAuthRouter(oauthClient: GoogleOAuthClient) {
  const router = new Hono<AppEnv>();

  router.get("/status", async (c) => {
    const session = await resolveSessionFromRequest(c);
    const googleConfigured = Boolean(
      c.env?.GOOGLE_OAUTH_CLIENT_ID?.trim() && c.env?.GOOGLE_OAUTH_CLIENT_SECRET?.trim(),
    );
    const allowlistConfigured = parseSingleAllowedEmail(c.env?.ALLOWED_ACCOUNT_EMAIL) !== null;

    return c.json({
      auth_mode: "google_oauth" as const,
      google_configured: googleConfigured,
      allowlist_configured: allowlistConfigured,
      public_url: publicBaseUrl(c.env),
      authenticated: session !== null,
      session_id: session?.session.id ?? null,
      session_kind: session?.session.kind ?? null,
      current_user: session?.user ?? null,
    });
  });

  router.get("/me", requireSession, (c) => {
    const session = c.get("session")!;
    return c.json({
      user: session.user,
      session: {
        id: session.session.id,
        kind: session.session.kind,
        expires_at: session.session.expires_at,
      },
    });
  });

  router.get("/sessions", requireSession, async (c) => {
    const session = c.get("session")!;
    const nowIso = new Date(c.get("now")()).toISOString();
    const sessions = await c
      .get("store")
      .listActiveSessions(session.user.id, nowIso, session.session.id);
    return c.json({ sessions });
  });

  router.delete("/sessions/:id", requireSession, async (c) => {
    const session = c.get("session")!;
    const targetId = c.req.param("id");
    if (session.session.kind === "web" && targetId !== session.session.id) {
      return c.json({ code: "read_only" }, 403);
    }
    const deleted = await c.get("store").deleteSessionById(session.user.id, targetId);
    if (!deleted) {
      return c.json({ error: "session not found", code: "session_not_found" }, 404);
    }
    await reauthorizeDashboards(c, session.user.id).catch(() => undefined);
    if (targetId === session.session.id && session.session.kind === "web") {
      const secure = isSecureCookie(c.env ?? {}, c.req.raw);
      c.header("Set-Cookie", formatCookie(sessionCookieName(secure), "", 0, secure, "Lax"));
    }
    return c.json({ ok: true });
  });

  router.post("/logout", async (c) => {
    const extracted = getRawSessionTokenFromRequest(c);
    if (extracted) {
      const tokenHash = await sha256Hex(extracted.token);
      await c.get("store").deleteSessionByTokenHash(tokenHash);
    }
    const secure = isSecureCookie(c.env ?? {}, c.req.raw);
    c.header("Set-Cookie", formatCookie(sessionCookieName(secure), "", 0, secure, "Lax"));
    return c.json({ ok: true });
  });

  router.post("/logout-everywhere", async (c) => {
    const session = await resolveSessionFromRequest(c);
    if (session?.session.kind === "web") return c.json({ code: "read_only" }, 403);
    const vaultAuth = session ? null : await authenticateVaultBearer(c);
    const userId = session?.user.id ?? vaultAuth?.user.id ?? null;
    if (!userId) {
      return c.json({ error: "authentication required", code: "authentication_required" }, 401);
    }

    let body: { confirm?: unknown };
    try {
      body = (await c.req.json()) as { confirm?: unknown };
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }
    if (body.confirm !== true) {
      return c.json(
        {
          error: "explicit confirmation ({ confirm: true }) is required to sign out everywhere",
          code: "confirmation_required",
        },
        400,
      );
    }

    const nowIso = new Date(c.get("now")()).toISOString();
    const { revokedSessions, revokedDevices } = await c
      .get("store")
      .logoutEverywhere(userId, nowIso);
    await reauthorizeDashboards(c, userId).catch(() => undefined);

    if (session) {
      const secure = isSecureCookie(c.env ?? {}, c.req.raw);
      c.header("Set-Cookie", formatCookie(sessionCookieName(secure), "", 0, secure, "Lax"));
    }

    return c.json({
      ok: true,
      revoked_sessions: revokedSessions,
      revoked_devices: revokedDevices,
    });
  });

  router.get("/google/start", async (c) => {
    const clientId = c.env?.GOOGLE_OAUTH_CLIENT_ID?.trim();
    const clientSecret = c.env?.GOOGLE_OAUTH_CLIENT_SECRET?.trim();
    if (!clientId || !clientSecret) {
      return c.json(
        { error: "Google OAuth is not configured on this server", code: "oauth_unconfigured" },
        503,
      );
    }
    if (!parseSingleAllowedEmail(c.env?.ALLOWED_ACCOUNT_EMAIL)) {
      return c.json(
        {
          error: "Account allowlist is not configured; all sign-ins are refused",
          code: "allowlist_unconfigured",
        },
        503,
      );
    }

    const state = randomBase64Url(24);
    const nonce = randomBase64Url(24);
    const codeVerifier = randomBase64Url(32);
    const codeChallenge = await pkceS256Challenge(codeVerifier);
    const nextPath = sanitizeNextPath(c.req.query("next"));
    const redirectUri = `${publicBaseUrl(c.env)}/api/v1/auth/google/callback`;

    const cookiePayload: WebOAuthStatePayload = {
      flow: "web",
      state,
      nonce,
      code_verifier: codeVerifier,
      next: nextPath,
    };
    const encodedCookie = base64UrlEncode(new TextEncoder().encode(JSON.stringify(cookiePayload)));
    const issued = c.get("now")();
    await c.get("store").registerOAuthState(await sha256Hex(encodedCookie), issued, issued + OAUTH_STATE_TTL_SECONDS * 1000);

    const authUrl = new URL(GOOGLE_AUTH_URL);
    authUrl.searchParams.set("client_id", clientId);
    authUrl.searchParams.set("redirect_uri", redirectUri);
    authUrl.searchParams.set("response_type", "code");
    authUrl.searchParams.set("scope", OAUTH_SCOPES.join(" "));
    authUrl.searchParams.set("state", state);
    authUrl.searchParams.set("nonce", nonce);
    authUrl.searchParams.set("code_challenge", codeChallenge);
    authUrl.searchParams.set("code_challenge_method", "S256");
    authUrl.searchParams.set("prompt", "select_account");

    const secure = isSecureCookie(c.env ?? {}, c.req.raw);
    c.header(
      "Set-Cookie",
      formatCookie(
        oauthStateCookieName(secure),
        encodedCookie,
        OAUTH_STATE_TTL_SECONDS,
        secure,
        "Lax",
      ),
    );
    return c.redirect(authUrl.toString(), 302);
  });

  // An existing browser session can authorize this Mac in one click.
  // The POST is same-origin, cookie-authenticated and never sees the verifier.
  router.post("/mac/connect", requireSession, async c => {
    const { user, session } = c.get("session")!;
    if (session.kind !== "web" || c.req.header("origin") !== publicBaseUrl(c.env)) {
      return c.json({ code: "web_session_required" }, 403);
    }
    const form = await c.req.parseBody();
    const { redirect_uri: uri, state, code_challenge: challenge } = form;
    if (typeof uri !== "string" || !isMacRedirect(uri) || typeof state !== "string" ||
        state.length < 16 || state.length > 256 || typeof challenge !== "string" || !isValidPkceChallenge(challenge)) {
      return c.json({ code: "invalid_request" }, 400);
    }
    const now = c.get("now")();
    const code = randomBase64Url(32);
    await c.get("store").createMobileAuthCode({
      codeHash: await sha256Hex(code), userId: user.id, redirectUri: uri,
      codeChallenge: challenge, platform: null, deviceName: null,
      nowIso: new Date(now).toISOString(), expiresAt: new Date(now + MOBILE_CODE_TTL_SECONDS * 1000).toISOString(),
    });
    return c.redirect(uri + "?" + new URLSearchParams({ code, state }), 303);
  });

  router.get("/mobile/start", async (c) => {
    const clientId = c.env?.GOOGLE_OAUTH_CLIENT_ID?.trim();
    const clientSecret = c.env?.GOOGLE_OAUTH_CLIENT_SECRET?.trim();
    if (!clientId || !clientSecret) {
      return c.json(
        { error: "Google OAuth is not configured on this server", code: "oauth_unconfigured" },
        503,
      );
    }
    if (!parseSingleAllowedEmail(c.env?.ALLOWED_ACCOUNT_EMAIL)) {
      return c.json(
        {
          error: "Account allowlist is not configured; all sign-ins are refused",
          code: "allowlist_unconfigured",
        },
        503,
      );
    }

    const mobileRedirectUri = c.req.query("redirect_uri")?.trim() ?? "";
    if (c.req.query("platform") === "macos" ? !isMacRedirect(mobileRedirectUri) : !MOBILE_REDIRECT_URI_SET.has(mobileRedirectUri)) {
      return c.json(
        { error: "redirect_uri is not on the mobile callback allowlist", code: "invalid_redirect_uri" },
        400,
      );
    }

    const mobileChallenge = c.req.query("code_challenge")?.trim() ?? "";
    const method = c.req.query("code_challenge_method")?.trim() ?? "";
    if (method !== "S256" || !isValidPkceChallenge(mobileChallenge)) {
      return c.json(
        {
          error: "valid PKCE S256 code_challenge and code_challenge_method=S256 are required",
          code: "invalid_pkce_challenge",
        },
        400,
      );
    }

    const mobileState = c.req.query("state")?.trim() ?? "";
    if (mobileState.length < 16 || mobileState.length > 256) {
      return c.json(
        { error: "state parameter must be between 16 and 256 characters", code: "invalid_state" },
        400,
      );
    }

    const platform = parseOptionalEcosystem(c.req.query("platform")?.trim());
    const deviceName = c.req.query("device_name")?.trim().slice(0, 80) || null;

    if (isMacRedirect(mobileRedirectUri)) {
      const signedIn = await resolveSessionFromRequest(c);
      if (signedIn?.session.kind === "web") {
        return c.html(html`<!doctype html><html lang="en"><head><meta charset="utf-8">
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <link rel="stylesheet" href="/account-ui.css"><title>Connect Mac · Hearth Fit</title></head>
          <body><main><h1>Connect this Mac to your Hearth Fit account?</h1>
          <p>${deviceName ?? "Mac Vault"} · ${signedIn.user.email}</p>
          <form method="post" action="/api/v1/auth/mac/connect">
          <input type="hidden" name="state" value="${mobileState}">
          <input type="hidden" name="redirect_uri" value="${mobileRedirectUri}">
          <input type="hidden" name="code_challenge" value="${mobileChallenge}">
          <button class="btn btn-primary" type="submit">Connect</button>
          <a class="btn" href="/">Cancel</a></form></main></body></html>`);
      }
    }
    const state = randomBase64Url(24);
    const nonce = randomBase64Url(24);
    const codeVerifier = randomBase64Url(32);
    const codeChallenge = await pkceS256Challenge(codeVerifier);
    const redirectUri = `${publicBaseUrl(c.env)}/api/v1/auth/google/callback`;

    const cookiePayload: MobileOAuthStatePayload = {
      flow: "mobile",
      state,
      nonce,
      code_verifier: codeVerifier,
      mobile_redirect_uri: mobileRedirectUri,
      mobile_state: mobileState,
      mobile_code_challenge: mobileChallenge,
      platform,
      device_name: deviceName,
    };
    const encodedCookie = base64UrlEncode(new TextEncoder().encode(JSON.stringify(cookiePayload)));
    const issued = c.get("now")();
    await c.get("store").registerOAuthState(await sha256Hex(encodedCookie), issued, issued + OAUTH_STATE_TTL_SECONDS * 1000);

    const authUrl = new URL(GOOGLE_AUTH_URL);
    authUrl.searchParams.set("client_id", clientId);
    authUrl.searchParams.set("redirect_uri", redirectUri);
    authUrl.searchParams.set("response_type", "code");
    authUrl.searchParams.set("scope", OAUTH_SCOPES.join(" "));
    authUrl.searchParams.set("state", state);
    authUrl.searchParams.set("nonce", nonce);
    authUrl.searchParams.set("code_challenge", codeChallenge);
    authUrl.searchParams.set("code_challenge_method", "S256");
    authUrl.searchParams.set("prompt", "select_account");

    const secure = isSecureCookie(c.env ?? {}, c.req.raw);
    c.header(
      "Set-Cookie",
      formatCookie(
        oauthStateCookieName(secure),
        encodedCookie,
        OAUTH_STATE_TTL_SECONDS,
        secure,
        "Lax",
      ),
    );
    return c.redirect(authUrl.toString(), 302);
  });

  router.get("/google/callback", async (c) => {
    const base = publicBaseUrl(c.env);
    const secure = isSecureCookie(c.env ?? {}, c.req.raw);
    const stateCookieName = oauthStateCookieName(secure);
    const clearStateCookie = () => {
      c.header("Set-Cookie", formatCookie(stateCookieName, "", 0, secure, "Lax"), {
        append: true,
      });
    };

    const rawStateCookie = getCookie(c.req.raw, stateCookieName);
    clearStateCookie();

    let parsedState: OAuthStatePayload | null = null;
    if (rawStateCookie && await c.get("store").consumeOAuthState(await sha256Hex(rawStateCookie), c.get("now")())) {
      try {
        parsedState = JSON.parse(
          new TextDecoder().decode(base64UrlDecode(rawStateCookie)),
        ) as OAuthStatePayload;
      } catch {
        parsedState = null;
      }
    }

    const failRedirect = (errCode: string) => {
      if (
        parsedState?.flow === "mobile" &&
        validNativeRedirect(parsedState.mobile_redirect_uri)
      ) {
        return c.redirect(
          redirectMobileError(parsedState.mobile_redirect_uri, errCode, parsedState.mobile_state),
          302,
        );
      }
      return c.redirect(`${base}/?auth_error=${encodeURIComponent(errCode)}`, 302);
    };

    const oauthError = c.req.query("error");
    if (oauthError) {
      return failRedirect(oauthError);
    }

    const code = c.req.query("code")?.trim();
    const state = c.req.query("state")?.trim();

    if (!code || !state || !parsedState || !parsedState.state) {
      return failRedirect("invalid_state");
    }

    if (!timingSafeEqual(state, parsedState.state)) {
      return failRedirect("invalid_state");
    }

    const clientId = c.env?.GOOGLE_OAUTH_CLIENT_ID?.trim();
    const clientSecret = c.env?.GOOGLE_OAUTH_CLIENT_SECRET?.trim();
    if (!clientId || !clientSecret) {
      return failRedirect("oauth_unconfigured");
    }

    const allowedEmail = parseSingleAllowedEmail(c.env?.ALLOWED_ACCOUNT_EMAIL);
    if (!allowedEmail) {
      return failRedirect("allowlist_unconfigured");
    }

    const redirectUri = `${base}/api/v1/auth/google/callback`;
    let identity;
    try {
      identity = await oauthClient.exchangeAndVerify({
        code,
        codeVerifier: parsedState.code_verifier,
        redirectUri,
        expectedNonce: parsedState.nonce,
        clientId,
        clientSecret,
      });
    } catch {
      return failRedirect("oauth_failed");
    }

    if (!identity.email_verified) {
      return failRedirect("email_unverified");
    }

    const email = normalizeEmail(identity.email);
    // Strict single-account allowlist check BEFORE creating or returning any user row.
    if (!timingSafeEqual(email, allowedEmail)) {
      return failRedirect("account_not_allowed");
    }

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    const user = await c.get("store").upsertUserByGoogleSub({
      googleSub: identity.sub,
      email,
      displayName: identity.name,
      avatarUrl: identity.picture,
      nowIso,
    });

    if (parsedState.flow === "mobile") {
      if (!validNativeRedirect(parsedState.mobile_redirect_uri)) {
        return c.redirect(`${base}/?auth_error=invalid_redirect_uri`, 302);
      }
      const mobileCode = randomBase64Url(32);
      const mobileCodeHash = await sha256Hex(mobileCode);
      const expiresAt = new Date(nowMs + MOBILE_CODE_TTL_SECONDS * 1000).toISOString();

      await c.get("store").createMobileAuthCode({
        codeHash: mobileCodeHash,
        userId: user.id,
        codeChallenge: parsedState.mobile_code_challenge,
        redirectUri: parsedState.mobile_redirect_uri,
        platform: parsedState.platform,
        deviceName: parsedState.device_name,
        expiresAt,
        nowIso,
      });

      const sep = parsedState.mobile_redirect_uri.includes("?") ? "&" : "?";
      const target =
        `${parsedState.mobile_redirect_uri}${sep}code=${encodeURIComponent(mobileCode)}` +
        `&state=${encodeURIComponent(parsedState.mobile_state)}`;
      return c.redirect(target, 302);
    }

    const rawSessionToken = `${SESSION_TOKEN_PREFIX}${randomHex(32)}`;
    const sessionTokenHash = await sha256Hex(rawSessionToken);
    const ttlSeconds = sessionTtlSeconds(c.env);
    const expiresAt = new Date(nowMs + ttlSeconds * 1000).toISOString();

    await c.get("store").createSession({
      userId: user.id,
      kind: "web",
      tokenHash: sessionTokenHash,
      platform: "web",
      deviceId: null,
      deviceName: null,
      expiresAt,
      nowIso,
    });

    c.header(
      "Set-Cookie",
      formatCookie(sessionCookieName(secure), rawSessionToken, ttlSeconds, secure, "Lax"),
      { append: true },
    );
    const destination = sanitizeNextPath(parsedState.next);
    return c.redirect(`${base}${destination}`, 302);
  });

  router.post("/mobile/exchange", async (c) => {
    let body: {
      code?: unknown;
      code_verifier?: unknown;
      redirect_uri?: unknown;
      device_id?: unknown;
      platform?: unknown;
      device_name?: unknown;
    };
    try {
      body = (await c.req.json()) as typeof body;
    } catch {
      return c.json({ error: "invalid JSON body", code: "invalid_json" }, 400);
    }

    const code = typeof body.code === "string" ? body.code.trim() : "";
    const codeVerifier = typeof body.code_verifier === "string" ? body.code_verifier.trim() : "";
    const redirectUri = typeof body.redirect_uri === "string" ? body.redirect_uri.trim() : "";

    if (!code || !codeVerifier || !redirectUri) {
      return c.json(
        { error: "code, code_verifier, and redirect_uri are required", code: "invalid_request" },
        400,
      );
    }
    if (!MOBILE_REDIRECT_URI_SET.has(redirectUri)) {
      return c.json({ error: "disallowed redirect_uri", code: "invalid_redirect_uri" }, 400);
    }
    if (!isValidPkceVerifier(codeVerifier)) {
      return c.json({ error: "invalid PKCE code_verifier format", code: "invalid_grant" }, 400);
    }

    const nowMs = c.get("now")();
    const nowIso = new Date(nowMs).toISOString();
    const codeHash = await sha256Hex(code);
    const record = await c.get("store").findValidMobileAuthCode(codeHash, nowIso);
    if (!record) {
      return c.json(
        { error: "authorization code is invalid, expired, or already used", code: "invalid_grant" },
        400,
      );
    }

    if (record.redirect_uri !== redirectUri) {
      return c.json({ error: "redirect_uri mismatch", code: "invalid_grant" }, 400);
    }

    const computedChallenge = await pkceS256Challenge(codeVerifier);
    if (!timingSafeEqual(computedChallenge, record.code_challenge)) {
      return c.json({ error: "PKCE code_verifier mismatch", code: "invalid_grant" }, 400);
    }

    const consumed = await c.get("store").consumeMobileAuthCode(record.id, nowIso);
    if (!consumed) {
      return c.json(
        { error: "authorization code was already consumed", code: "invalid_grant" },
        400,
      );
    }

    const user = await c.get("store").findUserById(record.user_id);
    if (!user) {
      return c.json({ error: "account not found", code: "account_not_found" }, 404);
    }

    const rawSessionToken = `${SESSION_TOKEN_PREFIX}${randomHex(32)}`;
    const sessionTokenHash = await sha256Hex(rawSessionToken);
    const ttlSeconds = sessionTtlSeconds(c.env);
    const expiresAt = new Date(nowMs + ttlSeconds * 1000).toISOString();

    const platform = parseOptionalEcosystem(body.platform) ?? record.platform;
    const deviceId =
      typeof body.device_id === "string" && body.device_id.trim()
        ? body.device_id.trim().slice(0, 128)
        : null;
    const deviceName =
      typeof body.device_name === "string" && body.device_name.trim()
        ? body.device_name.trim().slice(0, 80)
        : record.device_name;

    const session = await c.get("store").createSession({
      userId: user.id,
      kind: "mobile",
      tokenHash: sessionTokenHash,
      platform,
      deviceId,
      deviceName,
      expiresAt,
      nowIso,
    });

    return c.json({
      session_token: rawSessionToken,
      session_id: session.id,
      expires_at: session.expires_at,
      user,
    });
  });

  return router;
}
