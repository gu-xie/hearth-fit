// Shared by the session and load charts, history navigator and screen slots.
export const CHARTS_JS = String.raw`
function rove(group, items, columns=1) {
  if (!items.length) return;
  let current = 0;
  items.forEach((item,i)=>{
    item.tabIndex = i ? -1 : 0;
    item.onfocus = () => {
      items[current].tabIndex=-1;
      current=i;
      item.tabIndex=0;
    };
  });
  group.addEventListener("keydown",e=>{
    const delta = {ArrowRight:1, ArrowLeft:-1, ArrowUp:-columns, ArrowDown:columns,
      Home:-items.length, End:items.length}[e.key];
    if (!delta) return;
    e.preventDefault();
    items[Math.min(items.length-1,Math.max(0,current+delta))].focus();
  });
}

// Pointer capture keeps both a drag out of bounds and a single tap predictable.
// Only commit on release. A chart click still drills to its calendar bucket.
function brush(plot,from,to,history=false,columns) {
  const size = span(from,to);
  const marker = box("ov-window");
  plot.append(marker);
  const index = date => span(from,date)-1;
  const limit = i => Math.max(0,Math.min(size-1,i));
  const pos = e => {
    const rect=plot.getBoundingClientRect();
    const ratio=Math.min(1,Math.max(0,(e.clientX-rect.left)/rect.width));
    if (!columns) return limit(Math.floor(ratio*size));
    // Partial weeks at either edge occupy a full column too.
    const x=ratio*columns.length;
    const col=Math.min(columns.length-1,Math.floor(x));
    const b=columns[col];
    return limit(index(b.from)+Math.floor((x-col)*span(b.from,b.to)));
  };
  function show(a,b) {
    marker.hidden=false;
    marker.style.left = a*100/size+"%";
    marker.style.width = (b-a+1)*100/size+"%";
    marker.dataset.range=short(offset(from,a))+" – "+short(offset(from,b));
  }
  const lo=index(state.from), hi=index(state.to);
  const reset = () => { if (history) show(lo,hi); else marker.hidden=true; };
  reset();
  if (history) {
    for (const edge of ["from","to"]) {
      const handle=btn("",()=>{},"ov-handle ov-"+edge);
      handle.dataset.edge=edge;
      handle.setAttribute("role","slider");
      handle.setAttribute("aria-label",edge==="from"?"Range start":"Range end");
      handle.setAttribute("aria-valuemin",edge==="from"?0:lo);
      handle.setAttribute("aria-valuemax",edge==="from"?hi:size-1);
      handle.setAttribute("aria-valuenow",index(state[edge]));
      handle.setAttribute("aria-valuetext",full(state[edge]));
      handle.onkeydown=e=>{
        const step = e.shiftKey ? 7 : 1;
        const next = {ArrowRight:step,ArrowLeft:-step,Home:-size,End:size}[e.key];
        if (!next) return;
        e.preventDefault();
        const value=limit(index(state[edge])+next);
        go({[edge]:offset(from,edge==="from"?Math.min(value,hi):Math.max(value,lo))});
        root.querySelector(".ov-"+edge)?.focus({preventScroll:true});
      };
      marker.append(handle);
    }
    plot.ondblclick=()=>range(first,today);
  }
  let drag, suppress=false;
  plot.addEventListener("pointerdown",e=>{
    if (e.button!==0 || !e.isPrimary) return;
    suppress=false;
    drag={id:e.pointerId,x:e.clientX,i:pos(e),mode:e.target.dataset.edge ||
      (e.target===marker ? "move" : "select")};
  });
  plot.addEventListener("pointermove",e=>{
    if (drag?.id!==e.pointerId || (!suppress && Math.abs(e.clientX-drag.x)<4)) return;
    if (!suppress) plot.setPointerCapture(e.pointerId);
    suppress=true;
    const i=pos(e);
    let a=Math.min(i,drag.i), b=Math.max(i,drag.i);
    if (drag.mode==="from") { a=Math.min(i,hi); b=hi; }
    if (drag.mode==="to") { a=lo; b=Math.max(i,lo); }
    if (drag.mode==="move") {
      const delta=Math.max(-lo,Math.min(size-1-hi,i-drag.i));
      a=lo+delta; b=hi+delta;
    }
    drag.bounds=[a,b];
    show(a,b);
    marker.classList.add("ov-drag");
  });
  plot.addEventListener("pointerup",e=>{
    if (drag?.id!==e.pointerId) return;
    const sel=drag.bounds;
    drag=null;
    reset();
    marker.classList.remove("ov-drag");
    if (sel) range(offset(from,sel[0]),offset(from,sel[1]));
  });
  const cancel=()=>{ drag=null; marker.classList.remove("ov-drag"); reset(); };
  plot.addEventListener("pointercancel",cancel);
  plot.addEventListener("pointerleave",()=>{ if (!suppress) cancel(); });
  plot.addEventListener("click",e=>{ if (suppress && e.detail) e.stopPropagation(); },true);
}
function legend(key,value,label) {
  const button = btn("",()=>toggle(key,value),"ov-chip",state[key]===value);
  button.append(box("ov-swatch ov-"+value),label);
  return button;
}
function stack(b,max,load) {
  const bar=box("ov-stack");
  for (const key of ["strength","cardio",load?"rest":"other"]) {
    if (!b[key]) continue;
    const part=box("ov-"+key);
    part.style.height=(b[key]*(key==="rest"?10:1)*100/max)+"%";
    bar.append(part);
  }
  return bar;
}
function historyBrush() {
  const rows=series(first,today,"month",false);
  const max=Math.max(1,...rows.map(b=>b.strength+b.cardio+b.other));
  const header=box("ov-row",label("History brush · "+first.slice(0,4)+"–"+today.slice(0,4)),
    legend("kind","strength","Strength"),legend("kind","cardio","Cardio"),
    el("span","ov-hint","Drag to select range · Double-click to reset"),
    el("span","ov-push",span(state.from,state.to)+" days selected"),
    btn("Reset All",()=>range(first,today)));
  const plot=box("ov-history-plot");
  const points=[];
  const live=el("span","ov-sr");
  live.setAttribute("aria-live","polite");
  for (const b of rows) {
    const button=btn("",()=>range(b.from,b.to),"ov-density");
    const text=month(b.from)+" "+b.from.slice(0,4)+" · "+b.strength+" strength, "+b.cardio+" cardio, "+b.other+" other";
    button.setAttribute("aria-label",text);
    button.title=text;
    button.addEventListener("focus",()=>{ live.textContent=text; });
    button.style.flexGrow=String(span(b.from,b.to));
    button.append(stack(b,max,false));
    if (b===rows[0] || b.from.endsWith("-01-01")) button.append(el("span","ov-year",b.from.slice(0,4)));
    plot.append(button);
    points.push(button);
  }
  rove(plot,points);
  brush(plot,first,today,true);
  return box("ov-history",header,box("ov-track",plot),live);
}
function chart(load,mini=false) {
  const from=mini ? maxDate(first,offset(state.to,-83)) : state.from;
  const length=span(from,state.to);
  const unit=load ? (length<=7 ? "day" : mini || length<=140 ? "week":"month") :
    length>400 ? "year" : length>62 ? "month" : length>7 ? "week":"day";
  const rows=series(from,state.to,unit,load);
  const summary=load ? "Solid strength · Hatched cardio + steps/1,000 · Dotted rest days (×10)" :
    "Select a bar to drill down by "+unit;
  const heading=mini ? "Training-Load Balance · 12 Weeks" : load ? "Strength vs Cardio Strain & Rest Days" :
    "Session Volume by "+title(unit);
  const head=box("ov-between",box("",el("h3","",heading),sub(summary)));
  if (mini) head.append(link("Full Load View ↗","load"));
  if (!load) head.append(link("All Workouts ↗","workouts"));
  const keys=box("ov-row",legend("kind","strength",load?"Strength strain":"Strength"),
    legend("kind","cardio",load?"Cardio + steps/1k":"Cardio"));
  if (load) keys.append(legend("weekKind","rest","Rest days (×10)"));
  else if (rows.some(b=>b.other)) keys.append(legend("kind","other","Other"));
  const plot=box("ov-plot");
  const live=el("div","ov-read","Hover or use ←/→ to inspect · Drag to zoom · Click to drill down");
  live.setAttribute("aria-live","polite");
  const peak=Math.max(1,...rows.map(b=>b.strength+b.cardio+b.rest*10+b.other));
  const step=Math.pow(10,Math.floor(Math.log10(peak/4)));
  const max=Math.max(4,4*step*Math.ceil(peak/(4*step)));
  for (let n=0;n<=4;n++) {
    const tick=el("span","ov-tick",num(max*n/4));
    tick.style.bottom=n*25+"%";
    plot.append(tick);
  }
  const points=rows.map((b,i)=>{
    const text=full(b.from)+(b.from===b.to?"":" – "+full(b.to))+" · Strength "+num(b.strength)+
      " · Cardio "+num(b.cardio)+(load?" · Rest days "+b.rest:b.other?" · Other "+b.other:"");
    const button=btn("",()=>b.from===b.to ? openDay(b.from) : range(b.from,b.to),"ov-bar");
    button.setAttribute("aria-label",text);
    button.append(stack(b,max,load));
    button.onmouseenter=()=>{ live.textContent=text; };
    button.addEventListener("focus",button.onmouseenter);
    if (i%Math.ceil(rows.length/(mobile.matches?4:mini||!load?6:10))===0)
      button.append(el("span","ov-x",b.label));
    plot.append(button);
    return button;
  });
  rove(plot,points);
  brush(plot,from,state.to,false,rows);
  return box("ov-card ov-chart",head,keys,plot,live);
}
`;
