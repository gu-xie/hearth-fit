import { buildSync } from "esbuild";
import { chromium, type Page } from "playwright-core";
import { expect, inject, it } from "vitest";
import { createApp } from "../app";
import { analyticsFixture } from "./analyticsFixture";
import { syntheticDashboard } from "./syntheticDashboard";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInWeb } from "./testHelpers";

const origin = "https://app.hearthfit.app";
const stored = (page: Page) => page.evaluate<number | undefined>(`new Promise(resolve => {
  const open = indexedDB.open("hearth-dashboard");
  open.onsuccess = () => {
    const db = open.result;
    const read = db.transaction("snapshots").objectStore("snapshots").get("latest");
    read.onsuccess = () => resolve(read.result?.report.vault_revision);
    db.close();
  };
})`);

// Real Worker, D1, WebSocket, Chrome and IndexedDB. No external requests.
it("restores a scoped snapshot, recovers on restart and clears on revoke and offline sign-out", async () => {
  const script = buildSync({entryPoints:["src/index.ts"],bundle:true,write:false,format:"esm"}).outputFiles[0].text;
  const fixture = await createTestD1(script);
  const browser = await chromium.connect(inject("dashboardChrome"));
  const dir = process.env.DASHBOARD_VIDEO;
  const viewport = {width:1280,height:860};
  const context = await browser.newContext({viewport, recordVideo:dir ? {dir,size:viewport} : undefined});
  const app = createApp({oauthClient:makeOAuthClient(OWNER_IDENTITY)});
  const env = makeEnv(fixture.db);
  const owner = await signInWeb(app,env);
  const vault = await linkPrimaryVault(app,env,owner.sessionCookieValue!);
  await fixture.db.prepare("UPDATE vaults SET app_version='0.2.4' WHERE id=?").bind(vault.vaultId).run();
  let cookie = owner.sessionCookieHeader!;
  const authorization = "Bearer " + vault.vaultToken;
  const {mf} = fixture;
  const start = async (revision:number) => {
    const ws = (await mf.dispatchFetch(origin+"/api/v1/vaults/self/web",{
      headers:{authorization,Upgrade:"websocket"},
    })).webSocket!;
    ws.accept();
    ws.addEventListener("message", e => {
      const {report} = syntheticDashboard();
      report.vault_revision = revision;
      report.days[89].readiness = revision;
      ws.send(JSON.stringify({id:JSON.parse(String(e.data)).id,state:"online",report}));
    });
    return ws;
  };
  const page = await context.newPage();
  page.setDefaultTimeout(5000);
  const poll = () => page.evaluate('window.dispatchEvent(new Event("online"))');
  const banner = page.locator(".snapshot");
  try {
    // This test drives connectivity changes explicitly. Never open a real socket.
    await context.routeWebSocket("**/*", ws => ws.close());
    await context.route("**/*", async route => {
      const request = route.request();
      const url = new URL(request.url());
      const update = request.method()==="POST" && url.pathname==="/api/v1/vaults/"+vault.vaultId+"/update";
      if (url.origin !== origin || (request.method() !== "GET" && !update)) return route.abort();
      const res = await mf.dispatchFetch(url.href,{method:request.method(),headers:{cookie,...request.headers()}});
      await route.fulfill({status:res.status,headers:Object.fromEntries(res.headers),body:res.body ?
        Buffer.from(await res.arrayBuffer()) : ""});
    });
    await page.clock.install();
    let mac = await start(81);
    const hubRead = page.waitForResponse(origin+"/api/v1/vaults/hub");
    await page.goto(origin + "/#view=strength");
    await page.getByRole("heading", {name:"Update your Mac vault to see analytics"}).waitFor();
    const prompt = await page.locator("main").innerText();
    expect(prompt).toContain("Hearth Fit Vault 0.2.4");
    expect(prompt).toContain("Analytics requires version 0.2.5 or later");
    expect(await page.locator(".sheet").count()).toBe(0);
    const install = page.getByRole("button",{name:"Update vault",exact:true});
    const selected = page.locator('nav[aria-label="Analytics"] [aria-current="page"]');
    await hubRead;
    expect(await selected.innerText()).toBe("Strength");
    expect(new URL(page.url()).hash).toBe("#view=strength");
    expect(await install.count()).toBe(0);
    if (dir) await page.screenshot({path:dir+"/no-offer.png"});
    const updates = (await mf.dispatchFetch(origin+"/api/v1/vaults/self/updates", {
      headers:{authorization,Upgrade:"websocket"},
    })).webSocket!;
    updates.accept();
    const triggered:string[] = [];
    updates.addEventListener("message", e=>triggered.push(String(e.data)));
    updates.send(JSON.stringify({type:"update_status",current_version:"0.2.4",
      available_version:"0.2.5",channel:"stable"}));
    await page.getByRole("link",{name:"Cardio",exact:true}).click();
    await install.waitFor();
    expect(await selected.innerText()).toBe("Cardio");
    expect(new URL(page.url()).hash).toBe("#view=cardio");
    expect(await page.locator(".sheet").count()).toBe(0);
    if (dir) {
      await page.screenshot({path:dir+"/update-desktop.png"});
      await page.setViewportSize({width:390,height:844});
      await page.screenshot({path:dir+"/update-mobile.png"});
      await page.setViewportSize(viewport);
    }
    await install.click();
    await page.getByRole("button",{name:"Update requested",disabled:true}).waitFor();
    await expect.poll(()=>triggered).toEqual(['{"type":"trigger_update"}']);
    expect(new URL(page.url()).hash).toBe("#view=cardio");
    updates.close(1000);
    await page.getByRole("button", {name:"View Health"}).click();
    expect(page.url()).toBe(origin + "/");
    await page.locator(".sheet").waitFor();
    await expect.poll(() => stored(page)).toBe(81);
    mac.close(1000,"test stop");
    await poll();
    await banner.getByText(/Last synced/).waitFor();
    expect(await banner.textContent()).toContain("Mac vault offline");
    await page.clock.fastForward(240000);
    await banner.getByText(/Mac vault offline · showing data from .*4 min ago/).waitFor();
    expect(await page.locator(".sheet").count()).toBe(1);
    await page.reload();
    await banner.getByText(/Mac vault offline/).waitFor();
    const tab = await context.newPage();
    await tab.goto(origin);
    await tab.locator(".snapshot").getByText(/Mac vault offline/).waitFor();
    await tab.close();
    mac = await start(85);
    await poll();
    await expect.poll(() => stored(page)).toBe(85);
    await banner.waitFor({state:"detached"});
    mac.close(1000);
    cookie = (await signInWeb(app,env)).sessionCookieHeader!;
    await page.reload();
    await page.locator(".reconnecting").waitFor();
    expect(await stored(page)).toBeUndefined();
    const center = await page.locator("main").boundingBox();
    expect(Math.abs(center!.x + center!.width/2 - viewport.width/2)).toBeLessThan(2);
    expect(Math.abs(center!.y + center!.height/2 - viewport.height/2)).toBeLessThan(2);
    mac = await start(86);
    await poll();
    await expect.poll(() => stored(page)).toBe(86);
    mac.close(1000);
    await poll();
    await banner.getByRole("button",{name:"Sign out"}).click();
    await page.getByText(/View cleared/).waitFor();
    expect(await stored(page)).toBeUndefined();
    expect(await page.locator(".sheet").count()).toBe(0);
    mac = await start(87);
    await page.reload();
    await expect.poll(() => stored(page)).toBe(87);
    // A failed account logout must still clear this dashboard and its stored report.
    const account = await context.newPage();
    await account.goto(origin + "/account");
    await account.getByRole("button", {name:"Sign out this browser"}).click();
    await account.getByText(/still be signed in/).waitFor();
    await page.getByText("Your vault on the web").waitFor();
    expect(await stored(page)).toBeUndefined();
    await account.close();
    await page.reload();
    await expect.poll(() => stored(page)).toBe(87);
    // A live analytics-capable socket can precede the next version heartbeat.
    const capable = (await mf.dispatchFetch(origin+"/api/v1/vaults/self/web", {
      headers:{authorization, Upgrade:"websocket", "X-Analytics-Version":"2"},
    })).webSocket!;
    capable.accept();
    const respond = analyticsFixture();
    capable.addEventListener("message", e => {
      const frame = JSON.parse(String(e.data));
      capable.send(JSON.stringify({id:frame.id, state:"online", report:respond(frame)}));
    });
    await poll();
    await page.getByRole("navigation", {name:"Analytics"}).waitFor();
    await page.getByText("Training estimate",{exact:true}).waitFor();
    expect(await page.getByText("Update your Mac vault to see analytics").count()).toBe(0);
    mac = await start(88);
    await poll();
    await page.getByRole("heading", {name:"Update your Mac vault to see analytics"}).waitFor();
    expect(await selected.innerText()).toBe("Overview");
    expect(await page.locator(".sheet, .ov-root").count()).toBe(0);
    const revoke = await mf.dispatchFetch(origin+"/api/v1/vaults/self/unlink",{method:"POST",headers:{authorization}});
    expect(revoke.status).toBe(200);
    await poll();
    await page.getByText("Set up your Mac vault").waitFor();
    await expect.poll(() => stored(page)).toBeUndefined();
    mac.close(1000);
  } finally {
    await context.close();
    await browser.close();
    await fixture.dispose();
  }
},30000);
