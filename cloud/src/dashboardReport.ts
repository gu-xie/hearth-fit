import { isWorkoutActivity } from "./analyticsReport";
// Guard the browser boundary against an accidental full-feed response or new
// private fields in a future Mac build. Keep in sync with dashboard.rs.
type Check = (value: unknown) => boolean;
function record(fields: Record<string, Check>): Check {
  const keys = Object.keys(fields);
  return value => {
    if (!value || typeof value !== "object" || Array.isArray(value)) return false;
    const row = value as Record<string, unknown>;
    return Object.keys(row).length === keys.length && keys.every(k => fields[k](row[k]));
  };
}
function list(check: Check): Check {
  return value => Array.isArray(value) && value.every(check);
}
const label: Check = v => typeof v === "string";
const labels = list(label);
const optionalNumber: Check = v => v === null || Number.isFinite(v);
const baseline = record({
  median: optionalNumber, days_needed: Number.isInteger,
  days_count: Number.isInteger, min_days: Number.isInteger,
});
const metrics = {
  readiness: optionalNumber, sleep: optionalNumber, strain: optionalNumber,
  resting: optionalNumber, steps: optionalNumber,
};
const date: Check = v => typeof v === "string" && /^\d{4}-\d{2}-\d{2}$/.test(v);
const days = list(record({
  ...metrics,
  date,
  hrv: list(record({ series: Number.isInteger, method: label, source: label, value: Number.isFinite })),
}));

const overview = {
  vault_revision: Number.isInteger,
  selected: (v: unknown) => v === null || Number.isInteger(v),
  days: (v: unknown) => Array.isArray(v) && v.length === 90 && days(v),
  sources: record({ readiness: labels, resting: labels, strain: labels, steps: labels }),
  baselines: record({
    readiness: baseline, resting: baseline, strain: baseline, steps: baseline,
    hrv: list(record({ series: Number.isInteger, median: optionalNumber, days_needed: Number.isInteger })),
  }),
  workouts: list(record({
    activity: isWorkoutActivity, start: Number.isFinite, duration: Number.isFinite,
    sources: labels, possible_duplicate: v => typeof v === "boolean",
    distance: optionalNumber, energy: optionalNumber, avg: optionalNumber,
    peak: optionalNumber, gain: optionalNumber,
  })),
};

const offset: Check = v => v === null || (typeof v === "number" && Number.isInteger(v) && Math.abs(v) <= 18 * 3600);
const stage = record({
  start_ms: Number.isSafeInteger, end_ms: Number.isSafeInteger,
  stage: v => typeof v === "string" && ["awake","rem","core","deep","unspecified","unknown"].includes(v),
});
const interval = {
  start_ms: Number.isSafeInteger, end_ms: Number.isSafeInteger,
  start_zone_offset_sec: offset, end_zone_offset_sec: offset,
};
function selectedNight(extra: Record<string, Check>): Check {
  const night = record({ ...interval, stages: list(stage), ...extra });
  return value => {
    if (value === null) return true;
    if (!night(value)) return false;
    const row = value as { start_ms: number; end_ms: number; stages: { start_ms: number; end_ms: number }[] };
    let last = row.start_ms;
    for (const s of row.stages) {
      if (s.start_ms !== last || s.end_ms <= s.start_ms) return false;
      last = s.end_ms;
    }
    return last === row.end_ms && row.end_ms > row.start_ms;
  };
}

const bool: Check = v => typeof v === "boolean";
const nonnegative: Check = v => typeof v === "number" && Number.isSafeInteger(v) && v >= 0;
const goal: Check = v => typeof v === "number" && v >= 360 && v <= 600;
const source: Check = v => typeof v === "string" &&
  ["Apple Watch", "iPhone", "Apple Health", "Android wearable", "Health Connect"].includes(v);
const headline: Check = v => typeof v === "string" &&
  /^(?:Estimated sleep: \d{1,2}h [0-5]?\dm|Sleep goal met|Close to your sleep goal|(?:Short|Solid) sleep(?: with (?:several awakenings|a long (?:morning |night )?pause))?)$/.test(v);
const recording = record({
  source, asleep_ms: nonnegative,
  selection_reason: v => typeof v === "string" &&
    ["Recorded sleep stages", "More recorded time asleep", "Recording priority tie-break"].includes(v),
});
const nap = record({ ...interval, asleep_ms: nonnegative, split_gap_ms: v => v === null || nonnegative(v) });
const stats = record({ count: nonnegative, mean: optionalNumber, p25: optionalNumber, p75: optionalNumber });
const comparison: Check = v => {
  if (!stats(v)) return false;
  const { count, mean, p25, p75 } = v as {count:number; mean:number|null; p25:number|null; p75:number|null};
  return count <= 30 && [mean,p25,p75].every(n => count < 7 ? n === null : Number.isFinite(n));
};
const detail = selectedNight({
  source, headline, other_recordings: list(recording), partial: bool, different_source_majority: bool,
  asleep_ms: nonnegative, in_bed_ms: v => v === null || nonnegative(v),
  awakenings: v => v === null || nonnegative(v), continuity_percent: optionalNumber,
  comparisons: record({
    asleep_ms: comparison, awake_ms: comparison, core_ms: comparison, deep_ms: comparison,
    rem_ms: comparison, unspecified_ms: comparison, awakenings: comparison,
    continuity_percent: comparison, efficiency_percent: comparison,
  }),
});
const legacy = record({ ...overview, sleep_night: selectedNight({}) });
const selected = record({
  ...overview, sleep_date: date, sleep_night: detail, sleep_goal_minutes: goal, sleep_naps: list(nap),
});
const minute: Check = v => typeof v === "number" && nonnegative(v) && v < 1440;
const schedule = record({ onset: minute, wake: minute, source, headline, zone_changed: bool, nap_ms: nonnegative });
const noNight = record({ nap_ms: nonnegative });

export const isDashboardReport = record(overview);
export const isNightReport: Check = value => legacy(value) || selected(value);
export const isSleepTrends = record({
  ...overview, sleep_goal_minutes: goal,
  sleep_trends: v => Array.isArray(v) && v.length === 90 && v.every(row => schedule(row) || noNight(row)),
});

// 0.2.1 included sleep labels (also mixed into readiness) and a sleep
// baseline. Drop those fields before applying today's closed allowlist.
export function projectLegacyOverview(value: unknown): Record<string, unknown> | undefined {
  if (!value || typeof value !== "object") return;
  const report = value as Record<string, unknown>;
  const sources = report.sources as Record<string, unknown> | undefined;
  const baselines = report.baselines as Record<string, unknown> | undefined;
  if (!sources || !baselines || !labels(sources.sleep) || !labels(sources.readiness) || !baseline(baselines.sleep)) return;
  const { sleep: _labels, ...safeSources } = sources;
  const { sleep: _baseline, ...safeBaselines } = baselines;
  const safe = { ...report, sources: { ...safeSources, readiness: [] }, baselines: safeBaselines };
  return isDashboardReport(safe) ? safe : undefined;
}

// Older Vaults put hardware identifiers inside otherwise valid display
// labels. Normalize only after checking the entire legacy response shape.
const knownLabels = new Set(["Apple Watch", "iPhone", "Apple Health", "Android wearable", "Health Connect",
  "Hearth Fit", "Pixel Watch", "Wearable", "Phone", "Health", "Daily estimate"]);
export function redactLegacyLabels(value: unknown): unknown {
  const report = value as {
    sources: Record<string, string[]>;
    workouts: { sources: string[] }[];
    days: { hrv: { source: string; method: string }[] }[];
  };
  const safe = (name: string) => knownLabels.has(name) ? name : "Health";
  for (const key of Object.keys(report.sources)) report.sources[key] = report.sources[key].map(safe);
  for (const workout of report.workouts) workout.sources = workout.sources.map(safe);
  for (const day of report.days) {
    for (const h of day.hrv) {
      h.source = safe(h.source);
      if (h.method !== "sdnn" && h.method !== "rmssd") h.method = "other";
    }
  }
  return report;
}
