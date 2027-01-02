// Inside mountAnalyticsOverview. Dates are already local calendar days from
// the vault. UTC arithmetic keeps bucketing independent of DST and browser TZ.
export const analyticsViews = {
  overview: "Overview", workouts: "Workouts", strength: "Strength", cardio: "Cardio",
  load: "Training Load", recovery: "Recovery & Sleep", sleep: "Sleep", account: "Account"
};

export const MODEL_JS = String.raw`
const views = ${JSON.stringify(analyticsViews)};
const kinds = {
  strength: ["▲","Strength","Str"], cardio: ["●","Cardio","Card"], mixed: ["◆","Mixed","Mix"],
  light: ["◇","Light","Light"], rest: ["■","Rest","Rest"], missing: ["?","No data","N/A"],
  planned: ["○","Not logged","N/L"], ahead: ["·","Ahead","—"]
};
const presets = { "7D": 7, "30D": 30, "90D": 90, "1Y": 365, All: Infinity };
const ms = 86400000;
const at = date => Date.parse(date + "T00:00:00Z");
const iso = time => new Date(time).toISOString().slice(0,10);
const offset = (date,n) => iso(at(date) + n*ms);
const span = (a,b) => Math.round((at(b)-at(a))/ms)+1;
const sunday = date => offset(date,-new Date(at(date)).getUTCDay());
const formatter = opts => {
  const format = new Intl.DateTimeFormat("en-US",{ timeZone:"UTC", ...opts });
  return date => format.format(at(date));
};
const short = formatter({ month:"short",day:"numeric" });
const full = formatter({ month:"short",day:"numeric",year:"numeric" });
const month = formatter({ month:"short" });
const weekday = formatter({ weekday:"short" });
const title = value => value.replaceAll("_"," ").replace(/\b\w/g,c => c.toUpperCase());
const num = value => Number.isFinite(value) ? Math.round(value).toLocaleString("en-US") : "—";
const duration = mins => !Number.isFinite(mins) ? "—" :
  Math.floor(Math.round(mins)/60)+"h "+Math.round(mins)%60+"m";
const minDate = (a,b) => a < b ? a : b;
const maxDate = (a,b) => a > b ? a : b;
const { through:today, days, workouts } = report;
const first = report.from || days[0]?.date || today;
const dayMap = new Map(days.map(d => [d.date,d]));
const byKey = new Map(workouts.map(w => [w.key,w]));
const liftMap = new Map((report.strength || []).map(w => [w.key,w]));
const muscles = w => liftMap.get(w.key)?.muscles || [];
const last = n => n >= span(first,today) ? first : offset(today,1-n);
const validDay = d => /^\d{4}-\d\d-\d\d$/.test(d) && Number.isFinite(at(d)) &&
  iso(at(d)) === d && d >= first && d <= today;
function period(date, unit) {
  if (unit === "year") return [date.slice(0,4)+"-01-01",date.slice(0,4)+"-12-31"];
  if (unit === "month") {
    const start = date.slice(0,7)+"-01";
    return [start,offset(offset(start,32).slice(0,7)+"-01",-1)];
  }
  if (unit === "week") return [sunday(date),offset(sunday(date),6)];
  return [date,date];
}
function buckets(from,to,unit) {
  const result = [];
  for (let start = from; start <= to;) {
    const end = minDate(to,period(start,unit)[1]);
    const label = unit === "year" ? start.slice(0,4) : unit === "month" ? month(start) : short(start);
    result.push({from:start,to:end,label});
    start = offset(end,1);
  }
  return result;
}

// Only canonical category labels from the validated projection qualify.
// Free text (including the log search), arbitrary IDs and metrics stay local.
const catalog = values => [...new Set(values)].filter(v =>
  typeof v === "string" && /^[A-Za-z][A-Za-z _&'()/-]{0,63}$/.test(v));
const filters = {
  kind:["strength","cardio","other"], activity:catalog(workouts.map(w=>w.activity)),
  source:catalog(workouts.flatMap(w=>w.sources)), route:["has","none"],
  muscle:catalog(workouts.flatMap(w=>muscles(w).map(m=>m.muscle))),
  weekKind:Object.keys(kinds).filter(k=>k!=="ahead"), hr:["has","none"],
  effort:["easy","mod","hard"], dup:["only","none"]
};
const options = {
  ...filters, sort:["start","date","dayIdx","activity","kind","duration","distance","pace","speed",
    "avg","peak","energy","effort","strain","working_sets","volume","sources","possible_duplicate","rate","dup"],
  dir:["1","-1","asc","desc"], ex:catalog(workouts.flatMap(w=>w.exercises || [])),
  byGroup:["1"], cardioMode:["Run","Ride","Walk","All"], units:["km","mi"], wt:["kg","lb"], scatter:["1"]
};
// Resolve at render time. Keep only explicit web choices in the fragment so a
// new Vault preference can replace an inherited default on the next refresh.
function displayUnits() {
  const saved = report.display_units;
  const region = new Intl.Locale(navigator.language).maximize().region;
  const imperial = ["US","LR","MM"].includes(region);
  const wt = saved?.weight || (saved && imperial ? "lb" : "kg");
  const miles = saved?.weight ? saved.weight==="lb" : saved && (imperial || region==="GB");
  return {wt:state.wt || wt, units:state.units || saved?.distance || (miles ? "mi" : "km")};
}
const exerciseSlug = name => name.toLowerCase().replace(/[^a-z]+/g,"-").replace(/-$/,"");
function sanitize(raw) {
  const s = { view:Object.hasOwn(views,raw.view) ? raw.view : "overview",
    from:validDay(raw.from) ? raw.from : last(90), to:validDay(raw.to) ? raw.to : today };
  if (s.from > s.to) s.from = s.to;
  for (const [key,allowed] of Object.entries(options)) {
    let value=raw[key];
    if (key==="ex") value=allowed.find(name=>name===value || exerciseSlug(name)===value);
    if (key==="cardioMode" || key==="muscle")
      value=allowed.find(name=>name.toLowerCase()===String(value).toLowerCase());
    if ((key==="scatter" || key==="byGroup") && value===true) value="1";
    if (allowed.includes(value)) s[key] = value;
  }
  if (byKey.has(raw.wk) && /^wk_[a-zA-Z0-9_-]{1,96}$/.test(raw.wk) && !/[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}/i.test(raw.wk)) s.wk = raw.wk;
  else if (validDay(raw.day)) s.day = raw.day;
  return s;
}
const read = () => sanitize(Object.fromEntries(new URLSearchParams(location.hash.slice(1))));
function sync(push) {
  const params = new URLSearchParams(state);
  if (state.ex) params.set("ex",exerciseSlug(state.ex));
  if (state.cardioMode) params.set("cardioMode",state.cardioMode.toLowerCase());
  const hash = "#"+params;
  if (hash !== location.hash) history[push ? "pushState" : "replaceState"](null,"",hash);
}
const scoped = rows => rows.filter(row=>row.date >= state.from && row.date <= state.to);
function matchesScope(w) {
  return (!state.muscle || muscles(w).some(m=>m.muscle===state.muscle)) &&
    (!state.weekKind || dayMap.get(w.date)?.kind===state.weekKind);
}
function matches(w) {
  const f = state;
  if (f.kind && w.kind !== f.kind || f.activity && w.activity !== f.activity ||
      f.source && !w.sources.includes(f.source) ||
      f.dup && w.possible_duplicate !== (f.dup==="only") ||
      f.route && w.has_route !== (f.route==="has") || f.hr && w.has_hr !== (f.hr==="has")) return false;
  return !f.effort || Number.isFinite(w.effort) &&
    f.effort === (w.effort <= 4 ? "easy" : w.effort <= 7 ? "mod" : "hard");
}
function selection() {
  // Keep equal sort values in the same order in the log and inspector.
  const logRows = workouts.filter(matchesScope).sort((a,b)=>b.start-a.start);
  const filtered = logRows.filter(matches);
  const perDay = new Map();
  for (const w of filtered) {
    if (!perDay.has(w.date)) perDay.set(w.date,[]);
    perDay.get(w.date).push(w);
  }
  const constrained = Object.keys(filters).some(k=>k!=="weekKind" && state[k]);
  const included = days.filter(d=>(!state.weekKind || d.kind===state.weekKind) &&
    (!constrained || perDay.has(d.date)));
  const visible = new Map(included.map(d=>[d.date,d]));
  return { logRows, filtered, included, perDay, visible, constrained, workouts:scoped(filtered), days:scoped(included) };
}
function totals(from,to) {
  const rows = data.filtered.filter(w=>w.date>=from && w.date<=to);
  const cardio = rows.filter(w=>w.kind==="cardio");
  const trainingDays = new Set(rows.filter(w=>dayMap.get(w.date)?.kind!=="rest").map(w=>w.date));
  const sum = (items,get) => {
    const values=items.map(get).filter(Number.isFinite);
    return items.length && !values.length ? null : values.reduce((v,n)=>v+n,0);
  };
  return [rows.length, sum(rows.filter(w=>w.kind==="strength"),w=>state.muscle ?
    muscles(w).find(m=>m.muscle===state.muscle)?.volume : w.volume),
    sum(cardio,w=>w.distance),sum(cardio,w=>w.duration),trainingDays.size];
}
function series(from,to,unit,load) {
  return buckets(from,to,unit).map(b=>{
    let strength=0, cardio=0, rest=0, other=0;
    for (let date=b.from; date<=b.to; date=offset(date,1)) {
      const day = data.visible.get(date);
      if (load && day?.kind==="rest") rest++;
      if (load && day && !data.constrained) {
        // The Week projection already includes steps in cardio.
        strength += day.strength;
        cardio += day.cardio;
      } else {
        for (const w of data.perDay.get(date) || []) {
          const n = load ? w.strain : 1;
          if (w.kind==="strength") strength += n;
          else if (w.kind==="cardio" || load) cardio += n;
          else other++;
        }
        if (load && day && !state.muscle && state.kind!=="strength") cardio += (day.steps ?? 0)/1000;
      }
    }
    return {...b,strength,cardio,rest,other};
  });
}
`;
