import { TODAY_SLEEP_JS } from "./todaySleep";
import { SLEEP_JS } from "./sleep";

// Part of the same-origin external account script. All vault text goes through
// textContent. Navigation and selections stay in this document, never the URL.
export const HEALTH_JS = `
${TODAY_SLEEP_JS}
function showHealth(data, view, selectSleep, host = root) {
  const root = host;
  const { days, baselines, sources, selected } = data.report;
  const workouts = data.report.workouts.slice().sort((a,b) => b.start - a.start);
  // The summary has no record IDs. Keep an explicit selection across
  // refreshes and insertions without depending on the row's position.
  const matches = view.workout ? workouts.filter(w =>
    w.start === view.workout.start && w.activity === view.workout.activity) : [];
  let selectedWorkout = matches.length === 1 ? matches[0] : matches.find(w =>
    w.duration === view.workout.duration && w.sources.join() === view.workout.sources.join());
  if (!selectedWorkout) {
    delete view.workout;
    selectedWorkout = workouts[0];
  }
  const labels = { readiness:"Readiness", sleep:"Sleep", strain:"Strain", hrv:"HRV", resting:"Resting heart rate", steps:"Steps" };
  const reason = {
    readiness:"Waiting for enough sleep and heart readings.",
    sleep:"No completed sleep in the last 90 days.",
    strain:"No activity load recorded today.",
    resting:"No resting heart rate in the last 90 days.",
    hrv:"No HRV readings in the last 90 days.",
    steps:"No steps recorded today."
  };
  const series = new Map();
  for (const day of days) for (const point of day.hrv) series.set(point.series, point);
  const latestSeries = days.slice().reverse().find(day => day.hrv.length)?.hrv;
  const preferred = latestSeries?.find(h => h.series === selected) || latestSeries?.[0];
  const shortDate = date => new Date(date + "T12:00:00").toLocaleDateString("en-US", { month:"short", day:"numeric" });
  const number = value => value.toLocaleString("en-US", {maximumFractionDigits:1});
  const duration = mins => Math.floor(Math.round(mins)/60) + "h " + Math.round(mins)%60 + "m";
  function format(key, value) {
    if (!Number.isFinite(value)) return "—";
    if (key === "sleep") return duration(value);
    return number(value) + ({ resting:" bpm", hrv:" ms" }[key] || "");
  }
  const box = (cls, tag = "div") => el(tag, {className:cls});
  const text = (value, cls = "sub") => el("span", {className:cls}, value);
  function button(cls, label, action, pressed) {
    const b = el("button", {className:cls, type:"button"}, label);
    if (pressed !== undefined) b.setAttribute("aria-pressed", String(pressed));
    b.addEventListener("click", action);
    return b;
  }
  function svg(tag, attrs) {
    const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
    for (const [key,value] of Object.entries(attrs)) node.setAttribute(key, value);
    return node;
  }
  function points(key, source = preferred) {
    return days.map(day => ({
      date: day.date,
      value: key === "hrv" ? day.hrv.find(h => h.series === source?.series)?.value : day[key]
    }));
  }
  const latest = readings => readings.slice().reverse().find(p => Number.isFinite(p.value));
  function chart(readings, median, compact) {
    const values = readings.map(p => p.value).filter(Number.isFinite);
    if (Number.isFinite(median)) values.push(median);
    const w = compact ? 300 : 760, h = compact ? 54 : 208;
    const graph = svg("svg", { viewBox: "0 0 " + w + " " + h, "aria-hidden":"true", class:"chart", preserveAspectRatio:"none" });
    const high = Math.max(...values), low = Math.min(...values);
    const y = v => high === low ? h/2 : 8 + (h-16)*(high-v)/(high-low);
    if (!compact) {
      for (const line of [8, h/2, h-8]) graph.append(svg("path", {d:"M0 "+line+" H"+w, stroke:"var(--border)"}));
      if (Number.isFinite(median)) graph.append(svg("path", {d:"M0 "+y(median)+" H"+w, stroke:"var(--muted)", "stroke-width":1.5, "stroke-dasharray":"6 6"}));
    }
    let last;
    readings.forEach(({ value }, i) => {
      if (!Number.isFinite(value)) { last = null; return; }
      const x = 6 + i*(w-12)/(readings.length-1);
      if (last) graph.append(svg("line", {x1:last.x, y1:last.y, x2:x, y2:y(value), stroke:"currentColor", "stroke-width":compact ? 2.5 : 3}));
      graph.append(svg("circle", {cx:x, cy:y(value), r:readings.length > 30 ? 2 : 4, fill:"currentColor"}));
      last = {x,y:y(value)};
    });
    return graph;
  }

  ${SLEEP_JS}

  function overview(content) {
    const grid = box("tiles");
    const overnight = overnightDay(data.report);
    for (const [key,label] of Object.entries(labels)) {
      const readings = points(key);
      const needsNight = key === "readiness" || key === "sleep";
      const current = needsNight ? overnight && {date:overnight.date,value:overnight[key]}
        : ["strain","steps"].includes(key) ? readings.at(-1) : latest(readings);
      const missing = needsNight && !overnight;
      const tile = button("plate tile " + key, "", () => key === "sleep" ? selectSleep("latest") : navigate("Trends", key));
      const head = box("between");
      head.append(text(label,"label"), text("↗","arrow"));
      const value = box("between");
      value.append(text(missing ? "–" : format(key,current?.value), "big"));
      if (key === "readiness" && Number.isFinite(current?.value)) {
        const ring = svg("svg", {viewBox:"0 0 48 48", width:48, height:48, "aria-hidden":"true"});
        for (const track of [true,false]) ring.append(svg("circle", {cx:24, cy:24, r:20, fill:"none",
          "stroke-width":5, stroke:track ? "var(--raised)" : "currentColor", pathLength:100,
          "stroke-dasharray":(track ? 100 : current.value)+" 100", transform:"rotate(-90 24 24)"}));
        value.append(ring);
      }
      const detail = Number.isFinite(current?.value)
        ? shortDate(current.date) + (key === "hrv" ? " · " + preferred.method.toUpperCase() : key === "strain" ? " · Raw load" : "")
        : missing ? noLastNight : reason[key];
      tile.append(head, value, text(detail), chart(readings.slice(-7),null,true));
      grid.append(tile);
    }
    content.append(grid);
    const heading = box("between section");
    heading.append(el("h2",null,"Recent workouts"),button("link","All workouts (" + workouts.length + ") →", () => navigate("Workouts")));
    content.append(heading, workoutList(3));
  }

  function trends(content) {
    const key = view.metric;
    const controls = box("choices");
    for (const [k,label] of Object.entries(labels)) controls.append(button("pill",label,() => k === "sleep" ? selectSleep("latest") : navigate("Trends",k),k === key));
    content.append(controls);
    const range = box("choices");
    for (const n of [7,30,90]) range.append(button("pill",n + "D",() => { view.range = n; render(); }, n === view.range));
    const dates = box("between section");
    dates.append(text(shortDate(days.at(-view.range).date) + " – " + shortDate(days.at(-1).date)), range);
    content.append(dates);
    const all = key === "hrv" && series.size ? [...series.values()].sort((a,b) =>
      Number(b.series === preferred?.series) - Number(a.series === preferred?.series)) : [null];
    for (const source of all) {
      const baseline = source ? baselines.hrv.find(b => b.series === source.series) : baselines[key];
      const readings = points(key,source);
      const current = latest(readings);
      const title = labels[key] + (source ? " · " + source.method.toUpperCase() + " · " + source.source : "");
      const panel = box("plate plot " + key,"section");
      panel.append(el("h2",null,title));
      if (!current) {
        panel.append(text("— " + (["strain","steps"].includes(key) ? "No activity readings in the last 90 days." : reason[key])));
        content.append(panel);
        continue;
      }
      const row = box("between");
      const metric = box("stack"), typical = box("stack");
      metric.append(text(format(key,current.value),"big"),text("Latest · " + shortDate(current.date)));
      const needed = baseline?.days_needed;
      const median = baseline?.median;
      typical.append(text(Number.isFinite(median) ? format(key,median)
        : needed ? needed + " more " + (needed === 1 ? "day" : "days") + " needed" : "Not enough data","label"),text("28-day median","baseline"));
      row.append(metric,typical);
      panel.append(row);
      const visible = readings.slice(-view.range);
      if (latest(visible)) {
        const axis = box("between");
        for (const i of [0,Math.floor(visible.length/2),visible.length-1]) axis.append(text(shortDate(visible[i].date)));
        const plot = box("graph");
        const scale = box("scale");
        const samples = visible.map(p => p.value).concat(median).filter(Number.isFinite);
        const high = Math.max(...samples), low = Math.min(...samples);
        if (high === low) scale.append(text(""),text(format(key,high)),text(""));
        else scale.append(text(format(key,high)),text(format(key,low)));
        plot.append(scale,chart(visible,median,false));
        panel.append(plot,axis);
        const details = el("details");
        details.append(el("summary",null,"Daily readings"));
        for (const point of visible.reverse()) {
          const item = box("between reading");
          item.append(shortDate(point.date),format(key,point.value));
          details.append(item);
        }
        panel.append(details);
      } else panel.append(el("p",null,"No readings in this date range."));
      if (sources[key]?.length) panel.append(text("Sources · " + sources[key].join(", ")));
      content.append(panel);
    }
  }

  const activity = workout => {
    const names = {running_outdoor:"Outdoor run", running_indoor:"Indoor run", cycling_outdoor:"Outdoor ride",
      cycling_indoor:"Indoor ride", swimming_indoor:"Indoor swim", swimming_outdoor:"Outdoor swim", hiit:"HIIT"};
    if (Object.hasOwn(names,workout.activity)) return names[workout.activity];
    const name = workout.activity.replaceAll("_"," ");
    return name.charAt(0).toUpperCase() + name.slice(1);
  };
  const when = w => new Date(w.start).toLocaleString("en-US",{month:"short",day:"numeric",year:"numeric",hour:"numeric",minute:"2-digit"});
  const elapsed = w => {
    if (!Number.isFinite(w.duration)) return "—";
    const s = Math.round(w.duration/1000);
    return [Math.floor(s/3600), Math.floor(s/60)%60, s%60].map(n => String(n).padStart(2,"0")).join(":");
  };
  function workoutList(limit) {
    const list = box("plate sessions");
    if (!workouts.length) list.append(el("p",null,"No workouts have synced to this vault."));
    workouts.slice(0,limit).forEach(w => {
      const item = button("session","",() => {
        selectedWorkout = w;
        view.workout = { start:w.start, activity:w.activity, duration:w.duration, sources:w.sources };
        navigate("Workouts");
        root.querySelector(".session[aria-pressed=true]")?.scrollIntoView?.({block:"nearest"});
      },limit ? undefined : w === selectedWorkout);
      const copy = box("stack");
      copy.append(text(activity(w),"label"),text(when(w)));
      item.append(copy,text(elapsed(w),"clock"),text("›","arrow"));
      list.append(item);
    });
    return list;
  }
  function history(content) {
    if (!workouts.length) { content.append(workoutList()); return; }
    const group = box("history");
    const w = selectedWorkout;
    const panel = box("plate workout","section");
    panel.append(text(when(w)),el("h2",null,activity(w)));
    if (w.possible_duplicate) panel.append(el("p",null,"Possible duplicate · Review on your phone."));
    const cells = box("cells");
    const unit = (v,s) => Number.isFinite(v) ? number(v) + " " + s : "—";
    for (const [label,value] of [
      ["Duration",elapsed(w)],["Distance",Number.isFinite(w.distance) ? (w.distance/1000).toFixed(2)+" km" : "—"],
      ["Average HR",unit(w.avg,"bpm")],["Peak HR",unit(w.peak,"bpm")],
      ["Elevation gain",unit(w.gain,"m")],["Active energy",unit(w.energy,"kcal")]
    ]) {
      const cell = box("stack");
      cell.append(text(label),text(value,"metric"));
      cells.append(cell);
    }
    panel.append(cells,text("Sources · " + w.sources.join(", ")));
    if ([w.avg,w.peak,w.distance,w.energy,w.gain].some(n => n == null)) panel.append(el("p",null,"— means the source didn’t record this metric."));
    group.append(workoutList(),panel);
    content.append(group);
  }

  function navigate(page, metric) {
    view.page = page;
    if (metric) view.metric = metric;
    render(true);
  }
  function render(focus) {
    if (view.page === "Sleep") { sleepView(); return; }
    const header = box("between mast","header");
    const brand = box("brand");
    brand.append(el("span", {"aria-hidden":"true"}, "HF"),"Hearth Fit");
    const nav = el("nav", {"aria-label":"Dashboard",className:"choices"});
    for (const name of ["Health","Trends","Workouts"]) nav.append(button("pill",name,()=>navigate(name),view.page === name));
    header.append(brand,nav,el("a",{href:"/account"},"Account"));
    const content = box("sheet");
    const heading = box("between title");
    const left = box("stack");
    const title = el("h1",{tabindex:"-1"},view.page);
    left.append(text(view.page === "Workouts" ? workouts.length + " in your vault" :
      view.page === "Trends" ? "Health history" : "Last 7 days · " + shortDate(days.at(-7).date) + " – " + shortDate(days.at(-1).date),"eyebrow"),title);
    heading.append(left,text("●  Vault connected · " + data.name + " · Read-only","online"));
    content.append(heading);
    if (view.page === "Health") overview(content);
    if (view.page === "Trends") trends(content);
    if (view.page === "Workouts") history(content);
    const foot = el("p",{className:"transport"},"Web summaries travel over TLS and are readable by Cloudflare and the relay in transit. Phone sync stays end-to-end encrypted.");
    const active = document.activeElement;
    const index = [...root.querySelectorAll("button")].indexOf(active);
    root.replaceChildren(header,content,foot);
    if (focus) title.focus();
    else if (index >= 0) root.querySelectorAll("button")[index]?.focus({preventScroll:true});
  }
  render();
}
`;
