export const STREAMS_JS = String.raw`
// Both streams are ordered but sampled independently.
function nearest(points,t) {
  let lo=0, hi=points.length-1;
  while (lo<hi) {
    const mid = (lo+hi)>>1;
    if ((points[mid].t ?? points[mid].offset) < t) lo=mid+1;
    else hi=mid;
  }
  const a=points[lo-1], b=points[lo];
  return a && t-(a.t ?? a.offset) < (b.t ?? b.offset)-t ? a : b;
}
function zoneBars(c) {
  const total = c.zones.reduce((a,b)=>a+b,0);
  const list = box("zones",label("Time in zone"+(c.max_hr ? " · Max HR "+c.max_hr+" bpm" : "")));
  c.zones.forEach((seconds,i) => {
    const z=i+1;
    list.append(box("zone",node("span","z"+z,"Z"+z+"  "+(50+10*i)+"–"+(60+10*i)+"%"),
      bar(seconds,total,z),note(clock(seconds)+" ("+Math.round(100*seconds/(total||1))+"%)")));
  });
  return list;
}
function hrPanel(c,total,link) {
  const series=c.hr;
  if (!series.length) return {element:box("tile","No heart rate recorded"),paint:()=>{},move:()=>{}};
  const bpm=series.map(p=>p.bpm);
  const low=Math.min(...bpm)-4, high=Math.max(...bpm)+4;
  const x=t=>30+280*t/total, y=v=>12+104*(high-v)/(high-low);
  const graph=svg("svg",{class:"hfw-hr",viewBox:"0 0 320 144",role:"slider",tabindex:0,
    "aria-label":"Heart rate · Shift and arrow keys to highlight","aria-valuemin":0,"aria-valuemax":total});
  const brush=svg("rect",{y:5,height:118,fill:"var(--accent)",opacity:.2});
  graph.append(brush);
  for (const v of [low,(low+high)/2,high]) graph.append(
    svg("path",{d:"M30 "+y(v)+" H310",stroke:"var(--border)","stroke-dasharray":"2 3"}),
    svg("text",{x:25,y:y(v)+3,"text-anchor":"end"},Math.round(v)));
  for (let i=0;i<=4;i++) graph.append(svg("text",{x:x(i*total/4),y:138,
    "text-anchor":i===4?"end":"middle"},Math.round(i*total/240)+"m"));
  for (const p of c.pauses) graph.append(svg("rect",{x:x(p.start),y:5,width:Math.max(2,x(p.end)-x(p.start)),
    height:118,fill:"var(--muted)",opacity:.35},svg("title",{},"Paused "+clock(p.start)+" – "+clock(p.end))));
  series.slice(1).forEach((b,i) => {
    const a=series[i];
    graph.append(svg("line",{x1:x(a.offset),y1:y(a.bpm),x2:x(b.offset),y2:y(b.bpm),
      stroke:zoneColor(b.zone),"stroke-width":2,"stroke-linecap":"round"}));
  });
  const line=svg("path",{stroke:"var(--text)","stroke-dasharray":"2 2"});
  const dot=svg("circle",{r:4,stroke:"var(--bg)"});
  graph.append(line,dot);
  const slider=node("input","slider");
  slider.type="range";
  slider.min="0";
  slider.max=String(total);
  slider.step="1";
  slider.setAttribute("aria-label","Scrub heart rate");
  slider.oninput=()=>link.move(Number(slider.value));
  const reading=box("readout");
  reading.setAttribute("aria-live","polite");
  let anchor=null, drag=null;
  function move(t) {
    const p=nearest(series,t);
    line.setAttribute("d","M"+x(t)+" 5 V123");
    dot.setAttribute("cx",x(t));
    dot.setAttribute("cy",y(p.bpm));
    dot.setAttribute("fill",zoneColor(p.zone));
    slider.value=String(t);
    reading.replaceChildren(clock(t)+" · "+round(p.bpm)+" bpm ",node("span","z"+p.zone,"Z"+p.zone));
    graph.setAttribute("aria-valuenow",t);
    for (const input of [graph,slider]) input.setAttribute("aria-valuetext",reading.textContent);
  }
  function paint() {
    const [a,b]=link.range || [0,0];
    brush.setAttribute("x",x(a));
    brush.setAttribute("width",x(b)-x(a));
  }
  function keyboard(e) {
    if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
    e.preventDefault();
    const right=e.key==="ArrowRight";
    const p=nearest(series,link.t);
    const target = (right ? p.offset>link.t : p.offset<link.t) ? p :
      series[series.indexOf(p)+(right?1:-1)] || p;
    if (e.shiftKey) {
      anchor ??= link.t;
      link.brush(anchor,target.offset);
    } else {
      anchor=null;
      link.move(target.offset);
    }
  }
  graph.onkeydown=slider.onkeydown=keyboard;
  graph.onkeyup=slider.onkeyup=e=>{ if (!e.shiftKey) anchor=null; };
  function pointer(e) {
    const local=new DOMPoint(e.clientX,e.clientY).matrixTransform(graph.getScreenCTM().inverse());
    return Math.round(Math.max(0,Math.min(1,(local.x-30)/280))*total);
  }
  graph.onpointerdown=e=>{
    graph.setPointerCapture(e.pointerId);
    drag=pointer(e);
    link.move(drag);
  };
  graph.onpointermove=e=>{
    const t=pointer(e);
    if (drag == null) link.move(t);
    else link.brush(drag,t);
  };
  graph.onpointerup=graph.onpointercancel=graph.onlostpointercapture=()=>{ drag=null; };
  return {element:box("chart",label("Heart rate by zone"),graph,box("row",slider,reading),
    note("Drag or Shift + ←/→ to highlight · Hover or use slider to scrub"),zoneBars(c)),paint,move};
}
function streams(w,c,u) {
  const points=project(w,c);
  const splits=(u==="mi"?c.miles:c.splits).map((s,i) => {
    const distance=+length(s.distance,u);
    const size=usesSpeed(w) ? 5 : 1;
    const name=distance===size ? (size===1 ? title(u)+" "+(i+1) : (i+1)*size+" "+u) : distance+" "+u;
    return {...s,name};
  });
  const total=Math.max(1,Math.ceil(w.duration/1000),Math.ceil(c.hr.at(-1)?.offset||0),
    Math.ceil(splits.at(-1)?.end||0),Math.ceil(points.at(-1)?.t||0),Math.ceil(c.pauses.at(-1)?.end||0));
  const selection=box("between");
  const prompt=c.hr.length ? (splits.length ? "Select a split or drag the HR chart" : "Drag the HR chart") : "Select a split";
  const description=note(prompt);
  const clear=button("Clear highlight",()=>link.brush(link.t,link.t));
  clear.disabled=true;
  selection.append(description,clear);
  const link={
    t:0,range:null,split:null,
    move(t) {
      link.t=t;
      chart.move(t);
      route.move(t);
    },
    brush(a,b) {
      link.split=null;
      link.range=a===b ? null : [Math.min(a,b),Math.max(a,b)];
      link.move(b);
      paint();
    },
    select(i) {
      const s=splits[i];
      link.split=i;
      link.range=[s.start,s.end];
      link.move((s.start+s.end)/2);
      paint();
    }
  };
  const chart=hrPanel(c,total,link);
  const route=routePanel(w,c,u,points,splits,link);
  const rows=splits.map((s,i)=>{
    const v=s.distance>0 && s.duration>0 ? (usesSpeed(w) ?
      {speed:3.6*s.distance/s.duration} : {pace:s.duration*1000/s.distance}) : {};
    const row=button(bold(s.name),()=>link.select(i));
    row.append(node("span","",clock(s.duration)),node("span","",rate(v,u)),node("span","",show(round(s.avg)," bpm")));
    return row;
  });
  function paint() {
    chart.paint();
    route.paint();
    rows.forEach((row,i)=>{
      const s=splits[i];
      const active=link.range && s.start<link.range[1] && s.end>link.range[0];
      row.setAttribute("aria-pressed",String(!!active));
    });
    clear.disabled=!link.range;
    const caption=link.split==null ? "Highlight" : splits[link.split].name;
    description.textContent=link.range ? caption+" · "+link.range.map(clock).join(" – ") : prompt;
  }
  const grid=box(points.length ? "linked" : "stack",chart.element);
  const view=box("stack",grid,selection);
  if (rows.length) view.append(box("splits",label("Splits ("+rows.length+" · "+u+") · Select to highlight"),
    box("splithead",...["Split","Time",usesSpeed(w)?"Speed":"Pace","Avg HR"].map(label)),...rows));
  else view.append(note("No splits recorded"));
  // DOM order matches phone order. Wide screens place the map beside the HR chart.
  view.classList.add("hfw-streams");
  view.append(route.element);
  if (points.length) view.classList.add("hfw-outdoor");
  selection.hidden=!c.hr.length && !rows.length;
  link.move(0);
  return view;
}
`;
