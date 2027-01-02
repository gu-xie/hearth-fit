import test from "node:test";
import assert from "node:assert/strict";
import { JSDOM } from "jsdom";
import { assets } from "./assets.mjs";
import { fixture } from "./fixture.mjs";

const {OVERVIEW_JS,OVERVIEW_CSS,THEME_INIT_JS,HEALTH_V2_JS,HEALTH_BRIDGE_JS,
  WORKOUTS_JS,WORKOUT_BRIDGE_JS} = await assets();
function visit(t,hash="",report=fixture(),slots={}) {
  const dom=new JSDOM("<div id='root'></div>",{url:"https://example.test/"+hash,runScripts:"outside-only"});
  t.after(()=>dom.window.close());
  const win=dom.window;
  // Legacy Today follows the local clock even for a stale projection.
  win.Date.now=()=>new win.Date(2026,11,31,12).getTime();
  const media=new Map();
  win.matchMedia=query=>{
    if (!media.has(query)) {
      const m=new win.EventTarget();
      m.matches=query.includes("min-width");
      media.set(query,m);
    }
    return media.get(query);
  };
  win.HTMLDialogElement.prototype.showModal=function(){this.open=true;};
  win.HTMLDialogElement.prototype.close=function(){this.open=false;};
  win.eval(THEME_INIT_JS);
  const $=selector=>win.document.querySelector(selector);
  const all=selector=>Array.from(win.document.querySelectorAll(selector));
  const mount=win.eval(OVERVIEW_JS+"\nmountAnalyticsOverview");
  const destroy=mount($("#root"),report,typeof slots==="function"?slots(win):slots);
  const key=(key,target=win,init={})=>target.dispatchEvent(new win.KeyboardEvent("keydown",{key,bubbles:true,...init}));
  const params=()=>Object.fromEntries(new URLSearchParams(win.location.hash.slice(1)));
  const click=text=>all("button").find(b=>b.textContent.trim()===text).click();
  return {win,$,all,params,click,key,destroy};
}

test("today stays anchored while comparisons, session volume and load follow the selection",t=>{
  const {win,$,all,params,key,click}=visit(t);
  assert.equal(all(".ov-week button").length,7);
  assert.equal(all(".ov-dial").length,3);
  assert.equal(all(".ov-workout").length,10);
  assert.match($(".ov-intro").textContent,/Training estimateGood day to train hard/);
  assert.equal($(".ov-dial.ov-strain strong").textContent,"96");
  assert.deepEqual(all(".ov-number").map(n=>n.textContent),["24","75,910 kg","229.8 km","20 / 28d"]);
  assert.match($(".ov-time").textContent,/14h 16m vs 11h 45m/);
  key("5");
  assert.equal(params().from,"2023-01-01");
  const drill=()=>$(".ov-chart:last-child .ov-bar").click();
  drill();
  assert.equal(params().to,"2023-12-31");
  assert.match($(".ov-ribbon").textContent,/Dec 31, 2026/);
  drill();
  assert.equal(params().to,"2023-01-31");
  drill();
  assert.equal(params().to,"2023-01-07");
  drill();
  assert.equal(params().day,"2023-01-01");
  $(".ov-detail .ov-workout").click();
  assert.ok(params().wk.startsWith("wk_"));
  assert.equal(params().day,undefined);
  key("Escape");
  assert.equal($(".ov-detail"),null);
  click("Jan 7");
  assert.ok($("dialog"));
  key("Escape");
  key("1");
  assert.equal(params().from,"2026-12-25");
  const media=win.matchMedia("(max-height: 819px)");
  media.matches=true;
  media.dispatchEvent(new win.Event("change"));
  assert.equal($(".ov-today"),null);
  click("Expand Today ▾");
  key("3");
  assert.ok($(".ov-today"));
  click("Training Load");
  assert.equal($(".ov-today"),null);
  assert.equal(all(".ov-calendar button").length,90);
  assert.deepEqual(new Set(all(".ov-calendar button").map(b=>b.dataset.kind)),
    new Set(["strength","mixed","cardio","rest","missing","planned"]));
});

test("URL strips arbitrary keys, numbers, free text and invalid dates; valid navigation reloads",t=>{
  const {params,win,$,key}=visit(t,"#view=workouts&from=2026-02-30&to=2031-04-01&hr=166&strain=81&wk=unknown&source=notes&sort=avg&search=private&day=2026-11-31&route=has&ex=Bench+press&dir=1&state=loading");
  assert.deepEqual(params(),{view:"workouts",from:"2026-10-03",to:"2026-12-31",route:"has",sort:"avg",dir:"1",ex:"bench-press"});
  const hash="#view=strength&from=2026-09-01&to=2026-12-31&source=Garmin&ex=squat&wk=wk_1&units=mi&wt=lb&scatter=1";
  win.history.replaceState(null,"",hash);
  win.dispatchEvent(new win.PopStateEvent("popstate"));
  assert.ok($(".ov-detail"));
  assert.deepEqual(params(),Object.fromEntries(new URLSearchParams(hash.slice(1))));
  const reload=visit(t,win.location.hash);
  assert.deepEqual(reload.params(),params());
  key("Escape");
  assert.equal(params().wk,undefined);
});

test("filters intersect across brush, log, days, load and KPIs, with no double-counting steps",t=>{
  let context;
  const {params,$,all,click}=visit(t,"#view=load&from=2026-12-31&to=2026-12-31",fixture(),{
    workouts(node,ctx){context=ctx;node.append("Log");},
  });
  assert.match($(".ov-plot button").getAttribute("aria-label"),/Strength 84 · Cardio 12 · Rest days 0/);
  click("Strength strain");
  assert.match($(".ov-plot button").getAttribute("aria-label"),/Strength 84 · Cardio 0/);
  assert.ok(all(".ov-density .ov-cardio").length===0);
  click("Overview");
  assert.equal($(".ov-workout").dataset.workout,fixture().workouts.at(-1).key);
  assert.equal(all(".ov-number")[2].textContent,"0.0 km");
  $(".ov-kpi").click();
  assert.equal(context.workouts.length,1);
  const signal=context.signal;
  context.go({muscle:"chest",weekKind:"strength"});
  assert.equal(signal.aborted,true);
  assert.equal(context.workouts.length,0);
  assert.equal(context.days.length,0);
  assert.equal(params().muscle,"chest");
  click("Clear all");
  assert.equal(context.workouts.length,1);
  context.go({from:"2023-01-01",route:"has",hr:"has",source:"Apple Health",effort:"mod",activity:"run",dup:"only"});
  assert.ok(context.workouts.length>0);
  assert.ok(context.workouts.every(w=>w.has_hr && w.has_route && w.possible_duplicate && w.activity==="run" &&
    w.effort>=5 && w.effort<=7 && w.sources.includes("Apple Health")));
});

test("keyboard traversal, scoped shortcuts, focus restoration and session cleanup",t=>{
  const {win,$,key,params,destroy}=visit(t,"",fixture(),{
    workouts(node){const input=win.document.createElement("input");input.type="search";node.append(input);},
  });
  const row=$(".ov-workout");
  row.focus();
  key("ArrowDown",row);
  assert.equal(win.document.activeElement,row.nextElementSibling);
  row.nextElementSibling.click();
  key("Escape");
  assert.equal(win.document.activeElement,row.nextElementSibling);
  const bar=$(".ov-bar");
  bar.focus();
  key("ArrowRight",bar);
  assert.equal(win.document.activeElement,bar.nextElementSibling);
  assert.match($(".ov-read").textContent,/Strength/);
  key("ArrowRight",$(".ov-from"),{shiftKey:true});
  assert.equal(params().from,"2026-10-10");
  key("k",win,{ctrlKey:true});
  assert.ok($("dialog input"));
  key("1",$("dialog input"));
  assert.equal(params().from,"2026-10-10");
  key("Escape");
  key("t");
  assert.equal(win.hearthTheme.get(),"light");
  key("/");
  assert.equal(win.document.activeElement,$("input[type=search]"));
  destroy();
  key("1");
  assert.equal(params().from,"2026-10-10");
  assert.equal($("#root").childElementCount,0);
});

test("brush drag commits only on release, pointer cancellation leaves selected dates alone",t=>{
  const {win,$,params}=visit(t);
  function drag(plot,finish) {
    plot.getBoundingClientRect=()=>({left:0,width:100});
    plot.setPointerCapture=()=>{};
    for(const [type,x] of [["pointerdown",10],["pointermove",50],[finish,50]]) {
      const event=new win.MouseEvent(type,{clientX:x,bubbles:true});
      Object.assign(event,{pointerId:7,isPrimary:true,pointerType:"touch"});
      plot.dispatchEvent(event);
    }
  }
  drag($(".ov-chart:last-child .ov-plot"),"pointercancel");
  assert.equal(params().from,"2026-10-03");
  drag($(".ov-chart:last-child .ov-plot"),"pointerup");
  assert.equal(params().from,"2026-10-11");
  assert.equal(params().to,"2026-11-16");
  drag($(".ov-history-plot"),"pointerup");
  assert.equal(params().from,"2023-05-27");
});

test("baseline, no workouts, inert loading skeleton and untrusted display text",t=>{
  const report=fixture();
  report.days=report.days.slice(-4);
  report.from=report.days[0].date;
  report.days.at(-1).readiness=null;
  report.workouts.at(-1).split="<img src=x>";
  const {$}=visit(t,"",report);
  assert.equal($("img"),null);
  assert.match($(".ov-intro").textContent,/Follow your usual plan.*4\/7/);
  assert.equal($(".ov-readiness strong").textContent,"—");
  report.workouts=[];
  const empty=visit(t,"",report);
  assert.equal(empty.$(".ov-week [aria-current=date]").dataset.kind,"rest");
  report.days.forEach(d=>{d.steps=null;});
  assert.equal(visit(t,"",report).$(".ov-ribbon"),null);
  assert.match(empty.$(".ov-page").textContent,/No workouts yet/);
  assert.ok(visit(t,"",null).$(".ov-skeleton"));
  assert.match(OVERVIEW_CSS,/prefers-reduced-motion:no-preference/);
});

test("a brush edge resizes and the selected window moves without changing length",t=>{
  const {win,$,params}=visit(t);
  function drag(selector,x,delta) {
    const plot=$(".ov-history-plot");
    plot.getBoundingClientRect=()=>({left:0,width:1461});
    plot.setPointerCapture=()=>{};
    for (const [type,clientX] of [["pointerdown",x],["pointermove",x+delta],["pointerup",x+delta]]) {
      const event=new win.MouseEvent(type,{clientX,bubbles:true});
      Object.assign(event,{pointerId:1,isPrimary:true});
      $(selector).dispatchEvent(event);
    }
  }
  drag(".ov-history-plot .ov-window",1400,-7);
  assert.equal(params().to,"2026-12-24");
  assert.equal(params().from,"2026-09-26");
  drag(".ov-from",1364,7);
  assert.equal(params().from,"2026-10-03");
  assert.equal(params().to,"2026-12-24");
});

test("detail is isolated from its host screen and aborts on close",t=>{
  let screen,detail;
  const {win,$,key,params}=visit(t,"#view=workouts",fixture(),{
    workouts(node,ctx) {
      screen=ctx;
      const row=node.ownerDocument.createElement("button");
      row.id="row";
      row.onclick=()=>ctx.openWorkout(ctx.workouts[0].key,row);
      node.append(row);
    },
    detail(node,ctx){detail=ctx;node.textContent=ctx.workout.key;},
  });
  const dock=win.matchMedia("(min-width: 1220px)");
  dock.matches=false;
  dock.dispatchEvent(new win.Event("change"));
  const row=$("#row");
  row.click();
  assert.ok($("dialog.ov-detail").open);
  assert.equal(detail.workout.key,params().wk);
  assert.equal(detail.workout.strain,84);
  key("Escape");
  assert.ok(detail.signal.aborted);
  assert.equal(screen.signal.aborted,false);
  assert.equal(win.document.activeElement,row);
});

test("the URL writer cannot copy unknown slot properties or private values",t=>{
  let context;
  const report=fixture();
  report.workouts[0].key="wk_aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
  const {params}=visit(t,"#view=workouts",report,{workouts(_,ctx){context=ctx;}});
  context.go({route:"none",lat:1,lon:2,source:"unknown",activity:"Garmin",
    wk:report.workouts[0].key,ex:"123",hr:"84",effort:5,search:"abc",sort:"???",day:"2026-02-30"});
  assert.deepEqual(params(),{view:"workouts",from:"2026-10-03",to:"2026-12-31",route:"none"});
});

test("health and workout bridges share a single scope, inspector and account",t=>{
  const report=fixture();
  report.cardio=[];
  report.total=report.workouts.length;
  const byKey=new Map(report.workouts.map(w=>[w.key,w]));
  for (const w of report.strength) {
    const part=w.muscles[0];
    part.group=part.muscle==="chest"?"Push":"Legs";
    w.exercises=[{...part,working_sets:14,exercise:byKey.get(w.key).exercises[0]}];
  }
  const {win,$,all,key,params,click,destroy}=visit(t,"#view=strength&ex=bench-press",report,win=>{
    const script=[HEALTH_V2_JS,HEALTH_BRIDGE_JS,WORKOUTS_JS,WORKOUT_BRIDGE_JS,
      "({createWorkoutSlots,createHealthSlots})"].join("\n");
    const {createWorkoutSlots,createHealthSlots}=win.eval(script);
    const log=createWorkoutSlots(()=>new Promise(()=>{}),report);
    return {...log,...createHealthSlots(report,log)};
  });
  assert.equal($('[aria-label="Exercise"]').value,"Bench press");
  click("Monthly");
  assert.equal($('[aria-label="Period"] [aria-pressed=true]').textContent,"Monthly");
  click("Chest");
  assert.equal(params().muscle,"chest");
  key("/");
  assert.equal(win.document.activeElement,$("input[type=search]"));
  assert.ok(all("tbody tr").every(row=>byKey.get(row.dataset.workout).kind==="strength"));
  click("Clear all");
  function choose(label,value) {
    const control=$('select[aria-label="'+label+'"]');
    control.value=value;
    control.dispatchEvent(new win.Event("change"));
  }
  choose("Duplicates","none");
  choose("Sort by","rate");
  assert.equal(params().dup,"none");
  assert.equal(params().sort,"rate");
  const search=$("input[type=search]");
  search.value="ride";
  search.dispatchEvent(new win.Event("input"));
  const [first,second]=all("tbody tr");
  first.click();
  assert.equal($('tr[aria-current=true]'),first);
  all(".ov-detail button").find(b=>b.textContent==="Next").click();
  assert.equal($('tr[aria-current=true]')?.dataset.workout,second.dataset.workout);
  key("Escape");
  assert.equal($("tr[aria-current]"),null);
  assert.equal(win.document.activeElement,first);
  click("Cardio");
  click("Ride");
  assert.equal(params().cardioMode,"ride");
  assert.equal($('[aria-label="Activity"] [aria-pressed=true]').textContent,"Ride");
  click("Recovery & Sleep");
  click("Show Prior-Day Strain Scatter");
  assert.equal(params().scatter,"1");
  click("Account");
  assert.equal($(".ov-content .ov-page"),null);
  key("t");
  assert.equal($('[aria-label="Appearance"] [aria-pressed=true]').textContent,"Light");
  destroy();
});

test("revision changes and unmount dispose the banner, inspector and screen once",t=>{
  const disposed=[];
  let ctx;
  const {destroy,$}=visit(t,"#view=workouts",fixture(),{
    banner(){return ()=>disposed.push("banner");},
    workouts(node,current){ctx=current;return ()=>disposed.push("log");},
    detail(){return ()=>disposed.push("detail");}
  });
  ctx.openWorkout(ctx.workouts[0].key);
  assert.ok($(".ov-detail"));
  const old=ctx;
  destroy.update({...fixture(),workouts:[]});
  assert.equal(old.signal.aborted,true);
  assert.equal($(".ov-detail"),null);
  assert.deepEqual(disposed,["detail","banner","log"]);
  destroy();
  destroy();
  assert.deepEqual(disposed,["detail","banner","log","banner","log"]);
});

test("the mobile drawer and desktop rail share appearance and navigation state",t=>{
  const {win,$,params,key}=visit(t);
  for (const query of ["(max-width: 979px)","(max-width: 767px)"]) {
    const media=win.matchMedia(query);
    media.matches=true;
    media.dispatchEvent(new win.Event("change"));
  }
  assert.equal($(".ov-history"),null);
  $(".ov-top button").click();
  $(".ov-drawer [data-mode=dark]").click();
  assert.equal(win.hearthTheme.get(),"dark");
  assert.equal($(".ov-root > nav .ov-theme [aria-pressed=true]").dataset.mode,"dark");
  key("Escape");
  assert.equal($(".ov-drawer"),null);
  assert.equal(params().view,"overview");
  key("t");
  assert.equal($(".ov-root > nav .ov-theme [aria-pressed=true]").dataset.mode,"light");
});

test("inherited units stay out of links and explicit overrides win independently",t=>{
  const model = fixture();
  model.display_units = {weight:"lb",distance:"km"};
  const mixed = visit(t,"",model);
  assert.match(mixed.all(".ov-number")[1].textContent,/ lb$/);
  assert.match(mixed.all(".ov-number")[2].textContent,/ km$/);
  assert.equal(mixed.params().wt,undefined);
  assert.equal(mixed.params().units,undefined);
  const overridden = visit(t,"#wt=kg&units=mi",model);
  assert.match(overridden.all(".ov-number")[1].textContent,/ kg$/);
  assert.match(overridden.all(".ov-number")[2].textContent,/ mi$/);
  model.display_units.distance = null;
  const distance = visit(t,"#wt=kg",model);
  assert.match(distance.all(".ov-number")[2].textContent,/ mi$/);
});
