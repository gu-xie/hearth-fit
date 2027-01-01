// Entirely synthetic. No account, record or hardware identifiers.
export function syntheticDashboard() {
  const baseline = (median: number) => ({ median, days_needed:0, days_count:28, min_days:7 });
  const end = Date.UTC(2026, 9, 15, 14);
  const days = Array.from({ length: 90 }, (_,i) => {
    const date = new Date(end - (89-i)*86400000).toISOString().slice(0,10);
    const wave = Math.sin(i*2.2) + Math.sin(i*.45);
    return {
      date,
      readiness: i === 89 ? 84 : Math.round(77+wave*9),
      sleep: Math.round(458 + wave*22),
      strain: Math.round(62 + 29*Math.cos(i*2.4) + 12*Math.sin(i)),
      hrv: [
        {series:0,method:"sdnn",source:"Apple Watch",value:Math.round(53+wave*7)},
        {series:1,method:"rmssd",source:"Pixel Watch",value:Math.round(68+Math.cos(i*.95)*9)},
      ],
      resting:Math.round(56 - wave*3),
      steps:Math.round(8320 + 3200*Math.cos(i) + 948*Math.sin(i*4)),
    };
  });
  const workouts = ["running_outdoor","traditional_strength","cycling_indoor","walking","running_indoor","hiking"]
    .map((activity,i) => ({
      activity,start:end-86400000*i,duration: [2465,3192,1500,2583,1800,3625][i]*1000,
      distance:i===1 ? null : 7240,energy:424,avg:146,peak:172,gain:i===0 ? 62 : null,
      sources:[i%2 ? "Health Connect" : "Apple Watch"],possible_duplicate:false,
    }));
  return {state:"online",name:"Mac vault",report:{
    days,workouts,vault_revision:51,selected:0,
    sources:{readiness:["Apple Watch"],sleep:["Apple Watch"],resting:["Apple Watch"],steps:["Health Connect"],strain:["Apple Watch","Health Connect"]},
    baselines:{
      readiness:baseline(77),sleep:baseline(456),resting:baseline(56),steps:baseline(8100),strain:baseline(61),
      hrv:[{series:0,days_needed:0,median:53},{series:1,days_needed:0,median:68}],
    },
  }};
}
