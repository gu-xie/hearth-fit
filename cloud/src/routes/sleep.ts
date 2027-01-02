import { SLEEP_TRENDS_JS } from "./sleepTrends";

// Included in showHealth, using the same DOM helpers and external script CSP.
export const SLEEP_JS = `
function sleepView() {
  const report = data.report, night = report.sleep_night;
  const today = days.at(-1).date;
  const newest = days.findLast(d => d.sleep > 0);
  const date = report.sleep_date || (view.sleepTab === "Trends" && view.comparison?.revision === report.vault_revision && view.comparison.date) || (view.night === "latest" ? newest?.date || today : view.night);
  const index = days.findIndex(d => d.date === date);
  const minute = 60000, goal = report.sleep_goal_minutes;
  const asleep = night?.asleep_ms ?? (days[index]?.sleep > 0 ? days[index].sleep * minute : null);
  const stats = night?.comparisons;
  const names = {awake:"Awake", rem:"REM", core:"Core / Light", deep:"Deep", unspecified:"Asleep (unspecified)", unknown:"No data"};
  const totals = {};
  for (const s of night?.stages || []) totals[s.stage] = (totals[s.stage] || 0) + s.end_ms - s.start_ms;
  const stages = Object.keys(names).filter(k => !["unspecified","unknown"].includes(k) || totals[k]);
  const shown = stages.filter(k => !["awake","unknown"].includes(k)).reduce((a,k) => a + (totals[k] || 0), 0);
  const detailed = totals.core || totals.rem || totals.deep;
  const ms = v => {
    if (!Number.isFinite(v)) return "—";
    const n = Math.round(v / minute);
    if (v > 0 && !n) return "<1m";
    return n < 60 ? n + "m" : Math.floor(n/60) + "h" + (n%60 ? " " + String(n%60).padStart(2,"0") + "m" : "");
  };
  const dayName = d => new Date(d+"T12:00:00").toLocaleDateString("en-US",{weekday:"short",month:"short",day:"numeric"});
  const clock = (t, offset) => new Date(t + (offset ?? 0)*1000).toLocaleTimeString("en-US", {
    hour:"numeric", minute:"2-digit", timeZone:offset == null ? undefined : "UTC"
  });
  const zone = sec => sec == null ? "Local time (offset missing)" :
    "UTC" + (sec < 0 ? "−" : "+") + Math.floor(Math.abs(sec)/3600) +
    (sec%3600 ? ":" + String(Math.floor(Math.abs(sec)%3600/60)).padStart(2,"0") : "");
  const times = s => clock(s.start_ms,s.start_zone_offset_sec) + "–" + clock(s.end_ms,s.end_zone_offset_sec);
  const row = (cls,...items) => { const r = box(cls); r.append(...items); return r; };
  const pair = (...items) => row("between",...items);
  const strong = value => el("strong",null,value);
  const card = (title, note) => {
    const panel = box("plate sleep-card","section");
    if (title) panel.append(pair(el("h2",null,title), text(note || "","caption mono")));
    return panel;
  };
  const controls = (values, active, action) => {
    const group = box("switches");
    for (const value of values) group.append(button("",value,()=>{ if (value !== active) action(value); },active === value));
    return group;
  };
  const disclosure = (title,body) => {
    const d = el("details");
    d.append(el("summary",null,title),text(body));
    return d;
  };
  const stageLabel = k => row("stage-name",box("swatch "+k,"span"),strong(names[k]));
  const count = c => !c ? "—" : c.count < 7 ? c.count+" of 7 prior nights available" : "Based on "+c.count+" of 30 nights";
  // "latest" skips a nap-only day and can return an earlier main sleep.
  const openDay = d => selectSleep(d === today && newest?.date === today ? "latest" : d);
  const shell = box("sleep-report");
  const title = el("h1",{tabindex:"-1"},"Sleep");
  const tabs = controls(["Night","Trends"],view.sleepTab,tab=>selectSleep(view.night,tab === "Trends"));
  shell.append(row("between sleep-mast",view.embedded ? title : row("crumb",text("HF","hf"),button("link","Overview",()=>selectSleep()),text("/"),title,text("Read-only","tag")),tabs));
  const left = box("sleep-column"), right = box("sleep-column");
  if (!goal) shell.append(row("notice","Update the vault to see the full sleep report"));
  if (view.sleepTab === "Trends") trendsPanel();
  else nightPanel();
  shell.append(row("sleep-panes",left,right));
  const focused = document.activeElement;
  const position = [...root.querySelectorAll("button,input,summary")].indexOf(focused);
  if (view.embedded) root.replaceChildren(shell);
  else root.replaceChildren(shell,el("p",{className:"transport"},"Read-only web summary · Cloudflare and the relay can read these summaries in transit over TLS. Phone sync stays end-to-end encrypted."));
  if (position < 0) title.focus();
  else root.querySelectorAll("button,input,summary")[position]?.focus({preventScroll:true});

  function nightPanel() {
    const nav = box("date-nav");
    const step = delta => {
      const target = days[index+delta];
      const b = button("step",delta < 0 ? "‹" : "›",()=>openDay(target.date));
      b.setAttribute("aria-label",delta < 0 ? "Previous night" : "Next night");
      b.disabled = !target || (delta > 0 && date === newest?.date);
      return b;
    };
    nav.append(step(-1),row("stack",strong(dayName(date)),text(night ? times(night) : "—","caption mono")),step(1));
    const line = pair(nav);
    if (night?.source) {
      const others = night.other_recordings;
      const dialog = el("dialog",{"aria-label":"Sleep recordings",className:"plate"});
      dialog.append(pair(el("h2",null,"Recorded by "+night.source),button("link","Done",()=>dialog.close())),
        text("The vault selects one recording per overlap. Times from other recordings are not added."));
      for (const r of others) dialog.append(row("stack",strong(r.source+" · "+ms(r.asleep_ms)),text("Why "+night.source+" was selected · "+r.selection_reason)));
      line.append(button("tag source","Recorded by "+night.source+(others.length ? " +"+others.length : "")+" ⌄",()=>dialog.showModal()),dialog);
    } else line.append(text("Recorded by —","tag"));
    left.append(line);
    if (view.night === "latest" && date !== today) left.append(row("notice","Last night hasn't synced yet"));
    if (night) {
      const a = night.start_zone_offset_sec, b = night.end_zone_offset_sec;
      if (a !== b || a !== -new Date(night.start_ms).getTimezoneOffset()*60 || b !== -new Date(night.end_ms).getTimezoneOffset()*60)
        left.append(text(zone(a)+(a !== b ? " → "+zone(b) : "")+" · "+ms(night.end_ms-night.start_ms)+" elapsed"));
    }
    const hero = card();
    const score = goal && asleep ? Math.min(100,Math.round(100*asleep/(goal*minute))) : "—";
    hero.append(text("Sleep stages are device estimates","kicker"),
      el("h2",null,night?.headline || (asleep ? "Time asleep" : "No overnight sleep recorded")),
      row("between result", row("time-total",strong(ms(asleep)),text("asleep"),text((goal ? ms(goal*minute) : "—")+" goal","tag")),
        row("goal",row("stack",strong("Sleep goal"),text("Duration only")),strong(score))));
    if (night?.headline?.startsWith("Estimated sleep")) hero.append(text("Estimated from session length"));
    left.append(hero);
    if (night) {
      const lens = card();
      const options = ["Timeline","30-day average"];
      lens.append(controls(options, options[Number(!!view.average)], value => { view.average = value === options[1]; sleepView(); }));
      if (view.average) averages(lens);
      else timeline(lens);
      left.append(lens,stageCard());
      right.append(continuity());
    }
    if (report.sleep_naps?.length) {
      const other = card("Other sleep");
      for (const n of report.sleep_naps) {
        const split = n.split_gap_ms != null;
        other.append(disclosure((split ? "Another sleep period" : "Nap")+" · "+ms(n.asleep_ms)+" · "+times(n),
          (split ? Math.round(n.split_gap_ms/minute)+"m gap. " : "")+"Excluded from main sleep, Sleep goal and comparisons."));
      }
      right.append(other);
    }
    if (goal && (view.night === "latest" || date === wakeDate())) {
      const selected = lastNight([night],goal);
      const localClock = minutes => clock(minutes * minute,0);
      const tonight = card("Tonight","Wake time − goal");
      tonight.append(text(selected ? localClock(selected.bedtime) : "–","bedtime mono"),
        text(selected ? "Based on "+localClock(selected.wake)+" wake and "+ms(goal*minute)+" sleep goal." : noLastNight));
      right.append(tonight);
    }
    const note = card();
    note.append(strong("Overnight vitals are available in the phone apps"),
      text("Sleeping heart rate, HRV, respiratory rate, oxygen and temperature stay off the web dashboard."));
    right.append(note);
  }

  function stageCard() {
    const panel = card("Stages","% of asleep time · Device estimates");
    if (!detailed) panel.append(text("Stages not recorded"));
    if (night.partial) panel.append(text("Partial stage data"));
    for (const k of stages) {
      const value = totals[k];
      const pct = value && !["awake","unknown"].includes(k) ? 100*value/shown : null;
      const extra = k === "awake" ? "Separate time" : pct == null ? "—" : Math.round(pct)+"%";
      const item = row("stage-row "+k,pair(stageLabel(k),row("stage-value",strong(ms(value)),text(extra,"caption mono"))));
      if (pct != null) item.append(bar(pct,100));
      panel.append(item);
    }
    return panel;
  }

  function bar(value,max,marker) {
    const track = box("track");
    if (Number.isFinite(value)) {
      const fill = box("fill");
      fill.style.width = value/max*100+"%";
      track.append(fill);
    }
    if (Number.isFinite(marker)) {
      const tick = box("tick");
      tick.style.left = marker/max*100+"%";
      track.append(tick);
    }
    return track;
  }

  function averages(panel) {
    const avg = stats?.asleep_ms;
    panel.append(pair(strong("Asleep · "+ms(asleep)),text("30-day average "+ms(avg?.mean))),text(count(avg)));
    if (night.different_source_majority) panel.append(text("Includes more than one recording source"));
    const keys = stages.filter(k=>k !== "unknown");
    const max = Math.ceil(Math.max(minute,...keys.flatMap(k=>[totals[k] || 0,stats?.[k+"_ms"]?.mean || 0]))/(60*minute))*60*minute;
    for (const k of keys) {
      const c = stats?.[k+"_ms"];
      const delta = c?.mean != null && totals[k] ? Math.round((totals[k]-c.mean)/minute) : null;
      const desc = "avg "+ms(c?.mean)+(delta == null ? "" : "  "+(delta>0 ? "+" : "")+delta+"m");
      panel.append(row("avg-row "+k,pair(stageLabel(k),row("stage-value",strong(ms(totals[k])),text(desc),text(c ? c.count+" nights" : "—","caption"))),
        bar(totals[k],max,c?.mean)));
    }
    panel.append(pair(text("0h"),text("◆ 30-day average"),text(ms(max))),text("Stage averages use only nights with detailed stages. Each needs 7 recorded values."));
  }

  function continuity() {
    const panel = card("Continuity",count(stats?.asleep_ms));
    const bed = night.in_bed_ms;
    const pct = n => Math.round(n)+"%";
    const validBed = bed != null && bed >= asleep;
    for (const [name,key,value,fmt,hint] of [
      ["Awake time","awake_ms",totals.awake,ms],
      ["Awakenings","awakenings",night.awakenings,number],
      ["Continuity","continuity_percent",detailed || totals.awake ? night.continuity_percent : null,pct,"Asleep / (asleep + awake)"],
      ["Efficiency","efficiency_percent",validBed ? 100*asleep/bed : null,pct,
        validBed ? ms(bed)+" in bed" : bed == null ? "Time in bed not recorded" : "Time in bed inconsistent"]
    ]) {
      const c = stats?.[key];
      const valid = Number.isFinite(value);
      const status = !valid ? "○ No data" : c?.p25 == null ? "○ "+(c?.count ?? "—")+" of 7" :
        value < c.p25 ? "▼ Below" : value > c.p75 ? "▲ Above" : "● Within";
      const item = box("measure");
      item.append(pair(strong(name+"  "+(valid ? fmt(value) : "—")),text(status,"tag "+(status === "● Within" ? "within" : "shift"))));
      const range = box("track");
      if (c?.p25 != null) {
        const spread = Math.max(1,c.p75-c.p25,Math.abs((value ?? c.p25)-c.p25));
        const min = Math.max(0,Math.min(c.p25,value ?? c.p25)-spread*.7);
        const max = Math.max(c.p75,value || 0)+spread*.7;
        const position = v => (v-min)/(max-min)*100+"%";
        const band = box("band");
        band.style.left = position(c.p25);
        band.style.width = (c.p75-c.p25)/(max-min)*100+"%";
        range.append(band);
        if (valid) {
          const dot = box("dot");
          dot.style.left = position(value);
          range.append(dot);
        }
      }
      const label = c?.p25 == null ? "—" : fmt(c.p25)+"–"+fmt(c.p75);
      item.append(range,pair(text("Your usual range "+label+(c && c.count !== stats.asleep_ms.count ? " · "+c.count+" nights" : "")),text(hint || "")));
      panel.append(item);
    }
    panel.append(disclosure("How your usual range is calculated","The middle half of recorded values over the previous 30 days, excluding this night, naps and missing nights. Each measure needs at least 7 nights."));
    return panel;
  }

  function timeline(panel) {
    const { stages:segments, start_ms:start, end_ms:end, start_zone_offset_sec:a, end_zone_offset_sec:b } = night;
    const at = t => {
      // The exact offset transition is not in the web projection.
      const local = -new Date(t).getTimezoneOffset()*60;
      const offset = t === start ? a : t === end ? b : local === a || local === b ? local : a;
      return clock(t,offset);
    };
    const span = end-start;
    const lanes = stages.filter(k => k !== "unknown" && (detailed || totals[k]));
    if (!lanes.length) lanes.push("unknown");
    const labels = box("lanes");
    const graph = box("hypnogram");
    for (const k of lanes) {
      labels.append(text(names[k],"caption"));
      graph.append(box("lane"));
    }
    const x = t => (t-start)/span*100+"%";
    const blocks = segments.map(s => {
      const block = box("block "+s.stage);
      block.style.left = x(s.start_ms);
      block.style.width = (s.end_ms-s.start_ms)/span*100+"%";
      if (s.stage !== "unknown") {
        block.style.top = (lanes.indexOf(s.stage)+.2)/lanes.length*100+"%";
        block.style.height = 60/lanes.length+"%";
      }
      graph.append(block);
      return block;
    });
    const cursor = box("cursor");
    graph.append(cursor);
    const axis = pair(...[start,start+span/3,start+span*2/3,end].map(t=>text(at(t),"caption mono")));
    const slider = el("input",{type:"range",min:0,max:span-1,step:1,"aria-label":"Inspect sleep stages"});
    const output = box("between inspection");
    const inspect = value => {
      const t = Math.min(end-1,Math.max(start,Math.round(value)));
      const i = segments.findIndex(s => t < s.end_ms);
      const s = segments[i];
      view.cursor = t;
      slider.value = String(t-start);
      cursor.style.left = x(t);
      graph.querySelector(".inspected")?.classList.remove("inspected");
      blocks[i].classList.add("inspected");
      const label = names[s.stage]+" · "+at(s.start_ms)+"–"+at(s.end_ms)+" ("+ms(s.end_ms-s.start_ms)+")";
      output.replaceChildren(row("stage-name",box("swatch "+s.stage,"span"),strong(label)),text(at(t),"caption mono"));
      slider.setAttribute("aria-valuetext",at(t)+", "+label);
    };
    const pointer = e => {
      const rect = graph.getBoundingClientRect();
      if (rect.width) inspect(start+(e.clientX-rect.left)/rect.width*span);
    };
    graph.addEventListener("pointerdown", e => { graph.setPointerCapture(e.pointerId); pointer(e); });
    graph.addEventListener("pointermove",pointer);
    graph.addEventListener("click",pointer);
    slider.addEventListener("input",()=>inspect(start+Number(slider.value)));
    slider.addEventListener("keydown",e=>{
      if (!["ArrowRight","ArrowLeft","ArrowUp","ArrowDown"].includes(e.key)) return;
      e.preventDefault();
      const i = segments.findIndex(s=>view.cursor < s.end_ms);
      const next = i + (["ArrowRight","ArrowUp"].includes(e.key) ? 1 : -1);
      inspect(segments[next]?.start_ms ?? (next < 0 ? start : end-1));
    });
    const sleeping = s => !["awake","unknown"].includes(s.stage);
    const first = segments.findIndex(sleeping), last = segments.findLastIndex(sleeping);
    const longest = segments.filter((s,i) => s.stage === "awake" && i > first && i < last)
      .sort((a,b)=>(b.end_ms-b.start_ms)-(a.end_ms-a.start_ms))[0];
    inspect(view.cursor ?? (longest ? (longest.start_ms+longest.end_ms)/2 : start+span/2));
    panel.append(row("timeline",labels,graph,axis),slider,output);
    if (a !== b) panel.append(text("Offsets changed. Intermediate clock times are approximate."));
  }

  ${SLEEP_TRENDS_JS}
}
`;
