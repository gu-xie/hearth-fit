// This is the browser boundary. Never forward an unrecognized selector or
// permit a detail response to satisfy an index read, even for the same socket.
import { exercises } from "./analyticsExercises";

export const analyticsHeader = "X-Dashboard-Analytics";
type RangeKind = "daily" | "week" | "workouts" | "strength" | "cardio";
export type Selector = { kind: "overview" } | { kind: "workout"; key: string }
  | { kind: RangeKind; from: string; through: string; page: number };

type Check = (v: unknown) => boolean;
function record(fields: Record<string, Check>): Check {
  const keys = Object.keys(fields);
  return v => {
    if (!v || typeof v !== "object" || Array.isArray(v)) return false;
    const row = v as Record<string, unknown>;
    return Object.keys(row).length === keys.length && keys.every(k => Object.hasOwn(row, k) && fields[k](row[k]));
  };
}
const list = (check: Check, cap: number): Check => v => Array.isArray(v) && v.length <= cap && v.every(check);
const one = (...values: string[]): Check => v => typeof v === "string" && values.includes(v);
const maybe = (check: Check): Check => v => v === null || check(v);
const between = (min: number, max: number): Check => v => typeof v === "number" && v >= min && v <= max;
const natural: Check = v => Number.isSafeInteger(v) && (v as number) >= 0;
const amount = between(0, Number.MAX_SAFE_INTEGER);
const metric = maybe(amount);
const bool: Check = v => typeof v === "boolean";
const key: Check = v => typeof v === "string" && /^wk_[0-9a-f]{32}$/.test(v);
const date: Check = v => typeof v === "string" && /^\d{4}-\d{2}-\d{2}$/.test(v)
  && Number.isFinite(Date.parse(v)) && new Date(v).toISOString().slice(0, 10) === v;
const overviewRead = record({ kind: one("overview") });
const detailRead = record({ kind: one("workout"), key });
const rangeRead = record({
  kind: one("daily", "week", "workouts", "strength", "cardio"), from: date, through: date,
  page: v => natural(v) && (v as number) <= 1_000_000,
});
export function parseSelector(raw: string): Selector | undefined {
  if (raw.length > 256) return;
  try {
    const r = JSON.parse(raw);
    if (overviewRead(r) || detailRead(r) || (rangeRead(r) && r.from <= r.through)) return r;
  } catch { /* Never log browser input. */ }
}

const source = one("Apple Health", "Apple Watch", "iPhone", "Health Connect", "Android wearable", "Hearth Fit");
export const isWorkoutActivity = one("running_outdoor", "running_indoor", "cycling_outdoor", "cycling_indoor",
  "swimming_outdoor", "swimming_indoor", "walking", "hiking", "traditional_strength", "functional_strength",
  "core_training", "yoga", "pilates", "flexibility", "rowing", "elliptical", "stair_climbing", "hiit",
  "mixed_cardio", "cross_training", "dance", "other");
const tomorrow = maybe(one("strength", "rest", "cardio"));
const day = record({
  date, readiness: maybe(between(0, 100)), sleep: metric, strain: metric, resting: metric, steps: maybe(natural),
  hrv: list(record({ series: natural, method: one("sdnn", "rmssd", "other"),
    source: one("Wearable", "Phone", "Health"), value: amount }), 128),
  kind: one("strength", "cardio", "mixed", "light", "rest", "missing", "planned"),
  strength: amount, cardio: amount, tomorrow,
});
const week = record({ date, strength: amount, cardio: amount, rest: natural, workouts: natural,
  volume: amount, distance: amount, duration: amount, zones: v => zones(v) });
const exercise: Check = v => typeof v === "string" && exercises.has(v);
const split = maybe(one("Push", "Pull", "Legs", "Upper body", "Lower body", "Full body", "Fresh muscles", "Light day", "Core"));
const workoutFields: Record<string, Check> = {
  key, date, activity: isWorkoutActivity, kind: one("strength", "cardio", "other"), start: Number.isSafeInteger, duration: natural,
  sources: list(source, 6), possible_duplicate: bool, distance: metric, energy: metric, avg: metric, peak: metric,
  gain: metric, has_route: bool, has_hr: bool, effort: v => natural(v) && between(1, 10)(v),
  effort_method: one("review", "auto_hr", "auto_no_hr", "auto_sets", "default"),
  strain: amount, split, working_sets: maybe(natural), volume: metric, exercises: list(exercise, exercises.size),
  pace: metric, speed: metric,
};
const oldWorkout = record(workoutFields);
const canonicalWorkout = record({ ...workoutFields,
  hr_sources: list(one("Apple Health", "Health Connect", "Hearth Fit"), 3), hr_samples: natural,
});
const workout: Check = v => oldWorkout(v) || canonicalWorkout(v);
const muscle = one("Chest", "Shoulders", "Triceps", "Back", "Biceps", "Core", "Quads", "Glutes", "Hamstrings", "Calves", "Other");
const group = one("Push", "Pull", "Legs", "Core", "Other");
const lift = { exercise, group, muscle, per_hand: bool };
const totals = { working_sets: natural, volume: amount };
const trainingSet = record({ ...lift, order: natural, reps: natural, load: amount, warmup: bool, logged: maybe(Number.isSafeInteger) });
const progression = list(record({ ...lift, ...totals, e1rm: metric, top_load: metric, max_reps: maybe(natural),
  pr: maybe(one("e1rm", "load", "reps")) }), exercises.size);
const strength = record({ key, date, exercises: progression, muscles: list(record({ muscle, group, ...totals }), 11) });
const zones: Check = v => Array.isArray(v) && v.length === 5 && v.every(amount);
const efforts = list(record({ distance: amount, duration: amount }), 5);
const cardio = record({ key, date, zones, efforts });
const window = { start: amount, end: amount };
const splits = list(record({ ...window, distance: amount, duration: amount, avg: metric }), 1000);
const streams = record({
  max_hr: between(100, 240), zones, efforts,
  hr: list(record({ offset: amount, bpm: amount, zone: v => natural(v) && between(1, 5)(v) }), 600),
  pauses: list(record(window), 1000), splits, miles: splits,
  route_status: one("indoor", "hidden", "none", "short", "complete"),
  route: list(record({ offset: amount, lat: between(-90, 90), lon: between(-180, 180), distance: amount, gap: bool }), 2000),
});

const meta = { vault_revision: natural, snapshot_at: natural };
const page = { ...meta, next: maybe(natural), total: natural };
const overview = { ...meta, kind: one("overview"), from: date, through: date, total: natural,
    days: list(day, 90), workouts: list(workout, 10), tomorrow, sleep_goal_minutes: between(360, 600),
    baselines: record({ readiness: metric, strain: metric, sleep: metric }) };
const legacyOverview = record(overview);
const displayUnits = record({
  weight: maybe(one("lb", "kg")), distance: maybe(one("mi", "km")),
});
const unitsOverview = record({ ...overview, display_units: displayUnits });
const counts: Check = value => !!value && typeof value === "object" && !Array.isArray(value)
  && Object.entries(value).every(([k,v]) => ["apple_health","health_connect","hearth_fit"].includes(k) && natural(v));
const zone: Check = value => {
  if (typeof value !== "string" || !/^[A-Za-z][A-Za-z0-9_+/\-]*$/.test(value)) return false;
  try { new Intl.DateTimeFormat("en-US", {timeZone:value}); return true; }
  catch { return false; }
};
const canonicalOverview = record({ ...overview, display_units: displayUnits,
  canonical: record({ version: v=>v===1, reporting_time_zone: zone, source_counts: counts,
    today: record({ date, steps: maybe(natural), strain_milli: maybe(natural), readiness: maybe(between(0,100)),
      sleep: maybe(record({end_ms: Number.isSafeInteger, asleep_ms: natural})),
      message: maybe(one("No sleep recorded last night")) }),
  }),
});
const validators = {
  overview: (v: unknown) => legacyOverview(v) || unitsOverview(v) || canonicalOverview(v),
  daily: record({ ...page, kind: one("daily"), days: list(day, 366) }),
  week: record({ ...page, kind: one("week"), weeks: list(week, 104) }),
  workouts: record({ ...page, kind: one("workouts"), workouts: list(workout, 250) }),
  strength: record({ ...page, kind: one("strength"), workouts: list(strength, 80) }),
  cardio: record({ ...page, kind: one("cardio"), workouts: list(cardio, 250) }),
  workout: record({ ...meta, kind: one("workout"), workout, before: amount, target: amount, tomorrow,
    sets: list(trainingSet, 10_000), exercises: progression, cardio: streams }),
};

export function isAnalyticsReport(request: Selector, value: unknown): boolean {
  if (!validators[request.kind](value)) return false;
  if (request.kind === "workout") {
    const { workout, cardio } = value as {
      workout: { key: string; activity: string; has_route: boolean; kind: string };
      cardio: { route_status: string; route: unknown[] };
    };
    if (workout.key !== request.key) return false;
    if (cardio.route_status !== "complete") return cardio.route.length === 0;
    return workout.has_route && workout.kind === "cardio" && cardio.route.length >= 2 &&
      ["running_outdoor", "walking", "hiking", "cycling_outdoor", "swimming_outdoor"].includes(workout.activity);
  }
  if (request.kind === "overview") return true;
  const data = value as { next: number | null; workouts?: { date: string }[]; days?: { date: string }[] };
  return (data.next === null || data.next === request.page + 1)
    && (data.days ?? data.workouts ?? []).every(row => row.date >= request.from && row.date <= request.through);
}
