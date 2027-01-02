import { TODAY_READINGS_JS } from "../canonical";
import { TODAY_SLEEP_JS } from "../../routes/todaySleep";

export const DASHBOARD_VIEWS_JS = String.raw`
${TODAY_SLEEP_JS}
${TODAY_READINGS_JS}
function priorMedian(read) {
  const start=offset(today,-28);
  const values=days.filter(d=>d.date<today && d.date>=start)
    .map(read).filter(Number.isFinite).sort((a,b)=>a-b);
  const mid=Math.floor(values.length/2);
  return values.length>=7 ? (values[mid]+values[values.length-1-mid])/2 : null;
}
function baseline(key) {
  const projected=report.baselines?.[key];
  if (Number.isFinite(projected)) return projected;
  if (Number.isFinite(projected?.median)) return projected.median;
  return priorMedian(day=>day[key]);
}
function dial(key,name,value,max,missing=false) {
  const format=v=>v==null ? (report.canonical?"–":"—") : key==="sleep" ? duration(v) :
    key==="strain" ? v.toLocaleString("en-US",{maximumFractionDigits:3}) : num(v);
  const ring=svg("svg",{viewBox:"0 0 92 92",width:88,height:88,"aria-hidden":"true"});
  const circle={cx:46,cy:46,r:39,fill:"none","stroke-width":6.5,pathLength:100};
  const known=Number.isFinite(value);
  ring.append(svg("circle",{...circle,stroke:"var(--raised)","stroke-dasharray":known?"100":"4 3"}));
  if (known && value>0) ring.append(svg("circle",{...circle,stroke:"currentColor",
    "stroke-linecap":"round","stroke-dasharray":Math.min(100,100*value/max)+" 100",
    transform:"rotate(-90 46 46)"}));
  const med=baseline(key);
  const diff=known && med!=null ? Math.round(value)-Math.round(med):0;
  const display=missing?"–":format(value);
  const caption=missing?noLastNight:med==null?"Building baseline":(diff>0?"▲ ":diff<0?"▼ ":"◆ ")+format(med)+" · 28d";
  const button=btn("",()=>go({view:key==="sleep"?"sleep":"recovery"}),"ov-dial ov-"+key);
  button.append(box("ov-circle",ring,box("",el("strong","",display),el("small","",name))),
    el("span",diff>0?"ov-up":diff<0?"ov-down":"",caption));
  button.setAttribute("aria-label",name+" "+display+", "+(missing?noLastNight:"28-day median "+format(med)));
  return button;
}
function suggestion() {
  const next=report.tomorrow || dayMap.get(today)?.tomorrow;
  const text=typeof next==="string"?title(next):next?.title;
  return box("ov-next",box("ov-between",el("strong","","Tomorrow: "+(text || "Building history")),
    el("span","ov-tag","Non-binding suggestion")),
    sub(next?.reason || (text?"Based on your recent training and recovery.":"More recorded days are needed.")));
}
function cell(date,compact=false) {
  const kind=date>today?"ahead":dayMap.get(date)?.kind || "missing";
  const [glyph,name,abbr]=kinds[kind];
  const button=btn("",()=>openDay(date),"ov-cell");
  button.dataset.kind=kind;
  button.dataset.date=date;
  button.setAttribute("aria-label",full(date)+" · "+name);
  button.title=button.getAttribute("aria-label");
  if (date===today) button.setAttribute("aria-current","date");
  if (compact) button.append(el("span","",weekday(date)));
  button.append(el("strong","",Number(date.slice(8))),box("ov-line"),
    el("span","",glyph+" "+(compact||mobile.matches?abbr:name)));
  button.disabled=date>today || date<first;
  if (!compact && !data.visible.has(date)) button.classList.add("ov-dim");
  return button;
}
function ribbon() {
  const date=wakeDate(Date.now(),report.canonical?.reporting_time_zone);
  const d={...dayMap.get(date),...(report.canonical ? todayReadings(report) : {})};
  const overnight=report.canonical ? (d.sleep>0?d:null) : overnightDay(report);
  const r=overnight?.readiness;
  const verdict=d.day_off?"Time to recover":r==null?"Follow your usual plan":
    r>=75?"Good day to train hard":r>=55?"Good day for steady training":"Lighter day suggested";
  const head=box("ov-row",label("Today · "+weekday(date)+" "+full(date)));
  const toggle=btn((collapsed?"Expand":"Collapse")+" Today "+(collapsed?"▾":"▴"),()=>{
    collapsed=!collapsed;
    section.replaceWith(ribbon());
    root.querySelector(".ov-collapse")?.focus();
  },"ov-collapse");
  toggle.setAttribute("aria-expanded",String(!collapsed));
  const section=box("ov-ribbon",head);
  if (collapsed) {
    head.append(el("span","ov-compact","Training estimate: "),el("strong","ov-compact",verdict),
      el("span","ov-compact",overnight ? "Recovery "+num(r)+" · Strain "+num(d.strain)+" · Sleep "+duration(overnight.sleep)
        : "Recovery – · Sleep – · "+noLastNight+" · Strain "+num(d.strain)),toggle);
    return section;
  }
  head.append(toggle);
  const hrv=d.hrv?.find(h=>h.series===report.selected) || d.hrv?.[0];
  function difference(value,read) {
    const median=priorMedian(read);
    if (median==null) return "";
    const delta=Math.round(value-median);
    return " ("+(delta>0?"+":"")+delta+" vs 28d median)";
  }
  const evidence=[hrv?"HRV "+num(hrv.value)+" ms"+difference(hrv.value,
    day=>day.hrv?.find(h=>h.series===hrv.series)?.value):"",
    d.resting!=null?"resting HR "+num(d.resting)+" bpm"+difference(d.resting,day=>day.resting):"",
    overnight?duration(overnight.sleep)+" asleep":"",
    report.canonical && d.steps!=null ? num(d.steps)+" steps":""].filter(Boolean).join(", ");
  const intro=box("ov-intro",label("Training estimate"),el("h2","",verdict),sub(evidence));
  if (overnight && r==null) {
    const count=days.filter(day=>day.date<=today && day.date>=offset(today,-27) && day.sleep!=null).length;
    if (count<7) intro.append(sub("●".repeat(count)+"○".repeat(7-count)+"  "+count+"/7 nights for your baseline"));
  }
  const target=r==null?60:r>=80?85:r>=65?70:r>=40?50:30;
  const rings=box("ov-rings",dial("readiness","Recovery",r,100,!overnight),dial("strain","Strain",d.strain,target),
    dial("sleep","Sleep",overnight?.sleep,report.sleep_goal_minutes || 480,!overnight));
  const week=box("ov-week");
  const start=report.canonical?calendarStart(today,7):sunday(today);
  for(let n=0;n<7;n++) week.append(cell(offset(start,n),true));
  rove(week,[...week.querySelectorAll("button:enabled")]);
  section.append(box("ov-today",intro,rings,box("",week,suggestion())));
  return section;
}
function comparisons() {
  const end=state.to;
  const current=totals(offset(end,-27),end);
  const prior=totals(offset(end,-55),offset(end,-28));
  const complete=first<=offset(end,-55);
  const {wt,units}=displayUnits();
  const weight=n=>num(n*(wt==="lb"?2.20462262:1))+" "+wt;
  const distance=n=>(n/(units==="mi"?1609.344:1000)).toFixed(1)+" "+units;
  const cards=box("ov-kpis");
  const configs=[[0,"Workouts (4w)",num,"workouts"],[1,"Strength volume",weight,"strength"],
    [2,"Cardio distance",distance,"cardio"],
    [4,"Training days",n=>n+" / "+Math.min(28,span(first,end))+"d","load"]];
  configs.forEach(([i,name,format,view])=>{
    const a=current[i], b=prior[i];
    const diff=complete && b>0 && a!=null ? Math.round(100*(a-b)/b):null;
    const change=diff==null?"◆ —":diff>0?"▲ +"+diff+"%":diff<0?"▼ "+diff+"%":"◆ 0%";
    const button=btn("",()=>go({view}),"ov-kpi");
    button.append(box("ov-between",label(name),"↗"),el("strong","ov-number",a==null?"—":format(a)),
      box("ov-delta",el("b",diff>0?"ov-up":diff<0?"ov-down":"",change),
        complete?" vs prior 4w ("+(b==null?"—":format(b))+")":" Building history"));
    if (view==="cardio") {
      const time=ms=>ms==null?"—":duration(ms/60000);
      button.append(el("span","ov-time",time(current[3])+(complete?" vs "+time(prior[3]):"")+" · Duration"));
    }
    cards.append(button);
  });
  return cards;
}
function workoutList(rows) {
  const list=box("ov-list");
  if (!rows.length) return sub("No workouts match this selection.");
  for (const w of rows) {
    const row=btn("",()=>openWorkout(w.key,row),"ov-workout");
    row.dataset.workout=w.key;
    row.append(el("span","",full(w.date)),el("strong","",title(w.split||w.activity)+(isWalk(w)?" · Light activity":"")),
      el("span","",duration(w.duration/60000)),el("span","","Strain "+num(w.strain)),el("span","","↗"));
    list.append(row);
  }
  rove(list,[...list.children]);
  return list;
}
function overview() {
  const page=box("ov-page",box("ov-between",box("",el("h1","","Overview"),
    sub("4-week comparisons anchored to "+full(state.to)+" · Click any card or bar to explore")),
    box("ov-row",link("Strength Analytics ↗","strength"),link("Cardio Analytics ↗","cardio"),link("Recovery & Sleep ↗","recovery"))));
  if (!workouts.length) {
    page.append(box("ov-card",el("h3","","No workouts yet"),sub("Workouts will appear here after your phone syncs with the vault.")));
  } else {
    page.append(comparisons(),box("ov-charts",chart(true,true),chart(false)),
      box("ov-card",box("ov-between",el("h3","","Recent workouts"),link("Full log ↗","workouts")),
        workoutList(data.workouts.slice(0,10))));
  }
  return page;
}
function loadPage() {
  const keys=box("ov-row");
  for (const k of filters.weekKind) keys.append(legend("weekKind",k,kinds[k][0]+" "+kinds[k][1]));
  const calendar=box("ov-calendar");
  const points=[];
  for (let i=0;i<7;i++) calendar.append(label(weekday(offset(sunday(state.from),i))));
  for (let d=sunday(state.from); d<=state.to; d=offset(d,1)) {
    if (d<state.from) { calendar.append(box("")); continue; }
    const button=cell(d);
    if (d.endsWith("-01") || d===state.from) button.querySelector("strong").textContent=short(d);
    points.push(button);
    calendar.append(button);
  }
  rove(calendar,points,7);
  return box("ov-page",box("",el("h1","","Training-Load Balance"),
    sub("Strain = active minutes × effort / 5 + steps / 1,000 · Weekly and monthly totals")),
    chart(true),box("ov-card",el("h3","","WeekClassifier Calendar (Sun – Sat)"),
      sub("Choose a classification to filter, or a day to see its workouts."),keys,calendar),suggestion());
}
`;
