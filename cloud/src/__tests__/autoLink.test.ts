import { buildSync } from "esbuild";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createApp } from "../app";
import { sha256Hex } from "../crypto";
import { D1AccountStore } from "../store";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, makeSealedEnrollment,
  OWNER_IDENTITY, signInMobile, signInWeb, TEST_DEVICE_PUBKEY_A } from "./testHelpers";

const origin = "https://app.hearthfit.app";
const api = origin + "/api/v1/";
const script = buildSync({ entryPoints:["src/index.ts"], bundle:true, write:false, format:"esm", target:"es2022" })
  .outputFiles[0].text;

describe("automatic enrollment, device relay and hub", () => {
  let fixture: Awaited<ReturnType<typeof createTestD1>>;
  const app = createApp({ oauthClient:makeOAuthClient(OWNER_IDENTITY) });
  beforeEach(async () => { fixture = await createTestD1(script); });
  afterEach(async () => fixture.dispose());

  async function setup() {
    const env = makeEnv(fixture.db);
    const first = await signInWeb(app, env);
    const before = await app.request(api + "vaults/hub", {headers:{ cookie:first.sessionCookieHeader! }}, env);
    expect(await before.json()).toEqual({vault:null,devices:[]});
    const vault = await linkPrimaryVault(app,env,first.sessionCookieValue!);
    const mac = { authorization:"Bearer " + vault.vaultToken };
    const phone = await signInMobile(app,env,{platform:"ios", deviceId:"fixture"});
    const headers = { authorization:"Bearer " + phone.sessionToken };
    const request = (id = "fixture") => app.request(api + "devices/approval-requests", {
      method:"POST", headers, body:JSON.stringify({vault_id:vault.vaultId, device_id:id,
        ecosystem:"ios", display_name:"Phone", device_pubkey_x25519:TEST_DEVICE_PUBKEY_A}),
    },env);
    expect((await request("wrong")).status).toBe(403);
    const created = await request();
    expect(created.status).toBe(201);
    const grant = (await created.json() as {request_id:string}).request_id;
    const list = async () => (await app.request(api + "vaults/self/approval-requests", {headers:mac},env)).json();
    expect(await list()).toMatchObject({requests:[{request_id:grant,auto_approve:true,
      account_sub:OWNER_IDENTITY.sub,session_id:phone.sessionId}]});
    const credential = await sha256Hex("test scoped relay credential");
    const approve = async () => app.request(api + "vaults/self/approval-requests/" + grant + "/approve", {
      method:"POST", headers:mac, body:JSON.stringify({approved_by:"vault",
        relay_bearer_hash: await sha256Hex(credential), sealed_enrollment:makeSealedEnrollment()}),
    }, env);
    return {env,mac,headers,approve,list,request,credential,phone};
  }

  it("rechecks a live matching mobile session at both delivery and approval", async () => {
    const {list,approve,phone} = await setup();
    await fixture.db.prepare("DELETE FROM sessions WHERE id=?").bind(phone.sessionId).run();
    expect(await list()).toEqual({requests:[]});
    expect((await approve()).status).toBe(404);
    expect(await fixture.db.prepare("SELECT COUNT(*) AS n FROM account_devices").first("n")).toBe(0);
  });

  it("delivers one bare update trigger only for the live owner's current offer", async () => {
    const {env,mac,headers} = await setup();
    const {mf} = fixture;
    const cookie = (await signInWeb(app,env)).sessionCookieHeader!;
    const owner = {cookie, origin};
    const hub = async () => (await (await mf.dispatchFetch(api+"vaults/hub",{headers:{cookie}})).json() as
      import("../contract").VaultHubResponse).vault!;
    const initial = await hub();
    expect(initial.update).toBeNull();
    expect(initial.capabilities.start_update).toBe(false);
    const target = api+"vaults/"+initial.id+"/update";
    const post = (auth: Record<string,string>, body?:string, url=target) =>
      mf.dispatchFetch(url,{method:"POST",headers:auth,body});
    expect((await post({origin})).status).toBe(401);
    expect((await post({...headers,origin})).status).toBe(403);
    expect((await post({cookie})).status).toBe(403);
    expect((await post({...owner,origin:"https://other.invalid"})).status).toBe(403);
    expect((await post(owner,undefined,api+"vaults/other/update")).status).toBe(404);
    expect((await post(owner)).status).toBe(503);
    const connect = api+"vaults/self/updates";
    expect((await mf.dispatchFetch(connect,{headers:{...owner,Upgrade:"websocket"}})).status).toBe(401);
    expect((await mf.dispatchFetch(connect,{headers:{...mac,origin,Upgrade:"websocket"}})).status).toBe(403);
    const socket = (await mf.dispatchFetch(connect,{headers:{...mac,Upgrade:"websocket"}})).webSocket!;
    socket.accept();
    const seen:string[] = [];
    socket.addEventListener("message", e => seen.push(String(e.data)));
    const offer = {type:"update_status",current_version:"0.2.9",available_version:"0.2.10",channel:"pre-release"};
    try {
      for (const bad of [{...offer,url:"https://example.invalid"}, {...offer,channel:"dev"},
                         {...offer,available_version:"0.2.8"}, {...offer,available_version:"0.2.9"}]) {
        socket.send(JSON.stringify(bad));
        expect((await hub()).capabilities.start_update).toBe(false);
      }
      socket.send(JSON.stringify(offer));
      // Socket delivery and the browser request are separate events.
      await vi.waitFor(async () => expect((await hub()).capabilities.start_update).toBe(true));
      const live = await hub();
      expect(live.update).toMatchObject({channel:"pre-release",available_version:"0.2.10"});
      expect(live.capabilities.start_update).toBe(true);
      const trigger = {...owner,"If-Match":live.update!.offer!};
      expect((await post(trigger,'{"version":"1.0.0"}')).status).toBe(400);
      expect((await post(trigger,undefined,target+"?url=bad")).status).toBe(400);
      expect((await post({...owner,"If-Match":"stale"})).status).toBe(409);
      expect(seen).toHaveLength(0);
      expect((await post(trigger)).status).toBe(202);
      expect((await post(trigger)).status).toBe(409);
      expect((await hub()).capabilities.start_update).toBe(false);
      await vi.waitFor(() => expect(seen).toEqual(['{"type":"trigger_update"}']));
    } finally { socket.close(); }
  });

  it("returns retryable unavailability when the relay duration budget is exhausted", async () => {
    const {env,mac,approve,credential} = await setup();
    expect((await approve()).status).toBe(200);
    env.WEB_RELAY = {
      idFromName: () => ({}),
      get: () => ({fetch: async () => { throw new Error("Exceeded allowed duration in Durable Objects free tier."); }}),
    } as unknown as DurableObjectNamespace;
    const response = await app.request(origin + "/phone/api/v1/sync/canonical/health", {
      method:"POST", headers:{authorization:"Bearer " + credential, "content-type":"application/vnd.pulsebridge.e2ee+json"},
      body:JSON.stringify({version:2,device_id:"fixture",ephemeral_pubkey_b64:TEST_DEVICE_PUBKEY_A,
        nonce_b64:btoa("0".repeat(24)),ciphertext_b64:btoa("x".repeat(32))}),
    },env);
    expect(response.status).toBe(503);
    expect(await response.text()).toBe("");
    for (const route of ["phone","updates"]) {
      expect((await app.request(api + "vaults/self/" + route, {headers:{...mac,Upgrade:"websocket"}},env)).status).toBe(503);
    }
  });

  it("limits enrollment attempts", async () => {
    const {request} = await setup();
    for(let i=1;i<12;i++) expect((await request()).status).toBe(201);
    expect((await request()).status).toBe(429);
  });

  it("routes ciphertext only, exposes safe hub metadata, and blocks the next sync on web revoke", async () => {
    const {env,mac,headers,approve,credential} = await setup();
    expect((await approve()).status).toBe(200);
    const {mf} = fixture;
    const cookie = (await signInWeb(app,env)).sessionCookieHeader!;
    const hub = api + "vaults/hub";
    expect((await mf.dispatchFetch(hub)).status).toBe(401);
    expect((await mf.dispatchFetch(hub,{headers})).status).toBe(403);
    const state = await (await mf.dispatchFetch(hub,{headers:{cookie}})).json() as {devices:{id:string}[]};
    expect(state).toMatchObject({vault:{online:true,version:"0.2.0",last_seen_at:expect.any(String)},
      devices:[{name:"Phone",platform:"ios",linked_at:expect.any(String)}]});
    expect(JSON.stringify(state)).not.toMatch(/pubkey|token|relay_url|google_sub/);
    const path = origin + "/phone/api/v1/sync/training/pull?since_revision=0";
    const auth = {authorization:"Bearer " + credential};
    expect((await mf.dispatchFetch(path, {headers:auth})).status).toBe(503);
    const devices = async () => (await mf.dispatchFetch(api + "devices", {headers})).json();
    expect(await devices()).toMatchObject({devices:[{device_id:"fixture", last_seen_at:null}]});
    const connection = await mf.dispatchFetch(api + "vaults/self/phone", {headers:{...mac,Upgrade:"websocket"}});
    const socket = connection.webSocket!;
    socket.accept();
    try {
      const media = "application/vnd.pulsebridge.e2ee+json";
      expect((await mf.dispatchFetch(path,{method:"POST",headers:{...auth,"content-type":media},body:"{}"})).status).toBe(415);
      expect((await mf.dispatchFetch(origin + "/phone/api/v1/devices",{headers:auth})).status).toBe(404);
      const encrypted = {version:2, device_id:"fixture", ephemeral_pubkey_b64:TEST_DEVICE_PUBKEY_A,
        nonce_b64:btoa("0".repeat(24)), ciphertext_b64:btoa("x".repeat(32))};
      let seen;
      socket.addEventListener("message", event => {
        const frame = JSON.parse(String(event.data));
        seen = frame;
        socket.send(JSON.stringify({type:"http_response", request_id:frame.request_id, status:200,
          headers:{"content-type":media},body_base64:btoa(JSON.stringify(encrypted))}));
      });
      expect(await (await mf.dispatchFetch(path,{headers:{...auth,cookie}})).json()).toEqual(encrypted);
      expect(seen).toMatchObject({path:"/api/v1/sync/training/pull",query:"?since_revision=0",body_base64:""});
      expect(JSON.stringify(seen)).not.toContain("cookie");
      await vi.waitFor(async () => expect(await devices()).toMatchObject({
        devices:[{device_id:"fixture", last_seen_at:expect.stringMatching(/T\d\d:\d\d:00\.000Z$/)}],
      }));
      const revoke = hub + "/devices/" + state.devices[0].id + "/revoke";
      expect((await mf.dispatchFetch(revoke,{method:"POST",headers:{cookie,origin:"https://other.invalid"}})).status).toBe(403);
      expect((await mf.dispatchFetch(revoke,{method:"POST",headers:{cookie,origin}})).status).toBe(200);
      expect((await mf.dispatchFetch(path,{headers:auth})).status).toBe(403);
      expect((await mf.dispatchFetch(api+"auth/me",{headers})).status).toBe(401);
    } finally { socket.close(); }
  });

  it("keeps last seen monotonic and scoped to the active enrollment", async () => {
    const {approve, credential} = await setup();
    expect((await approve()).status).toBe(200);
    const store = new D1AccountStore(fixture.db);
    const hash = await sha256Hex(credential);
    const route = await store.phoneRoute(hash);
    if (typeof route === "number" || !route.enrollmentId) throw new Error("Missing phone enrollment");
    const first = "2026-12-29T15:45:00.000Z";
    const later = "2026-12-29T15:46:00.000Z";
    await store.markPhoneSeen(route.enrollmentId, later);
    await store.markPhoneSeen(route.enrollmentId, first);
    expect(await store.phoneRoute(hash)).toMatchObject({lastSeenAt: later});

    await fixture.db.prepare("UPDATE account_devices SET revoked_at=? WHERE id=?")
      .bind(later, route.enrollmentId).run();
    await store.markPhoneSeen(route.enrollmentId, "2026-12-29T15:47:00.000Z");
    expect(await store.phoneRoute(hash)).toBe(403);
    expect(await fixture.db.prepare("SELECT last_seen_at FROM account_devices WHERE id=?")
      .bind(route.enrollmentId).first("last_seen_at")).toBe(later);
  });

  it("reports only aggregate progress for the current enrollment", async () => {
    const {env,approve,credential,headers,mac} = await setup();
    expect((await approve()).status).toBe(200);
    const {mf} = fixture;
    const cookie = (await signInWeb(app,env)).sessionCookieHeader!;
    const hub = api + "vaults/hub";
    const read = async () => (await mf.dispatchFetch(hub,{headers:{cookie}})).json() as
      Promise<{devices:{id:string; history:unknown}[]}>;
    const counts = {completed:12,total:51,finished:false};
    const post = (value:unknown, auth = {authorization:"Bearer " + credential}) =>
      mf.dispatchFetch(origin + "/phone/history-progress", {
        method:"POST", headers:{...auth,"content-type":"application/json"}, body:JSON.stringify(value)
      });
    expect((await read()).devices[0].history).toBeNull();
    expect((await post(counts,headers)).status).toBe(401);
    for (const bad of [null, {...counts,extra:1}, {...counts,finished:true}, {...counts,total:11},
                       {...counts,completed:-1}, {...counts,completed:1.5}, {...counts,total:"51"}]) {
      expect((await post(bad)).status).toBe(400);
    }
    expect((await post(counts)).status).toBe(204);
    expect((await read()).devices[0].history).toEqual(counts);
    const dashboard = async () => (await mf.dispatchFetch(api+"vaults/dashboard", {
      headers:{cookie,"X-Dashboard-Offset":"0"},
    })).json();
    expect(await dashboard()).toMatchObject({state:"offline",progress:counts});
    const heartbeat = await mf.dispatchFetch(api+"vaults/self/heartbeat", {method:"POST",headers:mac,body:"{}"});
    expect(await heartbeat.json()).toMatchObject({progress:counts});
    const estimate = {...counts, phase:"samples",percent:42,etaSeconds:180};
    expect((await post(estimate)).status).toBe(204);
    expect((await read()).devices[0].history).toEqual(estimate);
    for (const bad of [{...estimate,phase:"custom"}, {...estimate,percent:100},
        {...estimate,etaSeconds:-1}, {...estimate,etaSeconds:0.5}, {...estimate,extra:"no"}]) {
      expect((await post(bad)).status).toBe(400);
    }
    expect(await dashboard()).toMatchObject({state:"offline",progress:estimate});
    const done = {...counts,completed:51,finished:true};
    expect((await post(done)).status).toBe(204);
    const {devices} = await read();
    expect(devices[0].history).toEqual(done);
    expect(await dashboard()).not.toHaveProperty("progress");
    expect((await mf.dispatchFetch(hub + "/devices/" + devices[0].id + "/revoke",
      {method:"POST",headers:{cookie,origin}})).status).toBe(200);
    expect((await post(counts)).status).toBe(403);
    expect((await read()).devices).toEqual([]);
  });
});
