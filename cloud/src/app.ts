import { reportProgress, routePhone } from "./phoneRelay";
import { Hono, type MiddlewareHandler } from "hono";
import { defaultGoogleOAuthClient } from "./crypto";
import type { AppEnv } from "./routes/auth";
import {
  createAuthRouter,
  MOBILE_CODE_TTL_SECONDS,
  MOBILE_REDIRECT_URIS,
  OAUTH_SCOPES,
  publicBaseUrl,
  sessionTtlSeconds,
} from "./routes/auth";
import { APPROVAL_REQUEST_TTL_SECONDS, createDevicesRouter } from "./routes/devices";
import { createUiRouter } from "./routes/ui";
import { createVaultsRouter } from "./routes/vaults";
import { csrfOriginMiddleware, noStoreApiMiddleware, securityHeadersMiddleware } from "./security";
import type { AccountControlPlaneStore } from "./store";
import { D1AccountStore } from "./store";
import type { ClockFn, GoogleOAuthClient } from "./types";

export const ACCOUNT_CONTROL_PLANE_VERSION = "0.1.0";

export interface CreateAppOptions {
  /** Optional store override for tests (defaults to D1AccountStore backed by `env.DB`). */
  store?: AccountControlPlaneStore;
  /** Optional Google OAuth code-exchange/ID-token verifier override for tests. */
  oauthClient?: GoogleOAuthClient;
  /** Optional deterministic clock override for expiry tests. */
  now?: ClockFn;
}

export function createApp(options: CreateAppOptions = {}) {
  const app = new Hono<AppEnv>();
  const oauthClient = options.oauthClient ?? defaultGoogleOAuthClient;
  const nowFn: ClockFn = options.now ?? (() => Date.now());

  app.use("*", securityHeadersMiddleware);
  app.use("*", async (c, next) => {
    if (c.env?.PUBLIC_URL?.startsWith("https://") && !c.req.url.startsWith("https://")) {
      c.header("Cache-Control", "no-store");
      return c.json({ code: "https_required" }, 403);
    }
    return next();
  });
  app.use("/api/v1/*", noStoreApiMiddleware);
  app.use("/api/v1/*", csrfOriginMiddleware);

  const bindRuntime: MiddlewareHandler<AppEnv> = async (c, next) => {
    c.set("now", nowFn);
    if (options.store) {
      c.set("store", options.store);
      return next();
    }
    if (!c.env?.DB) {
      return c.json(
        { error: "account database is not configured", code: "db_unconfigured" },
        503,
      );
    }
    c.set("store", new D1AccountStore(c.env.DB));
    return next();
  };

  app.get("/healthz", async (c) => {
    const publicUrl = publicBaseUrl(c.env);
    const store = options.store ?? (c.env?.DB ? new D1AccountStore(c.env.DB) : null);
    if (!store) {
      return c.json(
        {
          status: "error" as const,
          service: "hearth-fit-account" as const,
          version: ACCOUNT_CONTROL_PLANE_VERSION,
          public_url: publicUrl,
          db: "unconfigured" as const,
        },
        503,
      );
    }
    try {
      await store.probe();
      return c.json({
        status: "ok" as const,
        service: "hearth-fit-account" as const,
        version: ACCOUNT_CONTROL_PLANE_VERSION,
        public_url: publicUrl,
        db: "ok" as const,
      });
    } catch (err) {
      return c.json(
        {
          status: "error" as const,
          service: "hearth-fit-account" as const,
          version: ACCOUNT_CONTROL_PLANE_VERSION,
          public_url: publicUrl,
          db: "error" as const,
          error: err instanceof Error ? err.message : "database probe failed",
        },
        503,
      );
    }
  });

  app.get("/api/v1/meta", (c) => {
    const publicUrl = publicBaseUrl(c.env);
    const ttlDays = Math.round(sessionTtlSeconds(c.env) / (24 * 60 * 60));
    c.header("Cache-Control", "public, max-age=300, s-maxage=300");
    return c.json({
      name: "Hearth Fit Account" as const,
      version: ACCOUNT_CONTROL_PLANE_VERSION,
      public_url: publicUrl,
      auth_mode: "google_oauth" as const,
      single_account: true as const,
      oauth_scopes: [...OAUTH_SCOPES],
      mobile_redirect_uris: [...MOBILE_REDIRECT_URIS],
      session_ttl_days: ttlDays,
      mobile_code_ttl_seconds: MOBILE_CODE_TTL_SECONDS,
      vault_pair_code_ttl_seconds: 0,
      approval_request_ttl_seconds: APPROVAL_REQUEST_TTL_SECONDS,
    });
  });

  // Never accept an old QR link or let the static asset fallback serve a claim page.
  for (const path of ["/vault/pair/*", "/api/v1/vaults/pair/*", "/api/v1/devices/pair/*"]) {
    app.all(path, (c) => {
      c.header("Cache-Control", "no-store");
      return c.json({
        code: "manual_pairing_retired",
        error: "Sign in with the same Google account on your phone and Mac to link automatically.",
      }, 410);
    });
  }

  app.get("/phone/history-progress", bindRuntime, reportProgress);
  app.post("/phone/history-progress", bindRuntime, reportProgress);
  app.all("/phone/*", bindRuntime, routePhone);
  app.use("/api/v1/auth/*", bindRuntime);
  app.use("/api/v1/vaults", bindRuntime);
  app.use("/api/v1/vaults/*", bindRuntime);
  app.use("/api/v1/devices", bindRuntime);
  app.use("/api/v1/devices/*", bindRuntime);

  app.route("/api/v1/auth", createAuthRouter(oauthClient));
  app.route("/api/v1/vaults", createVaultsRouter());
  app.route("/api/v1/devices", createDevicesRouter());

  app.all("/api/v1/*", (c) => {
    return c.json({ error: "API endpoint not found", code: "not_found" }, 404);
  });

  app.route("/", createUiRouter());

  app.all("*", async (c) => {
    if (c.env?.ASSETS) {
      return c.env.ASSETS.fetch(c.req.raw);
    }
    return c.text("Not Found", 404);
  });

  return app;
}
