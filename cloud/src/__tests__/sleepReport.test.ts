import { expect, it } from "vitest";
import { isDashboardReport, isNightReport } from "../dashboardReport";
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
