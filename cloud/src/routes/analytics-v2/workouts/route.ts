export const ROUTE_JS = String.raw`
// Only a complete, vault-trimmed stream can be drawn. Keep offsets absolute
// so the first visible point doesn't become the beginning of split one.
function project(w,c) {
  if (c.route_status !== "complete" || !w.has_route || (w.distance != null && w.distance <= 400)) return [];
  // The vault trims both endpoints using cumulative GPS distance and a
  // radius around each actual endpoint. A workout's optional reported
  // distance can be shorter. Clip the extra tail without losing the map.
  if (c.route.some((p,i) => !(p.distance >= 200) || (i && p.distance < c.route[i-1].distance))) return [];
  const data = w.distance == null ? c.route : c.route.filter(p => p.distance <= w.distance - 200);
  if (data.length < 2) return [];
  const origin = data[0], rad = Math.PI / 180, m = 6371000 * rad;
  const points = data.map(p => ({
    t:p.offset, distance:p.distance, gap:p.gap,
    x:((p.lon-origin.lon+540)%360-180) * m * Math.cos(origin.lat * rad),
    y:(origin.lat-p.lat) * m
  }));
  const xs = points.map(p => p.x), ys = points.map(p => p.y);
  const left = Math.min(...xs), top = Math.min(...ys);
  const width = Math.max(...xs)-left, height = Math.max(...ys)-top;
  const scale = Math.min(280/Math.max(1,width), 154/Math.max(1,height));
  return points.map(p => ({...p,scale,x:160+(p.x-left-width/2)*scale,y:94+(p.y-top-height/2)*scale}));
}
const zoneColor = z => "var(--wz"+z+")";
function scaleBar(scale,u) {
  const units = 85/(scale*meters(u));
  const step = 10 ** Math.floor(Math.log10(units));
  const value = [5,2.5,2,1].find(n => step*n <= units) * step;
  const size = value * scale * meters(u);
  const text = u === "km" && value < 1 ? +(value*1000).toFixed(1)+" m" : +value.toPrecision(3)+" "+u;
  return svg("g",{stroke:"var(--muted)"},svg("path",{d:"M12 201 v4 h"+size+" v-4",fill:"none"}),
    svg("text",{x:12+size/2,y:198,"text-anchor":"middle",stroke:"none",fill:"var(--muted)"},text));
}
function routePanel(w,c,u,points,splits,link) {
  if (!points.length) {
    const status = c.route_status;
    const notice = status === "indoor" ? indoor() : box("tile",
      status === "short" || (status === "complete" && w.distance != null && w.distance <= 400) ?
        "Route hidden · Privacy trim covers routes 400 m or shorter." :
      status === "hidden" ? "Route hidden · Allow route access on your phone." : "No route recorded");
    return {element:notice,paint:()=>{},move:()=>{}};
  }
  const graph = svg("svg",{class:"hfw-map",viewBox:"0 0 320 212",tabindex:0,role:"group",
    "aria-label":"Route · arrow keys to scrub"});
  const lines = svg("g",{"stroke-linecap":"round",fill:"none"});
  const marks = svg("g",{});
  const cursor = svg("circle",{r:4,fill:"var(--bg)",stroke:"var(--text)","stroke-width":2,"pointer-events":"none"});
  const first = points[0], last = points.at(-1);
  const start = svg("circle",{cx:first.x,cy:first.y,r:6,fill:zoneColor(3)});
  const end = svg("rect",{x:last.x-6,y:last.y-6,width:12,height:12,fill:zoneColor(5)});
  graph.append(lines,scaleBar(first.scale,u),start,end,...[first,last].map(p =>
    svg("circle",{cx:p.x,cy:p.y,r:2.5,fill:"var(--bg)"})),marks,cursor);
  const legend = box("legend"), controls = box("buttons"), readout = box("readout");
  readout.setAttribute("aria-live","polite");
  const panel = box("route",box("between",box("row",label("Route"),note(show(length(w.distance,u)," "+u))),controls),
    box("row",node("span","z3","● Start"),node("span","z5","■ End"),legend),graph,readout,
    note("Privacy trim on · first and last ~200 m and points near both ends hidden."));
  const gaps = points.reduce((sum,p,i) => sum + (i && p.gap ? p.distance-points[i-1].distance : 0),0);
  if (points.some(p=>p.gap)) panel.append(note("Dashed line · GPS dropout (~"+length(gaps,u)+" "+u+")"));
  let mode = "Plain", current = 0;
  const baseline = w.speed ?? (w.pace > 0 ? 3600 / w.pace :
    last.t > first.t ? 3.6*(last.distance-first.distance)/(last.t-first.t) : 0);
  function formatRate(v) {
    if (!(v > 0)) return "—";
    return usesSpeed(w) ? rate({speed:v},u) : rate({pace:3600/v},u);
  }
  const speeds = points.map((p,i) => {
    const b = points[i-1] || p, a = points[i+1] || p;
    const from = p.gap ? p : b, to = a.gap ? p : a;
    return to.t > from.t ? 3.6*(to.distance-from.distance)/(to.t-from.t) : null;
  });
  const styles = points.map((p,i) => {
    const v = speeds[i];
    const tier = v < baseline*.95 ? 0 : v > baseline*1.05 ? 2 : 1;
    const zone = nearest(c.hr,p.t)?.zone;
    return {
      Plain:["var(--wr-line)",4],
      Pace:v == null ? ["var(--muted)",3] : [zoneColor([2,3,5][tier]),[3,4.2,5.4][tier]],
      "HR zone":zone ? [zoneColor(zone),2.5+.6*zone] : ["var(--wr-line)",4]
    };
  });
  function paint() {
    const range = link.range;
    const halo = svg("g",{}), path = svg("g",{}), dimmed = svg("g",{opacity:.4});
    for (let i=1; i<points.length; i++) {
      const a = points[i-1], b = points[i];
      const [color,width] = styles[i][mode];
      const segment = (lo,hi) => {
        const point = t => {
          const fraction = (t-a.t)/(b.t-a.t);
          return (a.x+(b.x-a.x)*fraction)+" "+(a.y+(b.y-a.y)*fraction);
        };
        return "M"+point(lo)+" L"+point(hi);
      };
      if (b.t <= a.t) continue;
      if (b.gap) {
        const inRange = !range || (a.t < range[1] && b.t > range[0]);
        (inRange ? path : dimmed).append(svg("path",{d:segment(a.t,b.t),stroke:"var(--muted)","stroke-width":2.5,
          "stroke-dasharray":"4 5","stroke-linecap":"butt"}));
        continue;
      }
      const bounds = range ? [a.t,...range.filter(t => a.t < t && t < b.t),b.t] : [a.t,b.t];
      for (let j=1;j<bounds.length;j++) {
        const lo = bounds[j-1], hi = bounds[j], d = segment(lo,hi);
        const active = range && lo >= range[0] && hi <= range[1];
        if (active) halo.append(svg("path",{d,stroke:"var(--text)","stroke-width":width+4}));
        (!range || active ? path : dimmed).append(svg("path",{d,stroke:color,"stroke-width":width}));
      }
    }
    lines.replaceChildren(dimmed,halo,path);
    for (const marker of marks.children) {
      const selected = link.split === Number(marker.dataset.index);
      marker.setAttribute("aria-pressed",String(selected));
      marker.firstChild.setAttribute("fill",selected ? "var(--accent)" : "var(--text)");
    }
  }
  function move(t) {
    const p = nearest(points,t);
    current = points.indexOf(p);
    const hr = nearest(c.hr,p.t);
    const text = clock(p.t)+" · "+length(p.distance,u)+" "+u+" · "+formatRate(speeds[current])+
      (hr ? " · "+round(hr.bpm)+" bpm · Z"+hr.zone : "");
    const visible = t >= first.t && t <= last.t && !points.some((b,i)=>i && b.gap && t > points[i-1].t && t < b.t);
    cursor.setAttribute("visibility",visible ? "visible" : "hidden");
    cursor.setAttribute("cx",p.x);
    cursor.setAttribute("cy",p.y);
    const prefix = link.split == null ? "" : splits[link.split].name+" · ";
    readout.textContent = prefix + (visible ? text : "Hover, touch or use ←/→ on route to scrub HR");
  }
  const modes = ["Plain","Pace","HR zone"];
  function switchMode(next) {
    mode = next;
    for (const b of controls.children) b.setAttribute("aria-pressed",String(b.textContent===mode));
    legend.replaceChildren();
    if (mode === "HR zone") {
      if (!c.hr.length) legend.append("No HR · plain route");
      else for (let z=1;z<=5;z++) legend.append(node("span","z"+z,"Z"+z));
    } else if (mode === "Pace") {
      legend.append(node("span","z2","▽ Slow"),node("span","z3","◆ Steady "+formatRate(.95*baseline)+" – "+formatRate(1.05*baseline)),
        node("span","z5","▲ Fast"));
    } else legend.append(node("span","z5","━ Route"));
    paint();
  }
  for (const name of modes) controls.append(button(name,() => switchMode(name)));
  // Place dense split markers in the nearest vacant spot, with a short leader.
  const occupied = [first,last];
  splits.forEach((s,i) => {
    if (s.end < first.t || s.end > last.t || points.some((p,k)=>k && p.gap && points[k-1].t < s.end && s.end < p.t)) return;
    const p = nearest(points,s.end);
    let pos;
    for (let r=0; r<160 && !pos; r+=10) {
      for (let j=0;j<16;j++) {
        const x = p.x + r*Math.cos(j*Math.PI/8), y = p.y + r*Math.sin(j*Math.PI/8);
        if (x>=12 && x<=308 && y>=12 && y<=178 && occupied.every(q=>Math.hypot(q.x-x,q.y-y)>=21)) {
          pos = {x,y};
          break;
        }
      }
    }
    if (!pos) return;
    occupied.push(pos);
    const marker = svg("g",{transform:"translate("+pos.x+" "+pos.y+")",role:"button",tabindex:0,
      "aria-label":"Highlight "+s.name,"data-index":i},
      svg("circle",{r:9,stroke:"var(--bg)"}),svg("text",{y:3.5,"text-anchor":"middle",fill:"var(--bg)"},String(i+1)));
    if (p.x !== pos.x) lines.before(svg("path",{d:"M"+p.x+" "+p.y+" L"+pos.x+" "+pos.y,stroke:"var(--muted)"}));
    marker.onclick = () => link.select(i);
    marker.onkeydown = e => {
      if (e.key === "Enter" || e.key === " ") { e.preventDefault(); link.select(i); }
    };
    marks.append(marker);
  });
  graph.onkeydown = e => {
    if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
    e.preventDefault();
    link.move(points[Math.max(0,Math.min(points.length-1,current+(e.key==="ArrowRight"?1:-1)))].t);
  };
  function scrub(e) {
    if (e.target.closest('[role="button"]')) return;
    const local = new DOMPoint(e.clientX,e.clientY).matrixTransform(graph.getScreenCTM().inverse());
    const distance = p => (local.x-p.x)**2 + (local.y-p.y)**2;
    link.move(points.reduce((a,b)=>distance(a)<distance(b) ? a : b).t);
  }
  graph.onpointerdown = e => {
    if (!e.target.closest('[role="button"]')) { graph.setPointerCapture(e.pointerId); scrub(e); }
  };
  graph.onpointermove = scrub;
  switchMode(mode);
  return {element:panel,paint,move};
}
`;
