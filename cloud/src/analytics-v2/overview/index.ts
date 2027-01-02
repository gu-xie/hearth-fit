import { CANONICAL_JS } from "../canonical";
import { DAY_KIND_JS } from "./dayKind";
import { MODEL_JS } from "./model";
import { CHARTS_JS } from "./charts";
import { DASHBOARD_VIEWS_JS } from "./dashboard";
import { NAVIGATION_JS } from "./navigation";
export { OVERVIEW_CSS } from "./styles";

// Embed in the external account script, alongside the other read-only views.
export const OVERVIEW_JS = String.raw`
${CANONICAL_JS}
function mountAnalyticsOverview(root, report, slots={}) {
  let dispose=mountOverviewScreen(root,report,slots);
  function destroy() {
    dispose?.();
    dispose=null;
  }
  destroy.update=(nextReport,nextSlots=slots)=>{
    if (!dispose) return;
    // Follow rolling presets across publication of a new day. Keep a
    // historical or custom range fixed when history changes underneath it.
    const preset=dispose.rollingPreset?.();
    dispose();
    slots=nextSlots;
    dispose=mountOverviewScreen(root,nextReport,slots,preset);
  };
  return destroy;
}
function mountOverviewScreen(root, report, slots, rollingPreset) {
  const el=(tag,cls,...children)=>{
    const node=document.createElement(tag);
    node.className=cls;
    node.append(...children);
    return node;
  };
  const box=(cls,...children)=>el("div",cls,...children);
  const label=text=>el("span","ov-label",text);
  const sub=text=>el("div","ov-sub",text);
  const svg=(tag,attrs)=>{
    const node=document.createElementNS("http://www.w3.org/2000/svg",tag);
    for (const [k,v] of Object.entries(attrs)) node.setAttribute(k,v);
    return node;
  };
  function btn(text,action,cls="",pressed) {
    const node=el("button","ov-btn "+cls,text);
    node.type="button";
    if (pressed!==undefined) node.setAttribute("aria-pressed",String(pressed));
    node.onclick=action;
    return node;
  }
  root.classList.add("ov-root");
  const life=new AbortController();
  let screen, detail;
  function destroy() {
    life.abort();
    detail?.abort();
    screen?.abort();
    root.replaceChildren();
    root.classList.remove("ov-root");
  }
  if (!report) {
    const loading=box("ov-skeleton",box(""),box("ov-kpis",...Array.from({length:5},()=>box(""))),box(""));
    loading.setAttribute("role","status");
    loading.setAttribute("aria-label","Loading analytics");
    root.replaceChildren(loading);
    return destroy;
  }
  ${DAY_KIND_JS}
  if (!report.canonical) report=classifyHistory(report);
  ${MODEL_JS}
  ${CHARTS_JS}
  ${DASHBOARD_VIEWS_JS}
  ${NAVIGATION_JS}

  const mobile=matchMedia("(max-width: 767px)");
  const shortScreen=matchMedia("(max-height: 819px)");
  const dock=matchMedia("(min-width: 1220px)");
  const narrow=matchMedia("(max-width: 979px)");
  let state=read(), data, workspace, origin;
  if (report.canonical && rollingPreset) {
    state.from=last(presets[rollingPreset]);
    state.to=today;
  }
  destroy.rollingPreset=()=>report.canonical && state.to===today &&
    Object.keys(presets).find(name=>state.from===last(presets[name]) &&
      (name==="All" || state.from>first));
  let collapsed=shortScreen.matches || state.view!=="overview";
  let showBrush=!mobile.matches;
  const link=(text,view)=>btn(text,()=>go({view}));
  const toggle=(key,value)=>go({[key]:state[key]===value?null:value});
  const range=(from,to)=>go({from,to});
  const preset=name=>range(last(presets[name]),today);
  function openDay(date) {
    origin=document.activeElement;
    go({day:date});
  }
  function openWorkout(key,row) {
    if (!state.day && !state.wk) origin=row || document.activeElement;
    go({wk:key});
  }
  function closeDetail() {
    go({});
    origin=null;
  }
  function go(patch) {
    if (life.signal.aborted) return;
    if (!state.wk && !state.day && !Object.keys(patch).length) {
      render();
      return;
    }
    navigate(sanitize({...state,wk:null,day:null,...patch}),true);
  }
  function navigate(next,push) {
    closeModal();
    const switched=state.view!==next.view;
    const samePage=Object.keys({...state,...next}).every(k=>k==="day" || k==="wk" || state[k]===next[k]);
    const closing=(state.wk || state.day) && !next.day && !next.wk;
    state=next;
    sync(push);
    if (switched) collapsed=shortScreen.matches || state.view!=="overview";
    if (samePage) {
      inspector();
      if (closing && origin?.isConnected) origin.focus({preventScroll:true});
    } else {
      render();
      if (switched) root.scrollIntoView?.({block:"start"});
    }
  }
  function context(signal=screen.signal) {
    return { state:{...state,...displayUnits()}, report, workouts:data.workouts, days:data.days,
      filtered:data.filtered, logRows:data.logRows, visibleDays:data.included, filteredDays:data.included,
      signal, go, range, toggle, openDay, openWorkout, closeDetail, brush, rove };
  }
  function mountSlot(slot,node,ctx) {
    const dispose=slot(node,ctx);
    if (typeof dispose==="function") {
      if (ctx.signal.aborted) dispose();
      else ctx.signal.addEventListener("abort",()=>dispose(),{once:true});
    }
  }
  function inspector() {
    detail?.abort();
    root.querySelector(".ov-detail")?.remove();
    workspace.classList.toggle("ov-split",!!(state.wk || state.day));
    for (const row of workspace.querySelectorAll("[data-workout]")) {
      const selected=row.dataset.workout===state.wk;
      row.classList.toggle("ov-selected",selected);
      if (selected) row.setAttribute("aria-current","true");
      else row.removeAttribute("aria-current");
    }
    if (!state.wk && !state.day) return;
    detail=new AbortController();
    // A docked inspector can open while its trigger is above the workspace.
    if (dock.matches && workspace.getBoundingClientRect().top>innerHeight-160)
      workspace.scrollIntoView?.({block:"start"});
    const w=byKey.get(state.wk);
    const name=w ? title(w.split||w.activity) : full(state.day);
    const header=box("ov-between",el("h2","",name),btn("Close",closeDetail));
    const body=box("ov-detail-body");
    const panel=el(dock.matches?"aside":"dialog","ov-detail",header,body);
    panel.setAttribute("aria-label",name);
    workspace.append(panel);
    if (!dock.matches) {
      panel.oncancel=e=>{e.preventDefault();closeDetail();};
      panel.showModal();
    }
    if (w) {
      const rows=state.view==="workouts" && slots.neighbors ? slots.neighbors(context()) : data.workouts;
      const index=rows.findIndex(item=>item.key===w.key);
      const steps=box("ov-row");
      for (const [name,delta] of [["Previous",-1],["Next",1]]) {
        const item=rows[index+delta];
        const button=btn(name,()=>openWorkout(item?.key));
        button.disabled=index<0 || !item;
        steps.append(button);
      }
      steps.append(link("Filtered log ↗","workouts"));
      body.append(steps);
      const content=box("");
      body.append(content);
      if (slots.detail) mountSlot(slots.detail,content,{...context(detail.signal),workout:w,day:dayMap.get(w.date)});
      else content.append(sub(full(w.date)+" · "+duration(w.duration/60000)+" · Strain "+num(w.strain)));
    } else {
      const day=dayMap.get(state.day);
      body.append(label(kinds[day?.kind||"missing"][1]));
      if (day) body.append(box("ov-row",
        el("span","","Recovery "+num(day.readiness)),el("span","","Strain "+num(day.strain)),
        el("span","","Sleep "+duration(day.sleep)),el("span","","Steps "+num(day.steps))));
      body.append(workoutList(data.perDay.get(state.day)||[]),
        btn("View this day",()=>range(state.day,state.day)));
    }
    header.querySelector("button").focus({preventScroll:true});
  }
  function render() {
    detail?.abort();
    screen?.abort();
    screen=new AbortController();
    data=selection();
    const top=box("ov-top",btn("☰ Menu",()=>modal("Navigation",nav(),true)),el("strong","","Hearth Fit"),
      btn("⌘K",palette));
    const page=box("ov-content");
    workspace=box("ov-workspace",page);
    const main=box("ov-main",top);
    root.replaceChildren(nav(),main);
    if (slots.banner) {
      const banner=box("");
      main.append(banner);
      mountSlot(slots.banner,banner,context());
    }
    if (report.canonical || workouts.length || days.some(d=>d.steps!=null)) main.append(ribbon());
    if (state.view!=="account") {
      const bar=scope();
      main.append(bar);
      if (window.ResizeObserver) {
        const observer=new ResizeObserver(([entry])=>{
          const height=entry.borderBoxSize?.[0]?.blockSize || bar.offsetHeight;
          main.style.setProperty("--ov-scope-height",height+"px");
        });
        observer.observe(bar);
        screen.signal.addEventListener("abort",()=>observer.disconnect(),{once:true});
      }
      if (showBrush) main.append(historyBrush());
    }
    main.append(workspace);
    if (state.view==="overview") page.append(overview());
    else if (state.view==="load") page.append(loadPage());
    else {
      if (slots[state.view]) {
        const node=box(state.view==="workouts"?"ov-slot":"ov-slot ov-padded");
        page.append(node);
        mountSlot(slots[state.view],node,context());
      } else if (state.view==="account") page.append(account());
      else {
        page.append(box("ov-page",el("h1","",views[state.view])));
      }
    }
    inspector();
  }
  function restore() {
    const next=read();
    if (JSON.stringify(next)!==JSON.stringify(state)) navigate(next,false);
    else sync(false);
  }
  const listen=(target,event,fn)=>target.addEventListener(event,fn,{signal:life.signal});
  listen(window,"hashchange",restore);
  listen(window,"popstate",restore);
  listen(window,"keydown",shortcuts);
  listen(window,"hearth-theme-change",()=>{
    for (const choice of root.querySelectorAll(".ov-theme button"))
      choice.setAttribute("aria-pressed",String(choice.dataset.mode===window.hearthTheme.get()));
  });
  listen(shortScreen,"change",()=>{collapsed=shortScreen.matches || state.view!=="overview";render();});
  listen(mobile,"change",()=>{showBrush=!mobile.matches;render();});
  listen(narrow,"change",closeModal);
  listen(dock,"change",inspector);
  sync(false);
  render();
  watchWakeDate(render,life.signal,report.canonical?.reporting_time_zone);
  return destroy;
}
`;
