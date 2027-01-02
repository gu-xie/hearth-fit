// Embedded in the account script. Keep the session, all page reads and
// on-demand details under one lifetime, including on back/forward restoration.
export const ANALYTICS_JS = String.raw`
function startAnalytics(initial) {
  const main = root.closest("main");
  main.classList.remove("wide");
  main.classList.add("analytics");
  const life = new AbortController();
  const banner = el("div");
  let screen = mountAnalyticsOverview(root,null);
  let model, slots, busy = false, pending = false;
  const watcher = watchDashboard(()=>refresh());
  const session = healthV2.createSession(root,reset,banner);
  const scopeId = initial.scope;
  function reset(leaving) {
    watcher.dispose();
    life.abort();
    screen?.();
    slots?.destroy();
    screen = slots = model = undefined;
    main.classList.remove("analytics");
    if (leaving && location.hash) history.replaceState(null,"",location.pathname);
  }
  window.addEventListener("pageshow",event=>{
    if (event.persisted) location.reload();
  });

  async function check(response) {
    const {data,scope,status,expires} = response;
    if ([401,403].includes(status) || data.code==="session_ended" ||
        ["unlinked","signed-out","session-ended","revoked"].includes(data.state) ||
        (scope && scope!==scopeId) || (expires && !(Date.parse(expires)>Date.now()))) {
      await session.end();
    }
    if (session.stopped || !scope || !expires || !response.ok) throw Error();
  }
  async function read(selector,signal) {
    const headers = {"X-Dashboard-Offset":String(-new Date().getTimezoneOffset())};
    if (typeof selector==="string") headers["X-Dashboard-Night"] = selector;
    // Re-negotiate after a reconnect, including when showing a cached v2 snapshot.
    else if (selector.kind==="overview") headers["X-Dashboard-Prefer"] = "analytics-v2";
    else headers["X-Dashboard-Analytics"] = JSON.stringify(selector);
    const response = await api("/api/v1/vaults/dashboard",{
      headers,cache:"no-store",
      signal:AbortSignal.any([life.signal,AbortSignal.timeout(32000),...(signal?[signal]:[])])
    });
    await check(response);
    return response;
  }
  async function pages(overview,kind) {
    const {from,through,vault_revision} = overview;
    const rows = [];
    let page = 0, total;
    do {
      const {data} = await read({kind,from,through,page});
      const r = data.report;
      if (r?.kind!==kind || r.vault_revision!==vault_revision) throw Error();
      const batch = kind==="daily" ? r.days : r.workouts;
      total ??= r.total;
      rows.push(...batch);
      if (total!==r.total || rows.length>total ||
          (r.next!==null && (!batch.length || r.next!==page+1))) throw Error();
      page = r.next;
    } while (page!==null);
    if (rows.length!==total) throw Error();
    return rows;
  }
  async function assemble(overview) {
    // The vault serializes distinct reads. Do not queue the entire history
    // on the relay or publish a page from a different sync revision.
    const days = await pages(overview,"daily");
    const workouts = await pages(overview,"workouts");
    const strength = await pages(overview,"strength");
    const cardio = await pages(overview,"cardio");
    const index = new Map(workouts.map(w=>[w.key,w]));
    if (workouts.length!==overview.total || index.size!==workouts.length ||
        days.length!==(Date.parse(overview.through)-Date.parse(overview.from))/86400000+1 ||
        days.some((d,i)=>Date.parse(d.date)!==Date.parse(overview.from)+i*86400000)) throw Error();
    for (const [kind,rows] of [["strength",strength],["cardio",cardio]]) {
      if (new Set(rows.map(w=>w.key)).size!==rows.length ||
          rows.length!==workouts.filter(w=>w.kind===kind).length ||
          rows.some(w=>index.get(w.key)?.kind!==kind || index.get(w.key).date!==w.date)) throw Error();
    }
    if (overview.canonical && (overview.canonical.today.date!==overview.through ||
        workouts.some(w=>!w.hr_sources))) throw Error();
    const sources=overview.canonical ? connectedSources(overview.canonical.source_counts) :
      [...new Set(workouts.flatMap(w=>w.sources))];
    // A strength category alone does not put a workout into Muscles.
    // Include warmup-only sessions, whose working set count is zero.
    const lifts=overview.canonical ? strength.filter(w=>index.get(w.key).working_sets!==null) : strength;
    return {...overview,days,workouts,strength:lifts,cardio,sources,details:[]};
  }
  async function detail(selector,signal,save=true) {
    const current = model;
    const id = typeof selector==="string" ? selector : selector.key;
    const cached = current.details.find(entry=>entry.id===id);
    if (current.offline && cached) return cached.report;
    const {data} = await read(selector,signal);
    if (signal?.aborted || current!==model || data.report?.vault_revision!==current.vault_revision) throw Error();
    // Sleep uses the existing night/trends contract. Discard its duplicate
    // workout list. Bound the detail cache even during a full CSV export.
    const report = typeof selector==="string" ? {...data.report,workouts:[]} : data.report;
    if (typeof selector!=="string") {
      if (report.workout?.key!==id) throw Error();
      if (current.canonical) report.workout.timeZone=current.canonical.reporting_time_zone;
    }
    if (!save) return report;
    const entry = {id,report};
    current.details.splice(0,current.details.length,...rememberDetail(current.details,entry));
    await snapshot(scopeId,undefined,()=>!session.stopped && current===model,
      {entry,version:current.canonical?.version,revision:current.vault_revision,through:current.through});
    return report;
  }
  function show(saved,changed) {
    if (session.stopped) return;
    if (!saved) {
      const retry = el("button",{className:"btn",type:"button"},"Retry Connection");
      retry.onclick = ()=>refresh();
      const leave = el("button",{className:"btn",type:"button"},"Sign out");
      leave.onclick = session.leave;
      screen?.();
      main.classList.remove("analytics");
      root.replaceChildren(el("h1",null,"Mac vault offline"),retry,leave);
      screen = null;
      return;
    }
    const {report,offline} = saved;
    if (!changed && model && model.offline===offline) {
      model.snapshot_at = report.snapshot_at;
      return;
    }
    model = {...report,offline};
    if (report.canonical) model.workouts = report.workouts.map(w=>({...w,timeZone:report.canonical.reporting_time_zone}));
    slots?.destroy();
    slots = createWorkoutSlots((key,signal,save)=>detail({kind:"workout",key},signal,save),model);
    const views = {...slots,...createHealthSlots(model,slots,session.leave,detail),
      banner:node=>node.append(banner)};
    main.classList.add("analytics");
    if (screen) screen.update(model,views);
    else screen = mountAnalyticsOverview(root,model,views);
  }
  async function refresh(first) {
    if (session.stopped) return;
    if (busy) { pending = true; return; }
    busy = true;
    let response;
    try {
      response = first || await read({kind:"overview"});
      await check(response);
      if (response.data.analyticsUpdate) {
        session.dispose();
        startDashboard(response);
        return;
      }
      watcher.enable(response);
      if (first) {
        const restored=await session.update(first); // Arm expiry before paging.
        if (restored && !restored.offline) return show(restored,true);
      }
      const overview = response.data.report;
      if (overview?.kind!=="overview") throw Error();
      // snapshot_at describes transport time. Only the vault can identify a
      // new projection. Never rewrite a complete snapshot for a repeated read.
      const changed = !model || overview.vault_revision!==model.vault_revision ||
        overview.canonical?.version!==model.canonical?.version || (!overview.canonical && overview.through!==model.through);
      const report = changed ? await assemble(overview) : undefined;
      const saved = await session.update(response,report,!changed);
      show(saved,changed);
    } catch {
      // Restore only against an authenticated scope, including when a later
      // page failed. A partial read must never replace the last good report.
      const fallback = response?.data.state==="online" ? {...response,data:{state:"offline"}} : response;
      show(await session.update(fallback),false);
    } finally {
      busy = false;
      // A notification can arrive during any page. Coalesce it, but never
      // lose the last edit or publish pages from two different revisions.
      if (pending) { pending = false; refresh(); }
    }
  }
  refresh(initial);
  initial = undefined;
}
`;
