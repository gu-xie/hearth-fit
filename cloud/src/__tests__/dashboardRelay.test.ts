import analyticsCases from "../../../vault/contracts/analytics-v2.json";
import { analyticsHeader } from "../analyticsReport";
import { buildSync } from "esbuild";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createApp } from "../app";
import { syntheticSleep } from "./syntheticSleep";
import { syntheticDashboard } from "./syntheticDashboard";
import { STRICT_CSP } from "../security";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInWeb } from "./testHelpers";

const origin = "https://app.hearthfit.app";
const api = origin + "/api/v1/";
const path = api + "vaults/dashboard";
const connect = api + "vaults/self/web";
const script = buildSync({
  entryPoints: ["src/index.ts"], bundle: true, write: false, format: "esm", target: "es2022",
}).outputFiles[0].text;

describe("account Worker and live read-only relay", () => {
  let fixture: Awaited<ReturnType<typeof createTestD1>>;
  let cookie: string, authorization: string, vaultId: string;
  const read = () => fixture.mf.dispatchFetch(path + "?vault_id=ignored", {
    headers: { cookie, "X-Dashboard-Offset": "-360", "X-User-Id": "ignored" },
  });
  const open = () => fixture.mf.dispatchFetch(connect, { headers: { authorization, Upgrade: "websocket" } });

  beforeEach(async () => {
    fixture = await createTestD1(script);
    const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
    const env = makeEnv(fixture.db);
    const owner = await signInWeb(app, env);
    const vault = await linkPrimaryVault(app, env, owner.sessionCookieValue!);
    authorization = "Bearer " + vault.vaultToken;
    vaultId = vault.vaultId;
    cookie = (await signInWeb(app, env)).sessionCookieHeader!;
  });
  afterEach(async () => fixture.dispose());

  it("restricts dashboard invalidations to same-origin web sessions and fixed signals", async () => {
    const watch = (headers: Record<string,string>) => fixture.mf.dispatchFetch(path+"/events", {
      headers: { Upgrade:"websocket", ...headers },
    });
    expect((await watch({origin})).status).toBe(401);
    expect((await watch({cookie,origin:"https://other.invalid"})).status).toBe(403);
    const mac=(await open()).webSocket!;
    mac.accept();
    const browser=(await watch({cookie,origin})).webSocket!;
    browser.accept();
    const messages:string[]=[];
    browser.addEventListener("message",e=>messages.push(String(e.data)));
    mac.send(JSON.stringify({type:"changed",notes:"must not leave the vault"}));
    mac.send(JSON.stringify({type:"changed"}));
    await expect.poll(()=>messages).toEqual(["changed"]);
    const closed=new Promise(resolve=>browser.addEventListener("close",resolve));
    browser.send(JSON.stringify({type:"changed"}));
    await closed;
    expect(messages).toEqual(["changed"]);
    mac.close(1000);
  });

  it("reports an update only for a connected legacy Mac below the analytics release", async () => {
    const request = () => fixture.mf.dispatchFetch(path, {
      headers: { cookie, "X-Dashboard-Offset": "0", "X-Dashboard-Prefer": "analytics-v2" },
    }).then(r => r.json() as Promise<{state:string; analyticsUpdate?:unknown}>);
    expect(await request()).not.toHaveProperty("analyticsUpdate");
    const mac = (await open()).webSocket!;
    mac.accept();
    let paused = false;
    mac.addEventListener("message", e => {
      const {id} = JSON.parse(String(e.data));
      mac.send(JSON.stringify({id, ...(paused ? {state:"paused"} : syntheticDashboard())}));
    });
    try {
      for (const installed of ["0.1.12", "0.2.3", "0.2.4", "0.2.5", "0.2.10", "1.0.0", "unknown", "0.2"]) {
        await fixture.db.prepare("UPDATE vaults SET app_version=? WHERE id=?").bind(installed, vaultId).run();
        const result = await request();
        expect(result.state).toBe("online");
        expect(result.analyticsUpdate).toEqual(["0.1.12","0.2.3","0.2.4"].includes(installed)
          ? {installed,required:"0.2.5"} : undefined);
      }
      await fixture.db.prepare("UPDATE vaults SET app_version='0.2.3' WHERE id=?").bind(vaultId).run();
      paused = true;
      expect(await request()).toEqual({state:"paused"});
    } finally { mac.close(); }
  });

  it("negotiates v2 and serializes parallel selectors without forwarding paths, credentials or extra fields", async () => {
    const get = (selector: unknown, extra: Record<string,string> = {}) => fixture.mf.dispatchFetch(path + "?ignored=true", {
      headers: { cookie, "X-Dashboard-Offset": "0", [analyticsHeader]: JSON.stringify(selector), ...extra },
    });
    const legacy = (await open()).webSocket!;
    legacy.accept();
    try {
      expect(await (await get({ kind: "overview" })).json()).toMatchObject({ state: "offline" });
      legacy.addEventListener("message", e => {
        const frame = JSON.parse(String(e.data));
        expect(frame).toEqual({ id: expect.any(String), offset: -360 });
        const response = syntheticDashboard();
        response.report.workouts[0].sources = ["Watch (private-device)"];
        response.report.days[0].hrv[0].source = "private-device";
        response.report.sources.steps = ["private-device"];
        legacy.send(JSON.stringify({ id: frame.id, ...response }));
      });
      const safe = await (await read()).text();
      expect(JSON.parse(safe).state).toBe("online");
      expect(safe).not.toContain("private-device");
    } finally { legacy.close(); }

    const socket = (await fixture.mf.dispatchFetch(connect, {
      headers: { authorization, Upgrade: "websocket", "X-Analytics-Version": "2" },
    })).webSocket!;
    socket.accept();
    const selectors = analyticsCases.map(({ kind, workout }) => kind === "overview" ? { kind }
      : kind === "workout" ? { kind, key: workout!.key } : { kind, from: "2026-12-29", through: "2026-12-31", page: 0 });
    let sent = 0, busy = false;
    let unexpected = false;
    socket.addEventListener("message", ({ data }) => {
      const frame = JSON.parse(String(data));
      const index = selectors.findIndex(s => JSON.stringify(s) === JSON.stringify(frame.analytics));
      expect(index).toBeGreaterThanOrEqual(0);
      expect(frame).toEqual({ id: expect.any(String), offset: 0, analytics: selectors[index] });
      expect(busy).toBe(false);
      busy = true;
      sent++;
      setTimeout(() => {
        busy = false;
        const report = unexpected ? { ...analyticsCases[index], notes: "private" } : analyticsCases[index];
        socket.send(JSON.stringify({ id: frame.id, state: "online", report }));
      }, 5);
    });
    try {
      expect((await get({ kind: "overview", path: "/export" })).status).toBe(400);
      expect((await get({ kind: "overview" }, { "X-Dashboard-Night": "latest" })).status).toBe(400);
      expect(sent).toBe(0);
      // Consume each stream as it arrives while the other selectors are
      // still in flight. Only collect fully decoded replies.
      const replies = await Promise.all(selectors.map(async selector => {
        const response = await get(selector);
        expect(response.headers.get("Cache-Control")).toBe("no-store");
        return response.json();
      }));
      expect(replies).toMatchObject(analyticsCases.map(report => ({ state: "online", report })));
      expect(sent).toBe(8);
      unexpected = true;
      expect(await (await get(selectors[6])).json()).toMatchObject({ state: "offline" });
    } finally { socket.close(); }
  });

  it("requires a session, TLS, an active link and a vault-only socket", async () => {
    const { mf } = fixture;
    expect((await mf.dispatchFetch(path)).status).toBe(401);
    expect((await mf.dispatchFetch(connect, { headers: { cookie } })).status).toBe(401);
    expect((await mf.dispatchFetch(path.replace("https:", "http:"), {
      headers: { cookie, "X-Dashboard-Offset": "0" },
    })).status).toBe(403);
    expect(await (await read()).json()).toMatchObject({ state: "offline" });
    for (const endpoint of ["devices", "devices/approval-requests", "devices/one/revoke",
      "auth/logout-everywhere", "vaults/dashboard", "triage", "health", "workouts", "export", "policy", "pause"]) {
      const response = await mf.dispatchFetch(api + endpoint, {
        method: endpoint === "devices" ? "GET" : "POST", headers: { cookie, origin },
      });
      expect([403, 404]).toContain(response.status);
      expect(response.headers.get("Content-Security-Policy")).toBe(STRICT_CSP);
    }
    for (const endpoint of ["auth/logout", "vaults/pair/confirm", "vaults/" + vaultId]) {
      for (const headers of [{ cookie }, { cookie, origin: "https://other.invalid" }]) {
        expect((await mf.dispatchFetch(api + endpoint, {
          method: endpoint.endsWith(vaultId) ? "DELETE" : "POST", headers,
        })).status).toBe(403);
      }
    }
  });

  it("requests one night by header only and rejects additional sleep details", async () => {
    const socket = (await open()).webSocket!;
    socket.accept();
    const get = (night: string) => fixture.mf.dispatchFetch(path, {
      headers: { cookie, "X-Dashboard-Offset": "0", "X-Dashboard-Night": night },
    });
    const { report } = syntheticDashboard();
    const stage = { start_ms: 100, end_ms: 200, stage: "unknown" };
    const sleep = { start_ms: 100, end_ms: 200, start_zone_offset_sec: 0, end_zone_offset_sec: null, stages: [stage] };
    let payload: unknown = sleep;
    socket.addEventListener("message", ({data}) => {
      const frame = JSON.parse(String(data));
      expect(frame).toEqual({ id: expect.any(String), offset: 0, night: "latest" });
      socket.send(JSON.stringify({ id: frame.id, state: "online", report: {...report, sleep_night: payload} }));
    });
    try {
      expect((await get("2026-02-31")).status).toBe(400);
      expect(await (await get("latest")).json()).toMatchObject({ state: "online", report: { sleep_night: sleep } });
      payload = { ...sleep, headline: "private" };
      expect(await (await get("latest")).json()).toMatchObject({ state: "offline" });
    } finally { socket.close(); }
  });

  it("isolates a detailed night from schedule reads across the real relay", async () => {
    const socket = (await open()).webSocket!;
    socket.accept();
    const {selected,trends} = syntheticSleep();
    const get = async (night:string, report:unknown) => {
      socket.addEventListener("message", ({data}) => {
        const frame = JSON.parse(String(data));
        expect(frame).toEqual({id:expect.any(String),offset:0,night});
        socket.send(JSON.stringify({id:frame.id,state:"online",report}));
      }, {once:true});
      return (await fixture.mf.dispatchFetch(path, {
        headers:{cookie,"X-Dashboard-Offset":"0","X-Dashboard-Night":night},
      })).json();
    };
    try {
      expect(await get("latest",selected)).toMatchObject({state:"online",report:selected});
      expect(await get("trends",trends)).toMatchObject({state:"online",report:trends});
      expect(await get("trends",selected)).toEqual({state:"offline",name:"Mac mini"});
      expect(await get("latest",trends)).toMatchObject({state:"offline"});
      Object.assign(selected.sleep_night,{vitals:{}});
      expect(await get("latest",selected)).toMatchObject({state:"offline"});
    } finally { socket.close(); }
  });

  it("shares a slow read across tabs beyond the former six-second cutoff", async () => {
    const mac = (await open()).webSocket!;
    mac.accept();
    let sent = 0;
    mac.addEventListener("message", e => {
      sent++;
      setTimeout(() => mac.send(JSON.stringify({
        id:JSON.parse(String(e.data)).id, ...syntheticDashboard(),
      })), 6200);
    });
    try {
      const reports = await Promise.all([read(),read()]);
      for (const report of reports) expect(await report.json()).toMatchObject({state:"online"});
      expect(sent).toBe(1);
    } finally { mac.close(1000); }
  });

  it("serves a live socket after discovery expires and recovers across replacement", async () => {
    await fixture.db.prepare("UPDATE vaults SET last_seen_at = ?").bind(new Date(0).toISOString()).run();
    const old = (await open()).webSocket!;
    old.accept();
    const seen = new Promise<void>(resolve => old.addEventListener("message", () => resolve()));
    const slow = read();
    await seen;
    const mac = (await open()).webSocket!;
    mac.accept();
    expect(await (await slow).json()).toMatchObject({state:"offline"});
    mac.addEventListener("message", e => mac.send(JSON.stringify({
      id:JSON.parse(String(e.data)).id, ...syntheticDashboard(),
    })));
    try {
      const res = await read();
      expect(res.headers.get("X-Dashboard-Scope")).toMatch(/^[a-f0-9]{64}$/);
      expect(await res.json()).toMatchObject({state:"online"});
    } finally { mac.close(1000); }
  });

  it("projects 0.2.1 without legacy sleep labels and never sends it a night selector", async () => {
    const mac = (await open()).webSocket!;
    mac.accept();
    const {report} = syntheticDashboard();
    Object.assign(report.sources, {sleep:["legacy"],readiness:["legacy"]});
    Object.assign(report.baselines, {sleep:report.baselines.strain});
    mac.addEventListener("message", e => {
      const frame = JSON.parse(String(e.data));
      expect(frame.night).toBeUndefined();
      mac.send(JSON.stringify({id:frame.id,state:"online",report}));
    });
    try {
      const first = await read();
      const result = await first.text();
      expect(result).not.toContain("legacy");
      expect(JSON.parse(result).state).toBe("online");
      const night = await fixture.mf.dispatchFetch(path, {headers:{
        cookie,"X-Dashboard-Offset":"0","X-Dashboard-Night":"latest",
      }});
      expect(await night.json()).toMatchObject({state:"online",report:{sleep_night:null}});
    } finally { mac.close(); }
  });

  it("clears an in-flight read on socket loss without replay or D1 writes", async () => {
    const connection = await open();
    const socket = connection.webSocket!;
    socket.accept();
    const snapshot = async () => {
      const tables = await fixture.db.prepare("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE '_cf_%'").all<{ name:string }>();
      return Promise.all(tables.results.map(async ({name}) => (await fixture.db.prepare("SELECT * FROM " + name).all()).results));
    };
    const before = await snapshot();
    let sent = false;
    socket.addEventListener("message", ({data}) => {
      const { id } = JSON.parse(String(data));
      if (sent) socket.close();
      else {
        sent = true;
        socket.send(JSON.stringify({id,...syntheticDashboard()}));
      }
    });
    try {
      expect(await (await read()).json()).toMatchObject({ state:"online" });
      expect(await (await read()).json()).toMatchObject({ state:"offline" });
      expect(await (await read()).json()).toMatchObject({ state:"offline" });
      expect(await snapshot()).toEqual(before);
    } finally {
      if (socket.readyState === 1) socket.close();
    }
  });

  it.each(["website", "Mac", "logout"])("forwards only a fresh projection and drops late replies after %s revocation", async (action) => {
    const connection = await open();
    expect(connection.status).toBe(101);
    const socket = connection.webSocket!;
    socket.accept();
    const {report} = syntheticDashboard();
    const receive = () => new Promise<string>(resolve => {
      socket.addEventListener("message", event => {
        const message = JSON.parse(String(event.data));
        expect(message).toEqual({ id: expect.any(String), offset: -360 });
        resolve(message.id);
      }, { once: true });
    });
    const next = async () => {
      const message = receive();
      const response = read();
      const id = await message;
      return { response, send: (state: string) => socket.send(JSON.stringify({ id, state, report })) };
    };
    try {
      const first = await next();
      first.send("online");
      const ok = await first.response;
      expect(ok.headers.get("Cache-Control")).toBe("no-store");
      expect(ok.headers.get("Content-Security-Policy")).toBe(STRICT_CSP);
      expect(await ok.json()).toEqual({ state: "online", name: "Mac mini", report });
      const second = await next();
      first.send("online");
      second.send("paused");
      expect(await (await second.response).json()).toEqual({ state: "paused" });

      const forbidden = await next();
      Object.assign(report.workouts[0], { route: [] });
      forbidden.send("online");
      expect(await (await forbidden.response).json()).toMatchObject({ state:"offline" });
      Reflect.deleteProperty(report.workouts[0], "route");

      const race = await next();
      const revoke = action === "Mac" ? "vaults/self/unlink" : action === "website" ? "vaults/" + vaultId : "auth/logout";
      const res = await fixture.mf.dispatchFetch(api + revoke, {
        method: action === "website" ? "DELETE" : "POST",
        headers: action === "Mac" ? { authorization } : { cookie, origin },
      });
      expect(res.status).toBe(200);
      race.send("online");
      for (const response of [await race.response, await read()]) {
        if (action === "logout") expect(response.status).toBe(401);
        else expect(await response.json()).toEqual({ state: "unlinked" });
      }
      if (action !== "logout") expect((await open()).status).toBe(401);
    } finally {
      socket.close();
    }
  });
});
