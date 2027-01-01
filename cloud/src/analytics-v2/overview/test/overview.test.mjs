import test from "node:test";
import assert from "node:assert/strict";
import { JSDOM } from "jsdom";
import { assets } from "./assets.mjs";
import { fixture } from "./fixture.mjs";

const {OVERVIEW_JS,OVERVIEW_CSS,THEME_INIT_JS} = await assets();
function visit(t,hash="",report=fixture(),slots={}) {
  const dom=new JSDOM("<div id='root'></div>",{url:"https://example.test/"+hash,runScripts:"outside-only"});
  t.after(()=>dom.window.close());
  const win=dom.window;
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
  const destroy=mount($("#root"),report,slots);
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
  assert.deepEqual(all(".ov-number").map(n=>n.textContent),["24","75,910 kg","229.8 km","22 / 28d"]);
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
  assert.equal(new Set(all(".ov-calendar button").map(b=>b.dataset.kind)).size,7);
});

test("URL strips arbitrary keys, numbers, free text and invalid dates; valid navigation reloads",t=>{
  const {params,win,$,key}=visit(t,"#view=workouts&from=2026-02-30&to=2031-04-01&hr=166&strain=81&wk=unknown&source=notes&sort=avg&search=private&day=2026-11-31&route=has&ex=Bench+press&dir=1&state=loading");
  assert.deepEqual(params(),{view:"workouts",from:"2026-10-03",to:"2026-12-31",route:"has",sort:"avg",dir:"1",ex:"Bench press"});
  const hash="#view=strength&from=2026-09-01&to=2026-12-31&source=Garmin&ex=Squat&wk=wk_1&units=mi&wt=lb&scatter=1";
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
  assert.equal(empty.$(".ov-ribbon"),null);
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
