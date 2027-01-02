import { buildSync } from "esbuild";
import { describe, expect, it, onTestFinished, vi } from "vitest";
import { createApp } from "../app";
import { sha256Hex } from "../crypto";
import { D1AccountStore } from "../store";
import { createTestD1, linkPrimaryVault, migrateTestD1, makeEnv, makeOAuthClient, makeSealedEnrollment,
  OWNER_IDENTITY, signInMobile, signInWeb, TEST_DEVICE_PUBKEY_A } from "./testHelpers";

const origin = "https://app.hearthfit.app";
const api = origin + "/api/v1/";
const script = buildSync({ entryPoints:["src/index.ts"], bundle:true, write:false, format:"esm", target:"es2022" })
  .outputFiles[0].text;

describe("automatic enrollment, device relay and hub", () => {
  let fixture: Awaited<ReturnType<typeof createTestD1>>;
  const app = createApp({ oauthClient:makeOAuthClient(OWNER_IDENTITY) });

  async function setup(through?: number, platform: "ios" | "android" = "ios") {
    fixture = await createTestD1(script,{},through);
    onTestFinished(fixture.dispose);
    const env = makeEnv(fixture.db);
    const first = await signInWeb(app, env);
    const before = await app.request(api + "vaults/hub", {headers:{ cookie:first.sessionCookieHeader! }}, env);
    expect(await before.json()).toEqual({vault:null,devices:[]});
    const vault = await linkPrimaryVault(app,env,first.sessionCookieValue!);
    const mac = { authorization:"Bearer " + vault.vaultToken };
    const phone = await signInMobile(app,env,{platform, deviceId:"fixture"});
    const headers = { authorization:"Bearer " + phone.sessionToken };
    const request = (id = "fixture") => app.request(api + "devices/approval-requests", {
      method:"POST", headers, body:JSON.stringify({vault_id:vault.vaultId, device_id:id,
        ecosystem:platform, display_name:"Phone", device_pubkey_x25519:TEST_DEVICE_PUBKEY_A}),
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

  async function importFixture(through?: number, platform: "ios" | "android" = "ios") {
    const {approve,credential,mac} = await setup(through,platform);
    expect((await approve()).status).toBe(200);
    const {mf,db} = fixture;
    const auth = {authorization:"Bearer " + credential};
    const url = origin + "/phone/history-progress";
    const roster = [{device_id:"fixture",bearer_hash:await sha256Hex(credential)}];
    const heartbeat = async (relay_devices = roster) => {
      const response = await mf.dispatchFetch(api+"vaults/self/heartbeat", {
        method:"POST",headers:mac,body:JSON.stringify({app_version:"0.2.4",device_name:"Mac",relay_devices}),
      });
      expect(response.status).toBe(200);
      const reply = await response.json() as {ok:boolean; progress?:typeof counts};
      expect(reply.ok).toBe(true);
      return reply;
    };
    const report = async (p: typeof counts) => mf.dispatchFetch(url, {
      method:"POST",headers:{...auth,"content-type":"application/json"},body:JSON.stringify(p),
    });
    const connect = async () => {
      const response = await mf.dispatchFetch(url,{headers:{...auth,Upgrade:"websocket"}});
      expect(response.status).toBe(101);
      const ws = response.webSocket!;
      ws.accept();
      return ws;
    };
    const row = () => db.prepare("SELECT completed,total,finished,state,updated_at,end_reason,error_code FROM transfer_progress").first();
    return {connect,report,heartbeat,row,mac,auth,roster};
  }

  const counts = {completed:31,total:34,finished:false};
  const done = {completed:34,total:34,finished:true};

  function build6() {
    // vault-v0.2.4 account.rs sync_with_control_plane_once and state.rs
    // try_update. A successful reply REPLACES a previously latched gate.
    let blocked = true;
    const apply = (reply: {progress?:typeof counts}) => {
      const p = reply.progress;
      blocked = !!p && !p.finished && p.total > 0 && p.completed <= p.total;
    };
    const eligible = (uploads=0,quiet=60,indexing=false,writer=false) =>
      uploads === 0 && quiet >= 60 && !indexing && !writer && !blocked;
    return {apply,eligible};
  }

  async function legacyFixture() {
    const phone = await importFixture(6,"android");
    const {db} = fixture;
    await db.prepare(`INSERT INTO transfer_progress(enrollment_id,completed,total,finished,eta_seconds)
      SELECT id,31,34,0,180 FROM account_devices`).run();
    await migrateTestD1(db,6,7);
    expect(await phone.row()).toMatchObject({state:"checkpoint",updated_at:null,end_reason:null});
    await migrateTestD1(db,7);
    expect(await db.prepare("SELECT run_id,eta_seconds FROM transfer_progress").first())
      .toEqual({run_id:null,eta_seconds:180});
    return phone;
  }

  it("reconciles a pre-0007 checkpoint once and releases an unmodified 0.2.4 vault", async () => {
    const {heartbeat,row,mac,roster} = await legacyFixture();
    const {apply,eligible} = build6();
    const env = makeEnv(fixture.db);
    const cookie = (await signInWeb(app,env)).sessionCookieHeader!;
    const hub = async () => (await fixture.mf.dispatchFetch(api+"vaults/hub",{headers:{cookie}})).json();
    expect(await hub()).toMatchObject({devices:[{history:{...counts,paused:true}}]});
    const before = await row();
    // During a rollout a previous relay may not implement /phone/activity.
    env.WEB_RELAY = {
      idFromName: () => ({}),
      get: () => ({fetch: async () => new Response(null,{status:503})}),
    } as unknown as DurableObjectNamespace;
    const unavailable = await app.request(api+"vaults/self/heartbeat",{
      method:"POST",headers:mac,body:JSON.stringify({relay_devices:roster}),
    },env);
    expect(unavailable.status).toBe(503);
    expect(await row()).toEqual(before);
    expect(eligible()).toBe(false);
    apply(await heartbeat());
    expect(eligible()).toBe(true);
    expect([eligible(1),eligible(0,59),eligible(0,60,true),eligible(0,60,false,true)]).toEqual(Array(4).fill(false));
    const lost = await row();
    expect(lost).toMatchObject({state:"abandoned",completed:31,total:34,finished:0,
      updated_at:expect.any(String),end_reason:"lost_owner",error_code:null});
    expect(await fixture.db.prepare("SELECT eta_seconds FROM transfer_progress").first("eta_seconds")).toBeNull();
    expect(await hub()).toMatchObject({devices:[{history:{...counts,paused:true,endReason:"lost_owner"}}]});
    apply(await heartbeat());
    expect(await row()).toEqual(lost);
  });

  it("protects a migrated checkpoint while its phone is uploading and accepts resumed progress", async () => {
    const {report,heartbeat,row,mac,auth} = await legacyFixture();
    const {mf} = fixture;
    const {apply,eligible} = build6();
    const socket = (await mf.dispatchFetch(api+"vaults/self/phone",{headers:{...mac,Upgrade:"websocket"}})).webSocket!;
    socket.accept();
    try {
      const sent = new Promise<string>(resolve => socket.addEventListener("message",
        e => resolve(JSON.parse(String(e.data)).request_id)));
      const media = "application/vnd.pulsebridge.e2ee+json";
      const upload = mf.dispatchFetch(origin+"/phone/api/v1/sync/canonical/health", {
        method:"POST",headers:{...auth,"content-type":media},
        body:JSON.stringify({version:2,device_id:"fixture",ephemeral_pubkey_b64:TEST_DEVICE_PUBKEY_A,
          nonce_b64:btoa("0".repeat(24)),ciphertext_b64:btoa("x".repeat(32))}),
      });
      const request_id = await sent;
      const live = await heartbeat();
      expect(live.progress).toMatchObject(counts);
      apply(live);
      expect(eligible()).toBe(false);
      expect(await row()).toMatchObject({state:"checkpoint",end_reason:null,completed:31});
      const resumed = {...counts,completed:32};
      expect((await report(resumed)).status).toBe(204);
      expect((await heartbeat()).progress).toEqual(resumed);
      expect(await row()).toMatchObject({state:"checkpoint",end_reason:null,completed:32});
      socket.send(JSON.stringify({type:"http_response",request_id,status:503}));
      expect((await upload).status).toBe(503);
      apply(await heartbeat());
      expect(eligible()).toBe(true);
      expect(await row()).toMatchObject({finished:0,completed:32,end_reason:"lost_owner"});
    } finally { socket.close(); }
  });

  it.each(["POST","socket"])("archives lost_owner when the migrated phone returns via %s", async transport => {
    const {report,heartbeat,row,connect} = await legacyFixture();
    await heartbeat();
    const lost = await row();
    const resumed = {...counts,completed:32};
    const socket = transport === "socket" ? await connect() : undefined;
    const send = async (p:typeof counts) => {
      if (socket) socket.send(JSON.stringify(p));
      else expect((await report(p)).status).toBe(204);
    };
    await send(resumed);
    await vi.waitFor(async () => expect(await row()).toMatchObject({
      completed:32,finished:0,state:socket ? "active" : "checkpoint",end_reason:null,
    }));
    if (socket) expect((await heartbeat()).progress).toEqual(resumed);
    await send(done);
    await vi.waitFor(async () => expect(await row()).toMatchObject({completed:34,finished:1,end_reason:"finished"}));
    expect((await heartbeat()).progress).toBeUndefined();
    const archive = await fixture.db.prepare("SELECT reason,ended_at FROM transfer_endings").all();
    expect(archive.results).toEqual([{reason:"lost_owner",ended_at:lost!.updated_at}]);
  });

  it("fences a delayed heartbeat against identical legacy reports, completion and a new stream", async () => {
    const {report,row,roster} = await legacyFixture();
    const {db} = fixture;
    const store = new D1AccountStore(db);
    const route = roster[0].bearer_hash;
    const {id:enrollment,vault_id} = (await db.prepare("SELECT id,vault_id FROM account_devices")
      .first<{id:string;vault_id:string}>())!;
    const {token_hash:vault} = (await db.prepare("SELECT token_hash FROM vaults").first<{token_hash:string}>())!;
    const race = (write:()=>Promise<unknown>) => store.transfers.snapshot(vault_id,async () => {
      await write();
      return [];
    },["fixture"]);
    await report(counts);
    // Interleave the deployed 0007 writer (no revision column in its
    // UPDATE) and the new writer while the relay read is outstanding.
    let seed = 267;
    for (let i=0; i<16; i++) {
      seed = (Math.imul(seed,1664525) + 1013904223) >>> 0;
      if (seed >>> 31) await race(() => report(counts));
      else await race(() => db.prepare("UPDATE transfer_progress SET completed=31,run_id=NULL").run());
      expect(await row()).toMatchObject({state:"checkpoint",end_reason:null,completed:31,finished:0});
    }
    const owner = {enrollment,route,vault};
    const state = await store.transfers.snapshot(vault_id,async () => {
      await store.transfers.report(owner,counts,"new",true);
      return [{enrollment,route,run:"new"}];
    },["fixture"]);
    expect(state.progress).toMatchObject({finished:false});
    expect(await row()).toMatchObject({state:"active",end_reason:null});
    expect(await db.prepare("SELECT reason FROM transfer_endings").first()).toEqual({reason:"superseded"});
    await race(() => store.transfers.report(owner,done,"new",false));
    expect(await row()).toMatchObject({state:"completed",end_reason:"finished"});
  });

  it("preserves a pre-0007 completion when a new pass takes over", async () => {
    const {heartbeat,row,connect} = await importFixture(6,"android");
    const {db} = fixture;
    await db.prepare(`INSERT INTO transfer_progress(enrollment_id,completed,total,finished)
      SELECT id,34,34,1 FROM account_devices`).run();
    await migrateTestD1(db,6);
    expect((await heartbeat()).progress).toBeUndefined();
    expect(await row()).toMatchObject({state:"completed",end_reason:"finished",finished:1});
    const socket = await connect();
    socket.send(JSON.stringify(counts));
    await vi.waitFor(async () => expect((await heartbeat()).progress).toEqual(counts));
    expect(await db.prepare("SELECT reason FROM transfer_endings").first()).toEqual({reason:"finished"});
    socket.close();
  });

  it.each([7,8])("closes checkpoints revoked at schema %i without waiting for a heartbeat", async version => {
    const {row} = await importFixture(6,"android");
    const {db} = fixture;
    await db.prepare(`INSERT INTO transfer_progress(enrollment_id,completed,total,finished)
      SELECT id,31,34,0 FROM account_devices`).run();
    await migrateTestD1(db,6,version);
    await db.prepare("UPDATE account_devices SET revoked_at=?").bind(new Date().toISOString()).run();
    if (version === 7) await migrateTestD1(db,7);
    expect(await row()).toMatchObject({state:"superseded",end_reason:"superseded",completed:31,finished:0});
  });

  it("scopes live progress to the owner and prevents stale completion, close and legacy writes", async () => {
    const {connect,report,heartbeat,row} = await importFixture();
    const first = await connect();
    first.send(JSON.stringify(counts));
    await vi.waitFor(async () => expect((await heartbeat()).progress).toEqual(counts));

    const next = await connect();
    expect(await row()).toMatchObject({state:"superseded",end_reason:"superseded",finished:0});
    const current = {...counts,completed:34};
    next.send(JSON.stringify(current));
    await vi.waitFor(async () => expect((await heartbeat()).progress).toEqual(current));
    await report(done);
    expect((await heartbeat()).progress).toEqual(current);
    next.send(JSON.stringify(done));
    await vi.waitFor(async () => expect(await row()).toMatchObject({state:"completed",end_reason:"finished",error_code:null,finished:1}));
    await report(counts);
    expect((await heartbeat()).progress).toBeUndefined();
    expect(await row()).toMatchObject({state:"completed",end_reason:"finished",error_code:null,finished:1});
  });

  it.each([
    [4001,"cancelled",null], [4002,"superseded",null], [1000,"error","stream_closed"],
    [4101,"error","network"], [4503,"error","http_503"], [4999,"error","stream_closed"],
  ] as const)("records only the allowed outcome for close %i and preserves it across a new pass",
    async (code,reason,error) => {
      const {connect,heartbeat,row} = await importFixture();
      const ws = await connect();
      ws.send(JSON.stringify(counts));
      await vi.waitFor(async () => expect((await heartbeat()).progress).toEqual(counts));
      ws.close(code,"private text must never be persisted");
      await vi.waitFor(async () => expect(await row()).toMatchObject({
        state:reason,end_reason:reason,error_code:error,completed:31,finished:0,
      }));
      expect((await heartbeat()).progress).toBeUndefined();
      const cookie = (await signInWeb(app,makeEnv(fixture.db))).sessionCookieHeader!;
      const hub = await fixture.mf.dispatchFetch(api+"vaults/hub",{headers:{cookie}});
      const data = await hub.json() as import("../contract").VaultHubResponse;
      expect(data.devices[0].history).toEqual({...counts,paused:true,endReason:reason,
        ...(error ? {errorCode:error} : {})});
      const next = await connect();
      next.send(JSON.stringify(done));
      await vi.waitFor(async () => expect(await row()).toMatchObject({end_reason:"finished",error_code:null}));
      expect(await fixture.db.prepare("SELECT reason,error_code FROM transfer_endings").first())
        .toEqual({reason,error_code:error});
    });

  it("retires a silent phone as lost_owner on continued build 6 heartbeats without a final report", async () => {
    const {connect,heartbeat,row,mac} = await importFixture();
    const {apply,eligible} = build6();
    const ws = await connect();
    try {
      ws.send(JSON.stringify(counts));
      await vi.waitFor(async () => expect(await row()).toMatchObject({state:"active",end_reason:null}));
      // Equal counters across heartbeats are safe while ownership is intact.
      for (let i=0; i<2; i++) {
        apply(await heartbeat());
        expect(eligible()).toBe(false);
      }
      // Same vault, enrollment and counters. A fresh authenticated relay
      // generation has no owner. No close callback or terminal phone frame.
      const env = makeEnv(fixture.db);
      const web = await signInWeb(app,env);
      const vault = await linkPrimaryVault(app,env,web.sessionCookieValue!);
      mac.authorization = "Bearer " + vault.vaultToken;
      apply(await heartbeat());
      expect(eligible()).toBe(true);
      expect(eligible(1)).toBe(false);
      const lost = await row();
      expect(lost).toMatchObject({state:"abandoned",end_reason:"lost_owner",error_code:null,
        completed:31,total:34,finished:0,updated_at:expect.any(String)});
      apply(await heartbeat());
      expect(eligible()).toBe(true);
      expect(await row()).toEqual(lost);
      const hub = await fixture.mf.dispatchFetch(api+"vaults/hub",{headers:{cookie:web.sessionCookieHeader!}});
      expect(await hub.json()).toMatchObject({devices:[{history:{...counts,paused:true,endReason:"lost_owner"}}]});
    } finally { ws.close(); }
  });

  it("retires a replaced route even with a live old socket", async () => {
    const {connect,heartbeat,row} = await importFixture();
    const ws = await connect();
    ws.send(JSON.stringify(counts));
    await vi.waitFor(async () => expect((await heartbeat()).progress).toEqual(counts));
    expect((await heartbeat([{device_id:"fixture",bearer_hash:await sha256Hex("rotated")}])).progress).toBeUndefined();
    ws.send(JSON.stringify(done));
    await vi.waitFor(async () => expect(await row()).toMatchObject({state:"superseded",end_reason:"superseded",finished:0}));
  });

  it("preserves the gate on an inconclusive read and retires a removed owner on the next roster", async () => {
    const {connect,heartbeat,row,mac} = await importFixture();
    const ws = await connect();
    ws.send(JSON.stringify(counts));
    await vi.waitFor(async () => expect((await heartbeat()).progress).toEqual(counts));
    const env = makeEnv(fixture.db);
    env.WEB_RELAY = {
      idFromName: () => ({}),
      get: () => ({fetch: async () => { throw Error("offline"); }}),
    } as unknown as DurableObjectNamespace;
    const reply = await app.request(api+"vaults/self/heartbeat",{method:"POST",headers:mac,body:"{}"},env);
    expect(reply.status).toBe(503);
    expect(await row()).toMatchObject({state:"active",finished:0});
    expect((await heartbeat([])).progress).toBeUndefined();
    expect(await row()).toMatchObject({state:"superseded",end_reason:"superseded",finished:0});
    ws.close();
  });

  it("retains only the current run across seeded late reports, disconnects and completions", async () => {
    const {heartbeat,auth} = await importFixture();
    const store = new D1AccountStore(fixture.db);
    const route = await sha256Hex(auth.authorization.slice(7));
    const device = await store.phoneRoute(route);
    if (typeof device === "number" || !device.enrollmentId) throw Error("unlinked");
    const enrollment = device.enrollmentId;
    const vault = device.tokenHash;
    const owner = {enrollment,route,vault};
    const vaultId = await fixture.db.prepare("SELECT vault_id FROM account_devices WHERE id=?")
      .bind(enrollment).first<string>("vault_id");
    const transfers = store.transfers;
    let seed = 747;
    const random = () => (seed = (Math.imul(seed,1664525) + 1013904223) >>> 0);
    let run = "0";
    let active = false;
    let finished = false;
    for (let step = 1; step <= 64; step++) {
      const old = String(random() % (Number(run) || 1));
      switch (random() >>> 29) {
        case 0: case 1: case 2:
          run = String(step);
          await transfers.report(owner,counts,run,true);
          active = true;
          finished = false;
          break;
        case 3:
          await transfers.end(enrollment,run,"cancelled");
          active = false;
          break;
        case 4:
          if (active) {
            await transfers.report(owner,done,run,false);
            active = false;
            finished = true;
          }
          break;
        case 5: await transfers.end(enrollment,old,"lost_owner"); break;
        case 6: if (run !== "0") await transfers.report(owner,done,old,false); break;
        case 7: if (run !== "0") await transfers.report(owner,counts,run,false); break;
      }
      const state = await transfers.snapshot(vaultId!, async () => [{enrollment,route,run}]);
      expect(!!state.progress).toBe(active);
      expect(state.history.get(enrollment)?.finished ?? false).toBe(finished);
    }
    expect((await heartbeat()).progress).toBeUndefined();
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
    expect((await read()).devices[0].history).toEqual({...counts,paused:true});
    const dashboard = async () => (await mf.dispatchFetch(api+"vaults/dashboard", {
      headers:{cookie,"X-Dashboard-Offset":"0"},
    })).json();
    expect(await dashboard()).not.toHaveProperty("progress");
    const heartbeat = await mf.dispatchFetch(api+"vaults/self/heartbeat", {method:"POST",headers:mac,body:"{}"});
    expect(await heartbeat.json()).not.toHaveProperty("progress");
    const estimate = {...counts, phase:"samples",percent:42,etaSeconds:180};
    expect((await post(estimate)).status).toBe(204);
    expect((await read()).devices[0].history).toEqual({...counts,phase:"samples",percent:42,paused:true});
    for (const bad of [{...estimate,phase:"custom"}, {...estimate,percent:100},
        {...estimate,etaSeconds:-1}, {...estimate,etaSeconds:0.5}, {...estimate,extra:"no"}]) {
      expect((await post(bad)).status).toBe(400);
    }
    expect(await dashboard()).not.toHaveProperty("progress");
    const done = {...counts,completed:51,finished:true};
    expect((await post(done)).status).toBe(204);
    const {devices} = await read();
    expect(devices[0].history).toEqual({...done,endReason:"finished"});
    expect(await dashboard()).not.toHaveProperty("progress");
    expect((await mf.dispatchFetch(hub + "/devices/" + devices[0].id + "/revoke",
      {method:"POST",headers:{cookie,origin}})).status).toBe(200);
    expect((await post(counts)).status).toBe(403);
    expect((await read()).devices).toEqual([]);
  });
});
