export const NAVIGATION_JS = String.raw`
const icons={
  overview:"M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z",
  workouts:"M4 6h16M4 12h16M4 18h16", strength:"M2 9v6M5 6v12M19 6v12M22 9v6M5 12h14",
  cardio:"M2 12h4l3-7 4 14 3-7h6", load:"M4 20V10M10 20V4M16 20v-7M21 20v-4",
  recovery:"M12 21L3.6 12.6a5.5 5.5 0 017.8-7.8L12 5.4l.6-.6a5.5 5.5 0 017.8 7.8z",
  sleep:"M21 14.5A8.5 8.5 0 019.5 3a8.5 8.5 0 1011.5 11.5z",
  account:"M12 12a4 4 0 100-8 4 4 0 000 8zM4 20a8 7 0 0116 0"
};
function icon(key) {
  const s=svg("svg",{width:17,height:17,viewBox:"0 0 24 24",stroke:"currentColor",
    "stroke-width":1.7,fill:"none","stroke-linejoin":"round","stroke-linecap":"round","aria-hidden":true});
  s.append(svg("path",{d:icons[key]}));
  return s;
}
function nav() {
  const menu=el("nav","ov-nav",box("ov-brand",icon("cardio"),box("",el("strong","","Hearth Fit"),label("Web Analytics"))));
  menu.setAttribute("aria-label","Analytics");
  for (const [view,name] of Object.entries(views)) {
    const button=link(name,view);
    button.prepend(icon(view));
    if (view===state.view) button.setAttribute("aria-current","page");
    if (view==="workouts") button.append(el("small","ov-push",num(data.workouts.length)));
    menu.append(button);
  }
  const appearance=box("ov-segment ov-theme");
  appearance.setAttribute("role","group");
  appearance.setAttribute("aria-label","Theme");
  for (const mode of ["system","light","dark"]) {
    const choice=btn(title(mode),()=>{
      window.hearthTheme.set(mode);
      if (state.view==="account") render();
    },"",window.hearthTheme.get()===mode);
    choice.dataset.mode=mode;
    appearance.append(choice);
  }
  menu.append(box("ov-status",el("strong","","Mac vault"),sub("Read-only health view"),appearance));
  return menu;
}
function modal(name,content,drawer=false) {
  closeModal();
  const dialog=el("dialog","ov-modal"+(drawer?" ov-drawer":""),box("ov-between",el("h3","",name),
    btn("Close",closeModal)),content);
  dialog.setAttribute("aria-label",name);
  dialog.oncancel=e=>{e.preventDefault(); closeModal();};
  dialog.onclick=e=>{ if (e.target===dialog && !drawer) closeModal(); };
  root.append(dialog);
  dialog.showModal();
  return dialog;
}
function closeModal() {
  const dialog=root.querySelector(".ov-modal");
  if (dialog) { dialog.close(); dialog.remove(); }
}
function toggleTheme() {
  const light=getComputedStyle(document.documentElement).colorScheme==="light";
  window.hearthTheme.set(light?"dark":"light");
  if (state.view==="account") render();
}
function account() {
  const group=box("ov-row");
  for (const mode of ["system","light","dark"]) {
    group.append(btn(title(mode),()=>{
      window.hearthTheme.set(mode);
      for (const b of group.children) b.setAttribute("aria-pressed",String(b.textContent===title(mode)));
    },"",window.hearthTheme.get()===mode));
  }
  return box("ov-page",el("h1","","Account & Vault"),box("ov-card",el("h3","","Appearance"),group),
    box("ov-card",el("h3","","Keyboard shortcuts"),sub("⌘K or Ctrl+K · Commands     / · Find workouts     T · Change theme"),
      sub("1–5 · Date presets     ← → · Inspect     Enter · Open     Esc · Close")));
}
function palette() {
  const find=el("input","ov-input");
  find.placeholder="Find a view, range, exercise or workout";
  find.setAttribute("aria-label","Search commands");
  const list=box("ov-commands");
  const commands=[
    ...Object.entries(views).map(([view,name])=>[name,()=>go({view})]),
    ...Object.keys(presets).map(p=>["Range · "+p,()=>preset(p)]),
    ["Change theme",toggleTheme],
    ...options.ex.map(ex=>["Exercise · "+title(ex),()=>go({view:"strength",ex})]),
    ...data.workouts.slice(0,10).map(w=>[full(w.date)+" · "+title(w.split||w.activity),()=>openWorkout(w.key)]),
  ];
  if (slots.export) commands.push(["Export CSV",()=>slots.export(context())]);
  function update() {
    list.replaceChildren();
    for (const [name,action] of commands) if (name.toLowerCase().includes(find.value.trim().toLowerCase())) {
      list.append(btn(name,()=>{ closeModal(); action(); }));
    }
    if (!list.children.length) list.append(sub("No matching commands."));
  }
  find.oninput=update;
  find.onkeydown=e=>{
    if (e.key==="Enter") list.querySelector("button")?.click();
    if (e.key==="ArrowDown") list.querySelector("button")?.focus();
  };
  list.onkeydown=e=>{
    if (e.key==="ArrowDown") e.target.nextElementSibling?.focus();
    if (e.key==="ArrowUp") (e.target.previousElementSibling||find).focus();
  };
  update();
  modal("Commands",box("",find,list));
  find.focus();
}
function picker(unit) {
  const choices=box("ov-row");
  const parent={year:null,month:"year",week:"month",day:"week"}[unit];
  const [start,end]=parent?period(state.to,parent):[first,today];
  for (const b of buckets(maxDate(first,start),minDate(today,end),unit)) {
    const name=unit==="week"?short(b.from)+" – "+short(b.to):b.label;
    choices.append(btn(name,()=>unit==="day"?openDay(b.from):range(b.from,b.to)));
  }
  modal("Choose "+unit,choices);
}
function filterMenu() {
  const choices=box("ov-filters");
  for (const [key,values] of Object.entries(filters)) {
    if (!values.length) continue;
    const select=el("select","ov-input");
    select.append(new Option("All",""));
    for (const v of values) select.append(new Option(filterName(key,v),v));
    select.value=state[key]||"";
    select.name=key;
    choices.append(el("label","",label(filterLabel(key)),select));
  }
  modal("Filters",box("",choices,btn("Apply filters",()=>{
    go(Object.fromEntries([...choices.querySelectorAll("select")].map(s=>[s.name,s.value])));
  })));
}
const filterLabel=k=>({hr:"Heart rate",weekKind:"Day type",dup:"Duplicates"}[k]||title(k));
const filterName=(k,v)=>k==="weekKind"?kinds[v][1]:k==="effort"?{easy:"Easy",mod:"Moderate",hard:"Hard"}[v]:
  k==="dup" && v==="none"?"No duplicates":({has:"Recorded",none:"Missing",only:"Possible duplicates"}[v]||title(v));
function scope() {
  const d=state.to;
  const week=Math.ceil(span(sunday(d.slice(0,4)+"-01-01"),d)/7);
  const crumbs=box("ov-crumbs",btn("All ("+first.slice(0,4)+"–"+today.slice(2,4)+")",()=>range(first,today)));
  for (const [unit,name] of Object.entries({year:d.slice(0,4),month:month(d),week:"W"+week,day:short(d)})) {
    const button=btn(name,()=>picker(unit));
    button.title="Choose "+unit;
    crumbs.append("›",button);
  }
  const bar=box("ov-between",crumbs,el("span","ov-dates",full(state.from)+" – "+full(d)));
  const buttons=box("ov-segment");
  for (const [name,n] of Object.entries(presets)) {
    buttons.append(btn(name,()=>preset(name),"",state.from===last(n) && d===today &&
      (n===Infinity || calendarStart(today,n)>first)));
  }
  const controls=box("ov-row ov-controls",buttons,btn("Brush "+(showBrush?"▴":"▾"),()=>{
    showBrush=!showBrush; render();
  },"",showBrush),btn("Filters",filterMenu));
  bar.append(controls);
  const section=box("ov-scope",bar);
  const chips=box("ov-row");
  for (const k of Object.keys(filters)) if (state[k]) {
    chips.append(btn(filterLabel(k)+" · "+filterName(k,state[k])+" ×",()=>toggle(k,state[k]),"ov-chip",true));
  }
  if (chips.children.length) {
    chips.append(btn("Clear all",()=>go(Object.fromEntries(Object.keys(filters).map(k=>[k,null])))));
    section.append(chips);
  }
  return section;
}
function shortcuts(e) {
  if (e.defaultPrevented) return;
  if ((e.metaKey||e.ctrlKey) && e.key.toLowerCase()==="k") {
    e.preventDefault();
    if (root.querySelector(".ov-modal")) closeModal(); else palette();
    return;
  }
  if (e.key==="Escape") {
    if (root.querySelector(".ov-modal")) closeModal();
    else if (state.wk || state.day) closeDetail();
    else return;
    e.preventDefault();
    return;
  }
  if (e.metaKey||e.ctrlKey||e.altKey||e.target.isContentEditable ||
      e.target.matches?.("input,textarea,select") || root.querySelector(".ov-modal")) return;
  if (e.key==="t") toggleTheme();
  else if (/^[1-5]$/.test(e.key)) preset(Object.keys(presets)[Number(e.key)-1]);
  else if (e.key==="/") {
    go({view:"workouts"});
    root.querySelector('[type="search"], [data-workout-search]')?.focus();
  } else return;
  e.preventDefault();
}
`;
