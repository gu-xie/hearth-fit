import { constantTimeEqual, extractBearer } from "./tunnelProtocol";
import { VaultRelayDO } from "./vaultRelay";

export { VaultRelayDO };

export interface Env {
  ASSETS: Fetcher;
  VAULT_RELAY: DurableObjectNamespace;
  VAULT_RELAY_TOKEN?: string;
  /** Optional edge-level owner bearer secret for remote dashboard access (Vault also independently enforces its own owner token). */
  DASHBOARD_ACCESS_TOKEN?: string;
}

const VAULT_SINGLETON_NAME = "primary-mac-mini-vault";

function withSecurityHeaders(resp: Response): Response {
  const headers = new Headers(resp.headers);
  headers.set("x-content-type-options", "nosniff");
  headers.set("referrer-policy", "no-referrer");
  return new Response(resp.body, {
    status: resp.status,
    statusText: resp.statusText,
    headers,
  });
}

function isPhoneSyncRoute(pathname: string): boolean {
  return (
    pathname.startsWith("/api/v1/sync/") ||
    pathname === "/api/v1/devices/pair/complete" ||
    /^\/api\/v1\/workouts\/[^/]+\/route$/.test(pathname)
  );
}

function isPublicHealthRoute(pathname: string): boolean {
  return pathname === "/healthz" || pathname === "/api/v1/healthz";
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const stub = env.VAULT_RELAY.get(env.VAULT_RELAY.idFromName(VAULT_SINGLETON_NAME));

    // 1. Authenticated Mac mini Vault outbound tunnel connect
    if (url.pathname === "/vault/connect") {
      const expected = env.VAULT_RELAY_TOKEN;
      if (!expected) {
        return withSecurityHeaders(
          new Response(
            JSON.stringify({ error: "VAULT_RELAY_TOKEN not configured", code: "misconfigured" }),
            { status: 503, headers: { "content-type": "application/json" } },
          ),
        );
      }
      const presented = extractBearer(request.headers.get("authorization"));
      if (!presented || !constantTimeEqual(presented, expected)) {
        return withSecurityHeaders(
          new Response(JSON.stringify({ error: "Invalid vault relay token", code: "unauthorized" }), {
            status: 401,
            headers: { "content-type": "application/json" },
          }),
        );
      }
      return stub.fetch(request);
    }

    // 2. Relay connection health status (no sensitive data)
    if (url.pathname === "/relay/status") {
      return withSecurityHeaders(await stub.fetch(request));
    }

    // 3. Public health & phone E2EE sync routes (Vault enforces device Bearer + v2 authenticated E2EE)
    if (isPublicHealthRoute(url.pathname) || isPhoneSyncRoute(url.pathname)) {
      return withSecurityHeaders(await stub.fetch(request));
    }

    // 4. Owner dashboard & admin API routes: fail closed unless DASHBOARD_ACCESS_TOKEN is configured and matched (C1)
    if (url.pathname.startsWith("/api/")) {
      const expectedEdgeToken = env.DASHBOARD_ACCESS_TOKEN;
      if (!expectedEdgeToken) {
        return withSecurityHeaders(
          new Response(
            JSON.stringify({
              error: "DASHBOARD_ACCESS_TOKEN not configured on relay worker",
              code: "misconfigured",
            }),
            { status: 503, headers: { "content-type": "application/json", "cache-control": "no-store" } },
          ),
        );
      }

      const presented = extractBearer(request.headers.get("authorization"));
      const ownerHeader = request.headers.get("x-pulsebridge-owner-token");
      const edgeMatch =
        (presented !== null && constantTimeEqual(presented, expectedEdgeToken)) ||
        (ownerHeader !== null && constantTimeEqual(ownerHeader, expectedEdgeToken));
      if (!edgeMatch) {
        return withSecurityHeaders(
          new Response(
            JSON.stringify({ error: "Owner authentication required", code: "owner_auth_required" }),
            { status: 401, headers: { "content-type": "application/json", "cache-control": "no-store" } },
          ),
        );
      }

      return withSecurityHeaders(await stub.fetch(request));
    }

    // 5. Static React 19 Dashboard SPA served from Cloudflare Static Assets
    return withSecurityHeaders(await env.ASSETS.fetch(request));
  },
};
