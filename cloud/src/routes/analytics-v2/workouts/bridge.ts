// The shell owns a single responsive inspector for every view. Keep local
// search text and paging in this mount only, never in URL or saved snapshots.
export const WORKOUT_BRIDGE_JS = String.raw`
function createWorkoutSlots(readDetail, report) {
  let log, query="", page=0, lastScope, stopped=false;
  const preferences=state=>({units:"km",wt:"kg",...state});
  function workouts(host,ctx) {
    const {state,signal}=ctx;
    const scope=JSON.stringify({...state,day:null,wk:null,units:null,wt:null});
    if (lastScope!==scope) page=0;
    lastScope=scope;
    const shell={
      query,page,catalog:report.workouts,openWorkout:ctx.openWorkout,
      remember(text,index) { query=text; page=index; }
    };
    log=workoutAnalytics.mount(host,{
      workouts:ctx.logRows || ctx.filtered,total:report.total,state,shell,
      onState(patch) {
        // Re-rendered controls should not lose keyboard focus.
        const active=document.activeElement;
        const label=host.contains(active) && active.getAttribute("aria-label");
        const column=active.closest("th")?.cellIndex;
        if ("from" in patch && !patch.from) patch.from=report.from;
        if ("to" in patch && !patch.to) patch.to=report.through;
        ctx.go(patch);
        const next=document.querySelector(".ov-slot .hfw-layout");
        if (column!=null) next?.querySelectorAll("th button")[column]?.focus({preventScroll:true});
        else if (label) Array.from(next?.querySelectorAll("[aria-label]") || [])
          .find(el=>el.getAttribute("aria-label")===label)?.focus({preventScroll:true});
      }
    });
    signal.addEventListener("abort",()=>{ log?.destroy(); log=null; },{once:true});
  }
  function neighbors(ctx) {
    return workoutAnalytics.filterLog(ctx.workouts,ctx.state,ctx.state.view==="workouts"?query:"");
  }
  function detail(host,ctx) {
    const {signal,state,workout:w}=ctx;
    host.classList.add("hfw-layout");
    const status=document.createElement("span");
    status.setAttribute("role","status");
    const change=patch=>ctx.go({...patch,wk:w.key});
    async function load() {
      status.textContent="Loading workout…";
      host.replaceChildren(status);
      try {
        const d=await readDetail(w.key,signal);
        if (stopped || signal.aborted) return;
        if (d?.workout?.key!==w.key) throw new Error();
        // The day projection also corrects suggestions in cached details.
        const detail=ctx.day ? {...d,tomorrow:ctx.day.tomorrow} : d;
        workoutAnalytics.renderDetail(host,detail,preferences(state),change,
          ex=>ctx.go({view:"strength",ex}));
      } catch {
        if (stopped || signal.aborted) return;
        const retry=document.createElement("button");
        retry.type="button";
        retry.textContent="Retry";
        retry.onclick=load;
        status.textContent="Detail unavailable. Showing the workout summary.";
        workoutAnalytics.renderSummary(host,w,preferences(state),status,retry);
      }
    }
    load();
  }
  async function exportSets(keys,wt,muscle,signal) {
    // Never export a partial selection after a disconnect or scope change.
    const details=[];
    for (const key of keys) {
      if (stopped || signal?.aborted) return;
      const d=await readDetail(key,signal,false);
      if (stopped || signal?.aborted) return;
      if (d?.workout?.key!==key || d.workout.kind!=="strength") throw new Error();
      details.push({workout:d.workout,exercises:d.exercises,sets:d.sets.filter(
        s=>!muscle || s.muscle.toLowerCase()===muscle.toLowerCase())});
    }
    if (!stopped && !signal?.aborted) workoutAnalytics.exportSets(details,wt);
  }
  return {workouts,detail,neighbors,exportSets,
    export(ctx) {
      if (log) log.exportLog();
      else workoutAnalytics.exportLog(neighbors(ctx),preferences(ctx.state));
    },
    destroy() {
      stopped=true;
      log?.destroy();
      log=null;
      query="";
    }
  };
}
`;
