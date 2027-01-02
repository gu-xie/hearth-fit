export const RECOVERY_JS = `
  function recovery(page,m,s,a) {
    const history=[...m.days].sort(byDate);
    const rows=history.filter(d=>inRange(d,s));
    const lookup=new Map(history.map(d=>[d.date,d]));
    const previous=(p,i)=>lookup.get(dateOf(Date.parse(p.date)-i*day));
    const strain=d=>m.canonical || d.strain==null ? d.strain : Math.round(d.strain);
    page.append(head("Recovery & Sleep · Side by Side",s.from+" – "+s.to+" · "+rows.length+" days",
      button((s.scatter?"Hide":"Show")+" Prior-Day Strain Scatter",()=>a.change({scatter:!s.scatter}),!!s.scatter)),
      node("aside","hv-info","Shown side by side. This does not show cause."));
    if(s.scatter) {
      const pairs=[];
      for(const d of rows) {
        const prior=previous(d,1);
        if(prior?.strain!=null && inRange(prior,s) && d.readiness!=null)
          pairs.push({date:d.date,x:strain(prior),values:[d.readiness]});
      }
      const scatter=card("Prior-Day Strain vs. Next-Morning Readiness",pairs.length+(pairs.length===1?" paired day":" paired days")+" · Horizontal axis shows prior-day strain");
      chart(scatter,pairs,[["Readiness",accent]],a,{scatter:true,lo:0,hi:100});
      page.append(scatter);
    }
    const readiness=card("Daily Readiness (0–100)","Shading shows ±8 points around the prior 28-day median · Minimum 7 readings");
    chart(readiness,rows.map(d=>{
      const prior=Array.from({length:28},(_,i)=>previous(d,i+1)?.readiness).filter(Number.isFinite);
      return {date:d.date,values:[d.readiness],base:prior.length>=7?median(prior):null};
    }),[["Readiness",green]],a,{lo:0,hi:100,band:true});
    const load=card("Daily Strain","Active minutes × effort / 5, plus steps / 1,000");
    chart(load,rows.map(d=>({date:d.date,values:[strain(d)]})),[["Strain",accent]],a,{lo:0,tick:v=>num(Math.round(v))});
    const sleep=card("Nightly Sleep Duration","Main sleep only · hours and minutes");
    chart(sleep,rows.map(d=>({date:d.date,values:[d.sleep>0?d.sleep:null]})),[["Sleep","var(--hv-3)"]],a,
      {lo:0,format:duration,tick:clock});
    page.append(readiness,load,sleep);
  }
`;
