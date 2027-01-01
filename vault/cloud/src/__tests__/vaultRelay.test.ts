import { describe, expect, it } from "vitest";
import {
  base64ToBytes,
  bytesToBase64,
  constantTimeEqual,
  extractBearer,
} from "../tunnelProtocol";
import worker, {
  isCanonicalSyncRoute,
  isForbiddenDashboardCanonicalRoute,
  isPhoneSyncRoute,
  type Env,
} from "../index";

function createTestEnv(overrides: Partial<Env> = {}) {
  const stubFetchCalls: Array<{ method: string; pathname: string }> = [];
  const relayToken = `relay-${crypto.randomUUID()}`;
  const dashboardToken = `owner-${crypto.randomUUID()}`;
  const env: Env = {
    VAULT_RELAY_TOKEN: relayToken,
    DASHBOARD_ACCESS_TOKEN: dashboardToken,
    VAULT_RELAY: {
      idFromName: (name: string) => name as unknown as DurableObjectId,
      get: () =>
        ({
          fetch: async (req: Request) => {
            stubFetchCalls.push({ method: req.method, pathname: new URL(req.url).pathname });
            return new Response(JSON.stringify({ ok: true, vaulted: true }), {
              status: 200,
              headers: { "content-type": "application/json" },
            });
          },
        }) as unknown as DurableObjectStub,
    } as unknown as DurableObjectNamespace,
    ...overrides,
  };
  return { env, stubFetchCalls, relayToken, dashboardToken };
}

describe("PulseBridge Cloudflare Relay", () => {
  it("validates bearer tokens in constant time and roundtrips base64 frames", () => {
    expect(constantTimeEqual("secret-token-123", "secret-token-123")).toBe(true);
    expect(constantTimeEqual("secret-token-123", "secret-token-124")).toBe(false);
    expect(constantTimeEqual("", "")).toBe(false);
    expect(extractBearer("Bearer abc123")).toBe("abc123");
    expect(extractBearer("Basic xyz")).toBeNull();

    const sample = new TextEncoder().encode(JSON.stringify({ steps: 11420, ok: true }));
    const encoded = bytesToBase64(sample);
    const decoded = new TextDecoder().decode(base64ToBytes(encoded));
    expect(JSON.parse(decoded)).toEqual({ steps: 11420, ok: true });
  });

  it("refuses remote dashboard access, requires a relay token on /vault/connect, and allows phone sync", async () => {
    const stubFetchCalls: string[] = [];
    const relayToken = `relay-${crypto.randomUUID()}`;
    const dashboardToken = `owner-${crypto.randomUUID()}`;
    const fakeEnv = {
      VAULT_RELAY_TOKEN: relayToken,
      DASHBOARD_ACCESS_TOKEN: dashboardToken,
      VAULT_RELAY: {
        idFromName: (name: string) => name as unknown as DurableObjectId,
        get: () =>
          ({
            fetch: async (req: Request) => {
              stubFetchCalls.push(new URL(req.url).pathname);
              return new Response(JSON.stringify({ ok: true, vaulted: true }), {
                status: 200,
                headers: { "content-type": "application/json" },
              });
            },
          }) as unknown as DurableObjectStub,
      } as unknown as DurableObjectNamespace,
    };

    const unauthVault = await worker.fetch(
      new Request("https://pulsebridge.example/vault/connect"),
      fakeEnv,
    );
    expect(unauthVault.status).toBe(401);

    const unconfigured = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/overview", {
        headers: { authorization: "Bearer arbitrary-token" },
      }),
      { ...fakeEnv, DASHBOARD_ACCESS_TOKEN: undefined },
    );
    expect(unconfigured.status).toBe(403);

    const unauthOverview = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/overview"),
      fakeEnv,
    );
    expect(unauthOverview.status).toBe(403);

    const authedOverview = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/overview", {
        headers: { "x-pulsebridge-owner-token": dashboardToken },
      }),
      fakeEnv,
    );
    expect(authedOverview.status).toBe(403);

    // Phone sync route forwards to Vault (where Vault enforces device token + v2 E2EE)
    const phoneSync = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/push", { method: "POST" }),
      fakeEnv,
    );
    expect(phoneSync.status).toBe(200);

    const spaResp = await worker.fetch(new Request("https://pulsebridge.example/"), fakeEnv);
    expect(spaResp.status).toBe(403);
    expect(stubFetchCalls).toEqual(["/api/v1/sync/push"]);
  });

  it("never forwards manual pairing to a legacy vault", async () => {
    const { env, stubFetchCalls } = createTestEnv();
    for (const path of [
      "/api/v1/devices/pair/init", "/api/v1/devices/pair/complete", "/api/v1/vaults/pair/init",
      "/vault/pair?code=ABCD-2345", "/vault/pair/claim",
    ]) {
      expect(isPhoneSyncRoute(path)).toBe(false);
      const response = await worker.fetch(new Request("https://pulsebridge.example" + path, { method: "POST" }), env);
      expect(response.status).toBe(410);
      expect(await response.json()).toEqual({ code: "manual_pairing_retired", error: expect.stringContaining("Google") });
    }
    expect(stubFetchCalls).toEqual([]);
  });

  it("classifies canonical feed endpoints strictly under the phone E2EE sync path", () => {
    const canonicalPaths = [
      "/api/v1/sync/canonical/feed",
      "/api/v1/sync/canonical/trends",
      "/api/v1/sync/canonical/triage",
      "/api/v1/sync/canonical/triage/conflicts/conflict-42/resolve",
      "/api/v1/sync/canonical/health",
      "/api/v1/sync/canonical/health/sleep",
      "/api/v1/sync/canonical/health/hrv",
      "/api/v1/sync/canonical/health/rhr",
      "/api/v1/sync/canonical/debug/health-inventory",
    ];
    for (const path of canonicalPaths) {
      expect(isCanonicalSyncRoute(path)).toBe(true);
      expect(isPhoneSyncRoute(path)).toBe(true);
      expect(isForbiddenDashboardCanonicalRoute(path)).toBe(false);
    }

    const forbiddenDashboardPaths = [
      "/api/v1/canonical/feed",
      "/api/v1/canonical/trends",
      "/api/v1/canonical/triage",
      "/api/v1/canonical/health",
      "/api/v1/dashboard/canonical/feed",
      "/api/v1/dashboard/canonical/trends",
      "/api/v1/dashboard/canonical/triage",
    ];
    for (const path of forbiddenDashboardPaths) {
      expect(isCanonicalSyncRoute(path)).toBe(false);
      expect(isPhoneSyncRoute(path)).toBe(false);
      expect(isForbiddenDashboardCanonicalRoute(path)).toBe(true);
    }
  });

  it("forwards canonical feed GET and E2EE POST requests over phone sync without requiring DASHBOARD_ACCESS_TOKEN", async () => {
    const { env, stubFetchCalls } = createTestEnv({ DASHBOARD_ACCESS_TOKEN: undefined });
    const deviceAuth = `Bearer device-${crypto.randomUUID()}`;
    const e2eeEnvelope = JSON.stringify({
      version: 2,
      device_id: "phone-a",
      ephemeral_pubkey_b64: "AAAA",
      nonce_b64: "BBBB",
      ciphertext_b64: "CCCC",
    });

    const feedResp = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/feed?since_rev=0", {
        method: "GET",
        headers: { authorization: deviceAuth },
      }),
      env,
    );
    expect(feedResp.status).toBe(200);

    const trendsResp = await worker.fetch(
      new Request(
        "https://pulsebridge.example/api/v1/sync/canonical/trends?from=2026-10-02&through=2026-12-30",
        {
          method: "GET",
          headers: { authorization: deviceAuth },
        },
      ),
      env,
    );
    expect(trendsResp.status).toBe(200);

    const triageResp = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/triage", {
        method: "POST",
        headers: {
          authorization: deviceAuth,
          "content-type": "application/vnd.pulsebridge.e2ee+json",
        },
        body: e2eeEnvelope,
      }),
      env,
    );
    expect(triageResp.status).toBe(200);

    const resolveResp = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/triage/conflicts/c-1/resolve", {
        method: "POST",
        headers: {
          authorization: deviceAuth,
          "content-type": "application/vnd.pulsebridge.e2ee+json; charset=utf-8",
        },
        body: e2eeEnvelope,
      }),
      env,
    );
    expect(resolveResp.status).toBe(200);

    const healthResp = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/health", {
        method: "POST",
        headers: {
          authorization: deviceAuth,
          "content-type": "application/vnd.pulsebridge.e2ee+json",
        },
        body: e2eeEnvelope,
      }),
      env,
    );
    expect(healthResp.status).toBe(200);

    for (const extraGet of [
      "/api/v1/sync/canonical/health/sleep?days=7",
      "/api/v1/sync/canonical/health/hrv?days=7",
      "/api/v1/sync/canonical/health/rhr?days=7",
      "/api/v1/sync/canonical/debug/health-inventory",
    ]) {
      const resp = await worker.fetch(
        new Request(`https://pulsebridge.example${extraGet}`, {
          method: "GET",
          headers: { authorization: deviceAuth },
        }),
        env,
      );
      expect(resp.status).toBe(200);
    }

    expect(stubFetchCalls).toEqual([
      { method: "GET", pathname: "/api/v1/sync/canonical/feed" },
      { method: "GET", pathname: "/api/v1/sync/canonical/trends" },
      { method: "POST", pathname: "/api/v1/sync/canonical/triage" },
      { method: "POST", pathname: "/api/v1/sync/canonical/triage/conflicts/c-1/resolve" },
      { method: "POST", pathname: "/api/v1/sync/canonical/health" },
      { method: "GET", pathname: "/api/v1/sync/canonical/health/sleep" },
      { method: "GET", pathname: "/api/v1/sync/canonical/health/hrv" },
      { method: "GET", pathname: "/api/v1/sync/canonical/health/rhr" },
      { method: "GET", pathname: "/api/v1/sync/canonical/debug/health-inventory" },
    ]);
  });

  it("rejects plaintext POSTs to /api/v1/sync/canonical/* with 415 e2ee_required at the relay edge", async () => {
    const { env, stubFetchCalls } = createTestEnv();
    const deviceAuth = `Bearer device-${crypto.randomUUID()}`;

    for (const [pathname, contentType] of [
      ["/api/v1/sync/canonical/triage", "application/json"],
      ["/api/v1/sync/canonical/triage/conflicts/c-7/resolve", "application/json"],
      ["/api/v1/sync/canonical/health", "text/plain"],
      ["/api/v1/sync/canonical/triage", ""],
    ] as const) {
      const headers: Record<string, string> = { authorization: deviceAuth };
      if (contentType) {
        headers["content-type"] = contentType;
      }
      const resp = await worker.fetch(
        new Request(`https://pulsebridge.example${pathname}`, {
          method: "POST",
          headers,
          body: JSON.stringify({ plaintext: true }),
        }),
        env,
      );
      expect(resp.status).toBe(415);
      expect(resp.headers.get("cache-control")).toBe("no-store");
      expect(await resp.json()).toMatchObject({ code: "e2ee_required" });
    }

    expect(stubFetchCalls).toEqual([]);
  });

  it("rejects missing device Bearer auth (401) and owner-token or dashboard-token auth (403) on /api/v1/sync/canonical/*", async () => {
    const { env, stubFetchCalls, dashboardToken } = createTestEnv();
    const deviceAuth = `Bearer device-${crypto.randomUUID()}`;

    // Missing Authorization header -> 401 device_auth_required
    const noAuthFeed = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/feed"),
      env,
    );
    expect(noAuthFeed.status).toBe(401);
    expect(await noAuthFeed.json()).toMatchObject({ code: "device_auth_required" });

    // Non-Bearer Authorization header -> 401 device_auth_required
    const basicAuthTriage = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/triage", {
        method: "POST",
        headers: {
          authorization: "Basic dXNlcjpwYXNz",
          "content-type": "application/vnd.pulsebridge.e2ee+json",
        },
        body: "{}",
      }),
      env,
    );
    expect(basicAuthTriage.status).toBe(401);
    expect(await basicAuthTriage.json()).toMatchObject({ code: "device_auth_required" });

    // Owner header on canonical feed (even alongside device Bearer + E2EE) -> 403 dashboard_path_forbidden
    const ownerOnFeed = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/feed", {
        headers: {
          authorization: deviceAuth,
          "x-pulsebridge-owner-token": dashboardToken,
        },
      }),
      env,
    );
    expect(ownerOnFeed.status).toBe(403);
    expect(await ownerOnFeed.json()).toMatchObject({ code: "dashboard_path_forbidden" });

    const ownerOnTriage = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/triage", {
        method: "POST",
        headers: {
          authorization: deviceAuth,
          "x-pulsebridge-owner-token": dashboardToken,
          "content-type": "application/vnd.pulsebridge.e2ee+json",
        },
        body: "{}",
      }),
      env,
    );
    expect(ownerOnTriage.status).toBe(403);
    expect(await ownerOnTriage.json()).toMatchObject({ code: "dashboard_path_forbidden" });

    // Reusing DASHBOARD_ACCESS_TOKEN as Bearer on canonical feed -> 403 dashboard_path_forbidden
    const dashboardBearerOnFeed = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/canonical/feed", {
        headers: { authorization: `Bearer ${dashboardToken}` },
      }),
      env,
    );
    expect(dashboardBearerOnFeed.status).toBe(403);
    expect(await dashboardBearerOnFeed.json()).toMatchObject({ code: "dashboard_path_forbidden" });

    expect(stubFetchCalls).toEqual([]);
  });

  it("blocks /api/v1/canonical* and /api/v1/dashboard/canonical* so canonical feed never rides the dashboard path", async () => {
    const { env, stubFetchCalls, dashboardToken } = createTestEnv();

    const blockedPaths = [
      "/api/v1/canonical/feed",
      "/api/v1/canonical/triage",
      "/api/v1/dashboard/canonical/feed",
      "/api/v1/dashboard/canonical/health",
      "/api/v1/%63anonical/feed",
    ];

    for (const path of blockedPaths) {
      // Blocked even with a valid owner dashboard token
      const withOwnerToken = await worker.fetch(
        new Request(`https://pulsebridge.example${path}`, {
          headers: { "x-pulsebridge-owner-token": dashboardToken },
        }),
        env,
      );
      expect(withOwnerToken.status).toBe(403);
      expect(withOwnerToken.headers.get("cache-control")).toBe("no-store");
      expect(await withOwnerToken.json()).toMatchObject({ code: "dashboard_path_forbidden" });

      // Blocked when DASHBOARD_ACCESS_TOKEN is unconfigured as well
      const withoutConfig = await worker.fetch(
        new Request(`https://pulsebridge.example${path}`, {
          headers: { authorization: "Bearer some-device-token" },
        }),
        { ...env, DASHBOARD_ACCESS_TOKEN: undefined },
      );
      expect(withoutConfig.status).toBe(403);
      expect(await withoutConfig.json()).toMatchObject({ code: "dashboard_path_forbidden" });
    }

    expect(stubFetchCalls).toEqual([]);
  });
});
