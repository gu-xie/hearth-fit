import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createApp } from "../app";
import {
  createTestD1,
  linkPrimaryVault,
  makeEnv,
  makeOAuthClient,
  OWNER_IDENTITY,
  signInMobile,
  signInWeb,
} from "./testHelpers";

const FAKE_AI_KEY = "FAKE_TEST_GEMINI_KEY_CONTROL_PLANE_5555";

describe("AI provider key isolation from account control plane & D1 (#90)", () => {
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

  it("never exposes AI key routes and never persists AI key material in D1 across account/vault/device flows", async () => {
    const app = createApp({
      oauthClient: makeOAuthClient(OWNER_IDENTITY),
      now: () => Date.parse("2026-12-31T19:00:00.000Z"),
    });
    const env = makeEnv(db);
    const web = await signInWeb(app, env);
    expect(web.sessionCookieValue).toBeTruthy();
    const linked = await linkPrimaryVault(app, env, web.sessionCookieValue!);
    const mobile = await signInMobile(app, env, {
      deviceId: "iphone-ai-iso-1",
      platform: "ios",
    });

    // Control plane must NOT expose any AI key route (keys travel strictly over E2EE v2 to Mac vault).
    const getAiKeys = await app.request(
      "https://app.hearthfit.app/api/v1/ai-keys",
      { headers: { Authorization: `Bearer ${mobile.sessionToken}` } },
      env,
    );
    expect(getAiKeys.status).toBe(404);

    const postAiKey = await app.request(
      "https://app.hearthfit.app/api/v1/sync/ai-keys/gemini",
      {
        method: "POST",
        headers: {
          Authorization: `Bearer ${mobile.sessionToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ api_key: FAKE_AI_KEY }),
      },
      env,
    );
    expect(postAiKey.status).toBe(404);

    const primaryRes = await app.request(
      "https://app.hearthfit.app/api/v1/vaults/primary",
      { headers: { Authorization: `Bearer ${mobile.sessionToken}` } },
      env,
    );
    expect(primaryRes.status).toBe(200);
    const primaryText = await primaryRes.text();
    expect(primaryText).not.toContain(FAKE_AI_KEY);
    expect(primaryText).not.toContain("api_key");

    // Inspect every D1 table row to confirm zero AI key columns or values exist.
    const tables = [
      "users",
      "sessions",
      "mobile_auth_codes",
      "oauth_states",
      "vault_pairing_codes",
      "vaults",
      "phone_approval_requests",
      "account_devices",
    ];
    for (const table of tables) {
      const result = await db.prepare(`SELECT * FROM ${table}`).all();
      const serialized = JSON.stringify(result.results ?? []);
      expect(serialized).not.toContain(FAKE_AI_KEY);
      expect(serialized).not.toContain("api_key");
    }

    expect(linked.vaultId).toBeTruthy();
  });
});
