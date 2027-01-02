import { buildSync } from "esbuild";
import { chromium, type BrowserContextOptions } from "playwright-core";
import { expect, inject } from "vitest";
import { createApp } from "../app";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInWeb } from "./testHelpers";

export const origin = "https://app.hearthfit.app";

// Run the production Worker, CSP, D1 and socket relay. The synthetic Mac is
// the only substituted peer. No browser request can reach a public service.
async function linkedWorker() {
  const script = buildSync({entryPoints:["src/index.ts"],bundle:true,write:false,format:"esm"}).outputFiles[0].text;
  const fixture = await createTestD1(script);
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
    expect(upgrade.headers.get("X-Analytics-Canonical")).toBe("1");
    const mac = upgrade.webSocket!;
    mac.accept();
    return {mf, owner, mac, dispose:fixture.dispose};
  } catch (error) {
    await fixture.dispose();
    throw error;
  }
}

export async function browserRelay(options:BrowserContextOptions) {
  // Open a fresh connection alongside the authenticated Worker. If either
  // fails, wait for the other resource so it can be closed too.
  const [client, server] = await Promise.allSettled([
    chromium.connect(inject("dashboardChrome")),
    linkedWorker(),
  ]);
  if (client.status==="rejected") {
    if (server.status==="fulfilled") await server.value.dispose();
    throw client.reason;
  }
  const browser=client.value;
  if (server.status==="rejected") {
    await browser.close();
    throw server.reason;
  }

  const {mf, owner, mac, dispose:disposeWorker}=server.value;
  async function dispose() {
    try {
      // Close contexts first to flush any requested video.
      await Promise.all(browser.contexts().map(context=>context.close()));
    } finally {
      await browser.close();
      mac.close(1000);
      await disposeWorker();
    }
  }
  try {
    const page=await browser.newPage(options);
    const errors:string[] = [];
    page.on("pageerror",error=>errors.push(error.name));
    await page.routeWebSocket("**/*", async client => {
      if (client.url()!=="wss://app.hearthfit.app/api/v1/vaults/dashboard/events") { errors.push("unexpected socket"); return client.close(); }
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
    return {page,mac,errors,dispose};
  } catch (error) {
    await dispose();
    throw error;
  }
}
