// Both account views embed these helpers inside their own scope. See
// vault/contracts/today-last-night.json. Historical navigation stays independent.
export const TODAY_SLEEP_JS = String.raw`
const noLastNight = "No sleep recorded last night";
function wakeDate(ms = Date.now(), timeZone) {
  const format = new Intl.DateTimeFormat("en-US",{timeZone, year:"numeric", month:"2-digit", day:"2-digit"});
  const parts = Object.fromEntries(format.formatToParts(ms).map(({type,value})=>[type,value]));
  return [parts.year,parts.month,parts.day].join("-");
}
function lastNight(mains, goal, now = Date.now(), timeZone) {
  const day = wakeDate(now,timeZone);
  const watch = s => ["Apple Watch","Pixel Watch","Android watch"].includes(s.source);
  const stages = s => s.detailed ?? !!s.stages?.some(t => ["core","deep","rem"].includes(t.stage));
  const night = mains.filter(s => s && s.asleep_ms > 0 && s.start_ms < s.end_ms &&
      s.end_ms <= now && now - s.end_ms <= 36*3600000 && wakeDate(s.end_ms,timeZone) === day)
    .sort((a,b) => Number(stages(b))-Number(stages(a)) || b.asleep_ms-a.asleep_ms ||
      Number(watch(b))-Number(watch(a)) || a.start_ms-b.start_ms || a.end_ms-b.end_ms ||
      (a.source < b.source ? -1 : a.source > b.source ? 1 : 0))[0];
  if (!night) return null;
  const clock = new Intl.DateTimeFormat("en-GB",{timeZone,hour:"2-digit",minute:"2-digit",hourCycle:"h23"});
  const [h,m] = clock.format(night.end_ms).split(":").map(Number);
  const wake = h*60+m;
  return {night,wake,bedtime:(wake-goal+1440)%1440};
}
// Vault's daily projection includes only completed main sleep, already resolved
// across sources. It omits timestamps and stages. A current local wake date
// bounds age even across a 25-hour day. Never use the report's through date as now.
function overnightDay(report, now = Date.now()) {
  const date = wakeDate(now);
  const day = report.days.find(d=>d.date===date);
  if (!(day?.sleep > 0)) return null;
  if (report.sleep_date === date && !lastNight([report.sleep_night],report.sleep_goal_minutes,now)) return null;
  return day;
}
function watchWakeDate(refresh, signal, timeZone) {
  let date = wakeDate(Date.now(),timeZone), timer;
  function check() {
    clearTimeout(timer);
    const now = Date.now();
    const current = wakeDate(now,timeZone);
    // Locate the next civil date, even when the vault and this browser
    // are on opposite sides of a DST change. No refresh before then.
    let next = new Date(now).setHours(24,0,0,0);
    if (timeZone) {
      let lo = now;
      next = now + 36*3600000;
      while (next-lo>1) {
        const mid = Math.floor((lo+next)/2);
        if (wakeDate(mid,timeZone)===current) lo=mid;
        else next=mid;
      }
    }
    timer = setTimeout(check,next-now);
    if (current !== date) {
      date = current;
      refresh();
    }
  }
  check();
  document.addEventListener("visibilitychange",check,{signal});
  signal.addEventListener("abort",()=>clearTimeout(timer),{once:true});
}
`;
