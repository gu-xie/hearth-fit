import { describe, expect, it } from "vitest";
import cases from "../../../vault/contracts/analytics-v2.json";
import { isAnalyticsReport, parseSelector, type Selector } from "../analyticsReport";

function selectorFor(report: typeof cases[number]): Selector {
  const { kind } = report;
  const raw = kind === "overview" ? { kind } : kind === "workout" ? { kind, key: report.workout!.key }
    : { kind, from: "2026-12-29", through: "2026-12-31", page: 0 };
  return parseSelector(JSON.stringify(raw))!;
}

describe("analytics v2 closed wire contract", () => {
  for (const report of cases) {
    const selector = selectorFor(report);
    it("accepts the Vault " + report.kind + " fixture and rejects additions at every depth", () => {
      expect(selector).toBeDefined();
      expect(isAnalyticsReport(selector, report)).toBe(true);
      expect(parseSelector(JSON.stringify({ ...selector, path: "/export" }))).toBeUndefined();
      const copy = structuredClone(report);
      function poison(row: unknown) {
        if (!row || typeof row !== "object") return;
        if (!Array.isArray(row)) {
          Object.assign(row, { notes: "private" });
          expect(isAnalyticsReport(selector, copy)).toBe(false);
          Reflect.deleteProperty(row, "notes");
        }
        Object.values(row).forEach(poison);
      }
      poison(copy);
      for (const other of cases) if (other !== report) expect(isAnalyticsReport(selector, other)).toBe(false);
    });
  }

  it("keeps identifiers and arbitrary labels out of otherwise valid fields", () => {
    const report = cases[6];
    for (const patch of [{ sources: ["device"] }, { activity: "title" }, { split: "notes" },
      { exercises: ["notes"] }, { key: "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa" }, { activity: "running_indoor" },
      { kind: "strength" }, { has_route: false }]) {
      expect(isAnalyticsReport(selectorFor(report), { ...report, workout: { ...report.workout, ...patch } })).toBe(false);
    }
    const cardio = report.cardio!;
    for (const patch of [{ route_status: "hidden" }, { route: Array(2001).fill(cardio.route[0]) },
      { hr: Array(601).fill(cardio.hr[0]) }, { route: [{ ...cardio.route[0], lat: 91 }, cardio.route[1]] }]) {
      expect(isAnalyticsReport(selectorFor(report), { ...report, cardio: { ...cardio, ...patch } })).toBe(false);
    }
  });

  it("accepts only the two display unit enums on overview and keeps old vaults compatible", () => {
    const check = (display_units: unknown) => isAnalyticsReport({kind:"overview"}, {...cases[0],display_units});
    expect(isAnalyticsReport({kind:"overview"},cases[0])).toBe(true);
    for (const value of [{weight:"lb",distance:"km"},{weight:"kg",distance:"mi"},{weight:null,distance:null}])
      expect(check(value)).toBe(true);
    for (const value of [null,{weight:"lb"},{weight:"lb",distance:"mi",gym:"private"},
      {weight:"private",distance:"km"},{weight:"kg",distance:"private"}]) expect(check(value)).toBe(false);
  });

  it("requires exact selectors with bounded pages, dates and opaque keys", () => {
    const base = selectorFor(cases[1]);
    for (const raw of [null, [], {}, { kind: "update" }, { kind: "workout", key: "raw" },
      { ...base, from: "2026-02-29" }, { ...base, from: "2027-01-01" }, { ...base, page: -1 },
      { ...base, page: 0.5 }, { ...base, page: 1000001 }, { ...base, night: "latest" }]) {
      expect(parseSelector(JSON.stringify(raw))).toBeUndefined();
    }
  });
});
