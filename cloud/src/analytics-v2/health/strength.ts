export const STRENGTH_JS = `
  const muscles=["Chest","Shoulders","Triceps","Back","Biceps","Core","Quads","Glutes","Hamstrings","Calves"];
  const groups=["Push","Pull","Legs","Core"];
  const matches=(a,b)=>a.toLowerCase()===b.toLowerCase();
  function strength(page,m,s,a) {
    const factor=s.wt==="lb"?2.20462262185:1;
    const weight=v=>v==null?"—":num(v*factor)+" "+s.wt;
    const keep=e=>!s.muscle || matches(e.muscle,s.muscle);
    const index=new Map(m.workouts.map(w=>[w.key,w]));
    const history=m.strength.filter(w=>index.has(w.key) && (!s.muscle || w.muscles.some(keep)))
      .map(w=>({...w,start:index.get(w.key).start})).sort(byDate);
    const rows=history.filter(w=>inRange(w,s));
    const controls=div("hv-actions",toggle("Load unit",["kg","lb"],s.wt,wt=>a.change({wt})));
    if(a.exportSets) {
      const label="Export Strength Sets CSV ↓";
      const status=node("span","hv-note");
      status.setAttribute("role","status");
      const csv=button(label,async()=>{
        csv.disabled=true;
        csv.textContent="Preparing CSV…";
        status.textContent="";
        try {
          await a.exportSets(rows.map(w=>w.key),s.wt,s.muscle);
        } catch {
          status.textContent="Couldn’t export strength sets. Please try again.";
        } finally {
          csv.disabled=false;
          csv.textContent=label;
        }
      },null,"hv-primary");
      csv.disabled=!rows.length;
      controls.append(csv,status);
    }
    page.append(head("Strength Analytics","Working sets only · Per-hand volume counts both sides · Epley e1RM",controls));
    const names=s.byGroup?groups:muscles;
    const series=names.map((name,i)=>[name,"var(--hv-"+i+")"]);
    const volume=card("Volume by "+(s.byGroup?"Training":"Muscle")+" Group ("+s.wt+")",
      s.byGroup?"Working volume by training group":"Choose a muscle to filter all views.",
      div("hv-actions",periodToggle(s,a),toggle("Group volume by",["10 Muscles","Push / Pull / Legs / Core"],
        s.byGroup?"Push / Pull / Legs / Core":"10 Muscles",value=>a.change({byGroup:value!=="10 Muscles"}))));
    if(!s.byGroup) volume.append(div("hv-legend",...series.map(([name,color])=>{
      const active=!!s.muscle && matches(name,s.muscle);
      const b=button(name,()=>a.change({muscle:active?"":name}),active);
      b.prepend(dot(color));
      return b;
    })));
    const totals=buckets(rows,s,list=>{
      const sums=names.map(()=>0);
      for(const w of list) for(const part of w.muscles.filter(keep)) {
        const i=names.findIndex(name=>matches(name,s.byGroup?part.group:part.muscle));
        if(i>=0) sums[i]+=part.volume*factor;
      }
      return sums;
    });
    chart(volume,rows.length?totals:[],series,a,{bars:true,legend:!!s.byGroup,unit:" "+s.wt});
    page.append(volume);
    const exercises=rows.flatMap(w=>w.exercises.filter(keep).map(e=>({...e,key:w.key,date:w.date})));
    const choices=[...new Set(exercises.map(e=>e.exercise))].sort();
    const selected=choices.includes(s.ex)?s.ex:choices[0];
    const select=node("select");
    select.setAttribute("aria-label","Exercise");
    for (const name of choices) select.append(node("option","",name));
    select.value=selected || "";
    select.disabled=!choices.length;
    select.onchange=()=>a.change({ex:select.value});
    const sessions=exercises.filter(e=>e.exercise===selected && e.working_sets>0);
    const first=sessions[0];
    const progress=card("Exercise Progression",first ? first.muscle+" · "+first.group+(first.per_hand?" · Per hand":"") : "",select);
    const points=sessions.map(e=>({...e,values:[e.e1rm>0?e.e1rm*factor:null,e.top_load>0?e.top_load*factor:null]}));
    points.forEach((p,i)=>{
      p.values.push(p.values[0]==null?null:median(points.slice(Math.max(0,i-4),i+1).map(row=>row.values[0])));
    });
    chart(progress,points,[["Best e1RM",accent],["Top load","var(--hv-3)"],["5-session e1RM median",green,true]],a,
      {unit:" "+s.wt,empty:"No weighted sets in this range."});
    if (sessions.length) {
      progress.append(node("h3","","Session Working Volume"));
      chart(progress,sessions.map(e=>({...e,values:[e.volume*factor]})),[["Volume",green]],a,{unit:" "+s.wt,lo:0});
    }
    const prs=exercises.filter(e=>e.pr).reverse();
    const timeline=card("PR Timeline",prs.length+" personal records in this range");
    const list=div("hv-list");
    for(const p of prs) {
      const type=p.pr.toLowerCase();
      const [kind,value]=type.startsWith("rep")?["Rep",p.max_reps+" reps"]:
        type.startsWith("load")?["Load",weight(p.top_load)]:["e1RM",weight(p.e1rm)];
      const b=button(div("",node("strong","",p.exercise),note(p.date)),()=>a.workout(p.key));
      b.append(div("",node("strong","hv-record",kind+" PR"),note(value)));
      list.append(b);
    }
    timeline.append(prs.length?list:div("hv-empty","No new personal records in this range."));
    page.append(div("hv-grid hv-progress",progress,timeline),heatmap(history,s,a,factor,keep));
  }

  function heatmap(history,s,a,factor,keep) {
    const mode=s.heatmap || "Sessions";
    const end=Date.parse(s.to), start=end-364*day;
    const byDay=new Map(), weeks=new Set();
    const week=t=>t-new Date(t).getUTCDay()*day;
    for(const w of history) {
      if(w.date>s.to) continue;
      const row=byDay.get(w.date) || {sessions:0,volume:0};
      row.sessions++;
      row.volume+=w.muscles.filter(keep).reduce((v,p)=>v+p.volume*factor,0);
      byDay.set(w.date,row);
      weeks.add(week(Date.parse(w.date)));
    }
    let streak=0;
    for(let t=week(end);weeks.has(t);t-=7*day) streak++;
    const panel=card("365-Day Strength Consistency","Through "+s.to+" · "+streak+" consecutive "+(streak===1?"week":"weeks")+" · Sun–Sat",
      toggle("Heatmap metric",["Sessions","Volume"],mode,heatmap=>a.change({heatmap})));
    const cells=Array.from({length:365},(_,i)=>{
      const date=dateOf(start+i*day);
      return {date,value:byDay.get(date)?.[mode.toLowerCase()] || 0};
    });
    const max=Math.max(1,...cells.map(c=>c.value));
    const plot=div("hv-calendar");
    const offset=new Date(start).getUTCDay();
    for(let i=0;i<offset;i++) plot.append(node("span"));
    const tiles=cells.map(c=>node("i","hv-level-"+Math.ceil(c.value*4/max)));
    plot.append(...tiles);
    const readout=div("hv-reading");
    const describe=p=>p.date+" · "+num(p.value)+(mode==="Sessions"?" sessions":" "+s.wt);
    const labels=div("hv-weekdays",...["Sun","","Tue","","Thu","","Sat"].map(v=>node("span","",v)));
    const scroll=div("hv-scroll",plot);
    let active;
    inspect(plot,"Strength consistency",cells,readout,describe,p=>a.day(p.date),e=>{
      const r=plot.getBoundingClientRect();
      const col=Math.floor((e.clientX-r.left)/r.width*Math.ceil((365+offset)/7));
      return col*7+Math.floor((e.clientY-r.top)/r.height*7)-offset;
    },i=>{
      active?.classList.remove("hv-current");
      active=tiles[i];
      active.classList.add("hv-current");
      if(document.activeElement===plot && active.scrollIntoView) active.scrollIntoView({inline:"nearest",block:"nearest"});
    });
    // Start narrow screens on the latest week, where keyboard inspection begins.
    window.requestAnimationFrame?.(()=>{ if(scroll.isConnected) scroll.scrollLeft=scroll.scrollWidth; });
    panel.append(div("hv-heat",labels,scroll),readout);
    return panel;
  }
`;
