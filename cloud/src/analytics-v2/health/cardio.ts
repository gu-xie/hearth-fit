export const CARDIO_JS = `
  function activity(name) {
    if (/(^|_)(running|run|jogging)(_|$)/i.test(name)) return "Run";
    if (/(^|_)(cycling|biking|bike|ride|spinning)(_|$)/i.test(name)) return "Ride";
    if (/(^|_)(walking|walk)(_|$)/i.test(name)) return "Walk";
    return "Other";
  }
  function cardio(page,m,s,a) {
    const details=new Map(m.cardio.map(w=>[w.key,w]));
    const mode=s.cardioMode;
    const rows=m.workouts.filter(w=>w.kind==="cardio" && inRange(w,s) && (mode==="All" || activity(w.activity)===mode))
      .map(w=>({...w,...details.get(w.key),mode:activity(w.activity)})).sort(byDate);
    const mile=s.units==="mi", km=mile?1.609344:1;
    const ride=mode==="Ride", speedUnit=mile?"mph":"km/h";
    const unit=ride?speedUnit:"per "+s.units;
    const dist=total(rows.map(w=>w.distance));
    const time=total(rows.map(w=>w.duration));
    const avg=rows.map(w=>w.avg).filter(Number.isFinite);
    const kpi=(name,value,sub)=>div("hv-card",node("span","hv-kicker",name),node("strong","hv-stat",value),note(sub));
    page.append(head("Cardio Analytics","Select a point for workout details or drag across a chart to change the range.",
      div("hv-actions",toggle("Activity",["Run","Ride","Walk","All"],mode,cardioMode=>a.change({cardioMode})),
        toggle("Distance unit",["km","mi"],s.units,units=>a.change({units})),periodToggle(s,a))),
      div("hv-kpis",kpi("Sessions",rows.length,mode+" in scope"),
        kpi("Total distance",dist==null?"—":num(dist/1000/km)+" "+s.units,"Cumulative"),
        kpi("Total duration",time==null?"—":duration(time/minute),"Active time"),
        kpi("Mean avg HR",avg.length?Math.round(total(avg)/avg.length)+" bpm":"—",avg.length+" HR sessions")));
    const perf=card((ride?"Speed":"Pace")+" Trend ("+unit+")","5-session rolling median"+(ride?"":" · Faster pace higher"));
    const valid=rows.filter(w=>(ride?w.speed:w.pace)>0);
    const rates=valid.map(w=>ride?w.speed/km:w.pace*km);
    chart(perf,valid.map((w,i)=>({...w,values:[rates[i],median(rates.slice(Math.max(0,i-4),i+1))]})),
      [[ride?"Speed":"Pace",accent],["Median",green,true]],a,
      {invert:!ride,format:ride?num:clock,unit:ride?" "+speedUnit:" /"+s.units});
    const hr=card("Average & Peak Heart Rate","Per session · beats per minute");
    chart(hr,rows.map(w=>({...w,values:[w.avg,w.peak]})),[["Average",green],["Peak",red]],a,{unit:" bpm"});
    const zones=card("Time in HR Zones (Z1–Z5)",s.period+" minutes · 10% bands from 50% to 100% of max HR");
    chart(zones,buckets(rows,s,list=>[0,1,2,3,4].map(i=>{
      const seconds=total(list.map(w=>w.zones?.[i]));
      return seconds==null?null:seconds/60;
    })),[["Z1 Easy",muted],["Z2 Aerobic",accent],["Z3 Tempo",green],["Z4 Threshold","var(--hv-8)"],["Z5 Peak",red]],a,
      {bars:true,unit:" min"});
    const metric=s.metric || "Distance";
    const distance=metric==="Distance";
    const totals=card(metric+" Totals ("+(distance?s.units:"min")+")",s.period+" by activity",
      toggle("Totals",["Distance","Duration"],metric,value=>a.change({metric:value})));
    const modes=["Run","Ride","Walk","Other"].filter(k=>rows.some(w=>w.mode===k));
    chart(totals,buckets(rows,s,list=>modes.map(k=>{
      const sum=total(list.filter(w=>w.mode===k).map(w=>distance?w.distance:w.duration));
      return sum==null?null:sum/(distance?1000*km:minute);
    })),modes.map((k,i)=>[k,[red,accent,green,muted][i]]),a,{bars:true,unit:distance?" "+s.units:" min"});
    page.append(div("hv-grid",perf,hr,zones,totals));
    const efforts=card("Best Efforts","Fastest split-based efforts in this range");
    const table=node("table");
    table.append(node("thead","",node("tr","",...["Activity","Distance","Time","Pace / speed","Workout"].map(v=>node("th","",v)))));
    const body=node("tbody");
    for(const kind of ["Run","Ride","Walk"]) {
      if(mode!=="All" && mode!==kind) continue;
      const candidates=rows.filter(w=>w.mode===kind).flatMap(w=>(w.efforts||[]).map(e=>({...e,key:w.key,date:w.date})));
      for(const meters of (kind==="Ride"?[10000,20000,40000]:[1000,1609.344,5000,10000,21097.5])) {
        const best=candidates.filter(e=>Math.abs(e.distance-meters)<1 && e.duration>0).sort((p,q)=>p.duration-q.duration)[0];
        if(!best) continue;
        const distanceName=meters===1609.344?"1 mi":meters===21097.5?"Half marathon":meters/1000+" km";
        const rate=kind==="Ride"?num(meters*3.6/best.duration/km)+" "+speedUnit:clock(best.duration*km*1000/meters)+" /"+s.units;
        body.append(node("tr","",...[kind,distanceName,clock(best.duration),rate,
          button(best.date+" ↗",()=>a.workout(best.key))].map(v=>node("td","",v))));
      }
    }
    table.append(body);
    efforts.append(body.childElementCount?div("hv-scroll",table):div("hv-empty","No qualifying splits in this range."));
    page.append(efforts);
  }
`;
