import { expect, it } from "vitest";
import vectors from "../../../vault/contracts/today-last-night.json";
import { TODAY_SLEEP_JS } from "../routes/todaySleep";

const {lastNight,overnightDay} = new Function(TODAY_SLEEP_JS+";return {lastNight,overnightDay}")();

it.each(vectors)("$name", v => {
  const result = lastNight(v.sessions.filter(s=>s.main),480,v.now_ms,v.zone);
  expect(result?.night ?? null).toEqual(v.expected == null ? null : v.sessions[v.expected]);
  expect(result?.wake ?? null).toBe(v.wake);
  expect(result?.bedtime ?? null).toBe(v.bedtime);
});

it("expires a cached through-date at local midnight and rejects unfinished details", () => {
  const before = new Date(2027,0,1,23,59).getTime();
  const day = {date:"2027-01-01", sleep:440, readiness:82};
  const report = {days:[day], through:day.date};
  expect(overnightDay(report,before)).toBe(day);
  expect(overnightDay(report,before+60000)).toBeNull();
  expect(overnightDay({...report,sleep_date:day.date,
    sleep_night:{start_ms:before-1000,end_ms:before+1000,asleep_ms:1000}},before)).toBeNull();
});
