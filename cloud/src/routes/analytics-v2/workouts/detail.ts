export const DETAIL_JS = String.raw`
function node(tag, cls, ...items) {
  const n = document.createElement(tag);
  if (cls) n.className = "hfw-" + cls;
  n.append(...items);
  return n;
}
const box = (cls,...items) => node("div",cls,...items);
const label = value => node("span","label",value);
const bold = value => node("strong","",value);
const note = value => node("span","note",value);
function button(text, fn, name) {
  const b = node("button","",text);
  b.type = "button";
  b.onclick = fn;
  if (name) b.setAttribute("aria-label",name);
  return b;
}
function svg(tag,attrs,...items) {
  const n = document.createElementNS("http://www.w3.org/2000/svg",tag);
  for (const [key,value] of Object.entries(attrs)) n.setAttribute(key,value);
  n.append(...items);
  return n;
}
function glyph(w) {
  const key = w.split || w.activity;
  const [icon,color] = ({Push:["▲",2],Pull:["▼",1],Legs:["◆",4],Upper:["■",3],Lower:["◆",5]})[key]
    || (/ride|cycl/.test(key) ? ["◎",5] : /walk/.test(key) ? ["○",4] : w.kind === "cardio" ? ["●",5] : ["■",2]);
  return node("span","z"+color,icon+" ");
}
function metrics(pairs) {
  return box("metrics",...pairs.map(([k,v]) => box("tile",label(k),bold(v))));
}
const indoor = () => box("tile","⌂  Indoor · no route");
function strength(d,wt,toggle,onExercise) {
  const w = d.workout;
  const summary = box("stack",
    box("between",label("Strength session summary"),button("Load · "+wt.toUpperCase(),toggle)),
    metrics([["Session volume",show(weight(w.volume,wt)," "+wt)],["Working sets",show(w.working_sets)],
      ["Duration",elapsed(w.duration)],["Effort",show(w.effort,"/10")],["Strain",show(round(w.strain))],
      ["PRs hit",d.exercises.filter(e => prLabel(e.pr)).length]]),
    note("Effort method · "+method(w)+" · Warmups are excluded from working volume."));
  const grouped = new Map();
  for (const s of [...d.sets].sort((a,b) => a.order - b.order)) {
    if (!grouped.has(s.exercise)) grouped.set(s.exercise,[]);
    grouped.get(s.exercise).push(s);
  }
  let i = 0;
  for (const [name,sets] of grouped) {
    const exercise = d.exercises.find(e => e.exercise === name);
    const pr = prLabel(exercise?.pr);
    const heading = box("between",bold(++i+". "+name));
    if (pr) heading.append(node("span","tag",pr));
    if (onExercise) heading.append(button("Trend ↗",() => onExercise(name)));
    const card = box("tile",heading,note(title(sets[0].muscle)+" · Best e1RM "+
      show(weight(exercise?.e1rm,wt)," "+wt)));
    let working = 0;
    for (const s of sets) {
      const line = box("set",s.warmup ? node("span","tag","W") : note("Set "+(++working)),
        bold(show(s.reps)+" × "+show(weight(s.load,wt)," "+wt)+(s.per_hand ? " ×2" : "")),
        note(s.warmup ? "Warmup" : "e1RM "+show(weight(setMetrics(s).e1rm,wt)," "+wt)));
      card.append(line);
    }
    summary.append(card);
  }
  summary.append(indoor());
  return summary;
}
function bar(value,total,zone) {
  const width = total > 0 ? Math.min(100,100 * value / total) : 0;
  return svg("svg",{width:"100%",height:10,"aria-hidden":"true",class:"hfw-bar"},
    svg("rect",{width:width+"%",height:10,fill:"var(--wz"+zone+")",rx:5}));
}
function cardioSummary(d,u,toggle) {
  const {workout:w,before,target,cardio:c} = d;
  const added = round(w.strain);
  const after = before == null || added == null ? null : round(before) + added;
  const strip = box("tile",box("between",bold("Strain strip · "+show(added == null ? null : "+"+added)),
    note("Before "+show(round(before))+" → After "+show(after)+" / Target "+show(round(target)))));
  if (after != null && target > 0) {
    const progress = bar(after,Math.max(after,target),2);
    progress.append(svg("rect",{width:100 * round(before) / Math.max(after,target)+"%",height:10,fill:"var(--muted)"}));
    strip.append(progress);
  }
  strip.append(note("Effort used · "+show(w.effort,"/10")+" · "+method(w)));
  const topZone = c.zones.indexOf(Math.max(...c.zones));
  const takeaway = c.zones[topZone] > 0 ? "Most time in Z"+(topZone+1)+" · "+clock(c.zones[topZone])+" in zone" :
    title(w.activity)+" · "+elapsed(w.duration);
  return box("stack",box("between",bold(takeaway),button("Distance · "+u.toUpperCase(),toggle)),
    metrics([["Duration",elapsed(w.duration)],["Distance",show(length(w.distance,u)," "+u)],
      [usesSpeed(w) ? "Speed" : "Pace",rate(w,u)],["Active energy",show(round(w.energy)," kcal")],
      ["Avg HR",show(round(w.avg)," bpm")],["Peak HR",show(round(w.peak)," bpm")]]),
    note("Elevation gain "+show(round(w.gain)," m")+" · "+(c.pauses.length ?
      c.pauses.length+" pauses · "+clock(c.pauses.reduce((t,p)=>t+p.end-p.start,0)) : "No pauses recorded")),strip);
}
function renderSummary(host,w,state,status,retry) {
  const summary = [["Duration",elapsed(w.duration)],["Effort",show(w.effort,"/10")],["Strain",show(round(w.strain))]];
  if (w.kind === "strength") summary.push(["Working sets",show(w.working_sets)],["Volume",show(weight(w.volume,state.wt)," "+state.wt)]);
  else summary.push(["Distance",show(length(w.distance,state.units)," "+state.units)],["Avg HR",show(round(w.avg)," bpm")]);
  host.replaceChildren(box("stack",note(day(w.date)+" · "+time(w)),box("between",status,retry),
    metrics(summary),note("Sources · "+w.sources.join(", "))));
}
function renderDetail(host,d,state,change,onExercise) {
  const w = d.workout;
  const body = box("stack");
  if (host.closest(".ov-detail")) body.append(note(day(w.date)+" · "+time(w)));
  const toggleWeight = () => change({wt:state.wt === "kg" ? "lb" : "kg"});
  const toggleDistance = () => change({units:state.units === "km" ? "mi" : "km"});
  if (w.kind === "strength") body.append(strength(d,state.wt,toggleWeight,onExercise));
  else {
    body.append(cardioSummary(d,state.units,toggleDistance));
    body.append(streams(w,d.cardio,state.units));
    if (d.tomorrow) body.append(box("call",box("between",bold("Tomorrow’s Call"),label("Non-binding suggestion")),note(title(d.tomorrow))));
  }
  if (w.hr_sources?.length) body.append(note("Heart rate · "+w.hr_sources.join(", ")+
    " · "+show(w.avg," bpm average")+" · "+show(w.peak," bpm peak")+" · "+w.hr_samples+" samples"));
  if (w.possible_duplicate) body.append(box("tile","Possible duplicate · Review on your phone."));
  body.append(box("between",note("Sources · "+w.sources.join(", ")),note("Read-only · Edit on phone")));
  host.replaceChildren(body);
}
`;
