export const LOG_JS = String.raw`
function mount(root,{workouts,readWorkout,state:initial={},onState,onExercise,total=workouts.length}) {
  const defaults={units:"km",wt:"kg",sort:"start",dir:"desc"};
  const state={...defaults};
  const pageSize=25;
  let page=0, filtered=[], selected=null, detail=null, pending=0, destroyed=false, origin=null;
  const layout=box("layout"), log=box("stack"), card=box("card"), filters=box("filters");
  const count=note(""), table=node("table","table"), scroll=box("scroll",table), pager=box("between");
  const sheet=node("dialog","sheet"), header=box("between"), body=box("body");
  sheet.setAttribute("aria-label","Workout detail");
  const narrow=window.matchMedia("(max-width:1219px)");
  const search=node("input","search");
  search.type="search";
  search.placeholder="Search activity, split, exercise, source… (/)";
  search.setAttribute("aria-label","Search workouts");
  search.oninput=()=>{ page=0; renderLog(); if (selected) inspect(false); };
  filters.append(search);
  const fields={};
  function field(key,name,options) {
    const input=node("select","");
    input.setAttribute("aria-label",name);
    for (const [value,text] of options) input.add(new Option(text,value));
    input.onchange=()=>change({[key]:input.value});
    fields[key]=input;
    filters.append(input);
  }
  function categories(key,name,values,format=title) {
    field(key,name,[["","All "+name.toLowerCase()],...Array.from(new Set(values)).sort().map(v=>[v,format(v)])]);
  }
  for (const [key,name] of [["from","From"],["to","Through"]]) {
    const input=node("input","");
    input.type="date";
    input.onchange=()=>change({[key]:input.value});
    fields[key]=input;
    filters.append(node("label","row",name,input));
  }
  categories("kind","Kinds",workouts.map(w=>w.kind));
  categories("activity","Activities",workouts.map(w=>w.activity));
  categories("source","Sources",workouts.flatMap(w=>w.sources),s=>s);
  field("route","Route",[["","Any route"],["has","Has route"],["none","No route"]]);
  field("hr","Heart rate",[["","Any HR"],["has","Has HR"],["none","No HR"]]);
  field("effort","Effort",[["","Any effort"],["easy","Easy (1–4)"],["mod","Moderate (5–7)"],["hard","Hard (8–10)"]]);
  field("dup","Duplicates",[["","All flags"],["only","Possible duplicates"],["none","No duplicates"]]);
  field("sort","Sort by",Object.entries(columns).map(([k,[name]])=>[k,"Sort · "+name]));
  field("dir","Order",[["asc","Ascending"],["desc","Descending"]]);
  filters.append(button("Reset",()=>{
    search.value="";
    change(Object.fromEntries(Object.keys(fields).map(k=>[k,defaults[k]||""])));
  }));
  const distance=button("",()=>change({units:state.units==="km"?"mi":"km"}),"Change distance units");
  const mass=button("",()=>change({wt:state.wt==="kg"?"lb":"kg"}),"Change weight units");
  const exportLog=()=>download("hearthfit-workouts.csv",workoutsCSV(filtered,state));
  const save=button("Export CSV ↓",exportLog);
  save.className="hfw-primary";
  log.append(box("between",box("title",node("h2","","Workouts Log"),count),box("row",distance,mass,save)),card);
  card.append(filters,scroll,pager);
  sheet.append(header,body);
  layout.append(log,sheet);
  root.replaceChildren(layout);

  function renderLog() {
    for (const [k,input] of Object.entries(fields)) input.value=state[k]||"";
    distance.textContent=state.units.toUpperCase();
    mass.textContent=state.wt.toUpperCase();
    filtered=filterLog(workouts,state,search.value);
    save.disabled=!filtered.length;
    count.textContent=filtered.length.toLocaleString()+" canonical workouts in scope ("+total.toLocaleString()+" total in vault) · Read-only";
    const last=Math.max(0,Math.ceil(filtered.length/pageSize)-1);
    page=Math.min(page,last);
    const index=filtered.findIndex(w=>w.key===state.wk);
    if (index>=0 && selected!==state.wk) page=Math.floor(index/pageSize);
    const begin=page*pageSize;
    const head=node("thead","");
    table.replaceChildren(head);
    const row=node("tr","");
    head.replaceChildren(row);
    for (const [k,[name]] of Object.entries(columns)) {
      const active=k===state.sort;
      const sort=button(name+(active ? (state.dir==="asc"?" ↑":" ↓"):""),()=>{
        change({sort:k,dir:active && state.dir==="desc"?"asc":"desc"});
        table.tHead.rows[0].cells[Object.keys(columns).indexOf(k)].firstChild.focus();
      });
      const cell=node("th","",sort);
      if (active) cell.setAttribute("aria-sort",state.dir==="asc"?"ascending":"descending");
      row.append(cell);
    }
    const tbody=table.createTBody();
    const visible=filtered.slice(begin,begin+pageSize);
    visible.forEach((w,i)=>{
      const tr=tbody.insertRow();
      tr.tabIndex=0;
      if (w.key===state.wk) tr.setAttribute("aria-current","true");
      tr.onclick=()=>{
        origin=w.key;
        change({wk:w.key});
      };
      tr.onkeydown=e=>{
        if (e.key==="Enter" || e.key===" ") { e.preventDefault(); tr.click(); }
        if (["ArrowUp","ArrowDown"].includes(e.key)) {
          e.preventDefault();
          tbody.rows[i+(e.key==="ArrowUp"?-1:1)]?.focus();
        }
      };
      for (const [k,[name,value,format]] of Object.entries(columns)) {
        const td=tr.insertCell();
        td.dataset.label=name;
        if (k==="start") td.append(day(w.date)," ",note(time(w)));
        else if (k==="activity") td.append(glyph(w),bold(activity(w)));
        else td.textContent=show((format||value)(w,state));
      }
    });
    function step(text,to) {
      const b=button(text,()=>{
        page=to;
        renderLog();
        table.tBodies[0].rows[0]?.focus();
      });
      b.disabled=to<0 || to>last || to===page;
      return b;
    }
    scroll.hidden=!visible.length;
    pager.replaceChildren(visible.length ? note("Showing "+(begin+1)+"–"+(begin+visible.length)+" of "+filtered.length) :
      note(workouts.length ? "No matching workouts. Try changing the filters." : "No workouts yet."));
    if (visible.length) pager.append(box("row",step("« First",0),step("‹ Prev",page-1),note((page+1)+" / "+(last+1)),
      step("Next ›",page+1),step("Last »",last)));
  }

  function close() { change({wk:""}); }
  sheet.oncancel=e=>{ e.preventDefault(); close(); };
  sheet.onclick=e=>{ if (e.target===sheet && e.clientX<sheet.getBoundingClientRect().left) close(); };
  function position() {
    if (!selected) return;
    if (sheet.open) sheet.close();
    if (narrow.matches) sheet.showModal();
    else sheet.show();
    header.querySelector("button:last-child")?.focus({preventScroll:true});
  }
  narrow.addEventListener("change",position);
  function draw() {
    const top=body.scrollTop;
    if (detail) renderDetail(body,detail,state,change,onExercise);
    body.scrollTop=top;
  }
  async function load(w) {
    const id=++pending;
    body.replaceChildren(note("Loading workout…"));
    try {
      const report=await readWorkout(w.key);
      if (id!==pending) return;
      if (report?.workout?.key!==w.key) throw new Error();
      detail=report;
    } catch {
      if (id!==pending) return;
      body.replaceChildren(note("Workout unavailable."),button("Retry",()=>load(w)));
      return;
    }
    draw();
  }
  function inspect(rebuild) {
    const w=workouts.find(w=>w.key===state.wk);
    const previous=selected;
    selected=w?.key || null;
    if (!w) {
      if (!previous) return;
      pending++;
      detail=null;
      sheet.close();
      const at=filtered.findIndex(w=>w.key===(origin||previous));
      if (at>=0) {
        page=Math.floor(at/pageSize);
        renderLog();
        table.tBodies[0].rows[at%pageSize].focus();
      } else search.focus();
      origin=null;
      return;
    }
    const index=filtered.findIndex(row=>row.key===w.key);
    function step(by) {
      const target=index>=0 && filtered[index+by];
      const b=button(by>0?"›":"‹",()=>change({wk:target.key}),by>0?"Next workout":"Previous workout");
      b.disabled=!target;
      return b;
    }
    sheet.classList.toggle("hfw-wide",w.kind!=="strength" && w.has_route);
    const name=bold(activity(w));
    name.prepend(glyph(w));
    header.replaceChildren(box("title",label(w.kind+" detail · "+w.key),
      box("row",name,note(day(w.date)+" · "+time(w)))),
      box("row",step(-1),step(1),button("Close ×",close,"Back to filtered log")));
    if (previous!==selected) {
      detail=null;
      body.scrollTop=0;
      position();
      load(w);
    } else if (rebuild) draw();
  }
  function apply(next) {
    if (destroyed) return;
    const rebuild=next.units!==state.units || next.wt!==state.wt;
    if (Object.keys(fields).some(k=>(next[k]||"")!==(state[k]||""))) page=0;
    for (const k of Object.keys(state)) delete state[k];
    Object.assign(state,defaults);
    // Only known category options, dates, units and vault web keys may leave this module.
    for (const [k,input] of Object.entries(fields)) {
      input.value=next[k]||"";
      if (input.value) state[k]=input.value;
    }
    if (next.units==="mi") state.units="mi";
    if (next.wt==="lb") state.wt="lb";
    if (workouts.some(w=>w.key===next.wk)) state.wk=next.wk;
    renderLog();
    inspect(rebuild);
  }
  function change(patch) {
    apply({...state,...patch});
    onState?.({...state});
  }
  function keydown(e) {
    if (e.defaultPrevented || e.ctrlKey || e.metaKey || e.altKey) return;
    if (e.key==="Escape" && selected) { e.preventDefault(); close(); }
    if (e.key==="/" && !selected && !e.target.closest("input,select,textarea,[contenteditable]")) {
      e.preventDefault();
      search.focus();
    }
  }
  document.addEventListener("keydown",keydown);
  apply(initial);
  return {
    update:apply,exportLog,focusSearch:()=>search.focus(),
    destroy() {
      pending++;
      destroyed=true;
      narrow.removeEventListener("change",position);
      document.removeEventListener("keydown",keydown);
      sheet.close();
      layout.remove();
      detail=null;
    }
  };
}
`;
