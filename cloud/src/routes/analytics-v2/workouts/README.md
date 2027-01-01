# Workout analytics

Append `WORKOUTS_CSS` and `WORKOUTS_JS` from `./index` to the account stylesheet and same-origin script respectively. Insert the script before the shell calls it, in the same lexical scope. The CSS uses the existing account palette. Set `--workout-inset` on the host to clear a sticky shell header.

```js
const log = workoutAnalytics.mount(host, {
  workouts, total, state,
  readWorkout: async key => (await readAnalytics({kind: "workout", key})).report,
  onState: next => replaceWorkoutScope(next),
  onExercise: exercise => openStrength(exercise)
});
```

- Supply all loaded canonical index rows from the serial `workouts` pages, with the unfiltered vault count in `total`. The shell owns requests, scheduling, snapshots and cross-view filters. The on-demand detail callback returns the report, including `workout`, `sets`, `exercises` and `cardio`. See [fixtures.mjs](./fixtures.mjs) for field shapes. Index times are milliseconds, stream times are seconds and distances are meters.
- Replace just the workout portion of shell state on change. Keys are `from/to` (inclusive ISO dates), `kind/activity/source` (wire categories), `route/hr` (has/none), `effort` (easy/mod/hard), `dup` (only/none), `sort/dir` (column, asc/desc), `units/wt` (km/mi, kg/lb) and opaque `wk`. Omitted keys clear filters. Pass restored state to `log.update(state)` on history changes. Search and stream selection stay local. Call `log.focusSearch()` for the shell shortcut and `log.destroy()` when leaving the view or clearing the session.
- The vault must remove the first and last 200 m and all points near either endpoint before transmission. Only `complete` routes with original cumulative distances inside the permitted interval are drawn. A point with `gap: true` starts a new GPS segment. The chart uses vault-supplied kilometer and mile splits.
- The log button and `log.exportLog()` export **all** matching rows. Wire the Strength export action to `workoutAnalytics.exportSets(details, wt)` with the filtered, already-loaded workout detail reports. Strength range aggregates alone lack individual sets. The caller must supply the matching details before enabling export. Neither exporter makes requests.

From this directory, after `npm ci` in `cloud`, run `node --test workouts.test.mjs` and `node preview.mjs`. The standalone synthetic preview uses the account CSP at `http://127.0.0.1:5147/`. Try `#wk=wk_1094` (run), `wk_1093` (GPS dropout), `wk_1092` (indoor), `wk_1089` (short) or `wk_1095` (strength). The preview and tests stay outside the production script and the shared Vitest glob.
