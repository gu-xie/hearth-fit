// Deterministic, invented vault projection. No imports from the account or device.
export function fixture() {
  const days = [], workouts = [], strength = [];
  const through = "2026-12-31", from = "2023-01-01";
  const tomorrow = { title:"Lighter aerobic or mobility day", reason:"Today’s strain (96) is above your 28-day median. A 30 min Zone 2 ride or walk balances load." };
  const end = Date.parse(through);
  for (let time=Date.parse(from);time<=end;time+=86400000) {
    const date = new Date(time).toISOString().slice(0,10);
    const i = (end-time)/86400000;
    const kind = ["strength","cardio","cardio","cardio","cardio","rest","light","mixed","rest","strength","cardio","strength","rest","cardio"][i%14];
    const missing = i%101===30 || i%101===31;
    const day = {date,kind:missing?(i%101===30?"missing":"planned"):kind,steps:missing?null:kind==="rest"?1200:i?4200+i*351%7100:12000,
      readiness:missing?null:i?67+i*23%31:91, sleep:missing?null:i?431+i*29%61:472,
      resting:missing?null:50+i%7, hrv:missing?[]:[{series:0,method:"rmssd",source:"Apple Health",value:73-i%14}],
      strength:0,cardio:0,strain:null,tomorrow:null};
    days.push(day);
    if (missing) continue;
    day.cardio = day.steps/1000;
    for (const type of ["strength","cardio"]) {
      if (kind!=="mixed" && kind!==type && !(kind==="light" && type==="cardio")) continue;
      const lift=type==="strength";
      const activity=lift?"strength":kind==="light"?"walking":i%3?"run":"ride";
      const minutes=kind==="light"?18:i?35+i*37%46:60;
      // Sample projected #93 efforts. HR sessions spent the whole time in zone 3.
      const effort=lift?7:kind==="light"?2:[0,15,35,60,90,125,160,200,250,310].filter(n=>minutes*3>=n).length;
      const strain=minutes*effort/5;
      const key="wk_"+(workouts.length+1);
      const volume=lift?7600+i*241%3800:null;
      workouts.push({key,date,activity,kind:type,start:time+(lift?9:15)*3600000,duration:minutes*60000,
        sources:[lift?"Hearth Fit":i%2?"Apple Health":"Garmin"],possible_duplicate:i%57===1,
        distance:lift?null:minutes*(activity==="walking"?80:activity==="run"?185:405),energy:minutes*8,
        avg:kind==="light"?null:142,peak:kind==="light"?null:152,gain:lift?null:20,
        has_route:!lift && i%4!==2,has_hr:kind!=="light",effort,
        effort_method:lift?"auto_sets":kind==="light"?"auto_no_hr":"auto_hr",strain,
        split:lift?i%2?"Push":"Legs":null,working_sets:lift?14:null,volume,
        exercises:lift?[i%2?"Bench press":"Squat"]:[],pace:null,speed:null});
      if (lift) strength.push({key,date,muscles:[{muscle:i%2?"chest":"quads",volume}]});
      day[type]+=strain;
    }
    day.strain=day.strength+day.cardio;
  }
  return {kind:"overview",from,through,days,workouts,strength,tomorrow,selected:0,sleep_goal_minutes:480};
}
