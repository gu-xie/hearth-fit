// Test and screenshot data only. No external services or account required.
export function syntheticHistory() {
  const days = Array.from({ length: 1461 }, (_, i) => ({
    date: new Date(Date.UTC(2023, 0, 1 + i)).toISOString().slice(0, 10),
    readiness: i < 7 || i % 53 === 0 ? null : Math.round(78 + 9 * Math.sin(i / 4) + 8 * Math.sin(i * 2.1)),
    strain: 62 + 34 * Math.cos(i * 1.83) + 16 * Math.sin(i * 0.4),
    sleep: i % 41 === 0 ? null : i === 1460 ? 472 : Math.round(444 + 35 * Math.sin(i) + 26 * Math.cos(i * 1.74)),
  }));
  const lifts = [
    ["Barbell Bench Press", "Chest", "Push"], ["Shoulder Press", "Shoulders", "Push"],
    ["Triceps Extension", "Triceps", "Push"], ["Bent-Over Row", "Back", "Pull"],
    ["Dumbbell Curl", "Biceps", "Pull"], ["Crunch", "Core", "Core"],
    ["Back Squat", "Quads", "Legs"], ["Hip Thrust", "Glutes", "Legs"],
    ["Romanian Deadlift", "Hamstrings", "Legs"], ["Calf Raise", "Calves", "Legs"],
  ];
  const workouts = days.flatMap(({ date }, i) => {
    if (i % 7 === 0) return [];
    const isLift = i % 2 === 0;
    const ride = i % 5 === 0;
    const activity = isLift ? "traditional_strength" : ride ? "cycling_outdoor" : i % 9 === 0 ? "walking" : "running_outdoor";
    const pace = ride ? 129 + Math.sin(i) * 10 : activity === "walking" ? 637 : 299 + 12 * Math.cos(i) + 7 * Math.sin(i / 4);
    const distance = ride ? 42000 : 6000 + (i % 7) * 1000;
    return [{
      date, key: "wk_" + i, start: Date.parse(date), activity, kind: isLift ? "strength" : "cardio",
      duration: isLift ? 3240000 : distance * pace, distance: isLift ? null : distance,
      avg: Math.round(148 + 7 * Math.cos(i * 0.65)), peak: Math.round(178 + 11 * Math.sin(i * 1.15)),
      speed: 3600 / pace, pace, effort: 6, effort_method: "auto_hr",
    }];
  });
  const strength = workouts.filter(w => w.kind === "strength").map(({ date, key }, i) => {
    const exercises = lifts.flatMap(([exercise, muscle, group], j) => {
      if ((i + j) % 3 === 0) return [];
      const per_hand = j === 4;
      const top_load = j === 5 ? 0 : Math.round((45 + i / 17 + 4 * Math.sin(i) + 3 * Math.sin(i * 2.7)) * (per_hand ? 0.25 : 1));
      const reps = j === 5 ? 22 : 7 + i % 3;
      return [{ exercise, muscle, group, working_sets: 3, per_hand, top_load, max_reps: reps,
        volume: top_load * reps * 3 * (per_hand ? 2 : 1), e1rm: top_load * (1 + reps / 30),
        pr: (i * 3 + j) % 29 === 0 ? j === 5 ? "rep" : j % 2 ? "load" : "e1rm" : null }];
    });
    return { date, key, exercises, muscles: exercises.map(({ muscle, group, volume, working_sets }) =>
      ({ muscle, group, volume, working_sets })) };
  });
  const cardio = workouts.filter(w => w.kind === "cardio").map(w => ({
    key: w.key, date: w.date, zones: [0.08, 0.24, 0.43, 0.19, 0.06].map(v => Math.round(v * w.duration / 1000)),
    efforts: [1000, 1609.344, 5000, 10000, 20000, 40000].filter(d => d <= w.distance! && (!w.activity.startsWith("cycling") || d >= 10000))
      .map(distance => ({ distance, duration: distance / 1000 * w.pace * (0.9 + distance / w.distance! / 10) })),
  }));
  return { days, workouts, strength, cardio, vault_revision: 3, snapshot_at: Date.now() - 7200000,
    sources: ["Apple Watch", "Hearth Fit", "Garmin"] };
}
