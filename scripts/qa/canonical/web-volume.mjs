// Execute the same pure model code embedded by the dashboard. Only redacted
// fields enter selection. Resolve scoped keys against the Rust test inputs
// after selection, just like the small Chrome capture.
import { strict as assert } from "node:assert";
import { createReadStream, createWriteStream } from "node:fs";
import { unlink } from "node:fs/promises";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { once } from "node:events";
import { pipeline } from "node:stream/promises";
import { createGzip, createGunzip, gzipSync } from "node:zlib";
import { MODEL_JS } from "../../../cloud/src/routes/analytics-v2/workouts/model.ts";
import { CANONICAL_JS, TODAY_READINGS_JS } from "../../../cloud/src/analytics-v2/canonical.ts";
import { TODAY_SLEEP_JS } from "../../../cloud/src/routes/todaySleep.ts";

const { calendarStart, connectedSources, todayReadings, filterLog, journalTotals } =
  Function(CANONICAL_JS + TODAY_SLEEP_JS + TODAY_READINGS_JS + MODEL_JS +
    "return { calendarStart, connectedSources, todayReadings, filterLog, journalTotals };")();
const root = process.argv[2];
const path = name => join(root, name);
const body = name => {
  const gzip = createGzip({ level: 1 });
  const done = pipeline(gzip, createWriteStream(path(name), { flags: "wx" }));
  return {
    async append(text) { if (!gzip.write(text)) await once(gzip, "drain"); },
    async finish() { gzip.end(); await done; }
  };
};
const days = body("web-days.gz"), workouts = body("web-workouts.gz");
const periods = [["journal_30d",30],["journal_12m","year"],["journal_all",Infinity]];
const totals = Object.fromEntries(periods.map(([key]) => [key,journalTotals([])]));
let header, singletons, lastDay, count = 0;
function line(row, names) {
  const record = JSON.stringify(row);
  const screens = names.map(k => JSON.stringify(k) + ":" + record).join(",");
  return '{"record":' + record + ',"screens":{' + screens + '}}\n';
}
const wire = createReadStream(path("web-wire.jsonl.gz")).pipe(createGunzip());
for await (const raw of createInterface({ input:wire, crlfDelay:Infinity })) {
  const { inputs, canonical, day, revision, workouts:rows } = JSON.parse(raw);
  const today = canonical.today.date;
  const zone = canonical.reporting_time_zone;
  assert.equal(revision,242);
  assert.equal(zone,"UTC");
  assert.equal(today,"2027-01-01");
  if (!header) {
    header = { version:1, role:"web", revision, reporting_date:today, reporting_time_zone:zone, totals };
    const readings = todayReadings({canonical}, Date.parse(today+"T12:00:00Z"));
    assert.equal(readings.steps,inputs.today.data.steps);
    assert.equal(readings.strain,inputs.today.data.strain_milli / 1000);
    assert.equal(readings.message,inputs.today.data.message);
    assert.deepEqual(canonical.today,inputs.today.data);
    assert.deepEqual(canonical.source_counts,inputs.all.data.source_counts);
    assert.equal(connectedSources(canonical.source_counts).length,Object.keys(canonical.source_counts).length);
    singletons = line(inputs.all,["today","health"]) + line(inputs.today,["today"]);
    count += 2;
  }
  assert.ok(!lastDay || lastDay < day.date);
  lastDay = day.date;
  const week = calendarStart(today,7);
  const daily = inputs[day.date];
  assert.equal(day.steps,daily.data.steps);
  assert.equal(day.strain,daily.data.strain_milli / 1000);
  assert.equal(day.sleep,null);
  assert.equal(daily.data.sleep,null);
  assert.equal(Object.keys(inputs).length, rows.length+3);
  await days.append(line(daily,day.date >= week ? ["health","week"] : ["health"]));
  const selected = new Map();
  for (const w of rows) {
    const d = inputs[w.key].data;
    assert.equal(w.date,day.date);
    assert.equal(w.date,d.date);
    assert.equal(w.start,d.start_ms);
    assert.equal(w.duration,d.active_ms);
    assert.equal(w.activity,d.subtype);
    assert.equal(w.effort,d.effort);
    assert.equal(w.effort_method,d.effort_method);
    assert.equal(w.avg,d.hr.mean_bpm);
    assert.equal(w.peak,d.hr.peak_bpm);
    assert.equal(w.hr_samples,d.hr.sample_count);
    assert.equal(w.working_sets,null);
    assert.equal(d.sets.length,0);
    assert.equal(w.sources.length,1);
    assert.equal(w.sources[0],"Health Connect");
    assert.ok(!selected.has(w.key));
    // Rust has already compared every detail response with this index row.
    selected.set(w.key,w.date >= week ? ["week","workout_details"] : ["workout_details"]);
  }
  for (const [name,range] of periods) {
    const chosen = filterLog(rows,{ from:calendarStart(today,range), to:today });
    const partial = journalTotals(chosen);
    for (const k of Object.keys(partial)) totals[name][k] += partial[k];
    for (const row of chosen) selected.get(row.key).push(name);
  }
  rows.sort((a,b) => Buffer.compare(Buffer.from(inputs[a.key].id), Buffer.from(inputs[b.key].id)));
  await workouts.append(rows.map(w => line(inputs[w.key],selected.get(w.key))).join(""));
  count += 1 + rows.length;
}
assert.equal(count,4_800_002);
await days.append(singletons);
await Promise.all([days.finish(), workouts.finish()]);
async function* members() {
  yield gzipSync(JSON.stringify(header)+"\n");
  for (const name of ["web-days.gz","web-workouts.gz"]) yield* createReadStream(path(name));
}
await pipeline(members(),createWriteStream(path("web.jsonl.gz"),{flags:"wx"}));
await Promise.all(["web-days.gz","web-workouts.gz"].map(name => unlink(path(name))));
console.log(JSON.stringify(header));
