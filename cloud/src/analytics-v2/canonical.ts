// Consume the vault's reporting dates as civil dates. Arithmetic here selects
// ranges only. Never re-bucket history using the browser's current UTC offset.
export const CANONICAL_JS = String.raw`
function calendarStart(today, days) {
  if (days===Infinity) return "";
  const d=new Date(today+"T00:00:00Z");
  if (days==="year") {
    const month=d.getUTCMonth();
    d.setUTCFullYear(d.getUTCFullYear()-1);
    if (d.getUTCMonth()!==month) d.setUTCDate(0);
    d.setUTCDate(d.getUTCDate()+1);
  } else d.setUTCDate(d.getUTCDate()+1-days);
  return d.toISOString().slice(0,10);
}
function connectedSources(counts) {
  const labels={apple_health:"Apple Health",health_connect:"Health Connect",hearth_fit:"Hearth Fit"};
  return Object.keys(labels).filter(k=>Object.hasOwn(counts,k))
    .map(k=>labels[k]+" "+counts[k].toLocaleString("en-US"));
}
`;
export const TODAY_READINGS_JS = String.raw`
function todayReadings(report,now=Date.now()) {
  const {today,reporting_time_zone:zone}=report.canonical;
  const end=today.sleep?.end_ms;
  const current=wakeDate(now,zone)===today.date;
  const valid=current && Number.isSafeInteger(end) && wakeDate(end,zone)===today.date &&
    end<=now && now-end<=129600000;
  return {
    steps:current ? today.steps : null,
    strain:current && today.strain_milli!==null ? today.strain_milli/1000 : null,
    readiness:valid ? today.readiness : null,
    sleep:valid ? today.sleep.asleep_ms/60000 : null,
    message:valid ? null : "No sleep recorded last night"
  };
}
`;
