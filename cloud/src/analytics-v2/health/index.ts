// Concatenate in the same-origin account script, inside the existing closure.
import { CHARTS_JS } from "./charts";
import { STRENGTH_JS } from "./strength";
import { CARDIO_JS } from "./cardio";
import { RECOVERY_JS } from "./recovery";
import { ACCOUNT_JS } from "./account";

export { HEALTH_BRIDGE_JS } from "./bridge";
export { HEALTH_V2_CSS } from "./styles";
export { SLEEP_V2_JS } from "./sleep";

export const HEALTH_V2_JS = `
const healthV2 = (() => {
  const minute = 60000, day = 86400000;
  const dateOf = t => new Date(t).toISOString().slice(0,10);
  const short = new Intl.DateTimeFormat("en-US",{month:"short", day:"numeric", timeZone:"UTC"});
  const fmt = new Intl.NumberFormat("en-US",{maximumFractionDigits:1});
  const num = v => Number.isFinite(v) ? fmt.format(v) : "—";
  const clock = seconds => {
    const n = Math.round(seconds);
    return Math.floor(n/60) + ":" + String(n%60).padStart(2,"0");
  };
  const duration = mins => Math.floor(Math.round(mins)/60) + "h " + Math.round(mins)%60 + "m";
  const total = values => values.some(Number.isFinite) ? values.reduce((a,v)=>a+(v??0),0) : null;
  const median = values => {
    const v = values.filter(Number.isFinite).sort((a,b)=>a-b);
    const i = v.length >> 1;
    return v.length ? (v[i] + v[(v.length-1)>>1])/2 : null;
  };
  function node(tag, cls, ...children) {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    n.append(...children.filter(c=>c != null));
    return n;
  }
  const div = (cls,...children) => node("div",cls,...children);
  const note = text => node("p","hv-note",text);
  const head = (label, sub, ...actions) => div("hv-head",div("",node("h2","",label),note(sub)),...actions);
  const card = (label, sub, ...actions) => node("section","hv-card",
    div("hv-head",div("",node("h3","",label),sub ? note(sub) : null),...actions));
  function button(label, click, pressed, cls="") {
    const b = node("button",cls,label);
    b.type = "button";
    b.onclick = click;
    if (pressed != null) b.setAttribute("aria-pressed",String(pressed));
    return b;
  }
  function toggle(title, choices, active, select) {
    const group = div("hv-toggle",...choices.map(c=>button(c,()=>select(c),c===active)));
    group.setAttribute("role","group");
    group.setAttribute("aria-label",title);
    return group;
  }
  function periods(from,to,monthly) {
    const out = [];
    for (let t=Date.parse(from); t<=Date.parse(to);) {
      const d = new Date(t);
      const next = monthly ? Date.UTC(d.getUTCFullYear(),d.getUTCMonth()+1,1) : t+(7-d.getUTCDay())*day;
      out.push({date:dateOf(t), end:dateOf(Math.min(next-day,Date.parse(to)))});
      t=next;
    }
    return out;
  }
  function buckets(rows, state, values) {
    const groups = periods(state.from,state.to,state.period==="Monthly");
    let i=0;
    for (const g of groups) {
      const start=i;
      while(i<rows.length && rows[i].date<=g.end) i++;
      g.values=values(rows.slice(start,i));
    }
    return groups;
  }
  const periodToggle = (s,a) => toggle("Period",["Weekly","Monthly"],s.period,period=>a.change({period}));
  const inRange = (d,s) => d.date>=s.from && d.date<=s.to;
  const byDate = (a,b) => a.date.localeCompare(b.date) || (a.start??0)-(b.start??0);
  const accent="var(--accent)", green="var(--success)", red="var(--danger)", muted="var(--muted)";

  ${CHARTS_JS}
  ${STRENGTH_JS}
  ${CARDIO_JS}
  ${RECOVERY_JS}
  ${ACCOUNT_JS}

  function render(host, model, state, actions) {
    const page = div("hv");
    const s = {period:Date.parse(state.to)-Date.parse(state.from)>180*day?"Monthly":"Weekly",
      units:"km",wt:"kg",cardioMode:"Run",...state};
    const focusable = "button,select,[tabindex='0']";
    const position = [...host.querySelectorAll(focusable)].indexOf(document.activeElement);
    const views = {strength,cardio,recovery,account,loading,signedOut};
    const cleanup = views[s.view](page,model,s,actions);
    host.replaceChildren(page);
    if (position>=0) page.querySelectorAll(focusable)[position]?.focus({preventScroll:true});
    return cleanup || (()=>{});
  }
  return {render, snapshotChip, createSession};
})();
`;
