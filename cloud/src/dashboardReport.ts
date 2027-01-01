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

export const isDashboardReport = record({
  vault_revision: Number.isInteger,
  selected: v => v === null || Number.isInteger(v),
  days: v => Array.isArray(v) && v.length === 90 && days(v),
  sources: record({ readiness: labels, sleep: labels, resting: labels, strain: labels, steps: labels }),
  baselines: record({
    readiness: baseline, sleep: baseline, resting: baseline, strain: baseline, steps: baseline,
    hrv: list(record({ series: Number.isInteger, median: optionalNumber, days_needed: Number.isInteger })),
  }),
  workouts: list(record({
    activity: label, start: Number.isFinite, duration: Number.isFinite,
    sources: labels, possible_duplicate: v => typeof v === "boolean",
    distance: optionalNumber, energy: optionalNumber, avg: optionalNumber,
    peak: optionalNumber, gain: optionalNumber,
  })),
});
