import { describe, expect, it } from "vitest";
import {
  base64ToBytes,
  bytesToBase64,
  constantTimeEqual,
  extractBearer,
} from "../tunnelProtocol";
import worker from "../index";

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

  it("enforces owner auth on dashboard APIs, relay token on /vault/connect, and allows phone sync", async () => {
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
      ASSETS: {
        fetch: async () => new Response("<html>spa</html>", { status: 200 }),
      } as unknown as Fetcher,
    };

    const unauthVault = await worker.fetch(
      new Request("https://pulsebridge.example/vault/connect"),
      fakeEnv,
    );
    expect(unauthVault.status).toBe(401);

    // Missing DASHBOARD_ACCESS_TOKEN MUST fail closed (503), even with arbitrary Authorization header
    const unconfigured = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/overview", {
        headers: { authorization: "Bearer arbitrary-token" },
      }),
      { ...fakeEnv, DASHBOARD_ACCESS_TOKEN: undefined },
    );
    expect(unconfigured.status).toBe(503);

    // Unauthenticated dashboard API request MUST be rejected at edge (401)
    const unauthOverview = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/overview"),
      fakeEnv,
    );
    expect(unauthOverview.status).toBe(401);

    // Authenticated owner dashboard request succeeds
    const authedOverview = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/overview", {
        headers: { "x-pulsebridge-owner-token": dashboardToken },
      }),
      fakeEnv,
    );
    expect(authedOverview.status).toBe(200);

    // Phone sync route forwards to Vault (where Vault enforces device token + v2 E2EE)
    const phoneSync = await worker.fetch(
      new Request("https://pulsebridge.example/api/v1/sync/push", { method: "POST" }),
      fakeEnv,
    );
    expect(phoneSync.status).toBe(200);

    const spaResp = await worker.fetch(new Request("https://pulsebridge.example/"), fakeEnv);
    expect(await spaResp.text()).toContain("spa");
    expect(stubFetchCalls).toEqual(["/api/v1/overview", "/api/v1/sync/push"]);
  });
});
