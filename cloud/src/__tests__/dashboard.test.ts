import { JSDOM } from "jsdom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp } from "../app";
import { VAULT_ONLINE_WINDOW_MS } from "../store";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInMobile, signInWeb } from "./testHelpers";

const path = "/api/v1/vaults/dashboard";
const origin = "https://app.hearthfit.app";

describe("web entry (#84, criterion 30)", () => {
  let fixture: Awaited<ReturnType<typeof createTestD1>>;
  let dom: JSDOM;
  let now: number;
  const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY), now: () => now });
  const requests: string[] = [];

  beforeEach(async () => {
    fixture = await createTestD1();
    now = Date.now();
    requests.length = 0;
  });

  afterEach(async () => {
    dom?.window.close();
    await fixture.dispose();
  });

  // Execute the actual external scripts with no network access. Only dispatch to
  // this in-process Worker and Miniflare D1. Advance the UI timer independently.
  async function visit(cookie = "", query = "") {
    const env = makeEnv(fixture.db);
    const get = (url: string) => app.request(origin + url, { headers: { cookie } }, env);
    dom = new JSDOM(await (await get("/")).text(), { url: origin + "/" + query, runScripts: "outside-only" });
    const { window } = dom;
    let retry: (() => void) | undefined;
    window.fetch = async (url, options) => {
      requests.push((options?.method ?? "GET") + " " + url);
      return get(String(url)) as unknown as ReturnType<typeof window.fetch>;
    };
    const timer = window.setTimeout.bind(window);
    window.setTimeout = ((fn: () => void, ms: number) => {
      if (ms === 5000 || ms === 1000) { retry = fn; return 0; }
      return timer(fn, ms);
    }) as typeof window.setTimeout;
    for (const script of window.document.querySelectorAll("script[src]")) {
      window.eval(await (await get(script.getAttribute("src")!)).text());
    }
    const root = window.document.getElementById("app")!;
    await vi.waitFor(() => expect(root.querySelector("h1")).toBeTruthy());
    return { root, poll: () => retry!() };
  }

  it("rejects anonymous reads and writes and excludes private vault and session fields", async () => {
    const env = makeEnv(fixture.db);
    expect((await app.request(origin + path, {}, env)).status).toBe(401);
    const web = await signInWeb(app, env);
    await linkPrimaryVault(app, env, web.sessionCookieValue!);
    const mobile = await signInMobile(app, env);
    const denied = await app.request(origin + path, {
      headers: { authorization: "Bearer " + mobile.sessionToken },
    }, env);
    expect(denied.status).toBe(403);
    const headers = { cookie: web.sessionCookieHeader!, origin };
    const res = await app.request(origin + path + "?vault_id=ignored", { headers }, env);
    expect(res.headers.get("cache-control")).toContain("no-store");
    expect(await res.json()).toEqual({
      state: "online", name: "Mac mini", lastSeen: new Date(now).toISOString(), phones: [],
    });
    expect((await app.request(origin + path, { method: "POST", headers }, env)).status).toBe(404);
  });

  it("offers one sign-in action, explains rejection and never echoes the query", async () => {
    const { root } = await visit("", "?auth_error=account_not_allowed");
    expect(root.textContent).toContain("different account");
    expect(root.textContent).not.toContain("account_not_allowed");
    const links = root.querySelectorAll("a");
    expect(links).toHaveLength(1);
    expect(links[0].textContent).toBe("Continue with Google");
    expect(links[0].getAttribute("href")).toBe("/api/v1/auth/google/start");
  });

  it.each(["light", "dark"])("opens the read-only dashboard after OAuth without pairing or approval in %s", async (theme) => {
    const env = makeEnv(fixture.db);
    const owner = await signInWeb(app, env);
    await linkPrimaryVault(app, env, owner.sessionCookieValue!, { deviceName: "Test <Mac>" });
    for (const phone of ["Connected", "Revoked"]) {
      await fixture.db.prepare(
        `INSERT INTO account_devices
          (id, user_id, vault_id, device_id, ecosystem, display_name, device_pubkey_x25519,
           enrollment_mode, created_at, revoked_at)
         SELECT ?, user_id, id, ?, 'ios', ?, ?, 'account_approved', created_at, ?
         FROM vaults WHERE is_primary = 1`,
      ).bind(phone, phone, phone, phone, phone === "Revoked" ? new Date(now).toISOString() : null).run();
    }
    const browser = await signInWeb(app, env);
    expect(browser.callbackRes.headers.get("location")).toBe(origin + "/");
    const { root } = await visit(browser.sessionCookieHeader!);
    dom.window.document.querySelector<HTMLButtonElement>('[data-appearance-option="' + theme + '"]')!.click();
    expect(dom.window.document.documentElement.dataset.theme).toBe(theme);
    expect(root.textContent).toContain("Vault dashboard");
    expect(root.textContent).toContain("Read-only");
    expect(root.textContent).toContain("Test <Mac>");
    expect(root.textContent).toContain("Connected");
    expect(root.textContent).not.toContain("Revoked");
    expect(root.querySelector("mac, button, input")).toBeNull();
    expect(requests).toEqual(["GET " + path]);
  });

  it("explains linking and phone-only data, then detects an offline vault and retries to online", async () => {
    const env = makeEnv(fixture.db);
    const web = await signInWeb(app, env);
    const { root, poll } = await visit(web.sessionCookieHeader!);
    expect(root.textContent).toContain("Open Hearth Fit Vault");
    expect(root.querySelector<HTMLAnchorElement>('a[href$=".dmg"]')?.href).toBe(
      "https://github.com/gu-xie/hearth-fit/releases/download/vault-v0.2.5/Hearth-Fit-Vault-0.2.5-build8-arm64.dmg",
    );
    expect(root.textContent).toContain("offline phone isn’t visible");
    const vault = await linkPrimaryVault(app, env, web.sessionCookieValue!);
    now += VAULT_ONLINE_WINDOW_MS + 1;
    poll();
    await vi.waitFor(() => expect(root.textContent).toContain("Connecting to your Mac vault"));
    expect(root.textContent).not.toContain("Read-only");
    const heartbeat = await app.request(origin + "/api/v1/vaults/self/heartbeat", {
      method: "POST", headers: { authorization: "Bearer " + vault.vaultToken }, body: "{}",
    }, env);
    expect(heartbeat.status).toBe(200);
    poll();
    await vi.waitFor(() => expect(root.textContent).toContain("Vault dashboard"));
    expect(requests).toEqual(Array(3).fill("GET " + path));
  });
});
