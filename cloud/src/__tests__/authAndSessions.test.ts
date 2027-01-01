import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createApp } from "../app";
import { pkceS256Challenge, sha256Hex } from "../crypto";
import {
  SECURE_OAUTH_STATE_COOKIE_NAME,
  SECURE_SESSION_COOKIE_NAME,
} from "../routes/auth";
import { STRICT_CSP } from "../security";
import type { GoogleOAuthClient } from "../types";
import {
  createTestD1,
  extractSetCookies,
  findCookieValue,
  INTRUDER_EMAIL,
  linkPrimaryVault,
  makeEnv,
  makeOAuthClient,
  OWNER_EMAIL,
  OWNER_IDENTITY,
  signInMobile,
  signInWeb,
  TEST_DEVICE_PUBKEY_A,
} from "./testHelpers";

describe("Google OIDC, Single-Account Allowlist, Sessions, Mobile Callback & CSRF", () => {
  let db: D1Database;
  let dispose: () => Promise<void>;

  beforeEach(async () => {
    const setup = await createTestD1();
    db = setup.db;
    dispose = setup.dispose;
  });

  afterEach(async () => {
    await dispose();
  });

  it("sets strict OIDC parameters (scopes openid email profile, PKCE S256, state, nonce) and host-only HttpOnly Secure SameSite=Lax cookie (criteria 1, 3)", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);

    const { startRes, callbackRes, sessionCookieValue, sessionCookieHeader } = await signInWeb(
      app,
      env,
      "/vault/pair?code=ABCD-2345",
    );

    expect(startRes.status).toBe(302);
    const googleUrl = new URL(startRes.headers.get("location")!);
    expect(googleUrl.origin).toBe("https://accounts.google.com");
    expect(googleUrl.searchParams.get("scope")).toBe("openid email profile");
    expect(googleUrl.searchParams.get("code_challenge_method")).toBe("S256");
    expect(googleUrl.searchParams.get("code_challenge")).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(googleUrl.searchParams.get("state")).toBeTruthy();
    expect(googleUrl.searchParams.get("nonce")).toBeTruthy();
    expect(googleUrl.searchParams.get("redirect_uri")).toBe(
      "https://app.hearthfit.app/api/v1/auth/google/callback",
    );

    expect(callbackRes.status).toBe(302);
    expect(callbackRes.headers.get("location")).toBe(
      "https://app.hearthfit.app/vault/pair?code=ABCD-2345",
    );

    expect(sessionCookieValue).toBeTruthy();
    expect(sessionCookieHeader).toContain(`${SECURE_SESSION_COOKIE_NAME}=`);
    expect(sessionCookieHeader).toContain("HttpOnly");
    expect(sessionCookieHeader).toContain("Secure");
    expect(sessionCookieHeader).toContain("SameSite=Lax");
    expect(sessionCookieHeader).toContain("Path=/");
    expect(sessionCookieHeader).not.toMatch(/\bDomain=/i);

    // Server stores ONLY SHA-256 hash of the session token in D1 (never plaintext).
    const expectedHash = await sha256Hex(sessionCookieValue!);
    const rows = await db
      .prepare("SELECT token_hash FROM sessions")
      .all<{ token_hash: string }>();
    expect(rows.results).toHaveLength(1);
    expect(rows.results[0].token_hash).toBe(expectedHash);
    expect(rows.results[0].token_hash).not.toBe(sessionCookieValue);

    // Security headers & CSP on API and UI responses.
    const statusRes = await app.request(
      "https://app.hearthfit.app/api/v1/auth/status",
      { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${sessionCookieValue}` } },
      env,
    );
    expect(statusRes.status).toBe(200);
    expect(statusRes.headers.get("content-security-policy")).toBe(STRICT_CSP);
    expect(statusRes.headers.get("x-content-type-options")).toBe("nosniff");
    expect(statusRes.headers.get("x-frame-options")).toBe("DENY");
    expect(statusRes.headers.get("cache-control")).toBe("no-store");

    const status = (await statusRes.json()) as {
      authenticated: boolean;
      current_user: { google_sub: string; email: string };
    };
    expect(status.authenticated).toBe(true);
    expect(status.current_user).toMatchObject({
      google_sub: OWNER_IDENTITY.sub,
      email: OWNER_EMAIL,
    });
  });

  it("ignores external redirects and consumes a web OAuth cookie only once", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);
    const { startRes, callbackRes } = await signInWeb(app, env, "https://other.invalid/");
    expect(callbackRes.headers.get("location")).toBe("https://app.hearthfit.app/");
    const state = new URL(startRes.headers.get("location")!).searchParams.get("state");
    const value = findCookieValue(extractSetCookies(startRes), SECURE_OAUTH_STATE_COOKIE_NAME);
    const replay = await app.request(
      "https://app.hearthfit.app/api/v1/auth/google/callback?code=new-code&state=" + state,
      { headers: { cookie: SECURE_OAUTH_STATE_COOKIE_NAME + "=" + value } }, env,
    );
    expect(replay.headers.get("location")).toContain("auth_error=invalid_state");
  });

  it("refuses sign-in on bad state, missing state cookie, or failed token/nonce verification (criterion 1)", async () => {
    const failingClient: GoogleOAuthClient = {
      async exchangeAndVerify() {
        throw new Error("Google ID token nonce mismatch");
      },
    };
    const app = createApp({ oauthClient: failingClient });
    const env = makeEnv(db);

    // Bad state parameter
    const startRes = await app.request("https://app.hearthfit.app/api/v1/auth/google/start", {}, env);
    const stateCookie = findCookieValue(extractSetCookies(startRes), SECURE_OAUTH_STATE_COOKIE_NAME)!;
    const badStateRes = await app.request(
      "https://app.hearthfit.app/api/v1/auth/google/callback?code=abc&state=wrong-state",
      { headers: { cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${stateCookie}` } },
      env,
    );
    expect(badStateRes.status).toBe(302);
    expect(badStateRes.headers.get("location")).toBe(
      "https://app.hearthfit.app/?auth_error=invalid_state",
    );

    // Valid state, failing OIDC nonce/PKCE verification
    const fresh = await app.request("https://app.hearthfit.app/api/v1/auth/google/start", {}, env);
    const freshCookie = findCookieValue(extractSetCookies(fresh), SECURE_OAUTH_STATE_COOKIE_NAME)!;
    const validState = new URL(fresh.headers.get("location")!).searchParams.get("state")!;
    const badOidcRes = await app.request(
      `https://app.hearthfit.app/api/v1/auth/google/callback?code=abc&state=${encodeURIComponent(validState)}`,
      { headers: { cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${freshCookie}` } },
      env,
    );
    expect(badOidcRes.status).toBe(302);
    expect(badOidcRes.headers.get("location")).toBe(
      "https://app.hearthfit.app/?auth_error=oauth_failed",
    );

    const userCount = await db.prepare("SELECT COUNT(*) AS cnt FROM users").first<{ cnt: number }>();
    expect(userCount?.cnt).toBe(0);
  });

  it("enforces single-account allowlist: refuses other accounts without creating a user and refuses all sign-ins if secret is missing (criterion 2)", async () => {
    const intruderApp = createApp({
      oauthClient: makeOAuthClient({
        sub: "google-sub-intruder",
        email: INTRUDER_EMAIL,
        email_verified: true,
        name: "Intruder",
        picture: null,
      }),
    });
    const env = makeEnv(db);

    const { callbackRes, sessionCookieValue } = await signInWeb(intruderApp, env);
    expect(callbackRes.status).toBe(302);
    expect(callbackRes.headers.get("location")).toBe(
      "https://app.hearthfit.app/?auth_error=account_not_allowed",
    );
    expect(sessionCookieValue).toBeNull();

    // Zero users created in D1 for refused account!
    const usersAfterIntruder = await db
      .prepare("SELECT COUNT(*) AS cnt FROM users")
      .first<{ cnt: number }>();
    expect(usersAfterIntruder?.cnt).toBe(0);

    // Missing allowlist secret refuses ALL sign-ins (both web and mobile).
    const ownerApp = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const missingAllowlistEnv = makeEnv(db, { ALLOWED_ACCOUNT_EMAIL: undefined });
    const webStartMissing = await ownerApp.request(
      "https://app.hearthfit.app/api/v1/auth/google/start",
      {},
      missingAllowlistEnv,
    );
    expect(webStartMissing.status).toBe(503);

    // Multi-email allowlist also fails closed.
    const multiEmailEnv = makeEnv(db, {
      ALLOWED_ACCOUNT_EMAIL: `${OWNER_EMAIL},${INTRUDER_EMAIL}`,
    });
    const webStartMulti = await ownerApp.request(
      "https://app.hearthfit.app/api/v1/auth/google/start",
      {},
      multiEmailEnv,
    );
    expect(webStartMulti.status).toBe(503);

    // Even if callback is invoked directly while allowlist secret is absent, it refuses.
    const startWithSecret = await ownerApp.request(
      "https://app.hearthfit.app/api/v1/auth/google/start",
      {},
      env,
    );
    const state = new URL(startWithSecret.headers.get("location")!).searchParams.get("state")!;
    const stateCookie = findCookieValue(
      extractSetCookies(startWithSecret),
      SECURE_OAUTH_STATE_COOKIE_NAME,
    )!;
    const cbMissing = await ownerApp.request(
      `https://app.hearthfit.app/api/v1/auth/google/callback?code=abc&state=${encodeURIComponent(state)}`,
      { headers: { cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${stateCookie}` } },
      missingAllowlistEnv,
    );
    expect(cbMissing.status).toBe(302);
    expect(cbMissing.headers.get("location")).toBe(
      "https://app.hearthfit.app/?auth_error=allowlist_unconfigured",
    );
    const usersAfterMissing = await db
      .prepare("SELECT COUNT(*) AS cnt FROM users")
      .first<{ cnt: number }>();
    expect(usersAfterMissing?.cnt).toBe(0);
  });

  it("enforces CSRF origin checks on mutating /api/v1/* endpoints (criterion 3)", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);
    const { sessionCookieValue } = await signInWeb(app, env);

    // Cross-origin POST rejected
    const crossOrigin = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout",
      {
        method: "POST",
        headers: {
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${sessionCookieValue}`,
          origin: "https://attacker.example.com",
        },
      },
      env,
    );
    expect(crossOrigin.status).toBe(403);

    // Null origin rejected
    const nullOrigin = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout",
      {
        method: "POST",
        headers: {
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${sessionCookieValue}`,
          origin: "null",
        },
      },
      env,
    );
    expect(nullOrigin.status).toBe(403);

    // Cross-site cookie fetch without Origin rejected
    const crossSiteFetch = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout",
      {
        method: "POST",
        headers: {
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${sessionCookieValue}`,
          "sec-fetch-site": "cross-site",
        },
      },
      env,
    );
    expect(crossSiteFetch.status).toBe(403);

    // Same-origin POST succeeds
    const sameOrigin = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout",
      {
        method: "POST",
        headers: {
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
      },
      env,
    );
    expect(sameOrigin.status).toBe(200);
  });

  it("enforces brokered mobile callback: allowlisted URI, 2-min TTL, single-use, PKCE S256 verifier, no session token in URL (criterion 4)", async () => {
    let nowMs = Date.parse("2026-12-31T19:00:00.000Z");
    const app = createApp({
      oauthClient: makeOAuthClient(OWNER_IDENTITY),
      now: () => nowMs,
    });
    const env = makeEnv(db);

    const codeVerifier = "correct-mobile-pkce-verifier-0123456789abcdefghijk";
    const codeChallenge = await pkceS256Challenge(codeVerifier);

    // Unlisted redirect_uri is rejected.
    const badUriRes = await app.request(
      `https://app.hearthfit.app/api/v1/auth/mobile/start?redirect_uri=${encodeURIComponent("https://evil.example.com/cb")}&code_challenge=${codeChallenge}&code_challenge_method=S256&state=state-12345678901234`,
      {},
      env,
    );
    expect(badUriRes.status).toBe(400);

    // Valid mobile/start -> google/callback returns single-use code (NO session token in URL, NO session cookie).
    const startRes = await app.request(
      `https://app.hearthfit.app/api/v1/auth/mobile/start?redirect_uri=${encodeURIComponent("hearthfit://auth/callback")}&code_challenge=${codeChallenge}&code_challenge_method=S256&state=mobile-state-12345678&platform=ios&device_name=iPhone`,
      {},
      env,
    );
    expect(startRes.status).toBe(302);
    const googleState = new URL(startRes.headers.get("location")!).searchParams.get("state")!;
    const stateCookie = findCookieValue(
      extractSetCookies(startRes),
      SECURE_OAUTH_STATE_COOKIE_NAME,
    )!;

    const cbRes = await app.request(
      `https://app.hearthfit.app/api/v1/auth/google/callback?code=google-code&state=${encodeURIComponent(googleState)}`,
      { headers: { cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${stateCookie}` } },
      env,
    );
    expect(cbRes.status).toBe(302);
    const redirectLocation = cbRes.headers.get("location")!;
    expect(redirectLocation).toMatch(/^hearthfit:\/\/auth\/callback\?code=.+&state=mobile-state-12345678$/);
    expect(redirectLocation).not.toContain("hfs_");
    expect(findCookieValue(extractSetCookies(cbRes), SECURE_SESSION_COOKIE_NAME)).toBeNull();

    const mobileCode = new URL(redirectLocation).searchParams.get("code")!;

    // Wrong PKCE verifier fails exchange.
    const wrongVerifierRes = await app.request(
      "https://app.hearthfit.app/api/v1/auth/mobile/exchange",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          code: mobileCode,
          code_verifier: "wrong-mobile-pkce-verifier-0123456789abcdefghijklm",
          redirect_uri: "hearthfit://auth/callback",
        }),
      },
      env,
    );
    expect(wrongVerifierRes.status).toBe(400);

    // Correct verifier succeeds once.
    const okRes = await app.request(
      "https://app.hearthfit.app/api/v1/auth/mobile/exchange",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          code: mobileCode,
          code_verifier: codeVerifier,
          redirect_uri: "hearthfit://auth/callback",
          device_id: "iphone-1",
          platform: "ios",
          device_name: "iPhone 16 Pro",
        }),
      },
      env,
    );
    expect(okRes.status).toBe(200);
    const exchanged = (await okRes.json()) as { session_token: string; user: { email: string } };
    expect(exchanged.session_token).toMatch(/^hfs_[0-9a-f]{64}$/);
    expect(exchanged.user.email).toBe(OWNER_EMAIL);

    // Replaying the same code fails (single-use).
    const replayRes = await app.request(
      "https://app.hearthfit.app/api/v1/auth/mobile/exchange",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          code: mobileCode,
          code_verifier: codeVerifier,
          redirect_uri: "hearthfit://auth/callback",
        }),
      },
      env,
    );
    expect(replayRes.status).toBe(400);

    // Mobile code expires after 2 minutes (120 seconds).
    const start2 = await app.request(
      `https://app.hearthfit.app/api/v1/auth/mobile/start?redirect_uri=${encodeURIComponent("hearthfit://auth/callback")}&code_challenge=${codeChallenge}&code_challenge_method=S256&state=mobile-state-87654321`,
      {},
      env,
    );
    const gState2 = new URL(start2.headers.get("location")!).searchParams.get("state")!;
    const sCookie2 = findCookieValue(extractSetCookies(start2), SECURE_OAUTH_STATE_COOKIE_NAME)!;
    const cb2 = await app.request(
      `https://app.hearthfit.app/api/v1/auth/google/callback?code=g2&state=${encodeURIComponent(gState2)}`,
      { headers: { cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${sCookie2}` } },
      env,
    );
    const expiredCode = new URL(cb2.headers.get("location")!).searchParams.get("code")!;

    nowMs += 121 * 1000; // Advance 2m01s
    const expiredExchangeRes = await app.request(
      "https://app.hearthfit.app/api/v1/auth/mobile/exchange",
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          code: expiredCode,
          code_verifier: codeVerifier,
          redirect_uri: "hearthfit://auth/callback",
        }),
      },
      env,
    );
    expect(expiredExchangeRes.status).toBe(400);
  });

  it("supports web sign-out (single browser session) and sign-out everywhere (all sessions + account-linked device revocations) (criterion 13)", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);

    const web1 = await signInWeb(app, env);
    const web2 = await signInWeb(app, env);
    const mobile = await signInMobile(app, env, { platform: "ios", deviceId: "iphone-1" });
    const vault = await linkPrimaryVault(app, env, web1.sessionCookieValue!);

    // Attach mobile device to vault so we verify sign-out everywhere queues its revocation.
    const attachRes = await app.request(
      "https://app.hearthfit.app/api/v1/devices/attach",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${mobile.sessionToken}`,
        },
        body: JSON.stringify({
          vault_id: vault.vaultId,
          device_id: "iphone-1",
          ecosystem: "ios",
          display_name: "iPhone 16 Pro",
          device_pubkey_x25519: TEST_DEVICE_PUBKEY_A,
        }),
      },
      env,
    );
    expect(attachRes.status).toBe(200);

    // Web logout ends ONLY web1; web2 and mobile remain valid, vault link remains active.
    const logoutWeb1 = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout",
      {
        method: "POST",
        headers: {
          cookie: `${SECURE_SESSION_COOKIE_NAME}=${web1.sessionCookieValue}`,
          origin: "https://app.hearthfit.app",
        },
      },
      env,
    );
    expect(logoutWeb1.status).toBe(200);

    const meWeb1 = await app.request(
      "https://app.hearthfit.app/api/v1/auth/me",
      { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web1.sessionCookieValue}` } },
      env,
    );
    expect(meWeb1.status).toBe(401);

    const meWeb2 = await app.request(
      "https://app.hearthfit.app/api/v1/auth/me",
      { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web2.sessionCookieValue}` } },
      env,
    );
    expect(meWeb2.status).toBe(200);

    const meMobile = await app.request(
      "https://app.hearthfit.app/api/v1/auth/me",
      { headers: { authorization: `Bearer ${mobile.sessionToken}` } },
      env,
    );
    expect(meMobile.status).toBe(200);

    // Sign out everywhere requires explicit confirmation.
    const noConfirm = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout-everywhere",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${mobile.sessionToken}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({}),
      },
      env,
    );
    expect(noConfirm.status).toBe(400);

    // Sign out everywhere with { confirm: true } revokes all sessions + queues device revocation.
    const everywhere = await app.request(
      "https://app.hearthfit.app/api/v1/auth/logout-everywhere",
      {
        method: "POST",
        headers: {
          "content-type": "application/json",
          authorization: `Bearer ${mobile.sessionToken}`,
          origin: "https://app.hearthfit.app",
        },
        body: JSON.stringify({ confirm: true }),
      },
      env,
    );
    expect(everywhere.status).toBe(200);
    const everywhereData = (await everywhere.json()) as {
      revoked_sessions: number;
      revoked_devices: number;
    };
    expect(everywhereData.revoked_sessions).toBe(2); // web2 + mobile
    expect(everywhereData.revoked_devices).toBe(1);

    // Both web2 and mobile sessions are now invalid.
    expect(
      (
        await app.request(
          "https://app.hearthfit.app/api/v1/auth/me",
          { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web2.sessionCookieValue}` } },
          env,
        )
      ).status,
    ).toBe(401);
    expect(
      (
        await app.request(
          "https://app.hearthfit.app/api/v1/auth/me",
          { headers: { authorization: `Bearer ${mobile.sessionToken}` } },
          env,
        )
      ).status,
    ).toBe(401);

    // Mac vault receives the pending revocation for iphone-1!
    const revRes = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/self/revocations",
      { headers: { authorization: `Bearer ${vault.vaultToken}` } },
      env,
    );
    expect(revRes.status).toBe(200);
    const revData = (await revRes.json()) as {
      revocations: Array<{ device_id: string; revocation_source: string }>;
    };
    expect(revData.revocations).toHaveLength(1);
    expect(revData.revocations[0]).toMatchObject({
      device_id: "iphone-1",
      revocation_source: "logout_everywhere",
    });
  });
});
