import { test } from "node:test";
import assert from "node:assert/strict";
import { JSDOM } from "jsdom";
import { assets } from "./preview.mjs";
import { fixtures } from "./fixtures.mjs";

const { WORKOUTS_JS, WORKOUT_BRIDGE_JS } = assets();
const sample = fixtures();
const run = "wk_1094";
const tick = () => new Promise(resolve=>setImmediate(resolve));
function setup(t,options={}) {
  const {window} = new JSDOM("<main></main>",{runScripts:"outside-only"});
  t.after(()=>window.close());
  window.matchMedia = ()=>({matches:false, addEventListener(){},removeEventListener(){}});
  const dialog = window.HTMLDialogElement.prototype;
  dialog.show = function(){ this.open=true; };
  dialog.close = function(){ this.open=false; };
  const lib = window.eval(WORKOUTS_JS+"\nworkoutAnalytics");
  const find = selector=>window.document.querySelector(selector);
  const all = selector=>Array.from(window.document.querySelectorAll(selector));
  const states = [];
  const ui = lib.mount(find("main"),{...sample,onState:s=>states.push(s),...options});
  const key = (el,key,shiftKey=false)=>el.dispatchEvent(new window.KeyboardEvent("keydown",{bubbles:true,key,shiftKey}));
  const enter = (el,value,event="change")=>{el.value=value; el.dispatchEvent(new window.Event(event));};
  return {window,lib,find,all,states,ui,key,enter};
}

test("combined filters, free text, oldest page and all sort controls",t=>{
  const {lib,find,all,enter,states}=setup(t);
  const {workouts}=sample;
  assert.equal(all("tbody tr").length,25);
  all(".hfw-card button").at(-1).click();
  assert.equal(all("tbody tr").length,20);
  assert.match(find(".hfw-card").textContent,/1076–1095 of 1095/);
  const criteria={kind:"cardio",activity:"run",source:"Garmin",hr:"has",route:"has",dup:"only",
    from:"2026-12-28",to:"2026-12-29",effort:"mod"};
  assert.deepEqual(Array.from(lib.filterLog(workouts,criteria,"Apple"),w=>w.key),["wk_1093"]);
  for (const [k,v] of Object.entries({kind:"strength",activity:"walk",source:"Peloton",hr:"none",
    route:"none",dup:"none",from:"2026-12-30",to:"2026-12-28",effort:"easy"})) {
    assert.equal(lib.filterLog(workouts,{...criteria,[k]:v}).length,0,k);
  }
  for (const term of ["bench","Push","run","Garmin"]) assert.ok(lib.filterLog(workouts,{},term).length);
  for (let i=0;i<15;i++) {
    all("th button")[i].click();
    const first=states.at(-1);
    all("th button")[i].click();
    const second=states.at(-1);
    assert.notEqual(first.dir,second.dir);
    assert.equal(first.sort,second.sort);
    assert.equal(find("th[aria-sort]").cellIndex,i);
  }
  assert.equal(new Set(states.map(s=>s.sort)).size,15);
  enter(find(".hfw-search"),"barbell bench","input");
  enter(find('[aria-label="Kinds"]'),"strength");
  assert.ok(!JSON.stringify(states).includes("bench"));
  assert.match(find("tbody").textContent,/Push/);
  assert.doesNotMatch(find("tbody").textContent,/Pull/);
});

test("log CSV uses all filtered pages, units, safe escaping, true zero and no location or keys from source",t=>{
  const {lib}=setup(t);
  const rows=lib.filterLog(sample.workouts,{route:"has",hr:"none"});
  const csv=lib.workoutsCSV(rows,{units:"mi",wt:"lb"});
  assert.ok(rows.length>25);
  assert.equal(csv.trim().split("\r\n").length,rows.length+1);
  assert.match(csv,/Distance \(mi\),Pace \(sec\/mi\),Speed \(mph\)/);
  const row={...rows[0],sources:['a,"b"\n'],split:" =2+2",energy:0,volume:null,lat:73.12345,record_key:"private"};
  const data=lib.workoutsCSV([row]);
  assert.match(data,/"a,""b""\n"/);
  assert.ok(data.includes("' =2+2"));
  assert.ok(data.includes(",,,,0,"));
  assert.doesNotMatch(data,/private|73\.12345|route|latitude|longitude/i);
});

test("strength sets exclude warmups, count both hands only for volume and cap Epley at 30",async t=>{
  const {lib,find,all}=setup(t,{state:{wk:"wk_1095"}});
  await tick();
  assert.equal(all(".hfw-set").length,8);
  assert.match(find(".hfw-body").textContent,/3120 kg.*Load PR.*25 kg ×2/s);
  assert.match(find(".hfw-body").textContent,/Indoor · no route/);
  const d=sample.readWorkout("wk_1095");
  d.sets=[1,5,12,35].map(reps=>({...d.sets[5],reps,load:30})).concat(d.sets[0]);
  d.sets[0].lon=67.998877;
  const csv=lib.setsCSV([d]);
  assert.doesNotMatch(csv,/67\.998877|route|latitude|longitude/i);
  const data=csv.trim().split("\r\n").slice(1).map(line=>line.split(","));
  assert.deepEqual(data.map(r=>r[12]),["30","35","42","60",""]);
  assert.deepEqual(data.map(r=>r[11]),["60","300","720","2100",""]);
  assert.match(lib.setsCSV([d],"lb"),/66\.14/);
});

test("split, marker, keyboard brush, route scrubber, unit changes and GPS gaps",async t=>{
  const {key,find,all,states,enter}=setup(t,{state:{wk:"wk_1093"}});
  await tick();
  const map=find(".hfw-map"), slider=find(".hfw-slider"), graph=find(".hfw-hr");
  assert.ok(map && graph);
  assert.match(find(".hfw-body").textContent,/GPS dropout.*Possible duplicate/s);
  assert.ok(graph.querySelector("rect title"));
  all(".hfw-splits button")[1].click();
  assert.ok(+graph.querySelector("rect").getAttribute("width")>0);
  const selection=()=>all(".hfw-map [aria-pressed=true]").map(m=>m.textContent);
  assert.deepEqual(selection(),["2"]);
  const t0=slider.value;
  key(map,"ArrowRight");
  assert.notEqual(slider.value,t0);
  key(all(".hfw-map [role=button]")[2],"Enter");
  assert.deepEqual(selection(),["3"]);
  key(graph,"ArrowRight",true);
  assert.deepEqual(selection(),[]);
  assert.ok(+graph.querySelector("rect").getAttribute("width")>0);
  assert.equal(find('.hfw-map path[stroke="var(--text)"]'),null,"never paint through a gap");
  all(".hfw-splits button")[1].click();
  for (const mode of all(".hfw-buttons button")) {
    mode.click();
    assert.equal(all('.hfw-map path[stroke-dasharray="4 5"]').length,1);
    assert.ok(find('.hfw-map path[stroke="var(--text)"]'));
  }
  enter(slider,"300","input");
  assert.match(find(".hfw-route .hfw-readout").textContent,/bpm · Z/);
  assert.equal(states.length,0);
  find(".hfw-body button").click();
  assert.equal(states[0].units,"mi");
  assert.equal(all(".hfw-splits button").length,5);
  assert.match(find(".hfw-map").textContent,/mi/);
  assert.doesNotMatch(JSON.stringify(states),/offset|lon|lat|bpm/);
});

test("status gating, cumulative endpoint guard and absent heart rate",async t=>{
  const {find,ui}=setup(t,{state:{wk:run},readWorkout:key=>{
    const report=sample.readWorkout(key);
    if (key===run) report.cardio.route_status="hidden";
    if (key==="wk_1093") report.cardio.route=report.cardio.route.map(p=>({...p,distance:25}));
    return report;
  }});
  await tick();
  for (const [wk,text] of [[run,/Route hidden/],["wk_1093",/No route recorded/],["wk_1089",/400 m/],["wk_1092",/Indoor · no route/]]) {
    ui.update({wk});
    await tick();
    assert.match(find(".hfw-body").textContent,text);
    assert.equal(find(".hfw-map"),null);
  }
  ui.update({wk:"wk_1088"});
  await tick();
  find(".hfw-buttons button:last-child").click();
  assert.match(find(".hfw-route").textContent,/No HR · plain route/);
});

test("navigation rejects stale data, preserves search, restores focus and destroys the inspector",async t=>{
  let release;
  const {find,all,window,key,enter,states,ui}=setup(t,{readWorkout:k=>k===run?
    new Promise(resolve=>{release=resolve;}):sample.readWorkout(k)});
  enter(find(".hfw-search"),"run","input");
  key(find("tbody tr"),"Enter");
  find('[aria-label="Next workout"]').click();
  release(sample.readWorkout(run));
  await tick();
  assert.match(find(".hfw-body").textContent,/GPS dropout/);
  key(find("dialog"),"Escape");
  assert.equal(window.document.activeElement,find("tbody tr"));
  assert.equal(find(".hfw-search").value,"run");
  assert.ok(!states.at(-1).wk);
  ui.update({wk:run,search:"private",route:"has"});
  ui.destroy();
  release(sample.readWorkout(run));
  await tick();
  assert.equal(all("main *").length,0);
});

function integrated(t,read=sample.readWorkout) {
  const env=setup(t);
  const {window,ui}=env;
  ui.destroy();
  const create=window.eval(WORKOUTS_JS+WORKOUT_BRIDGE_JS+"\ncreateWorkoutSlots");
  const controller=new window.AbortController();
  const slots=create(read,sample);
  const ctx={state:{view:"workouts"},workouts:sample.workouts,logRows:sample.workouts,signal:controller.signal};
  t.after(()=>{controller.abort();slots.destroy();});
  return {...env,slots,ctx,controller};
}

test("shared log keeps local search, sort and page in inspector navigation",t=>{
  const {window,find,all,enter,ctx,slots,controller}=integrated(t);
  let origin,patch;
  ctx.openWorkout=(key,row)=>{ origin={key,row}; };
  ctx.go=value=>{patch=value;};
  slots.workouts(find("main"),ctx);
  enter(find(".hfw-search"),"run","input");
  all(".hfw-card button").at(-1).click();
  const row=find("tbody tr");
  row.click();
  assert.equal(origin.key,row.dataset.workout);
  assert.equal(origin.row,row);
  assert.equal(find("dialog"),null);
  const matches=slots.neighbors(ctx);
  assert.ok(matches.length>25 && matches.every(w=>w.activity==="run"));
  assert.equal(matches[Math.floor((matches.length-1)/25)*25].key,origin.key);
  all("th button")[0].click();
  assert.equal(patch.dir,"asc");
  controller.abort();
  const signal=new window.AbortController().signal;
  slots.workouts(find("main"),{...ctx,state:{...ctx.state,...patch},signal});
  assert.equal(find(".hfw-search").value,"run");
  assert.equal(find("tbody tr").dataset.workout,matches.at(-1).key);
});

test("shared inspector shows only index metrics offline and retries with activity-specific rates",async t=>{
  let offline=true;
  const {slots,ctx,find}=integrated(t,key=>{
    if (offline) throw new Error("offline");
    const d=sample.readWorkout(key);
    return {...d,workout:{...d.workout,speed:12,activity:"running_outdoor"}};
  });
  slots.detail(find("main"),{...ctx,workout:sample.workouts[1]});
  await tick();
  assert.match(find("main").textContent,/Detail unavailable.*8.40 km/s);
  assert.doesNotMatch(find("main").textContent,/No pauses|No route|0 PRs/);
  offline=false;
  find("button").click();
  await tick();
  assert.match(find(".hfw-metrics").textContent,/Pace.*\/km/);
});

test("shared strength export filters sets and cancels incomplete downloads",async t=>{
  const {slots,window,controller}=integrated(t);
  const downloads=[];
  window.URL.createObjectURL=blob=>{downloads.push(blob);return "blob:test";};
  window.Blob=class {constructor([value]){this.value=value;}};
  window.HTMLAnchorElement.prototype.click=()=>{};
  await slots.exportSets(["wk_1095"],"lb","Chest");
  assert.match(downloads[0].value,/Volume \(lb\).*Barbell Bench Press/s);
  assert.doesNotMatch(downloads[0].value,/Dumbbell|shoulders/);
  await assert.rejects(slots.exportSets(["wk_1095",run],"kg"));
  const pending=slots.exportSets(["wk_1095"],"kg",null,controller.signal);
  controller.abort();
  await pending;
  assert.equal(downloads.length,1);
});

test("vault-trimmed GPS maps survive absent or shorter reported workout distances",async t=>{
  const {find,ui,enter}=setup(t,{state:{wk:run},readWorkout:id=>{
    const d=sample.readWorkout(id);
    return {...d,workout:{...d.workout,distance:id===run?7200:null}};
  }});
  await tick();
  enter(find(".hfw-slider"),"2052","input");
  assert.match(find(".hfw-route .hfw-readout").textContent,/7\.00 km/);
  ui.update({wk:"wk_1093"});
  await tick();
  assert.ok(find(".hfw-map"));
  assert.doesNotMatch(find(".hfw-route").textContent,/null|undefined|NaN/);
});
