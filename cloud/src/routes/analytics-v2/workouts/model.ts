export const MODEL_JS = String.raw`
const mile = 1609.344;
const meters = unit => unit === "mi" ? mile : 1000;
const weight = (kg, unit) => kg == null ? null : +(kg * (unit === "lb" ? 2.20462262 : 1)).toFixed(2);
const length = (m, unit) => m == null ? null : (m / meters(unit)).toFixed(2);
const pace = (s, unit) => s == null ? null : Math.round(s * meters(unit) / 1000);
const speed = (v, unit) => v == null ? null : (v * 1000 / meters(unit)).toFixed(1);
const speedUnit = unit => unit === "mi" ? "mph" : "km/h";
const round = value => value == null ? null : Math.round(value);
const show = (v, suffix = "") => v == null ? "—" : v + suffix;
const clock = s => Math.floor(Math.round(s) / 60) + ":" + String(Math.round(s) % 60).padStart(2, "0");
const elapsed = ms => {
  const min = Math.round(ms / 60000);
  return min < 60 ? min + "m" : Math.floor(min / 60) + "h " + min % 60 + "m";
};
// Both rate fields can be populated. Use speed only for rides.
const usesSpeed = w => w.activity ? /ride|cycl/i.test(w.activity) : w.speed != null;
const rate = (w, unit) => usesSpeed(w) && w.speed != null ? speed(w.speed, unit) + " " + speedUnit(unit) :
  w.pace != null ? clock(pace(w.pace, unit)) + " /" + unit : "—";
const title = name => name.replaceAll("_", " ").replace(/^./, c => c.toUpperCase());
const activity = w => w.split || title(w.activity);
const method = w => ({review:"Review",auto_hr:"Auto (HR)",auto_no_hr:"Auto (no HR)",
  auto_sets:"Auto (sets)",default:"Default"})[w.effort_method] || "—";
const day = date => new Date(date + "T12:00:00").toLocaleDateString("en-US", {year:"numeric",month:"short",day:"numeric"});
const time = w => new Date(w.start).toLocaleTimeString("en-GB", {hour:"2-digit",minute:"2-digit",timeZone:w.timeZone});
const tier = v => v == null ? "" : v <= 4 ? "easy" : v < 8 ? "mod" : "hard";
const presence = (filter, value) => !filter || (filter === "has") === !!value;
const columns = {
  start:["Date & time", w => w.start],
  activity:["Activity", activity],
  kind:["Kind", w => title(w.kind)],
  duration:["Duration", w => w.duration, w => elapsed(w.duration)],
  distance:["Distance", w => w.distance, (w,s) => show(length(w.distance,s.units)," "+s.units)],
  rate:["Pace / speed", w => usesSpeed(w) ? w.speed : w.pace, (w,s) => rate(w,s.units)],
  avg:["Avg HR", w => w.avg, w => show(round(w.avg)," bpm")],
  peak:["Peak HR", w => w.peak, w => show(round(w.peak)," bpm")],
  energy:["Energy", w => w.energy, w => show(round(w.energy)," kcal")],
  effort:["Effort", w => w.effort, w => show(w.effort,"/10") + " · " + method(w)],
  strain:["Strain", w => w.strain, w => show(round(w.strain))],
  working_sets:["Sets", w => w.working_sets],
  volume:["Volume", w => w.volume, (w,s) => show(weight(w.volume,s.wt)," "+s.wt)],
  sources:["Sources", w => w.sources.join(", ")],
  dup:["Duplicate", w => Number(w.possible_duplicate), w => w.possible_duplicate ? "Possible duplicate" : "—"]
};
function journalTotals(rows) {
  return {workouts:rows.length,active_days:new Set(rows.map(w=>w.date)).size,
    active_ms:rows.reduce((total,w)=>total+w.duration,0)};
}
function filterLog(rows, state, query = "") {
  const q = query.trim().toLowerCase();
  const {from,to,kind,activity,source,route,hr,effort,dup,sort,dir} = state;
  const value = columns[sort]?.[1] || columns.start[1];
  return rows.filter(w =>
    (!from || w.date >= from) && (!to || w.date <= to) &&
    (!kind || w.kind === kind) && (!activity || w.activity === activity) &&
    (!source || w.sources.includes(source)) && presence(route,w.has_route) && presence(hr,w.has_hr) &&
    (!effort || tier(w.effort) === effort) && (!dup || w.possible_duplicate === (dup === "only")) &&
    (!q || [title(w.activity), w.split, ...w.exercises, ...w.sources].join(" ").toLowerCase().includes(q))
  ).sort((a,b) => {
    const x = value(a), y = value(b);
    if (x == null || y == null) return Number(x == null) - Number(y == null);
    return (dir === "asc" ? 1 : -1) * (typeof x === "string" ? x.localeCompare(y) : x - y);
  });
}

function setMetrics(s) {
  if (s.warmup || s.load == null || s.reps == null) return {};
  return {
    volume: s.load * s.reps * (s.per_hand ? 2 : 1),
    e1rm: s.load <= 0 || s.reps < 1 ? 0 : s.reps === 1 ? s.load : s.load * (1 + Math.min(s.reps,30) / 30)
  };
}
// Explicit column lists keep streams, locations and arbitrary future fields out of downloads.
function csv(rows) {
  function cell(value) {
    if (value == null) return "";
    let text = String(value);
    if (typeof value === "string" && /^[\s\u0000-\u001f]*[=+@-]/.test(text)) text = "'" + text;
    return /[",\r\n]/.test(text) ? '"' + text.replaceAll('"','""') + '"' : text;
  }
  return rows.map(row => row.map(cell).join(",")).join("\r\n") + "\r\n";
}
function workoutsCSV(rows, {units:u="km",wt="kg"} = {}) {
  return csv([["Date","Start time","Workout key","Activity","Kind","Split","Duration (min)",
    "Distance ("+u+")","Pace (sec/"+u+")","Speed ("+speedUnit(u)+")","Avg HR (bpm)","Peak HR (bpm)",
    "Energy (kcal)","Effort (1-10)","Effort method","Strain","Working sets","Volume ("+wt+")","Sources","Possible duplicate"],
    ...rows.map(w => [w.date,time(w),w.key,title(w.activity),w.kind,w.split,
      w.duration == null ? null : +(w.duration/60000).toFixed(2),length(w.distance,u),pace(w.pace,u),speed(w.speed,u),
      round(w.avg),round(w.peak),round(w.energy),w.effort,w.effort_method,round(w.strain),w.working_sets,
      weight(w.volume,wt),w.sources.join(" | "),w.possible_duplicate ? "Yes" : "No"])]);
}
function setsCSV(details, wt = "kg") {
  return csv([["Date","Workout key","Split","Set order","Exercise","Muscle","Training group",
    "Warmup","Per hand","Reps","Load ("+wt+")","Volume ("+wt+")","Estimated 1RM ("+wt+")","Exercise PR"],
    ...details.flatMap(({workout:w,sets,exercises}) => sets.map(s => {
      const {volume,e1rm} = setMetrics(s);
      const pr = exercises.find(e => e.exercise === s.exercise)?.pr;
      return [w.date,w.key,w.split,s.order,s.exercise,s.muscle,s.group,s.warmup ? "Yes" : "No",
        s.per_hand ? "Yes" : "No",s.reps,weight(s.load,wt),weight(volume,wt),weight(e1rm,wt),s.warmup ? "" : prLabel(pr)];
    }))]);
}
function prLabel(pr) {
  if (pr === "e1rm") return "e1RM PR";
  if (pr === "load") return "Load PR";
  if (pr === "reps") return "Rep PR";
  return Array.isArray(pr) ? pr.join(" / ") : pr === true ? "PR" : pr || "";
}
function download(filename, content) {
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([content], {type:"text/csv;charset=utf-8"}));
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
`;
