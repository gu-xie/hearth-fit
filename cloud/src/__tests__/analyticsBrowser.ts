import { buildSync } from "esbuild";
import type { Page } from "playwright-core";
import { expect } from "vitest";
import { createApp } from "../app";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInWeb } from "./testHelpers";

export const origin = "https://app.hearthfit.app";

// Run the production Worker, CSP, D1 and socket relay. The synthetic Mac is
// the only substituted peer. No browser request can reach a public service.
export async function browserRelay(page:Page) {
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
    return {mac,errors,dispose:fixture.dispose};
  } catch (error) {
    await fixture.dispose();
    throw error;
  }
}
