import type { MiddlewareHandler } from "hono";
import type { Env } from "./types";

export const STRICT_CSP =
  "default-src 'self'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data: https://lh3.googleusercontent.com; connect-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'";

interface OriginTriple {
  scheme: string;
  host: string;
  port: number;
}

function defaultPort(scheme: string): number | null {
  if (scheme === "https") return 443;
  if (scheme === "http") return 80;
  return null;
}

export function urlToOriginTriple(raw: string, allowPath: boolean): OriginTriple | null {
  const trimmed = raw.trim();
  if (!trimmed || trimmed.toLowerCase() === "null") {
    return null;
  }
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return null;
  }
  const scheme = parsed.protocol.replace(/:$/, "").toLowerCase();
  if (scheme !== "http" && scheme !== "https") {
    return null;
  }
  if (parsed.username || parsed.password) {
    return null;
  }
  if (!allowPath && (parsed.pathname !== "/" || parsed.search || parsed.hash)) {
    return null;
  }
  const host = parsed.hostname.toLowerCase();
  if (!host) {
    return null;
  }
  const port = parsed.port ? Number(parsed.port) : defaultPort(scheme);
  if (!port || !Number.isInteger(port) || port <= 0 || port > 65535) {
    return null;
  }
  return { scheme, host, port };
}

function sameOrigin(a: OriginTriple | null, b: OriginTriple | null): boolean {
  if (!a || !b) return false;
  return a.scheme === b.scheme && a.host === b.host && a.port === b.port;
}

function inferRequestScheme(req: Request): "http" | "https" {
  try {
    const u = new URL(req.url);
    if (u.protocol === "https:") return "https";
    if (u.protocol === "http:") return "http";
  } catch {
    // Fall through to header inspection.
  }
  const forwarded = req.headers.get("x-forwarded-proto")?.split(",")[0]?.trim().toLowerCase();
  if (forwarded === "https") return "https";
  return "http";
}

function parseHostOrigin(req: Request, scheme: "http" | "https"): OriginTriple | null {
  const hostHeader = req.headers.get("host")?.trim();
  if (!hostHeader) {
    return urlToOriginTriple(req.url, true);
  }
  if (/[@/\\?#\s,]/.test(hostHeader)) {
    return null;
  }
  return urlToOriginTriple(`${scheme}://${hostHeader}`, false);
}

const MUTATING_METHODS = new Set(["POST", "PATCH", "PUT", "DELETE"]);

export const securityHeadersMiddleware: MiddlewareHandler<{ Bindings: Env }> = async (
  c,
  next,
) => {
  await next();
  if (c.res.status === 101) return;
  c.header("Content-Security-Policy", STRICT_CSP);
  c.header("X-Content-Type-Options", "nosniff");
  c.header("X-Frame-Options", "DENY");
  c.header("Referrer-Policy", "strict-origin-when-cross-origin");
};

export const noStoreApiMiddleware: MiddlewareHandler<{ Bindings: Env }> = async (c, next) => {
  await next();
  if (c.res.status === 101) return;
  if (c.req.path !== "/api/v1/meta") {
    c.header("Cache-Control", "no-store");
  }
};

/**
 * Same-origin CSRF protection for mutating `/api/v1/*` requests.
 * Matches the browser `Origin` header against the request's `Host` or configured `PUBLIC_URL`.
 * Also blocks cross-site browser requests that rely on cookies (`Sec-Fetch-Site: cross-site`).
 */
export const csrfOriginMiddleware: MiddlewareHandler<{ Bindings: Env }> = async (c, next) => {
  if (!MUTATING_METHODS.has(c.req.method.toUpperCase())) {
    return next();
  }

  const originHeader = c.req.header("origin");
  if (originHeader !== undefined) {
    if (originHeader.includes(",")) {
      return c.json(
        {
          error: "cross-origin request rejected: multiple Origin headers",
          code: "csrf_origin_rejected",
        },
        403,
      );
    }

    const origin = urlToOriginTriple(originHeader, false);
    if (!origin) {
      return c.json(
        {
          error: "cross-origin request rejected: disallowed Origin",
          code: "csrf_origin_rejected",
        },
        403,
      );
    }

    const scheme = inferRequestScheme(c.req.raw);
    const hostOrigin = parseHostOrigin(c.req.raw, scheme);
    const publicOrigin = c.env?.PUBLIC_URL ? urlToOriginTriple(c.env.PUBLIC_URL, true) : null;

    if (!sameOrigin(origin, hostOrigin) && !sameOrigin(origin, publicOrigin)) {
      return c.json(
        {
          error: "cross-origin request rejected by CSRF protection",
          code: "csrf_origin_rejected",
        },
        403,
      );
    }
    return next();
  }

  // Native bearer clients can omit Origin. Browser mutations must supply it.
  const secFetchSite = c.req.header("sec-fetch-site")?.trim().toLowerCase();
  const hasBearer = Boolean(c.req.header("authorization"));
  if (c.req.header("cookie") || (!hasBearer && secFetchSite === "cross-site")) {
    return c.json(
      {
        error: "cross-site cookie request rejected by CSRF protection",
        code: "csrf_origin_rejected",
      },
      403,
    );
  }

  return next();
};
