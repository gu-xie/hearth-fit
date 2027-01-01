// Synthetic data for local checks only. Never imported by the account script.
export function fixtures(count = 1095) {
  const workouts = Array.from({ length: count }, (_, i) => {
    const start = Date.UTC(2026,11,31-i,14,43);
    const k = i%8, strength = k===0 || k===5;
    const ride = k===3 || k===4;
    const km = strength ? null : [0,8.4,7.4,18.6,24.8,0,.35,4.2][k];
    const duration = [3300,2486,2205,2220,2940,2760,240,2460][k]*1000;
    return {
      key:"wk_"+(count-i), start,date:new Date(start).toISOString().slice(0,10),
      activity:["strength_training","run","run","indoor_ride","ride","strength_training","walk","walk"][k],
      kind:strength?"strength":"cardio",duration,distance:km && km*1000,
      sources:strength?["Hearth Fit"]:k===3?["Peloton"]:["Garmin","Apple Health"],
      possible_duplicate:i%11===2,energy:602,avg:k===7?null:strength?131:152,peak:k===7?null:173,
      gain:strength?null:76,has_route:[1,2,4,7].includes(k),has_hr:k!==7,
      effort:[8,5,7,6,6,8,2,3][k],effort_method:strength?"auto_sets":k===7?"auto_no_hr":k===2?"review":"auto_hr",
      strain:strength?88:Math.round(duration/60000),split:strength?(k?"Pull":"Push"):null,
      working_sets:strength?6:null,volume:strength?3120:null,
      exercises:strength?[k?"Barbell Row":"Barbell Bench Press",k?"Dumbbell Curl":"Incline Dumbbell Press"]:[],
      pace:!ride && km?duration/1000/km:null,speed:ride?3600000*km/duration:null
    };
  });
  function readWorkout(key) {
    const w=workouts.find(row=>row.key===key), sec=w.duration/1000;
    const hr=w.has_hr?Array.from({length:121},(_,i)=>{
      const bpm=Math.round(150+12*Math.sin(i/13-1)+4*Math.cos(i*.8)+3*Math.sin(2*i));
      return {offset:Math.round(sec*i/120),bpm,zone:bpm>=151?4:3};
    }):[];
    const totals=[0,0,0,0,0];
    hr.slice(1).forEach((h,i)=>totals[h.zone-1]+=h.offset-hr[i].offset);
    const route=[];
    const dropout=w.possible_duplicate;
    if (w.has_route) {
      for (let i=0;i<=300;i++) {
        const f=i/300, distance=w.distance*f;
        if (distance<200 || distance>w.distance-200 || (dropout && i>95 && i<112)) continue;
        const a=f*5.9+2.1, r=1+.12*Math.sin(6*a)+.07*Math.sin(9*a+.25);
        route.push({offset:Math.round(sec*(f+.009*Math.sin(4*Math.PI*f))),distance,
          lat:.008*r*Math.sin(a),lon:.014*r*Math.cos(a)+.002*Math.sin(3*a),gap:dropout && i===112});
      }
    }
    function splitBy(m) {
      if (w.speed) m*=5;
      return Array.from({length:Math.ceil(w.distance/m)},(_,i)=>{
        const start=Math.round(i*m/w.distance*sec), end=Math.min(sec,Math.round((i+1)*m/w.distance*sec));
        return {start,end,distance:Math.min(m,w.distance-i*m),duration:end-start,avg:w.avg && w.avg+i};
      });
    }
    const exercises=w.exercises.map((exercise,i)=>({exercise,muscle:i?"shoulders":"chest",group:"push",
      per_hand:!!i,working_sets:3,volume:i?1500:1620,e1rm:i?33.33:108,top_load:i?25:90,max_reps:i?10:6,pr:i?"Load PR":null}));
    const sets=exercises.flatMap((e,i)=>[0,1,2,3].map(j=>({exercise:e.exercise,order:4*i+j+1,reps:i||!j?10:6,
      load:j?e.top_load:15,warmup:!j,logged:w.start,per_hand:e.per_hand,muscle:e.muscle,group:e.group})));
    return {workout:w,before:12,target:80,tomorrow:"Moderate cardio load · An upper/lower strength session or steady aerobic day fits well tomorrow.",
      sets,exercises,cardio:{max_hr:188,zones:totals,efforts:[],hr,pauses:dropout?[{start:560,end:590}]:[],
        splits:splitBy(1000),miles:splitBy(1609.344),route_status:w.has_route?"complete":w.distance===350?"short":"indoor",route}};
  }
  return {workouts,readWorkout};
}
