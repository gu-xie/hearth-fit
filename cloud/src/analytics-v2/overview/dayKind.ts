// Inside mountOverviewScreen, after all pages for one revision have been
// joined. Older vaults and offline snapshots can still carry load-based kinds.
// Mirror vault web_analytics/effort.rs and vault/contracts/week-day-kind.json.
export const DAY_KIND_JS = String.raw`
function isWalk(w) {
  const walkingMaxMps=2;
  return w.activity==="walking" || (w.activity==="hiking" &&
    !(w.duration>0 && w.distance*1000>walkingMaxMps*w.duration));
}
function dayKind(day,rows) {
  if (!rows) {
    if (day.steps==null && (day.kind==="missing" || day.kind==="planned")) return day.kind;
    return "rest";
  }
  const lifting=rows.some(w=>w.kind==="strength");
  const cardio=rows.some(w=>w.kind==="cardio" && !isWalk(w));
  if (lifting) return cardio?"mixed":"strength";
  if (cardio) return "cardio";
  return rows.some(w=>w.kind==="other")?"light":"rest";
}
function suggest(history) {
  const last=history.at(-1);
  if (last.readiness!=null && last.readiness<40) return "rest";
  const recorded=d=>d.kind!=="missing" && d.kind!=="planned";
  if (history.filter(recorded).length<3) return null;
  // Only adjacent recorded transitions qualify. The latest wins ties.
  if (!recorded(last)) return "strength";
  const counts=new Map();
  let prediction;
  for (let i=1; i<history.length; i++) {
    const next=history[i];
    if (history[i-1].kind!==last.kind || !recorded(next)) continue;
    const count=(counts.get(next.kind)||0)+1;
    counts.set(next.kind,count);
    if (count>=(counts.get(prediction)||0)) prediction=next.kind;
  }
  if (prediction==="rest") return "rest";
  return prediction==="cardio" || prediction==="light" ? "cardio" : "strength";
}
function classifyHistory(report) {
  const sessions=new Map();
  for (const w of report.workouts) {
    if (!sessions.has(w.date)) sessions.set(w.date,[]);
    sessions.get(w.date).push(w);
  }
  const days=[];
  let affectedThrough=0;
  for (const day of report.days) {
    const kind=dayKind(day,sessions.get(day.date));
    if (kind!==day.kind) affectedThrough=days.length+14;
    days.push({...day,kind});
    // Preserve vault predictions outside the affected 14-day windows.
    if (days.length<=affectedThrough) days.at(-1).tomorrow=suggest(days.slice(-14));
  }
  return {...report,days,tomorrow:days.length && days.length<=affectedThrough ? days.at(-1).tomorrow : report.tomorrow};
}
`;
