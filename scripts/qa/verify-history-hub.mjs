// Exercise the unmodified Worker UI without a network, account or device.
import assert from "node:assert/strict";
import {createRequire} from "node:module";
import {fileURLToPath} from "node:url";
const cloud = new URL("../../cloud/",import.meta.url);
const require = createRequire(cloud);
const {chromium} = require("playwright-core");
const {buildSync} = require("esbuild");
const bundle = buildSync({absWorkingDir:fileURLToPath(cloud),bundle:true,write:false,platform:"node",
  format:"esm",stdin:{resolveDir:fileURLToPath(cloud),contents:'export {createApp} from "./src/app"'}}).outputFiles[0];
const {createApp} = await import("data:text/javascript;base64,"+Buffer.from(bundle.contents).toString("base64"));
const app = createApp();
const origin = "https://dashboard.invalid";
const browser = await chromium.launch({channel:"chrome",headless:true});
try {
  const dir = process.argv[2];
  const size = {width:960,height:800};
  const page = await browser.newPage({viewport:size,timezoneId:"UTC",recordVideo:dir ? {dir,size} : undefined});
  page.setDefaultTimeout(7500);
  const phases = [["recent",5,"Last 90 days"],["finishing",26,"Sync pending"],["history",39,"Older history"],
    ["samples",78,"Detailed samples"],["finishing",99,"Finishing sync"],["complete",100,"History synced"]];
  let n = 0;
  await page.route("**/*", async route => {
    const req=route.request(), url=new URL(req.url());
    assert.equal(req.method(),"GET");
    assert.equal(url.origin,origin);
    if(url.pathname==="/api/v1/auth/status")
      return route.fulfill({json:{authenticated:true,current_user:{email:"demo@example.com"}}});
    if(url.pathname==="/api/v1/vaults/hub") {
      const [phase,percent]=phases[Math.min(n++,phases.length-1)];
      const history={phase,percent,completed:percent*1000,total:percent*1000,finished:percent===100,
        etaSeconds:percent===100 ? undefined : 60*(100-percent)};
      return route.fulfill({json:{vault:{name:"Demo Mac",online:true,version:"Test"},
        devices:[{id:"test",platform:"ios",name:"Demo iPhone",linked_at:"2026-12-31T12:00:00Z",history}]}});
    }
    assert(["/account","/account-ui.js","/account-ui.css","/theme-init.js"].includes(url.pathname));
    const res=await app.request(req.url());
    return route.fulfill({headers:Object.fromEntries(res.headers),status:res.status,body:await res.text()});
  });
  await page.goto(origin+"/account");
  for (const [,percent,title] of phases) {
    await page.getByText(title,{exact:false}).first().waitFor();
    if(percent<100) await page.getByText(percent+"% of windows",{exact:false}).waitFor();
    assert(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth));
  }
  await page.close();
  console.log("Verified sync phases and interrupted imports.");
} finally {await browser.close();}
