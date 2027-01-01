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
const days = list(record({
  ...metrics,
  date: v => typeof v === "string" && /^\d{4}-\d{2}-\d{2}$/.test(v),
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
    activity: label, start: Number.isFinite, duration: Number.isFinite,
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
const night = record({
  start_ms: Number.isSafeInteger, end_ms: Number.isSafeInteger,
  start_zone_offset_sec: offset, end_zone_offset_sec: offset, stages: list(stage),
});
const sleepNight: Check = value => {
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

export const isDashboardReport = record(overview);
export const isNightReport = record({ ...overview, sleep_night: sleepNight });
