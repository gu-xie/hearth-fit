import { syntheticDashboard } from "./syntheticDashboard";
import shared from "../../../vault/contracts/sleep-v2-night.json";

const minute = 60_000;
const day = 1440 * minute;
export function syntheticSleep(prior = 28) {
  const data = syntheticDashboard();
  const days = data.report.days;
  days[89].sleep = 440;
  for (let i = 1; i <= 30; i++) {
    if (i > prior) Object.assign(days[89-i], {sleep:null});
  }
  // Keep the daily series and the selected baseline consistent.
  const baseline = days.slice(-31,-1).filter(d=>d.sleep);
  if (prior) baseline[0].sleep += 454*prior - baseline.reduce((sum,d)=>sum+d.sleep,0);
  const main = shared.days[0].main_sleep;
  const shift = Date.UTC(2026,9,14,23) - main.start_ms;
  const move = (t:number) => t + shift;
  function stats(mean:number, p25:number, p75:number, count=prior) {
    return count >= 7 ? {count,mean,p25,p75} : {count,mean:null,p25:null,p75:null};
  }
  const stages = main.report.timeline.map(s=>({stage:s.stage,start_ms:move(s.start_ms),end_ms:move(s.end_ms)}));
  const sleep_night = {
    start_ms:move(main.start_ms), end_ms:move(main.end_ms), stages,
    start_zone_offset_sec:0, end_zone_offset_sec:0,
    asleep_ms:main.asleep_duration_ms, in_bed_ms:main.in_bed_duration_ms,
    source:main.report.source, headline:main.report.headline, partial:false, different_source_majority:false,
    other_recordings:[{ source:"Android wearable", asleep_ms:420*minute, selection_reason:"Recorded sleep stages" }],
    continuity_percent:main.report.continuity_percent, awakenings:main.report.awakenings.length,
    comparisons:{
      asleep_ms:stats(454*minute,427*minute,472*minute),
      awake_ms:stats(27*minute,21*minute,33*minute), awakenings:stats(1,1,1),
      continuity_percent:stats(94,93,96), efficiency_percent:stats(88,87,90),
      rem_ms:stats(114*minute,100*minute,129*minute), core_ms:stats(264*minute,210*minute,280*minute),
      deep_ms:stats(75*minute,60*minute,90*minute), unspecified_ms:stats(0,0,0,0),
    },
  };
  const nap = { start_ms:sleep_night.end_ms+day/3,end_ms:sleep_night.end_ms+day/3+32*minute,
    asleep_ms:32*minute,start_zone_offset_sec:0,end_zone_offset_sec:0,split_gap_ms:null };
  const selected = { ...data.report, sleep_night, sleep_date:days[89].date, sleep_goal_minutes:480, sleep_naps:[nap] };
  const trends = { ...data.report, sleep_goal_minutes:480, sleep_trends:days.map((d,i) => d.sleep ? {
    onset:i===89 ? 1380 : 1380+i%19, wake:i===89 ? 430 : 430+i%33, zone_changed:i===78, source:sleep_night.source,
    headline:i===89 ? sleep_night.headline : "Solid sleep", nap_ms:i===89 || i%4===0 ? 32*minute : 0,
  } : {nap_ms:0}) };
  return { data, selected, trends };
}
