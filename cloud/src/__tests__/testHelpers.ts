import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { Miniflare } from "miniflare";
import { createApp } from "../app";
import { pkceS256Challenge } from "../crypto";
import {
  SECURE_OAUTH_STATE_COOKIE_NAME,
  SECURE_SESSION_COOKIE_NAME,
} from "../routes/auth";
import type { Env, GoogleOAuthClient, VerifiedGoogleIdentity } from "../types";

const MIGRATION_SQL = readFileSync(
  resolve(process.cwd(), "migrations/0001_account_control_plane.sql"),
  "utf8",
) + "\n" + readFileSync(resolve(process.cwd(), "migrations/0002_oauth_states.sql"), "utf8") + "\n" + readFileSync(resolve(process.cwd(), "migrations/0003_phone_relay.sql"), "utf8") + "\n" +
  readFileSync(resolve(process.cwd(), "migrations/0004_transfer_progress.sql"), "utf8") + "\n" +
  readFileSync(resolve(process.cwd(), "migrations/0005_device_last_seen.sql"), "utf8") + "\n" +
  readFileSync(resolve(process.cwd(), "migrations/0006_transfer_estimates.sql"), "utf8") + "\n" +
  readFileSync(resolve(process.cwd(), "migrations/0007_transfer_ownership.sql"), "utf8");

export const OWNER_EMAIL = "owner@example.com";
export const INTRUDER_EMAIL = "intruder@example.com";

export const TEST_VAULT_PUBKEY_A = "ERERERERERERERERERERERERERERERERERERERERERE="; // 32 * 0x11
export const TEST_VAULT_PUBKEY_B = "MzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzM="; // 32 * 0x33
export const TEST_DEVICE_PUBKEY_A = "IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI="; // 32 * 0x22
export const TEST_DEVICE_PUBKEY_B = "REREREREREREREREREREREREREREREREREREREREREQ="; // 32 * 0x44
export const TEST_EPHEMERAL_PUBKEY = "VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVU="; // 32 * 0x55
export const TEST_NONCE_24B = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="; // 24 bytes
export const TEST_CIPHERTEXT = "Y2lwaGVydGV4dC1zZWFsZWQtdjItcGF5bG9hZA=="; // >16 bytes

export function makeSealedEnrollment(vaultPubkey = TEST_VAULT_PUBKEY_A) {
  return {
    version: 2 as const,
    vault_pubkey_x25519: vaultPubkey,
    ephemeral_pubkey_b64: TEST_EPHEMERAL_PUBKEY,
    nonce_b64: Buffer.alloc(24, 0x77).toString("base64"),
    ciphertext_b64: TEST_CIPHERTEXT,
  };
}

export async function createTestD1(workerScript?: string, bindings: Record<string, string> = {}): Promise<{
  mf: Miniflare;
  db: D1Database;
  dispose: () => Promise<void>;
}> {
  const mf = new Miniflare({
    modules: true,
    ...(workerScript ? {
      compatibilityDate: "2025-09-01",
      durableObjects: { WEB_RELAY: "DashboardRelay" },
      bindings: { ALLOWED_ACCOUNT_EMAIL: OWNER_EMAIL, PUBLIC_URL: "https://app.hearthfit.app", ...bindings },
    } : {}),
    script: workerScript ?? "export default { fetch() { return new Response('ok'); } }",
    d1Databases: ["DB"],
  });
  const db = (await mf.getD1Database("DB")) as unknown as D1Database;

  // Keep SQLite statements in migration order, but cross the Miniflare
  // boundary just once per fresh database.
  const statements = MIGRATION_SQL.split(/;\s*(?:\r?\n|$)/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0 && !s.split("\n").every((l) => l.trim() === "" || l.trim().startsWith("--")));
  try {
    await db.batch(statements.map(stmt => db.prepare(stmt)));
  } catch (error) {
    await mf.dispose();
    throw error;
  }

  return {
    mf,
    db,
    dispose: () => mf.dispose(),
  };
}

export function makeEnv(db: D1Database, overrides: Partial<Env> = {}): Env {
  return {
    DB: db,
    PUBLIC_URL: "https://app.hearthfit.app",
    SESSION_TTL_DAYS: "14",
    GOOGLE_OAUTH_CLIENT_ID: "test-google-web-client-id.apps.googleusercontent.com",
    GOOGLE_OAUTH_CLIENT_SECRET: "test-google-web-client-secret",
    ALLOWED_ACCOUNT_EMAIL: OWNER_EMAIL,
    ...overrides,
  };
}

export function makeOAuthClient(identity: VerifiedGoogleIdentity): GoogleOAuthClient {
  return {
    async exchangeAndVerify() {
      return identity;
    },
  };
}

export const OWNER_IDENTITY: VerifiedGoogleIdentity = {
  sub: "google-sub-owner-001",
  email: OWNER_EMAIL,
  email_verified: true,
  name: "Hearth Owner",
  picture: "https://lh3.googleusercontent.com/avatar.png",
};

export function extractSetCookies(res: Response): string[] {
  const h = res.headers as Headers & { getSetCookie?: () => string[] };
  if (typeof h.getSetCookie === "function") {
    return h.getSetCookie();
  }
  const single = res.headers.get("set-cookie");
  return single ? [single] : [];
}

export function findCookieHeader(setCookies: string[], name: string): string | null {
  for (const header of setCookies) {
    const firstPart = header.split(";")[0]?.trim() ?? "";
    if (firstPart.startsWith(`${name}=`)) {
      return header;
    }
  }
  return null;
}

export function findCookieValue(setCookies: string[], name: string): string | null {
  const header = findCookieHeader(setCookies, name);
  if (!header) return null;
  const firstPart = header.split(";")[0]?.trim() ?? "";
  return firstPart.slice(name.length + 1);
}

export async function signInWeb(
  app: ReturnType<typeof createApp>,
  env: Env,
  nextPath = "/",
): Promise<{
  startRes: Response;
  callbackRes: Response;
  sessionCookieValue: string | null;
  sessionCookieHeader: string | null;
}> {
  const startRes = await app.request(
    `https://app.hearthfit.app/api/v1/auth/google/start?next=${encodeURIComponent(nextPath)}`,
    {},
    env,
  );
  if (startRes.status !== 302) {
    return { startRes, callbackRes: startRes, sessionCookieValue: null, sessionCookieHeader: null };
  }
  const loc = new URL(startRes.headers.get("location")!);
  const state = loc.searchParams.get("state")!;
  const stateCookie = findCookieValue(extractSetCookies(startRes), SECURE_OAUTH_STATE_COOKIE_NAME)!;

  const callbackRes = await app.request(
    `https://app.hearthfit.app/api/v1/auth/google/callback?code=mock-google-code&state=${encodeURIComponent(state)}`,
    {
      headers: {
        cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${stateCookie}`,
      },
    },
    env,
  );
  const cookies = extractSetCookies(callbackRes);
  return {
    startRes,
    callbackRes,
    sessionCookieValue: findCookieValue(cookies, SECURE_SESSION_COOKIE_NAME),
    sessionCookieHeader: findCookieHeader(cookies, SECURE_SESSION_COOKIE_NAME),
  };
}

export async function signInMobile(
  app: ReturnType<typeof createApp>,
  env: Env,
  opts: {
    redirectUri?: string;
    platform?: "ios" | "android";
    deviceId?: string;
    deviceName?: string;
  } = {},
): Promise<{
  code: string;
  codeVerifier: string;
  redirectUri: string;
  sessionToken: string;
  sessionId: string;
}> {
  const redirectUri = opts.redirectUri ?? "hearthfit://auth/callback";
  const codeVerifier = "mobile-pkce-verifier-0123456789abcdefghijklmnopqrstuvwxyz";
  const codeChallenge = await pkceS256Challenge(codeVerifier);
  const mobileState = "mobile-state-nonce-1234567890";

  const startUrl = new URL("https://app.hearthfit.app/api/v1/auth/mobile/start");
  startUrl.searchParams.set("redirect_uri", redirectUri);
  startUrl.searchParams.set("code_challenge", codeChallenge);
  startUrl.searchParams.set("code_challenge_method", "S256");
  startUrl.searchParams.set("state", mobileState);
  if (opts.platform) startUrl.searchParams.set("platform", opts.platform);
  if (opts.deviceName) startUrl.searchParams.set("device_name", opts.deviceName);

  const startRes = await app.request(startUrl.toString(), {}, env);
  if (startRes.status !== 302) {
    throw new Error(`mobile/start failed with ${startRes.status}: ${await startRes.text()}`);
  }
  const googleLoc = new URL(startRes.headers.get("location")!);
  const googleState = googleLoc.searchParams.get("state")!;
  const stateCookie = findCookieValue(extractSetCookies(startRes), SECURE_OAUTH_STATE_COOKIE_NAME)!;

  const cbRes = await app.request(
    `https://app.hearthfit.app/api/v1/auth/google/callback?code=mock-mobile-code&state=${encodeURIComponent(googleState)}`,
    { headers: { cookie: `${SECURE_OAUTH_STATE_COOKIE_NAME}=${stateCookie}` } },
    env,
  );
  if (cbRes.status !== 302) {
    throw new Error(`google/callback failed with ${cbRes.status}`);
  }
  const appRedirect = new URL(cbRes.headers.get("location")!);
  const code = appRedirect.searchParams.get("code")!;

  const exchangeRes = await app.request(
    "https://app.hearthfit.app/api/v1/auth/mobile/exchange",
    {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        code,
        code_verifier: codeVerifier,
        redirect_uri: redirectUri,
        device_id: opts.deviceId,
        platform: opts.platform,
        device_name: opts.deviceName,
      }),
    },
    env,
  );
  if (exchangeRes.status !== 200) {
    throw new Error(`mobile/exchange failed with ${exchangeRes.status}: ${await exchangeRes.text()}`);
  }
  const data = (await exchangeRes.json()) as { session_token: string; session_id: string };
  return {
    code,
    codeVerifier,
    redirectUri,
    sessionToken: data.session_token,
    sessionId: data.session_id,
  };
}

export async function macGrant(app: ReturnType<typeof createApp>, env: Env, sessionCookie: string) {
  const redirect_uri = "http://127.0.0.1:54321/callback";
  const code_verifier = "mac-test-" + crypto.randomUUID();
  const fields = new URLSearchParams({ platform: "macos", redirect_uri,
    code_challenge: await pkceS256Challenge(code_verifier), code_challenge_method: "S256",
    state: crypto.randomUUID(), device_name: "Test Mac" });
  const headers = { origin: "https://app.hearthfit.app", cookie: SECURE_SESSION_COOKIE_NAME + "=" + sessionCookie };
  const page = await app.request(headers.origin + "/api/v1/auth/mobile/start?" + fields, { headers }, env);
  if (page.status !== 200 || !(await page.text()).includes(">Connect</button>")) throw Error("Missing handoff");
  const result = await app.request(headers.origin + "/api/v1/auth/mac/connect", { method: "POST", headers, body: fields }, env);
  const url = new URL(result.headers.get("location")!);
  if (result.status !== 303 || url.searchParams.get("state") !== fields.get("state")) throw Error("Invalid handoff");
  return { code: url.searchParams.get("code")!, code_verifier, redirect_uri };
}

export async function linkPrimaryVault(
  app: ReturnType<typeof createApp>, env: Env, sessionCookie: string,
  opts: {deviceName?: string; pubkey?: string; expectedPrimaryVaultId?: string} = {},
) {
  const pubkey = opts.pubkey ?? TEST_VAULT_PUBKEY_A;
  const response = await app.request("https://app.hearthfit.app/api/v1/vaults/register", {
    method: "POST", headers: {"content-type": "application/json"}, body: JSON.stringify({
      ...await macGrant(app, env, sessionCookie), device_name: opts.deviceName ?? "Mac mini",
      vault_pubkey_x25519: pubkey, app_version: "0.2.0", replace_vault_id: opts.expectedPrimaryVaultId,
    }),
  }, env);
  if (!response.ok) throw Error("registration failed " + response.status);
  const data = await response.json() as { vault_token: string; vault: { id: string } };
  return { vaultId: data.vault.id, vaultToken: data.vault_token, pubkey };
}
