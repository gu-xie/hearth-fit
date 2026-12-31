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
const E2EE_CONTENT_TYPE = "application/vnd.pulsebridge.e2ee+json";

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

function jsonError(status: number, code: string, error: string): Response {
  return withSecurityHeaders(
    new Response(JSON.stringify({ error, code }), {
      status,
      headers: {
        "content-type": "application/json",
        "cache-control": "no-store",
      },
    }),
  );
}

function isE2eeContentType(contentType: string | null): boolean {
  if (!contentType) return false;
  const mediaType = contentType.split(";", 1)[0].trim().toLowerCase();
  return mediaType === E2EE_CONTENT_TYPE;
}

/**
 * Canonical phone-feed routes (/api/v1/sync/canonical/feed, /trends, /triage,
 * /triage/conflicts/:id/resolve, /health) are strictly end-to-end encrypted
 * phone sync tunnel endpoints and must never ride the dashboard path.
 */
export function isCanonicalSyncRoute(pathname: string): boolean {
  const normalized = pathname.toLowerCase();
  return (
    normalized === "/api/v1/sync/canonical/feed" ||
    normalized === "/api/v1/sync/canonical/trends" ||
    normalized === "/api/v1/sync/canonical/triage" ||
    normalized === "/api/v1/sync/canonical/health" ||
    /^\/api\/v1\/sync\/canonical\/triage\/conflicts\/[^/]+\/resolve$/.test(normalized) ||
    normalized === "/api/v1/sync/canonical" ||
    normalized.startsWith("/api/v1/sync/canonical/")
  );
}

/**
 * Explicitly blocks any attempt to access canonical feed data under the
 * Cloudflare dashboard/owner API namespace (/api/v1/canonical* or
 * /api/v1/dashboard/canonical*).
 */
export function isForbiddenDashboardCanonicalRoute(pathname: string): boolean {
  const normalized = pathname.toLowerCase();
  return (
    normalized.startsWith("/api/v1/canonical") ||
    normalized.startsWith("/api/v1/dashboard/canonical")
  );
}

export function isPhoneSyncRoute(pathname: string): boolean {
  if (isForbiddenDashboardCanonicalRoute(pathname)) {
    return false;
  }
  return (
    isCanonicalSyncRoute(pathname) ||
    pathname.startsWith("/api/v1/sync/") ||
    pathname === "/api/v1/devices/pair/complete" ||
    /^\/api\/v1\/workouts\/[^/]+\/route$/.test(pathname)
  );
}

function isPublicHealthRoute(pathname: string): boolean {
  return pathname === "/healthz" || pathname === "/api/v1/healthz";
}

function enforceCanonicalSyncGuard(request: Request, env: Env): Response | null {
  if (request.headers.has("x-pulsebridge-owner-token")) {
    return jsonError(
      403,
      "dashboard_path_forbidden",
      "Canonical feed cannot use dashboard owner authentication",
    );
  }

  const deviceBearer = extractBearer(request.headers.get("authorization"));
  if (!deviceBearer) {
    return jsonError(
      401,
      "device_auth_required",
      "Device Bearer authentication required for canonical feed",
    );
  }

  if (env.DASHBOARD_ACCESS_TOKEN && constantTimeEqual(deviceBearer, env.DASHBOARD_ACCESS_TOKEN)) {
    return jsonError(
      403,
      "dashboard_path_forbidden",
      "Dashboard access token cannot be used on the canonical feed path",
    );
  }

  const method = request.method.toUpperCase();
  if (
    (method === "POST" || method === "PUT" || method === "PATCH") &&
    !isE2eeContentType(request.headers.get("content-type"))
  ) {
    return jsonError(
      415,
      "e2ee_required",
      "Authenticated v2 E2EE envelope (application/vnd.pulsebridge.e2ee+json) is required",
    );
  }

  return null;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const stub = env.VAULT_RELAY.get(env.VAULT_RELAY.idFromName(VAULT_SINGLETON_NAME));

    let decodedPathname = url.pathname;
    try {
      decodedPathname = decodeURIComponent(url.pathname);
    } catch {
      return jsonError(400, "bad_request", "Malformed request path");
    }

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

    // 2.5 Hard block: canonical feed can never be routed through the dashboard API path
    if (
      isForbiddenDashboardCanonicalRoute(url.pathname) ||
      isForbiddenDashboardCanonicalRoute(decodedPathname)
    ) {
      return jsonError(
        403,
        "dashboard_path_forbidden",
        "Canonical feed is only available over the end-to-end encrypted phone sync path",
      );
    }

    // 3. Public health & phone E2EE sync routes (Vault enforces device Bearer + v2 authenticated E2EE)
    if (isPublicHealthRoute(url.pathname) || isPhoneSyncRoute(url.pathname)) {
      if (isCanonicalSyncRoute(url.pathname) || isCanonicalSyncRoute(decodedPathname)) {
        const guardFailure = enforceCanonicalSyncGuard(request, env);
        if (guardFailure) {
          return guardFailure;
        }
      }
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
