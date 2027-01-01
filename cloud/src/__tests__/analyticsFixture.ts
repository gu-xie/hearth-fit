// Synthetic relay responses for browser QA. No network, personal data or account state.
import samples from "../../../vault/contracts/analytics-v2.json";
import type { Selector } from "../analyticsReport";
import { syntheticSleep } from "./syntheticSleep";

type Week = NonNullable<typeof samples[number]["weeks"]>[number];
const dayMs = 86_400_000;
const iso = (ms: number) => new Date(ms).toISOString().slice(0, 10);
const programs = [
  [["Bench press","Chest",65],["Dumbbell shoulder press","Shoulders",20],["Cable triceps pushdown","Triceps",25]],
  [["Barbell row","Back",55],["Dumbbell curl","Biceps",15],["Cable face pull","Shoulders",20]],
  [["Back squat","Quads",90],["Barbell hip thrust","Glutes",70],["Seated leg curl","Hamstrings",40],["Calf raise","Calves",30]],
] as const;

export function analyticsFixture() {
  const { selected, trends } = syntheticSleep();
  const through = selected.sleep_date, end = Date.parse(through);
  const meta = { snapshot_at:Date.now(), vault_revision:81 };
  const run = samples[6].workout!, lift = samples[7].workout!;
  const days = Array.from({ length:400 }, (_,i) => {
    const age = 399-i, date = iso(end-age*dayMs);
    const wave = Math.sin(i*.84)+Math.sin(i*.24);
    const rest = age%5===4, lifting = age%5===1 || age%5===3;
    const effort = lifting ? 6+i%3 : 4+i%4;
    const minutes = lifting ? 46+i%13 : 38+i%17;
    const steps = Math.round(8500+2300*wave);
    const strength = lifting ? minutes*effort/5 : 0;
    const cardio = rest || lifting ? 0 : minutes*effort/5;
    return { date, kind:rest?"rest":lifting?"strength":"cardio", strength, cardio,
      readiness:age ? Math.round(78+wave*8) : 84,
      resting:Math.round(56-wave*3), steps, strain:strength+cardio+steps/1000,
      sleep:age<90 ? selected.days[89-age].sleep : Math.round(445+wave*32),
      hrv:[{series:0,method:"sdnn",source:"Wearable",value:Math.round(56+wave*9)},
        {series:1,method:"rmssd",source:"Phone",value:Math.round(65+9*Math.cos(i))}],
      tomorrow:lifting?"cardio":"strength" };
  });
  const sessions = days.flatMap((d,i)=>{
    if (d.kind==="rest") return [];
    const age=399-i, lifting=d.kind==="strength", today=age===0;
    const key=today?run.key:age===1?lift.key:"wk_"+i.toString(16).padStart(32,"0");
    const start=Date.parse(d.date)+(14+i%4)*3600000;
    const effort=lifting?6+i%3:4+i%4, duration=Math.round((d.strength+d.cardio)*5/effort*60000);
    const groupIndex=Math.floor(age/2)%3, group=["Push","Pull","Legs"][groupIndex];
    const exercises=lifting?programs[groupIndex].map(([exercise,muscle,base],n)=>{
      const per_hand=exercise.startsWith("Dumbbell"), top_load=base+2.5*Math.floor(i/90);
      const max_reps=6+i%5, working_sets=3;
      return { exercise,muscle,group,per_hand,top_load,max_reps,working_sets,
        volume:working_sets*top_load*max_reps*(per_hand?2:1), e1rm:top_load*(1+max_reps/30),
        pr:n===0 && (age===1 || i%7===0)?"load":null };
    }):[];
    const muscles=exercises.map(({muscle,group,volume,working_sets})=>({muscle,group,volume,working_sets}));
    const ride=!today && i%7===0, walk=!today && !ride && i%6===0;
    const distance=today?8400:Math.round(duration/(ride?155:walk?625:312+Math.sin(i)*28));
    const zones=lifting?[0,0,0,0,0]:[.08,.16,.4,.3,.06].map(v=>v*duration/1000);
    const efforts=lifting?[]:[1000,1609.344,5000,10000,21097.5].filter(m=>m<=distance)
      .map(m=>({distance:m,duration:duration/1000*m/distance*.98}));
    const workout={...(lifting?lift:run), date:d.date, start, duration, key, effort,
      activity:lifting?lift.activity:ride?"cycling_outdoor":walk?"walking":run.activity,
      effort_method:lifting?"auto_sets":"auto_hr", strain:d.strength+d.cardio, energy:300+i%240,
      possible_duplicate:age%31===5, has_route:today, gain:lifting?null:32+i%60,
      avg:lifting?null:137+i%20, peak:lifting?null:166+i%15, distance:lifting?null:distance,
      pace:lifting?null:duration/distance, speed:lifting?null:3600*distance/duration,
      split:lifting?group:null, exercises:exercises.map(e=>e.exercise),
      working_sets:lifting?3*exercises.length:null, volume:lifting?muscles.reduce((sum,m)=>sum+m.volume,0):null };
    return [{workout,exercises,muscles,zones,efforts}];
  }).reverse();
  const workouts=sessions.map(s=>s.workout);
  function detail(key:string) {
    const session=sessions.find(s=>s.workout.key===key);
    if (!session) throw new Error("Unknown synthetic workout");
    const {workout,exercises,zones,efforts}=session;
    const sets=exercises.flatMap((e,n)=>[0,1,2,3].map(j=>({
      exercise:e.exercise,muscle:e.muscle,group:e.group,per_hand:e.per_hand,order:4*n+j,
      warmup:j===0,reps:j?e.max_reps:5,load:j?e.top_load:e.top_load/2,logged:workout.start+(4*n+j)*180000,
    })));
    const sec=workout.duration/1000, meters=workout.distance??0;
    const hr=workout.has_hr?Array.from({length:241},(_,i)=>{
      const bpm=Math.round(150+14*Math.sin(i*.1)+6*Math.sin(i*.53)-40*Math.exp(-i/20));
      return {offset:Math.round(sec*i/240),bpm,zone:Math.max(1,Math.min(5,Math.floor(bpm/19)-4))};
    }):[];
    const splits=(step:number)=>Array.from({length:Math.ceil(meters/step)},(_,i)=>{
      const distance=Math.min(step,meters-i*step),start=sec*i*step/meters,duration=sec*distance/meters;
      return {distance,start,end:start+duration,duration,avg:146+i%13};
    });
    // A fictional loop near (0,0). Omit both endpoint neighborhoods as well
    // as the first and last 200 metres, before exposing any route points.
    const route=workout.has_route?Array.from({length:361},(_,i)=>{
      const f=i/360, a=f*2*Math.PI, r=1+.13*Math.sin(5*a)+.08*Math.cos(9*a);
      return {offset:Math.round(f*sec),distance:meters*f,lat:.008*r*Math.sin(a),
        lon:.014*r*Math.cos(a)+.002*Math.sin(3*a),gap:false};
    }).filter(p=>p.distance>200 && p.distance<meters-200 && Math.hypot(p.lat,p.lon-.014*1.08)*111000>200):[];
    const cardio={zones,efforts,hr,route,max_hr:190,pauses:[],splits:splits(1000),miles:splits(1609.344),
      route_status:route.length?"complete":meters?"none":"indoor"};
    return {...meta,kind:"workout",workout,exercises,sets,cardio,before:8,target:85,tomorrow:"strength"};
  }
  return ({analytics:r,night}:{analytics?:Selector;night?:string})=>{
    if (!r) {
      // The separate sleep protocol has vault_revision but no snapshot_at field.
      if (night==="trends") return {...trends,vault_revision:81};
      const sleep_date=night && /^\d{4}-\d\d-\d\d$/.test(night)?night:through;
      const shift=Date.parse(sleep_date)-end;
      const move=<T extends {start_ms:number;end_ms:number}>(row:T)=>({...row,start_ms:row.start_ms+shift,end_ms:row.end_ms+shift});
      return {...selected,vault_revision:81,sleep_date,sleep_naps:selected.sleep_naps.map(move),
        sleep_night:{...move(selected.sleep_night),stages:selected.sleep_night.stages.map(move)}};
    }
    const {kind}=r;
    if (kind==="overview") return {...meta,kind,from:days[0].date,through,total:workouts.length,
      days:days.slice(-90),workouts:workouts.slice(0,10),tomorrow:"strength",sleep_goal_minutes:480,
      baselines:{readiness:78,sleep:450,strain:58}};
    if (kind==="workout") return detail(r.key);
    const within=({date}:{date:string})=>date>=r.from && date<=r.through;
    const limit={daily:366,week:104,workouts:250,strength:80,cardio:250}[kind];
    const page=(rows:unknown[],field="workouts")=>({...meta,kind,total:rows.length,
      next:(r.page+1)*limit<rows.length?r.page+1:null,[field]:rows.slice(r.page*limit,(r.page+1)*limit)});
    if (kind==="daily") return page(days.filter(within),"days");
    const scope=sessions.filter(s=>within(s.workout));
    if (kind==="week") {
      const weeks=new Map<string,Week>();
      const byDate=new Map(scope.map(s=>[s.workout.date,s]));
      for (const d of days.filter(within)) {
        const date=iso(Date.parse(d.date)-new Date(d.date).getUTCDay()*dayMs);
        const w=weeks.get(date)??{date,strength:0,cardio:0,volume:0,distance:0,workouts:0,duration:0,rest:0,zones:[0,0,0,0,0]};
        w.strength+=d.strength;w.cardio+=d.cardio;
        const s=byDate.get(d.date);
        if (!s) w.rest++;
        else {
          w.workouts++;w.volume+=s.workout.volume??0;w.distance+=s.workout.distance??0;w.duration+=s.workout.duration;
          s.zones.forEach((v,i)=>w.zones[i]+=v);
        }
        weeks.set(date,w);
      }
      return page([...weeks.values()],"weeks");
    }
    if (kind==="workouts") return page(scope.map(s=>s.workout));
    return page(scope.filter(s=>s.workout.kind===kind).map(({workout:{key,date},zones,efforts,muscles,exercises})=>
      kind==="strength"?{key,date,muscles,exercises}:{key,date,zones,efforts}));
  };
}
