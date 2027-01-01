// Run after npm ci in cloud/. Intercept every request in an isolated browser.
// Exercise the Worker's real HTML, script, CSP and styles without a live vault.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { mkdir } from "node:fs/promises";
import { fileURLToPath } from "node:url";

const cloud = new URL("../../cloud/", import.meta.url);
const require = createRequire(cloud);
const { chromium } = require("playwright-core");
const { buildSync } = require("esbuild");
const bundle = buildSync({
  absWorkingDir:fileURLToPath(cloud), bundle:true, write:false, platform:"node", format:"esm",
  stdin:{resolveDir:fileURLToPath(cloud), contents:`
    export { createApp } from "./src/app";
    export { isNightReport, isSleepTrends } from "./src/dashboardReport";
    export { syntheticSleep } from "./src/__tests__/syntheticSleep";
  `},
}).outputFiles[0];
const { createApp, syntheticSleep, isNightReport, isSleepTrends } =
  await import("data:text/javascript;base64,"+Buffer.from(bundle.contents).toString("base64"));
const app = createApp();
const origin = "https://dashboard.invalid";
const out = process.argv[2];
if (out) await mkdir(out, {recursive:true});
const browser = await chromium.launch({channel:"chrome", headless:true});
try {
  const page = await browser.newPage({timezoneId:"UTC", viewport:{width:1280,height:860}, colorScheme:"dark"});
  page.setDefaultTimeout(4500);
  const errors = [], selections = [];
  page.on("pageerror", e=>errors.push(e.message));
  page.on("console", m=>{ if (m.type() === "error") errors.push(m.text()); });
  let fixture = syntheticSleep();
  const save = async name => {
    if (!out) return;
    const original = page.viewportSize();
    await page.evaluate(()=>window.scrollTo(0,0));
    const height = await page.evaluate(()=>document.documentElement.scrollHeight);
    await page.setViewportSize({...original,height});
    await page.screenshot({path:out+"/"+name+".png",animations:"disabled"});
    await page.setViewportSize(original);
  };
  await page.route("**/*", async route=>{
    const request = route.request();
    const url = new URL(request.url());
    assert.equal(request.method(),"GET");
    assert.equal(url.origin,origin);
    assert.equal(url.search,"");
    if (url.pathname === "/api/v1/vaults/dashboard") {
      const key = request.headers()["x-dashboard-night"];
      selections.push(key);
      const { data, trends, selected } = fixture;
      let report = data.report;
      if (key === "trends") {
        assert(isSleepTrends(trends));
        report = trends;
      } else if (key) {
        report = structuredClone(selected);
        if (key !== "latest") {
          report.sleep_date = key;
          if (key === report.days.at(-1).date && !report.days.at(-1).sleep) {
            report.sleep_night = null;
          }
        }
        assert(isNightReport(report));
      }
      return route.fulfill({json:{...data,report}});
    }
    assert(["/","/account-ui.js","/account-ui.css","/theme-init.js"].includes(url.pathname));
    const result = await app.request(request.url());
    return route.fulfill({headers:Object.fromEntries(result.headers),status:result.status,body:await result.text()});
  });
  const click = name=>page.getByRole("button",{name,exact:true}).click();
  const see = async text=>page.getByText(text,{exact:false}).first().waitFor();
  const fits = async () => assert.deepEqual(await page.evaluate(() =>
    [...document.querySelectorAll("html, .sleep-report, .sleep-report *")].filter(e=>
      e.clientWidth && e.scrollWidth > e.clientWidth+1 && !e.matches("input,.hypnogram,.track,.tick,.sleep-plot,.day-bar"))
      .map(e=>e.className || e.tagName)),[]);
  const open = async () => {
    await page.goto(origin);
    await page.locator(".tile.sleep").click();
    await page.locator(".result").waitFor();
    assert.equal(selections.at(-1),"latest");
  };
  await open();
  for (const s of ["Solid sleep with a long morning pause","7h 20m","Awake time 50m","Awakenings 1",
    "Continuity 90%","Efficiency 80%","39%","48%","14%","Duration only","Recorded by Apple Watch"]) await see(s);
  assert.equal(await page.locator(".goal > strong").innerText(),"92");
  assert.equal(await page.locator("form,input:not([type=range]),video").count(),0);
  for (const [size,width,height] of [["wide",1280,860],["narrow",390,844]]) {
    await page.setViewportSize({width,height});
    for (const colorScheme of ["dark","light"]) {
      await page.emulateMedia({colorScheme});
      await fits();
      const cols = await page.locator(".sleep-column").evaluateAll(els=>els.map(e=>e.offsetLeft));
      assert.equal(cols[0] === cols[1],size==="narrow");
      await save(size+"-"+colorScheme);
    }
    await page.evaluate(()=>document.documentElement.style.fontSize="200%");
    await fits();
    await page.evaluate(()=>document.documentElement.style.removeProperty("font-size"));
  }
  const slider = page.getByRole("slider");
  await slider.press("ArrowRight");
  assert.match(await slider.getAttribute("aria-valuetext"),/REM/);
  await slider.press("ArrowLeft");
  assert.match(await slider.getAttribute("aria-valuetext"),/4:00 AM, Awake/);
  await page.locator(".hypnogram").hover({position:{x:20,y:12}});
  assert.match(await slider.getAttribute("aria-valuetext"),/Core/);
  await page.locator(".source").click();
  await see("Android wearable");
  await click("Done");
  await click("30-day average");
  await see("30-day average 7h 34m");
  await fits();
  await save("average-narrow-light");
  await page.setViewportSize({width:1280,height:860});
  await page.emulateMedia({colorScheme:"dark"});
  await save("average-wide-dark");
  await click("Trends");
  await see("Schedule consistency");
  assert.equal(selections.at(-1),"trends");
  await click("Show naps");
  await save("trends-wide-dark");
  for (const n of [90,30,7]) {
    await click(n+"D");
    assert.equal(await page.locator(".night-row").count(),n);
  }
  await page.setViewportSize({width:390,height:844});
  await fits();
  await save("trends-narrow-dark");
  await page.locator(".night-row").nth(2).click();
  await see("Tue, Oct 13");
  assert.equal(selections.at(-1),"2026-10-13");
  await click("Trends");
  await see("Before Oct 13");
  await page.locator(".night-row").nth(2).click();
  await see("Tue, Oct 13");
  await click("Next night");
  await see("Wed, Oct 14");
  await click("Next night");
  await see("Thu, Oct 15");
  assert.equal(selections.at(-1),"latest");
  assert.equal(page.url(),origin+"/");
  assert.equal(await page.evaluate(()=>localStorage.length+sessionStorage.length),0);
  for (const [prior,minutes,score] of [[6,360,75],[7,480,100],[30,540,100]]) {
    fixture = syntheticSleep(prior);
    fixture.selected.sleep_night.asleep_ms = minutes*60000;
    await open();
    assert.equal(await page.locator(".goal > strong").innerText(),String(score));
    await click("30-day average");
    await see(prior<7 ? "6 of 7 prior nights available" : "Based on "+prior+" of 30 nights");
    await see("30-day average "+(prior<7 ? "—" : "7h 34m"));
    await click("Trends");
    await see("Schedule consistency");
    assert.equal(await page.locator(".fact strong").nth(2).innerText(),
      prior<7 ? "—" : "7h 34m");
  }
  fixture = syntheticSleep();
  const n = fixture.selected.sleep_night;
  const {start_ms, end_ms, start_zone_offset_sec, end_zone_offset_sec} = n;
  n.stages = [{start_ms,end_ms:start_ms+600000,stage:"unknown"},
    {start_ms:start_ms+600000,end_ms,stage:"unspecified"}];
  Object.assign(n,{headline:"Close to your sleep goal",awakenings:null,in_bed_ms:null,partial:true});
  fixture.selected.sleep_naps.push({...fixture.selected.sleep_naps[0],split_gap_ms:3600000});
  await open();
  for (const label of ["Stages not recorded","Partial stage data","Another sleep period","60m gap",
    "Asleep (unspecified)","Time in bed not recorded","Continuity —"]) {
    if (label==="60m gap") await page.getByText("Another sleep period",{exact:false}).click();
    await see(label);
  }
  assert.equal(await page.locator(".block.unknown").count(),1);
  for (const key of ["awake","deep","core","rem"])
    assert.equal(await page.locator(".stage-row."+key+" .stage-value strong").innerText(),"—");
  n.headline="Estimated sleep: 7h 20m";
  n.stages=[{start_ms,end_ms,stage:"unknown"}];
  await open();
  await see("Estimated from session length");
  n.start_zone_offset_sec=-21600;
  n.end_zone_offset_sec=-18000;
  await open();
  await see("UTC−6 → UTC−5");
  // Today has a nap, but "latest" still means yesterday's main sleep.
  fixture = syntheticSleep();
  const { selected } = fixture;
  selected.sleep_date=selected.days.at(-2).date;
  selected.days.at(-1).sleep=null;
  fixture.trends.sleep_trends[89] = {nap_ms:selected.sleep_naps[0].asleep_ms};
  await open();
  await see("Last night hasn't synced yet");
  await see("Wed, Oct 14");
  const napLabel = "Thu, Oct 15 · Nap only · 32m";
  const napRow = page.locator(".night-row").first();
  const napBars = page.locator(".sleep-plot .day-bar:last-of-type");
  for (const showNaps of [false,true]) {
    await click("Trends");
    await see("Schedule consistency");
    if (showNaps) await click("Show naps");
    await page.getByRole("button",{name:"Show naps",pressed:showNaps}).waitFor();
    assert.equal(await napBars.count(),2);
    for (const bar of await napBars.all()) {
      assert.equal(await bar.getAttribute("aria-label"),napLabel);
      // Inspection defaults to today. Move away first to exercise each focus handler.
      await page.locator(".day-bar:nth-last-of-type(2)").first().focus();
      assert.match(await page.locator(".inspection").innerText(),/^Wed, Oct 14/);
      await bar.focus();
      assert.equal(await page.locator(".inspection").innerText(),napLabel);
    }
    const rowText = await napRow.innerText();
    assert.match(rowText,/Nap only · 32m/);
    assert.match(rowText,/No overnight sleep/);
    assert.doesNotMatch(rowText,/No data|Other sleep/);
    await (showNaps ? napBars.first() : napRow).click();
    await see("No overnight sleep recorded");
    assert.equal(selections.at(-1),"2026-10-15");
    await see("Thu, Oct 15");
    await see("Other sleep");
    await see("Nap · 32m");
  }
  fixture.selected={...fixture.data.report,sleep_night:{start_ms,end_ms,start_zone_offset_sec,end_zone_offset_sec,stages:n.stages}};
  await open();
  await see("Update the vault");
  await see("Wed, Oct 14");
  await click("Trends");
  await see("Duration · 30 days");
  assert(!await page.getByText("Schedule consistency").count());
  fixture=syntheticSleep();
  fixture.selected.days.forEach(d=>d.sleep=null);
  fixture.selected.sleep_night=null;
  await open();
  await see("No overnight sleep recorded");
  await see("Other sleep");
  assert.equal(await page.locator(".goal > strong").innerText(),"—");
  fixture.selected.sleep_naps=[];
  await open();
  assert.equal(await page.getByText("Other sleep").count(),0);
  assert.deepEqual(errors,[]);
  console.log("PASS Sleep web · Night, charts, Trends, keyboard, navigation, themes, 200% text, privacy");
} finally {
  await browser.close();
}
