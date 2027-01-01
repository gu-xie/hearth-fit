// Daily summaries are aligned with the 90 overview dates. No detail prefetch.
export const SLEEP_TRENDS_JS = `
function trendsPanel() {
  const range = view.range;
  const rows = days.map((day,i)=>({...day,...report.sleep_trends?.[i]})).slice(-range);
  const recorded = rows.filter(d=>d.sleep > 0);
  const naps = !!view.naps && !!report.sleep_trends;
  const choices = controls(["7D","30D","90D"],range+"D",v=>{view.range=parseInt(v); sleepView();});
  const tools = pair(choices);
  if (report.sleep_trends) tools.append(button("tag naps","Show naps",()=>{view.naps=!naps; sleepView();},naps));
  left.append(tools);
  const n = recorded.length;
  const durationCard = card("Duration · "+range+" days",n+" of "+range+" nights");
  const fact = (label,value) => row("stack fact",text(label),strong(value));
  const mean = list => list.reduce((a,d)=>a+d.sleep,0)/list.length;
  const saved = view.comparison;
  const comparison = saved?.revision === report.vault_revision && saved.date === date ? saved : null;
  const prior = days.slice(Math.max(0,index-30),index).filter(d=>d.sleep > 0);
  const avg = comparison ? (comparison.mean == null ? null : comparison.mean/minute)
    : index >= 30 && prior.length >= 7 ? mean(prior) : null;
  durationCard.append(row("facts",fact("Average",ms(mean(recorded)*minute)),
    fact("Goal met",goal && n ? recorded.filter(d=>d.sleep >= goal).length+" / "+n : "—"),
    fact("30-day average",avg ? ms(avg*minute) : "—")),text((comparison || index >= 30 ? count(comparison || {count:prior.length}) : "Incomplete history")+" · Before "+shortDate(date)));
  const nap = d => naps ? d.nap_ms/minute : 0;
  const max = Math.max(600,goal || 0,avg || 0,...rows.map(d=>(d.sleep || 0)+nap(d)));
  const reading = row("inspection","Select a night to inspect it");
  const list = card("Nights","Select a night to open");
  const describe = d => dayName(d.date)+" · "+(d.sleep ? ms(d.sleep*minute) : d.nap_ms ? "Nap only · "+ms(d.nap_ms) : "No data")+
    (d.sleep && nap(d) ? " + "+ms(d.nap_ms)+" naps" : "")+
    (d.onset != null ? " · "+clock(d.onset*minute,0)+"–"+clock(d.wake*minute,0)+(d.zone_changed ? " · TZ" : "") : "");
  const inspect = d => { reading.textContent = describe(d); };
  inspect(rows.at(-1));
  const graph = schedule => {
    const plot = box("sleep-plot");
    for (const d of rows) {
      const b = button("day-bar","",()=>openDay(d.date));
      b.setAttribute("aria-label",describe(d));
      b.addEventListener("focus",()=>inspect(d));
      b.addEventListener("pointerenter",()=>inspect(d));
      b.disabled = !d.sleep && !d.nap_ms;
      const block = (cls,bottom,height) => {
        const bar = box(cls,"span");
        bar.style.bottom = bottom+"%";
        bar.style.height = height+"%";
        b.append(bar);
      };
      if (schedule && d.onset != null) {
        // Plot local times on a noon-to-noon axis.
        const wake = (d.wake+720)%1440;
        const onset = (d.onset+720)%1440;
        const color = d.zone_changed ? "rem" : "core";
        if (wake < onset) {
          block(color,0,(1440-onset)/14.4);
          block(color,100-wake/14.4,wake/14.4);
        } else block(color,100-wake/14.4,(wake-onset)/14.4);
      } else if (!schedule) {
        if (d.sleep) block("core",0,d.sleep/max*100);
        if (nap(d)) block("rem",(d.sleep || 0)/max*100,nap(d)/max*100);
      }
      plot.append(b);
    }
    if (!schedule) for (const [v,cls] of [[goal,"target"],[avg,"mean"]]) {
      if (!v) continue;
      const line = box(cls);
      line.style.bottom = v/max*100+"%";
      plot.append(line);
    }
    const scale = schedule ? ["Noon","12 AM","Noon"] : [ms(max*minute),ms(max*minute/2),"0h"];
    return row("trend-chart",row("scale",...scale.map(v=>text(v,"caption"))),plot,
      pair(...[rows[0],rows[Math.floor(range/2)],rows.at(-1)].map(d=>text(shortDate(d.date),"caption mono"))));
  };
  durationCard.append(graph(false),reading,text("Main sleep"+(naps ? " · Purple = naps" : "")+
    (goal ? " · Dashed goal "+ms(goal*minute) : "")+(avg ? " · Solid 30-day average" : "")));
  left.append(durationCard);
  if (report.sleep_trends) {
    const eligible = recorded.filter(d=>d.onset != null && !d.zone_changed);
    const schedule = card("Schedule consistency",eligible.length+" eligible nights");
    function variation(key) {
      if (eligible.length < 7) return "—";
      const times = eligible.map(d=>d[key]).sort((a,b)=>a-b);
      const distance = (a,b)=>Math.min(Math.abs(a-b),1440-Math.abs(a-b));
      const sum = a=>times.reduce((total,b)=>total+distance(a,b),0);
      const center = times.reduce((a,b)=>sum(b)<sum(a) ? b : a);
      const sorted = times.map(t=>distance(center,t)).sort((a,b)=>a-b);
      const mid = (sorted.length-1)/2;
      return "±"+number((sorted[Math.floor(mid)]+sorted[Math.ceil(mid)])/2)+" min · "+clock(center*minute,0);
    }
    schedule.append(row("facts",fact("Bedtime variation",variation("onset")),fact("Wake variation",variation("wake"))),
      graph(true),text("Requires 7 nights. TZ marks offset changes excluded from consistency."));
    left.append(schedule);
  }
  for (const d of rows.reverse()) {
    const b = button("between night-row","",()=>openDay(d.date),d.date === date);
    b.disabled = !d.sleep && !d.nap_ms;
    b.append(row("stack",strong(dayName(d.date)+(d.zone_changed ? " · TZ" : "")),text(d.sleep ? d.headline || "Main sleep" : d.nap_ms ? "Nap only · "+ms(d.nap_ms) : "No data")),
      row("stack",strong(d.sleep ? ms(d.sleep*minute) : "—"),text(d.sleep ? d.source || "" : d.nap_ms ? "No overnight sleep" : "")));
    list.append(b);
  }
  right.append(list);
}
`;
