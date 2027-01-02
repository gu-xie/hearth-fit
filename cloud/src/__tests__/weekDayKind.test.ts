import { JSDOM } from "jsdom";
import { expect, it, onTestFinished } from "vitest";
import vectors from "../../../vault/contracts/week-day-kind.json";
import samples from "../../../vault/contracts/analytics-v2.json";
import { OVERVIEW_JS } from "../analytics-v2/overview";
import { WORKOUTS_JS, WORKOUT_BRIDGE_JS } from "../routes/analytics-v2/workouts";
import { THEME_INIT_JS } from "../themeTokens";
import { isAnalyticsReport } from "../analyticsReport";

// Replay complete pre-fix pages. Keep workout kinds and loads distinct from
// the obsolete daily labels, just like an offline account snapshot.
function history(ids: string[]) {
  const days = ids.map((id,i) => {
    const c = vectors.cases.find(c=>c.id===id)!;
    const date = new Date(Date.UTC(2026,11,31-ids.length+1+i)).toISOString().slice(0,10);
    const strength = c.workouts.some(w=>w.activity==="traditional_strength") ? 20 : 0;
    const cardio = c.steps/1000 + (c.workouts.length - Number(strength>0))*12;
    return {...samples[1].days![0],date,steps:c.steps,readiness:75,strength,cardio,strain:strength+cardio,
      kind:strength?"mixed":id==="walk-only"?"light":"cardio",tomorrow:"cardio"};
  });
  const workouts = ids.flatMap((id,i)=>vectors.cases.find(c=>c.id===id)!.workouts.map((w,j)=>{
    const lift = w.activity==="traditional_strength";
    const date = days[i].date;
    return {...samples[lift?7:6].workout!,date,activity:w.activity,has_route:false,
      start:Date.parse(date)+j*3600000, duration:w.durationSeconds*1000,
      distance:"distanceMeters" in w?w.distanceMeters:null, strain:lift?20:12,
      key:"wk_"+(2*i+j).toString(16).padStart(32,"0")};
  }));
  return {from:days[0].date,through:days.at(-1)!.date,days,workouts,tomorrow:"cardio",offline:true};
}

function mount(report: ReturnType<typeof history>,hash="",now=Date.now()) {
  const dom = new JSDOM("<main></main>",{url:"https://dashboard.invalid/"+hash,runScripts:"outside-only"});
  onTestFinished(()=>dom.window.close());
  const win = dom.window;
  win.Date.now = () => now;
  win.matchMedia = query=>Object.assign(new win.EventTarget(),{matches:query.includes("min-width")}) as MediaQueryList;
  const root = win.document.querySelector("main")!;
  const render = win.eval([THEME_INIT_JS,OVERVIEW_JS,WORKOUTS_JS,WORKOUT_BRIDGE_JS,
    "(root,report,detail)=>mountAnalyticsOverview(root,report,createWorkoutSlots(detail,report))"].join("\n"));
  if (typeof render !== "function") throw new Error("Missing analytics renderer");
  render(root,report,async (key:string)=>({...samples[6],tomorrow:"cardio",
    workout:report.workouts.find(w=>w.key===key),cardio:{...samples[6].cardio,route:[],route_status:"none"}}));
  return root;
}

it("reclassifies every shared case before calendar filters without changing the saved report",()=>{
  const report = history(vectors.cases.map(c=>c.id));
  const original = structuredClone(report);
  for (const kind of ["daily","workouts"] as const) {
    const selector = {kind,from:report.from,through:report.through,page:0};
    const field = kind==="daily"?"days":"workouts";
    expect(isAnalyticsReport(selector,{...samples[kind==="daily"?1:5],[field]:report[field],total:report[field].length})).toBe(true);
  }
  const root = mount(report,"#view=load&weekKind=rest");
  const cells = [...root.querySelectorAll<HTMLButtonElement>(".ov-calendar button")];
  expect(cells.map(b=>b.dataset.kind)).toEqual(vectors.cases.map(c=>c.kind));
  expect(cells.filter(b=>!b.classList.contains("ov-dim")).length).toBe(vectors.cases.filter(c=>c.kind==="rest").length);
  expect(report).toEqual(original);
});

it("shows Rest on Today and in the inspector even with no workout history",()=>{
  const root = mount(history(["steps-only"]));
  const today = root.querySelector<HTMLButtonElement>(".ov-week [aria-current=date]")!;
  expect(today.dataset.kind).toBe("rest");
  today.click();
  expect(root.querySelector(".ov-detail-body")!.textContent).toMatch(/Rest.*Strain 15.*Steps 15,000/);
});

it("keeps light activity, load and a Rest prediction in the ribbon, chart, timeline and cached detail",async ()=>{
  const report = history(vectors.suggestion.history);
  const root = mount(report);
  expect(root.querySelector(".ov-next")!.textContent).toContain("Tomorrow: Rest");
  expect(root.querySelectorAll(".ov-number")[3].textContent).toBe("0 / 3d");
  expect(root.querySelectorAll(".ov-chart:first-child .ov-bar")[1].getAttribute("aria-label")).toContain("Cardio 24 · Rest days 1");
  const week = root.querySelectorAll<HTMLButtonElement>(".ov-week button:enabled");
  expect([...week].map(b=>b.dataset.kind)).toEqual(["rest","rest","rest"]);
  week[1].click();
  expect(root.querySelector(".ov-detail-body")!.textContent).toMatch(/Rest.*Walking · Light activity.*Strain 12/);
  week[2].click();
  const hike = root.querySelector<HTMLButtonElement>(".ov-detail .ov-workout")!;
  expect(hike.textContent).toContain("Hiking · Light activity");
  hike.click();
  await expect.poll(()=>root.querySelector(".hfw-call")?.textContent).toMatch(/Tomorrow’s Call.*Rest/);
});

it("a walk cannot turn a lift into mixed or hide it when filtering by strength days",()=>{
  const root = mount(history(["strength-and-walk"]),"#weekKind=strength&day=2026-12-31");
  expect(root.querySelector(".ov-detail .ov-label")!.textContent).toBe("Strength");
  expect(root.querySelectorAll(".ov-detail .ov-workout")).toHaveLength(2);
  expect(root.querySelectorAll(".ov-number")[3].textContent).toBe("1 / 1d");
});

it("learns only adjacent transitions, keeping real cardio, recovery and the 14-day window",()=>{
  const prediction = (report: ReturnType<typeof history>) => mount(report).querySelector(".ov-next")!.textContent;
  const tied = history(["steps-only","walk-only","ride","walk-only"]);
  expect(prediction(tied)).toContain("Tomorrow: Cardio");
  tied.days.at(-1)!.readiness=39;
  expect(prediction(tied)).toContain("Tomorrow: Rest");
  const gap = history(["steps-only","walk-only","ride","steps-only"]);
  Object.assign(gap.days[1],{kind:"missing",steps:null});
  gap.workouts=gap.workouts.filter(w=>w.date!==gap.days[1].date);
  expect(prediction(gap)).toContain("Tomorrow: Strength");
  const short = history(["walk-only","steps-only"]);
  expect(prediction(short)).toContain("Building history");
  const old = history(["walk-only",...Array(14).fill("ride")]);
  old.tomorrow="strength";
  expect(prediction(old)).toContain("Tomorrow: Strength");
});

it("counts filtered Rest days once while retaining walking strain and steps",()=>{
  const root=mount(history(["walk-only"]),"#view=load&activity=walking");
  expect(root.querySelector(".ov-bar")!.getAttribute("aria-label")).toContain("Cardio 24 · Rest days 1");
});

it("uses the browser wake day for both Today dials, even with a cached report",()=>{
  const report = history(["steps-only"]);
  Object.assign(report.days[0], {sleep:440, readiness:82});
  const now = new Date(2026,11,31,16).getTime();
  const live = mount(report,"",now);
  expect(live.querySelector(".ov-readiness strong")?.textContent).toBe("82");
  expect(live.querySelector(".ov-sleep strong")?.textContent).toContain("7h");
  const stale = mount(report,"",now+8*3600000);
  for (const key of ["readiness","sleep"]) {
    const ring = stale.querySelector(".ov-"+key)!;
    expect(ring.querySelector("strong")?.textContent).toBe("–");
    expect(ring.textContent).toContain("No sleep recorded last night");
  }
  expect(report.days[0].sleep).toBe(440);
});
