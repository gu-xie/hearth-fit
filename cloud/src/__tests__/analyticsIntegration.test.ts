import { buildSync } from "esbuild";
import { chromium, type Page } from "playwright-core";
import { expect, it } from "vitest";
import { createApp } from "../app";
import { analyticsFixture } from "./analyticsFixture";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInWeb } from "./testHelpers";

const origin = "https://app.hearthfit.app";
const snapshot = (page: Page) => page.evaluate(`new Promise(resolve => {
  const open = indexedDB.open("hearth-dashboard");
  open.onsuccess = () => {
    const db = open.result;
    const read = db.transaction("snapshots").objectStore("snapshots").get("latest");
    read.onsuccess = () => {
      const r = read.result?.report;
      resolve(r ? [r.vault_revision,r.days.length,r.workouts.length,r.strength.length,r.cardio.length] : null);
    };
    db.close();
  };
})`);

// Real Worker, CSP, session, D1, Durable Object, WebSocket and browser storage.
// Only the Mac's responses are synthetic. Block all non-Worker requests.
it("joins paged analytics, drills into routes and sleep, exports and restores just the last complete revision", async () => {
  const script = buildSync({entryPoints:["src/index.ts"],bundle:true,write:false,format:"esm"}).outputFiles[0].text;
  const fixture = await createTestD1(script);
  const browser = await chromium.launch({channel:"chrome",headless:true});
  try {
    const app = createApp({oauthClient:makeOAuthClient(OWNER_IDENTITY)});
    const env = makeEnv(fixture.db);
    const owner = await signInWeb(app,env);
    const vault = await linkPrimaryVault(app,env,owner.sessionCookieValue!);
    const {mf} = fixture;
    const upgrade = await mf.dispatchFetch(origin+"/api/v1/vaults/self/web",{
      headers:{authorization:"Bearer "+vault.vaultToken,Upgrade:"websocket","X-Analytics-Version":"2"},
    });
    expect(upgrade.headers.get("X-Analytics-Units")).toBe("1");
    const mac = upgrade.webSocket!;
    mac.accept();
    const respond = analyticsFixture();
    let offline = false, changing = false, revision = 81, interleave = false;
    const requests:string[] = [];
    mac.addEventListener("message",e=>{
      const frame = JSON.parse(String(e.data));
      requests.push(frame.analytics?.kind ?? "sleep");
      const report = respond(frame);
      if (frame.analytics?.kind==="overview") Object.assign(report,{display_units:{weight:"lb",distance:null}});
      report.vault_revision=revision;
      if (changing && frame.analytics?.kind!=="cardio") report.vault_revision++;
      if (interleave && frame.analytics?.kind==="daily") {
        interleave = false;
        revision++;
        mac.send(JSON.stringify({type:"changed"}));
      }
      mac.send(JSON.stringify({id:frame.id,state:offline?"paused":"online",report:offline?undefined:report}));
    });
    const page = await browser.newPage({viewport:{width:1440,height:900}});
    page.setDefaultTimeout(6000);
    const errors:string[] = [];
    page.on("pageerror",error=>errors.push(error.name));
    await page.clock.install();
    await page.routeWebSocket("**/*", async client => {
      const result = await mf.dispatchFetch(origin+"/api/v1/vaults/dashboard/events", {
        headers:{Upgrade:"websocket",origin,cookie:owner.sessionCookieHeader!},
      });
      const watch = result.webSocket!;
      watch.accept();
      watch.addEventListener("message", event=>client.send(String(event.data)));
      client.onClose(()=>{ if (watch.readyState===1) watch.close(); });
    });
    await page.route("**/*",async route=>{
      const req = route.request(), url = new URL(req.url());
      if (url.origin!==origin || url.search || (req.method()!=="GET" && url.pathname!=="/api/v1/auth/logout")) {
        errors.push("unexpected request");
        return route.abort();
      }
      const res = await mf.dispatchFetch(url.href,{method:req.method(),headers:{...req.headers(),cookie:owner.sessionCookieHeader!}});
      await route.fulfill({status:res.status,headers:Object.fromEntries(res.headers),
        body:res.body ? Buffer.from(await res.arrayBuffer()) : ""});
    });
    const nav = async (name: RegExp)=>{
      if (page.viewportSize()!.width<980) await page.locator(".ov-top button").first().click();
      await page.getByRole("navigation",{name:"Analytics"}).getByRole("button",{name}).click();
    };
    await page.goto(origin);
    await page.getByText("Training estimate",{exact:true}).waitFor();
    expect(await page.locator(".ov-number").nth(1).textContent()).toMatch(/ lb$/);
    expect(await page.locator(".ov-number").nth(2).textContent()).toMatch(/ mi$/);
    const complete = [81,400,320,160,160];
    expect(await snapshot(page)).toEqual(complete);
    // Subscription open revalidates once, covering any race with the first read.
    await expect.poll(()=>requests.filter(k=>k==="overview").length).toBe(2);
    const before = requests.length;
    await page.clock.fastForward(601000);
    expect(requests).toHaveLength(before);
    mac.send(JSON.stringify({type:"changed"}));
    await expect.poll(()=>requests.length).toBe(before+1);
    await nav(/^Workouts/);
    expect(requests.slice(before)).toEqual(["overview"]);
    const download = page.waitForEvent("download");
    await page.getByRole("button",{name:/Export CSV/}).click();
    const csv = await (await download).createReadStream();
    let text = "";
    for await (const chunk of csv) text+=chunk;
    expect(text.trim().split("\r\n")).toHaveLength(73);
    expect(text).toContain("Volume (lb)");
    expect(text).toContain("Distance (mi)");
    expect(text).not.toMatch(/latitude|longitude|route|notes|token/i);
    await page.locator("tr[data-workout]").first().click();
    await page.locator(".hfw-route svg").first().waitFor();
    expect(await page.locator(".hfw-route").innerText()).toContain(" mi");
    const fragment = new URLSearchParams(new URL(page.url()).hash.slice(1));
    expect([...fragment.keys()].sort()).toEqual(["from","to","view","wk"]);
    expect(fragment.get("wk")).toMatch(/^wk_[a-f0-9]{32}$/);
    await page.getByRole("button",{name:"Close",exact:true}).click();
    await page.setViewportSize({width:390,height:844});
    for (const name of [/^Strength$/, /^Cardio$/, /^Training Load$/, /^Recovery & Sleep$/, /^Sleep$/]) {
      await nav(name);
      expect(await page.evaluate("document.documentElement.scrollWidth")).toBe(390);
    }
    await page.getByRole("button",{name:"Trends",exact:true}).click();
    await page.getByText(/Schedule consistency/).first().waitFor();
    changing = true;
    mac.send(JSON.stringify({type:"changed"}));
    await page.locator(".hv-snapshot").waitFor();
    expect(await snapshot(page)).toEqual(complete);
    const failed = requests.length;
    await page.clock.fastForward(61000);
    expect(requests).toHaveLength(failed);
    changing = false;
    offline = true;
    await page.reload();
    await page.locator(".hv-snapshot").waitFor();
    await page.locator(".sleep-report").waitFor();
    await nav(/^Workouts/);
    await page.locator("tr[data-workout]").first().click();
    await page.locator(".hfw-route svg").first().waitFor();
    expect(await page.locator(".hfw-route").innerText()).toContain(" mi");
    await page.getByRole("button",{name:"Close",exact:true}).click();
    await nav(/^Account$/);
    offline = false;
    // A second commit and signal arrive during the first commit's daily
    // page. The pending invalidation must survive rejection of the torn read.
    revision = 82;
    interleave = true;
    mac.send(JSON.stringify({type:"changed"}));
    await expect.poll(()=>snapshot(page)).toEqual([83,400,320,160,160]);
    await page.locator(".hv-snapshot").first().waitFor({state:"detached"});
    await page.getByRole("button",{name:"Revoke this browser"}).click();
    await page.getByText("Your vault on the web").waitFor();
    expect(await snapshot(page)).toBeNull();
    expect(errors).toEqual([]);
    mac.close(1000);
  } finally {
    await browser.close();
    await fixture.dispose();
  }
},30000);
