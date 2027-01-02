import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createApp } from "../app";
import { SECURE_SESSION_COOKIE_NAME } from "../routes/auth";
import { STRICT_CSP } from "../security";
import {
  createTestD1,
  makeEnv,
  makeOAuthClient,
  OWNER_IDENTITY,
  signInWeb,
} from "./testHelpers";

describe("Worker Health, Meta, Session TTL, Built-in Account UI & Schema Isolation", () => {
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

  it("reports healthy D1 on /healthz, 503 when DB is unbound, and advertises exact contract limits on /api/v1/meta", async () => {
    const app = createApp();
    const env = makeEnv(db);

    const healthOk = await app.request("https://app.hearthfit.app/healthz", {}, env);
    expect(healthOk.status).toBe(200);
    expect(await healthOk.json()).toMatchObject({
      status: "ok",
      service: "hearth-fit-account",
      db: "ok",
    });

    const healthUnconfigured = await app.request(
      "https://app.hearthfit.app/healthz",
      {},
      { PUBLIC_URL: "https://app.hearthfit.app" },
    );
    expect(healthUnconfigured.status).toBe(503);

    const metaRes = await app.request("https://app.hearthfit.app/api/v1/meta", {}, env);
    expect(metaRes.status).toBe(200);
    expect(await metaRes.json()).toMatchObject({
      name: "Hearth Fit Account",
      auth_mode: "google_oauth",
      single_account: true,
      oauth_scopes: ["openid", "email", "profile"],
      session_ttl_days: 14,
      mobile_code_ttl_seconds: 120,
      vault_pair_code_ttl_seconds: 0,
      approval_request_ttl_seconds: 600,
    });
  });

  it("expires sessions cleanly after 14 days", async () => {
    let nowMs = Date.parse("2026-12-31T19:00:00.000Z");
    const app = createApp({
      oauthClient: makeOAuthClient(OWNER_IDENTITY),
      now: () => nowMs,
    });
    const env = makeEnv(db);
    const web = await signInWeb(app, env);

    // Valid at 13 days, 23 hours
    nowMs += 14 * 24 * 60 * 60 * 1000 - 3600 * 1000;
    const stillValid = await app.request(
      "https://app.hearthfit.app/api/v1/auth/me",
      { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}` } },
      env,
    );
    expect(stillValid.status).toBe(200);

    // Expired at 14 days + 1 second
    nowMs += 3601 * 1000;
    const expired = await app.request(
      "https://app.hearthfit.app/api/v1/auth/me",
      { headers: { cookie: `${SECURE_SESSION_COOKIE_NAME}=${web.sessionCookieValue}` } },
      env,
    );
    expect(expired.status).toBe(401);
  });

  it("retires manual code issuance, polling and claims without issuing credentials", async () => {
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(db);
    const { sessionCookieValue } = await signInWeb(app, env);
    const origin = "https://app.hearthfit.app";
    for (const [method, path] of [
      ["GET", "/vault/pair"],
      ["GET", "/vault/pair?code=ABCD-2345"],
      ["POST", "/vault/pair"],
      ["POST", "/vault/pair/claim"],
      ["POST", "/api/v1/vaults/pair/init"],
      ["GET", "/api/v1/vaults/pair/preview?code=ABCD-2345"],
      ["POST", "/api/v1/vaults/pair/confirm"],
      ["POST", "/api/v1/vaults/pair/poll"],
      ["POST", "/api/v1/devices/pair/init"],
      ["POST", "/api/v1/devices/pair/complete"],
    ]) {
      const res = await app.request(origin + path, {
        method, headers: { origin, cookie: `${SECURE_SESSION_COOKIE_NAME}=${sessionCookieValue}` },
      }, env);
      expect(res.status, path).toBe(410);
      expect(res.headers.get("cache-control")).toBe("no-store");
      expect(await res.json()).toEqual({ code: "manual_pairing_retired", error: expect.stringContaining("Google") });
    }
    expect(await db.prepare("SELECT COUNT(*) AS n FROM vault_pairing_codes").first("n")).toBe(0);
  });

  it("serves CSP-clean dashboard and account pages with zero inline scripts or styles", async () => {
    const app = createApp();
    const env = makeEnv(db);

    for (const path of ["/", "/account"]) {
      const res = await app.request(`https://app.hearthfit.app${path}`, {}, env);
      expect(res.status).toBe(200);
      expect(res.headers.get("content-security-policy")).toBe(STRICT_CSP);
      const html = await res.text();
      expect(/static\.cloudflareinsights\.com|data-cf-beacon\b/i.test(html)).toBe(false);
      expect(html).not.toMatch(/<script(?![^>]*\bsrc=)/i);
      expect(html).not.toMatch(/<style\b/i);
      expect(html).toContain("https://hearthfit.app/privacy");
      expect(html).toContain("https://hearthfit.app/terms");
    }

    const css = await app.request("https://app.hearthfit.app/account-ui.css", {}, env);
    expect(css.status).toBe(200);
    const js = await app.request("https://app.hearthfit.app/account-ui.js", {}, env);
    expect(js.status).toBe(200);
  });

  it("verifies D1 schema contains zero health tables or columns (criterion 16)", async () => {
    const tables = await db
      .prepare(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '_cf_%'",
      )
      .all<{ name: string }>();
    const names = tables.results.map((r) => r.name).sort();
    expect(names).toEqual([
      "account_devices",
      "mobile_auth_codes",
      "oauth_states",
      "phone_approval_requests",
      "phone_routes",
      "sessions",
      "transfer_endings",
      "transfer_progress",
      "users",
      "vault_pairing_codes",
      "vaults",
    ]);

    for (const table of names) {
      const cols = await db.prepare(`PRAGMA table_info(${table})`).all<{ name: string }>();
      for (const col of cols.results) {
        expect(col.name).not.toMatch(/sleep|hrv|heart|workout|weight|calorie|step|health/i);
      }
    }
  });
});
