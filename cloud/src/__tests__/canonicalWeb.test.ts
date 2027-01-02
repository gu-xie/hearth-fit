import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import type { Page } from "playwright-core";
import { expect, it } from "vitest";
import expected from "../../../docs/sync/fixtures/canonical-v1/expected.json";
import captures from "../../../vault/contracts/web-canonical-v1.json";
import { browserRelay, origin } from "./analyticsBrowser";
import { TODAY_SLEEP_JS } from "../routes/todaySleep";
import { CANONICAL_JS, TODAY_READINGS_JS } from "../analytics-v2/canonical";

const wire={snapshot:captures.snapshot.wire,changes:captures.changes.wire};
type Operation=keyof typeof wire;
type Workout=typeof wire.snapshot.workouts.workouts[number];
type Records<T>=T[keyof T];
type RecordInput=Records<typeof captures.snapshot.inputs>|Records<typeof captures.changes.inputs>;
const utf8=(a:string,b:string)=>Buffer.compare(Buffer.from(a),Buffer.from(b));
const sha=(s:string)=>createHash("sha256").update(s).digest("hex");
const labels={apple_health:"Apple Health",health_connect:"Health Connect",hearth_fit:"Hearth Fit"};
const label=(k:string)=>labels[k as keyof typeof labels];
const scaled=(n:number|null)=>n===null?null:n/1000;

function encode(v:unknown):string {
  if (Array.isArray(v)) return "["+v.map(encode).join(",")+"]";
  if (v && typeof v==="object") return "{"+Object.entries(v).sort(([a],[b])=>utf8(a,b))
    .map(([k,x])=>JSON.stringify(k)+":"+encode(x)).join(",")+"}";
  if (typeof v==="number" && !Number.isSafeInteger(v)) throw Error("Unsafe semantic number");
  return JSON.stringify(v);
}

// Resolve only the keys selected by the browser against the vault test
// build's pre-redaction projection. The browser receives only the wire half.
// No transfer fixture or reference records are used to reconstruct a screen.
function inputs(source:typeof captures[Operation]) {
  const rows=new Map<string,RecordInput>();
  for (const [key,record] of Object.entries(source.inputs)) {
    const input=structuredClone(record) as RecordInput;
    const d=input.data;
    if ("sources" in d) {
      d.sources.sort((a,b)=>utf8(a.ecosystem,b.ecosystem)||utf8(a.origin_record_id,b.origin_record_id)||utf8(a.device_id,b.device_id));
      d.sets.sort((a,b)=>utf8(a.id,b.id));
      d.review_ids.sort(utf8);
      d.hr.ecosystems.sort(utf8);
    }
    if ("workout_efforts" in d) d.workout_efforts.sort((a,b)=>utf8(a.id,b.id));
    if ("sleep" in d) d.sleep?.stages.sort((a,b)=>a.start_ms-b.start_ms||a.end_ms-b.end_ms||utf8(a.stage,b.stage));
    rows.set(key,input);
  }
  return rows;
}

async function capture(page:Page,operation:Operation|"new_year"|"midnight"|"stale") {
  const golden=operation==="snapshot" || operation==="changes";
  const source=golden?captures[operation]:releaseFixture(operation);
  const rows=inputs(source);
  const report=await page.evaluate(`new Promise(resolve=>{
    const open=indexedDB.open("hearth-dashboard");
    open.onsuccess=()=>{
      const db=open.result, read=db.transaction("snapshots").objectStore("snapshots").get("latest");
      read.onsuccess=()=>resolve(read.result.report);
      db.close();
    };
  })`) as Omit<typeof wire.snapshot.overview,"workouts"|"days"> & {workouts:Workout[];days:typeof wire.snapshot.daily.days;strength:typeof wire.snapshot.strength.workouts};
  const {today,reporting_time_zone,source_counts}=report.canonical;
  expect(report.vault_revision).toBe(source.wire.overview.vault_revision);
  expect(reporting_time_zone).toBe("America/Chicago");
  expect(rows.get("today")!.data).toMatchObject(today);
  expect(rows.get("all")!.data).toEqual({source_counts});
  const lookup=(key:string)=>{const row=rows.get(key);if (!row) throw Error("Unexpected screen input");return row;};
  const days=report.days.filter(d=>d.kind!=="missing").map(d=>{
    const row=lookup(d.date), raw=row.data;
    if (!("hrv_milli_ms" in raw)) throw Error("Missing day");
    expect(d).toMatchObject({steps:raw.steps,readiness:raw.readiness,strain:scaled(raw.strain_milli),
      resting:scaled(raw.rhr_milli_bpm),sleep:raw.sleep?raw.sleep.asleep_ms/60000:null});
    expect(d.hrv[0]?.value??null).toBe(scaled(raw.hrv_milli_ms));
    return row;
  });
  const workouts=report.workouts.map(w=>{
    const row=lookup(w.key),raw=row.data;
    if (!("sources" in raw) || !raw.sources) throw Error("Missing workout");
    expect(w).toMatchObject({activity:raw.subtype,start:raw.start_ms,date:raw.date,duration:raw.active_ms,
      effort:raw.effort,effort_method:raw.effort_method,avg:raw.hr.mean_bpm,peak:raw.hr.peak_bpm,
      hr_samples:raw.hr.sample_count,hr_sources:raw.hr.ecosystems.map(label),
      sources:[...new Set(raw.sources.map(s=>label(s.ecosystem)))].sort(utf8),
      distance:scaled(raw.distance_mm),energy:scaled(raw.active_energy_mkcal)});
    return row;
  });
  const records=[...days,...workouts,lookup("today"),lookup("all")];
  expect(records).toHaveLength(rows.size);
  const digest=(items:RecordInput[])=>sha(encode({version:1,reporting_time_zone,
    records:[...items].sort((a,b)=>utf8(a.kind,b.kind)||utf8(a.id,b.id))}));
  const week=new Set(await page.locator(".ov-week button").evaluateAll(nodes=>nodes.map(n=>n.getAttribute("data-date"))));
  expect(week.size).toBe(7);
  const screens:Record<string,{records:RecordInput[];totals?:unknown}>={
    today:{records:[lookup("today"),lookup("all")]},
    week:{records:[...days,...workouts].filter(r=>"date" in r.data && week.has(r.data.date!))},
    health:{records:[...days,lookup("all")]},
    muscles:{records:report.strength.map(w=>lookup(w.key))},
    workout_details:{records:[]},
  };
  const nav=async (name:RegExp)=>page.getByRole("navigation",{name:"Analytics"}).getByRole("button",{name}).click();
  await nav(/^Workouts/);
  for (const [preset,screen] of [["30D","journal_30d"],["1Y","journal_12m"],["All","journal_all"]]) {
    await page.getByRole("button",{name:preset,exact:true}).click();
    const keys=await page.locator("tr[data-workout]").evaluateAll(nodes=>nodes.map(n=>n.getAttribute("data-workout")!));
    const count=page.locator("[data-active-ms]");
    screens[screen]={records:keys.map(lookup),totals:{workouts:keys.length,
      active_days:Number(await count.getAttribute("data-active-days")),active_ms:Number(await count.getAttribute("data-active-ms"))}};
  }
  for (const w of report.workouts) {
    await page.locator('tr[data-workout="'+w.key+'"]').click();
    const detail=page.locator(".ov-detail-body");
    if (golden) await detail.getByText("Strength session summary",{exact:true}).waitFor();
    else await detail.getByText(/Read-only · Edit on phone/).waitFor();
    expect(await detail.innerText()).toContain(w.effort+"/10");
    const input=lookup(w.key).data;
    if (!("sets" in input) || !input.sets) throw Error("Missing attached sets");
    expect(await detail.locator(".hfw-set").count()).toBe(input.sets.length);
    for (const set of input.sets) expect(await detail.innerText()).toContain(set.reps+" × "+set.weight_g/1000+" kg");
    if (w.hr_samples) expect(await detail.innerText()).toContain(w.hr_sources.join(", ")+" · 120 bpm average · 130 bpm peak · 2 samples");
    screens.workout_details.records.push(lookup(w.key));
    await page.getByRole("button",{name:"Close",exact:true}).click();
  }
  if (!golden) {
    await nav(/^Account$/);
    await page.getByText("Apple Health 4 · Health Connect 2 · Hearth Fit 1",{exact:true}).waitFor();
    writeFileSync(process.env.WEB_CANONICAL_CAPTURE_DIR+"/web-"+operation+".json",
      encode({version:1,revision:report.vault_revision,reporting_date:today.date,reporting_time_zone,records,screens}));
    return;
  }
  await nav(/^Strength/);
  expect(await page.locator('select[aria-label="Exercise"]').inputValue()).toBe("Row");
  expect(await page.getByRole("slider",{name:"Session Working Volume"}).getAttribute("aria-valuetext")).toContain("240");
  await nav(/^Recovery/);
  const strain=page.getByRole("slider",{name:"Daily Strain"});
  expect(Number(await strain.getAttribute("aria-valuemax"))).toBe(report.days.length);
  if (operation==="changes") await strain.press("Home");
  expect(await strain.getAttribute("aria-valuetext")).toContain(operation==="changes"?"50.2":"74.2");
  await nav(/^Account$/);
  await page.getByText("Apple Health 1 · Health Connect 1 · Hearth Fit 1",{exact:true}).waitFor();
  const hashes:Record<string,string>={snapshot:digest(records)};
  for (const [name,screen] of Object.entries(screens)) hashes[name]=digest(screen.records);
  for (const [name,reference] of Object.entries(expected[operation].screens)) {
    expect(hashes[name],name).toBe(reference.sha256);
    if ("totals" in reference) expect(screens[name].totals).toEqual(reference.totals);
  }
  expect(hashes.workout_details).toBe(hashes.journal_all);
  console.log(operation,JSON.stringify(hashes));
  if (process.env.WEB_CANONICAL_CAPTURE_DIR) writeFileSync(process.env.WEB_CANONICAL_CAPTURE_DIR+"/"+operation+".json",
    encode({version:1,revision:report.vault_revision,reporting_date:today.date,reporting_time_zone,records,screens}));
}

it("uses the reporting civil day offline and clamps the anniversary before selecting 12 months",()=>{
  const {calendarStart,todayReadings}=Function(TODAY_SLEEP_JS+TODAY_READINGS_JS+CANONICAL_JS+";return {calendarStart,todayReadings}")();
  expect(calendarStart("2024-02-29","year")).toBe("2023-03-01");
  expect(calendarStart("2024-03-01","year")).toBe("2023-03-02");
  const report=structuredClone(wire.snapshot.overview);
  const end=report.canonical.today.sleep.end_ms;
  expect(todayReadings(report,end-1).sleep).toBeNull();
  expect(todayReadings(report,end).sleep).toBe(480);
  expect(todayReadings(report,Date.parse("2026-11-02T05:59:59Z")).sleep).toBe(480);
  expect(todayReadings(report,Date.parse("2026-11-02T06:00:00Z"))).toMatchObject({
    sleep:null,readiness:null,message:"No sleep recorded last night",steps:null,strain:null,
  });
  expect(report).toEqual(wire.snapshot.overview);
});

it("rerenders an offline Today at Chicago midnight across the repeated hour",()=>{
  const start=Date.parse("2026-11-01T05:00:00Z");
  let now=start, scheduled=0, calls=0, fire=()=>{};
  class Clock extends Date { static now(){ return now; } }
  const timer=(fn:()=>void,delay:number)=>{ fire=fn; scheduled=now+delay; };
  const watch=Function("Date","setTimeout","clearTimeout","document",TODAY_SLEEP_JS+";return watchWakeDate")(
    Clock,timer,()=>{},new EventTarget());
  const life=new AbortController();
  watch(()=>calls++,life.signal,"America/Chicago");
  expect(scheduled-start).toBe(25*3600000);
  expect(calls).toBe(0);
  now=scheduled;
  fire();
  expect(calls).toBe(1);
  expect(scheduled-now).toBe(24*3600000);
  life.abort();
});

it("renders the vault's canonical screen inputs across a merge, deletion and civil-day change",async()=>{
  const dir=process.env.DASHBOARD_VIDEO;
  const viewport={width:1440,height:960};
  const fixture=await browserRelay({viewport,timezoneId:"Pacific/Kiritimati",locale:"en-CA",recordVideo:dir?{dir,size:viewport}:undefined});
  try {
    const {page,mac,errors}=fixture;
    let operation:Operation="snapshot";
    const requests:string[]=[];
    mac.addEventListener("message",event=>{
      const {id,analytics}=JSON.parse(String(event.data));
      const key=analytics.kind==="workout"?analytics.key:analytics.kind;
      const report=(wire[operation] as Record<string,unknown>)[key];
      requests.push(key);
      mac.send(JSON.stringify({id,state:"online",report}));
    });
    await page.clock.setFixedTime(wire.snapshot.overview.snapshot_at);
    await page.goto(origin);
    await page.getByText("Training estimate",{exact:true}).waitFor();
    expect(await page.locator(".ov-intro").innerText()).toContain("8,200 steps");
    expect(await page.locator(".ov-sleep strong").innerText()).toBe("8h 0m");
    await capture(page,operation);
    operation="changes";
    await page.clock.setFixedTime(wire.changes.overview.snapshot_at);
    mac.send(JSON.stringify({type:"changed"}));
    await page.locator(".ov-compact").filter({hasText:"No sleep recorded last night"}).waitFor();
    await page.getByRole("navigation",{name:"Analytics"}).getByRole("button",{name:/^Overview/}).click();
    for (const key of ["sleep","readiness"]) expect(await page.locator(".ov-"+key+" strong").innerText()).toBe("–");
    await capture(page,operation);
    const beforeReload=requests.length;
    await page.reload();
    await page.getByText("Apple Health 1 · Health Connect 1 · Hearth Fit 1",{exact:true}).waitFor();
    // Reload gets one authenticated overview and one subscription check.
    // Neither should page the revision already confirmed in IndexedDB.
    await expect.poll(()=>requests.slice(beforeReload)).toEqual(["overview","overview"]);
    expect(requests.filter(k=>k==="daily")).toHaveLength(2);
    expect(errors).toEqual([]);
  } finally {
    await fixture.dispose();
  }
});


function releaseFixture(name:string):typeof captures.snapshot {
  return JSON.parse(readFileSync(process.env.CANONICAL_QA_EXPORT+"/wire-"+name+".json","utf8"));
}

if (process.env.CANONICAL_QA_EXPORT) {
  for (const name of ["new_year","midnight","stale"] as const) {
    it("renders the encrypted vault publication for "+name,async()=>{
      const {wire}=releaseFixture(name);
      const fixture=await browserRelay({viewport:{width:1440,height:960},timezoneId:"Pacific/Kiritimati",locale:"en-CA"});
      try {
        const {page,mac,errors}=fixture;
        mac.addEventListener("message",event=>{
          const {id,analytics}=JSON.parse(String(event.data));
          const key=analytics.kind==="workout"?analytics.key:analytics.kind+(analytics.page?"-"+analytics.page:"");
          const report=(wire as Record<string,unknown>)[key];
          if (!report) throw Error("Missing synthetic page");
          mac.send(JSON.stringify({id,state:"online",report}));
        });
        await page.clock.setFixedTime(wire.overview.snapshot_at);
        await page.goto(origin);
        await page.locator(".ov-week button").first().waitFor();
        expect(await page.locator(".ov-sleep strong").innerText()).toBe(name==="new_year"?"8h 0m":"–");
        await capture(page,name);
        expect(errors).toEqual([]);
      } finally {
        await fixture.dispose();
      }
    });
  }
}
