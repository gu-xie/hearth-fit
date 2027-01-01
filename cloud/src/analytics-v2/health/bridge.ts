// These slots live for one dashboard mount. Only allowlisted filters go through
// shared navigation. Chart preferences and the selected night stay in memory.
export const HEALTH_BRIDGE_JS = `
function createHealthSlots(report, workoutSlots, leave, readSleep) {
  const preferences = {strength:{}, cardio:{}, recovery:{}, account:{}};
  function panel(host, ctx) {
    const local = preferences[ctx.state.view];
    function change(patch) {
      const next = {};
      for (const [key,value] of Object.entries(patch)) {
        if (["heatmap","period","metric"].includes(key)) local[key] = value;
        else if (key === "scatter" || key === "byGroup") next[key] = value ? "1" : null;
        else if (key !== "theme") next[key] = value;
      }
      ctx.go(next);
    }
    return healthV2.render(host, {...report, workouts:ctx.filtered, days:ctx.visibleDays},
      {...ctx.state,...local}, {
        change, day:ctx.openDay, workout:ctx.openWorkout, range:ctx.range, leave,
        exportSets:(keys,wt,muscle)=>workoutSlots.exportSets(keys,wt,muscle,ctx.signal)
      });
  }

  const view = {page:"Sleep", embedded:true, range:30, night:"latest", sleepTab:"Night"};
  function sleep(host,ctx) {
    host.classList.add("wide","hv-sleep");
    const status = document.createElement("div");
    status.className = "hv";
    status.setAttribute("role","status");
    let current, sequence = 0;
    async function selectSleep(night,trends=false) {
      if (!night) return ctx.go({view:"overview"});
      const id = ++sequence;
      const active = () => !ctx.signal.aborted && id === sequence;
      status.textContent = "Loading sleep…";
      host.prepend(status);
      try {
        const data = await readSleep(trends ? "trends" : night,ctx.signal);
        if (!active()) return;
        if (trends && current?.sleep_night?.comparisons) {
          view.comparison = {date:current.sleep_date, revision:current.vault_revision,
            ...current.sleep_night.comparisons.asleep_ms};
        }
        if (view.night !== night) {
          view.cursor = undefined;
          view.average = false;
        }
        view.night = night;
        view.sleepTab = trends ? "Trends" : "Night";
        status.remove();
        showHealth({report:data},view,selectSleep,host);
        current = data;
      } catch {
        if (!active()) return;
        const retry = document.createElement("button");
        retry.type = "button";
        retry.textContent = "Retry";
        retry.onclick = () => selectSleep(night,trends);
        status.replaceChildren("Sleep details unavailable. ",retry);
        if (!current) {
          const day = night === "latest" ? report.days.findLast(d=>d.sleep>0) : report.days.find(d=>d.date===night);
          if (day?.sleep > 0) {
            const mins = Math.round(day.sleep);
            status.prepend(day.date+" · "+Math.floor(mins/60)+"h "+mins%60+"m. ");
          }
          host.replaceChildren(status);
        } else host.prepend(status);
      }
    }
    selectSleep(view.night,view.sleepTab === "Trends");
  }
  return {strength:panel, cardio:panel, recovery:panel, account:panel, sleep};
}
`;
