export const CHARTS_JS = `
  function svg(tag, attrs) {
    const el = document.createElementNS("http://www.w3.org/2000/svg", tag);
    for (const [k,v] of Object.entries(attrs)) el.setAttribute(k,v);
    return el;
  }
  function dot(color) {
    const icon=svg("svg",{width:10,height:10,"aria-hidden":true});
    icon.append(svg("rect",{width:10,height:10,rx:2,fill:color}));
    return icon;
  }
  // One tab stop per plot, including every day of long ranges. Values stay in
  // the readout even when the plot is too dense to draw individual dots.
  function inspect(plot, label, points, readout, describe, activate, locate, highlight, range) {
    let cursor = points.length-1, anchor;
    plot.tabIndex=0;
    plot.setAttribute("role","slider");
    plot.setAttribute("aria-label",label);
    plot.setAttribute("aria-description","Use the arrow keys to inspect and Enter to open the selection.");
    plot.setAttribute("aria-valuemin","1");
    plot.setAttribute("aria-valuemax",String(points.length));
    readout.setAttribute("aria-live","polite");
    function move(i) {
      cursor = Math.max(0,Math.min(points.length-1,i));
      const text = describe(points[cursor]);
      plot.setAttribute("aria-valuenow",String(cursor+1));
      plot.setAttribute("aria-valuetext",text);
      readout.textContent=text;
      highlight(cursor,anchor);
    }
    move(cursor);
    plot.onkeydown = e => {
      const step = {ArrowLeft:-1,ArrowRight:1,ArrowDown:-1,ArrowUp:1,Home:-points.length,End:points.length}[e.key];
      if (typeof step==="number") move(cursor+step);
      else if (e.key==="Enter" || e.key===" ") activate(points[cursor]);
      else return;
      e.preventDefault();
    };
    plot.addEventListener("pointerdown", e => {
      if (!e.isPrimary || e.button!==0) return;
      plot.setPointerCapture(e.pointerId);
      anchor=locate(e);
      move(anchor);
    });
    plot.addEventListener("pointermove", e => { if(e.isPrimary) move(locate(e)); });
    plot.addEventListener("pointercancel", () => {anchor=undefined; move(cursor);});
    plot.addEventListener("pointerup", e => {
      if (!e.isPrimary || anchor==null) return;
      const start=anchor;
      anchor=undefined;
      move(locate(e));
      if(range && start!==cursor) range(points[Math.min(start,cursor)].date,points[Math.max(start,cursor)].end || points[Math.max(start,cursor)].date);
      else activate(points[cursor]);
    });
  }
  function chart(panel, rows, series, a, opts={}) {
    const label=[...panel.querySelectorAll("h3")].at(-1).textContent;
    const {bars,scatter,invert,unit="",format=num,legend=true} = opts;
    const values=rows.flatMap(p=>bars ? [total(p.values)] : p.values).filter(Number.isFinite);
    if (!values.length) {
      panel.append(div("hv-empty",opts.empty || "No readings in this range."));
      return;
    }
    const lo=opts.lo ?? (bars?0:Math.floor(Math.min(...values)));
    const high=Math.max(lo+1,Math.ceil(Math.max(...values)));
    const step=10**Math.floor(Math.log10(high));
    const hi=opts.hi ?? (bars?Math.ceil(high/step)*step:high);
    const width=800, height=180, n=rows.length;
    const maxX=scatter ? Math.max(1,...rows.map(p=>p.x)) : n;
    const x=i=>scatter ? rows[i].x*width/maxX : bars || n===1 ? (i+0.5)*width/n : i*width/(n-1);
    const y=v=>height*(invert?(v-lo):(hi-v))/(hi-lo);
    const plot=div("hv-plot"), axis=div("hv-axis"), ticks=div("hv-ticks");
    const drawing=svg("svg",{viewBox:"0 0 800 180",preserveAspectRatio:"none","aria-hidden":true});
    const line=(d,color,attrs={})=>drawing.append(svg("path",{d,stroke:color,fill:"none","stroke-width":2,"vector-effect":"non-scaling-stroke",...attrs}));
    for(let i=0;i<=4;i++) {
      const v=(invert ? lo : hi)+(invert?1:-1)*(hi-lo)*i/4;
      axis.append(node("span","",opts.tick ? opts.tick(v) : hi>=10000 && v>0 ? num(v/1000)+"k" : format(v)));
      line("M0 "+i*45+"h800","var(--border)",{"stroke-width":1});
    }
    const tickCount=Math.min(5,scatter?5:n);
    for(let i=0;i<tickCount;i++) {
      const f=tickCount===1?0:i/(tickCount-1);
      const d=rows[Math.round(f*(n-1))].date;
      const long=Date.parse(rows.at(-1).date)-Date.parse(rows[0].date)>365*day;
      ticks.append(node("span","",scatter ? num(f*maxX) : long ? d.slice(0,7) : short.format(Date.parse(d))));
    }
    if (legend) panel.append(div("hv-legend",...series.map(([name,color,dash])=>
      node("span","",dot(color),name+(dash?" · dashed":"")))));
    if (bars) {
      const w=width/n*0.7;
      rows.forEach((p,i)=>{
        let sum=0;
        p.values.forEach((v,j)=>{
          if (!(v>0)) return;
          const base=y(sum);
          sum+=v;
          drawing.append(svg("rect",{x:x(i)-w/2,y:y(sum),width:w,height:base-y(sum),rx:Math.min(2,w/5),
            fill:series[j][1],stroke:"var(--surface)","stroke-width":0.4}));
        });
      });
    } else {
      if (opts.band) {
        rows.forEach((p,i)=>{
          if(p.base==null) return;
          const top=y(Math.min(100,p.base+8));
          const left=i===0?0:(x(i-1)+x(i))/2;
          const right=i===n-1?width:(x(i)+x(i+1))/2;
          drawing.append(svg("rect",{x:left,y:top,width:right-left,
            height:y(Math.max(0,p.base-8))-top,fill:accent,opacity:0.14}));
        });
      }
      series.forEach(([,color,dash],j)=>{
        let path="", connected=false;
        rows.forEach((p,i)=>{
          const v=p.values[j];
          if(!Number.isFinite(v)) {connected=false;return;}
          path+=(connected?"L":"M")+x(i).toFixed(2)+" "+y(v).toFixed(2);
          if (scatter || n<60 || (!connected && rows[i+1]?.values[j]==null))
            drawing.append(svg("circle",{cx:x(i),cy:y(v),r:0.25,stroke:color,
              "stroke-width":scatter?5:3,"vector-effect":"non-scaling-stroke",fill:color,opacity:scatter?0.63:1}));
          connected=true;
        });
        if(!scatter) line(path,color,dash?{"stroke-dasharray":"5 4"}:{});
      });
    }
    const mark=svg("rect",{height,fill:accent,opacity:0.13});
    const guide=svg("line",{y1:0,y2:height,stroke:muted,"stroke-dasharray":"3 4"});
    drawing.append(mark,guide);
    plot.append(drawing);
    const readout=div("hv-reading");
    const locate=e=>{
      const r=plot.getBoundingClientRect();
      const f=Math.max(0,Math.min(1,(e.clientX-r.left)/r.width));
      if(!scatter) return Math.min(n-1,bars ? Math.floor(f*n) : Math.round(f*(n-1)));
      let best=Infinity,index=0;
      rows.forEach((p,i)=>{
        const distance=Math.hypot((x(i)/width-f)*r.width,y(p.values[0])/height*r.height-(e.clientY-r.top));
        if(distance<best) {best=distance;index=i;}
      });
      return index;
    };
    const describe=p=>[p.date+(p.end?" – "+p.end:""),bars && total(p.values)!=null && (series.length>1 || total(p.values)===0)?"Total "+format(total(p.values))+unit:null,scatter?"Prior strain "+p.x:null,
      ...series.map(([name],i)=>bars && (p.values[i]===0 || p.values[i]==null && series.length>1)?null:name+" "+(p.values[i]==null?"—":format(p.values[i])+unit))].filter(Boolean).join(" · ");
    inspect(plot,label,rows,readout,describe,p=>p.key ? a.workout(p.key) : p.end ? a.range(p.date,p.end) : a.day(p.date),
      locate,(i,start=i)=>{
        guide.setAttribute("x1",x(i));
        guide.setAttribute("x2",x(i));
        mark.setAttribute("x",Math.min(x(start),x(i))-(bars?width/(2*n):0));
        mark.setAttribute("width",scatter?0:Math.abs(x(start)-x(i))+(bars?width/n:0));
      },scatter?null:a.range);
    panel.append(div("hv-chart",axis,plot,ticks),readout);
  }
`;
