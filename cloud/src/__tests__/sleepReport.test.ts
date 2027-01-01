import { expect, it } from "vitest";
import { isDashboardReport, isNightReport, isSleepTrends } from "../dashboardReport";
import { syntheticSleep } from "./syntheticSleep";
import { syntheticDashboard } from "./syntheticDashboard";

const { report } = syntheticDashboard();
const segment = { start_ms: 100, end_ms: 200, stage: "unspecified" };
const night = { start_ms: 100, end_ms: 200, start_zone_offset_sec: 0, end_zone_offset_sec: null, stages: [segment] };
const selected = { ...report, sleep_night: night };

it("requires an explicit selection and a single time-only sleep projection", () => {
  expect(isDashboardReport(report)).toBe(true);
  expect(isDashboardReport(selected)).toBe(false);
  expect(isNightReport(report)).toBe(false);
  expect(isNightReport({ ...report, sleep_night: null })).toBe(true);
  expect(isNightReport(selected)).toBe(true);
  for (const extra of ["source","device_id","record_id","headline","continuity","naps","totals","goal",
    "efficiency","heart_rate","hrv","respiratory_rate","oxygen_saturation","temperature","private"]) {
    for (const row of [selected, night, segment, report.days[0], report.sources, report.baselines]) {
      Object.assign(row, { [extra]: "private" });
      expect(isNightReport(selected)).toBe(false);
      Reflect.deleteProperty(row, extra);
    }
  }
  for (const bad of [{stage:"device name"}, {stage:1}, {end_ms:199}, {start_ms:101}, {end_ms:Infinity}]) {
    expect(isNightReport({...report, sleep_night:{...night, stages:[{...segment,...bad}]}})).toBe(false);
  }
  expect(isNightReport({...selected, sources:{...report.sources,sleep:["watch"]}})).toBe(false);
  expect(isNightReport({...selected, baselines:{...report.baselines,sleep:report.baselines.steps}})).toBe(false);
});

it("keeps Night, Trends and overview projections disjoint and rejects nested identifiers and vitals", () => {
  const {selected, trends} = syntheticSleep();
  const n = selected.sleep_night;
  expect(isNightReport(selected)).toBe(true);
  expect(isSleepTrends(trends)).toBe(true);
  expect(isNightReport(trends)).toBe(false);
  expect(isSleepTrends(selected)).toBe(false);
  expect(isDashboardReport(selected)).toBe(false);
  expect(isDashboardReport(trends)).toBe(false);
  for (const key of ["device_id","record_id","tz_name","heart_rate","oxygen_saturation","respiratory_rate","hrv","vitals","temperature","private"]) {
    for (const row of [selected,n,n.other_recordings[0],n.stages[0],selected.sleep_naps[0],n.comparisons,n.comparisons.core_ms]) {
      Object.assign(row,{[key]:0});
      expect(isNightReport(selected)).toBe(false);
      Reflect.deleteProperty(row,key);
    }
    Object.assign(trends.sleep_trends[0],{[key]:0});
    expect(isSleepTrends(trends)).toBe(false);
    Reflect.deleteProperty(trends.sleep_trends[0],key);
  }
  for (const field of ["source","headline"]) {
    expect(isNightReport({...selected,sleep_night:{...n,[field]:"private"}})).toBe(false);
  }
  n.comparisons.asleep_ms.count = 6;
  expect(isNightReport(selected)).toBe(false);
});
