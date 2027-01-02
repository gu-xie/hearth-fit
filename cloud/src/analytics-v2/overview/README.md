# Analytics shell, Overview and Training Load

Include `OVERVIEW_JS` from `./index` in the external account script and append
`OVERVIEW_CSS` to the external account stylesheet. Keep the existing theme
tokens and theme-init script. Mount into a dedicated full-width div outside
the narrow account card. This module makes no requests or storage writes.

```js
const unmount = mountAnalyticsOverview(host, report, {
  workouts, detail, neighbors, strength, cardio, recovery, sleep, account, banner,
  export: exportFilteredCSV,
});
```

Pass null for the loading skeleton. For a populated screen, merge the validated
overview with **all** daily and workout pages for one vault revision, replacing
its short days and recent workouts arrays. Set `report.strength` to the strength
range rows keyed by workout key (for muscle filters). Keep inclusive ISO
`from` and `through`, day kinds, step-inclusive daily cardio, active duration
in ms, distance in metres and working volume in kg. Use the vault's auto-rated effort and strain. The browser never estimates effort from HR.
Canonical v1 supplies the reporting zone, Today result, day labels, source counts
and workout HR provenance. Use the seven reporting dates ending today and the
strictly-after-anniversary window for 1Y. Only legacy reports and snapshots
need the shell's day classifier. Walking and hikes at up to 2 m/s (or without usable
pace) remain light activity in the timeline. Only faster hikes count as cardio.
Steps and walks retain their load but cannot create a training day. If a day
changes, the shell recomputes the affected 14-day suggestions for both the
ribbon and workout details. Shared examples live in `vault/contracts/week-day-kind.json`.

The four-week comparisons and 84-day mini chart end on the
selected last day. Today stays anchored to `through`.

Each optional screen receives `(node, ctx)` and may return a cleanup function.
The account slot replaces the fallback account screen. The log supplies
`neighbors(ctx)` for inspector navigation in local search and sort order.
Use `ctx.workouts` and `ctx.days` for scoped rows, `ctx.filtered` for matching
workouts across history, `ctx.visibleDays` for matching days across history and
`ctx.report` for aggregates. `ctx.logRows` applies only muscle and day-type scope
so the log can apply the rest of its controls. Call `ctx.go(patch)`
for URL-backed state, `ctx.toggle(key, value)`, `ctx.range(from, to)`,
`ctx.openDay(date)` or `ctx.openWorkout(key, row)`. The detail slot also receives
`ctx.workout`. Fetch detail on demand with `ctx.signal`, which aborts on
replacement or unmount. The optional export action receives only `ctx`.
Keep log search and local workout chart selections out of navigation state.
Use `ctx.brush(plot, from, to)` on linear page timelines and
`ctx.rove(group, buttons, columns)` for arrow navigation. Use a search input
or `data-workout-search` for the slash shortcut.

Call `unmount.update(report, slots)` to replace the report and `unmount()` when ending the session. The host
owns authentication, snapshot lifecycle, sign-out and clearing the fragment
when leaving analytics. Supply only allowlisted categorical labels and opaque
workout keys. The shell validates fragment values against that loaded catalog.

From `cloud/` after `npm ci`, run `node --test src/analytics-v2/overview/test/overview.test.mjs`
and `npm run typecheck`. Run `node src/analytics-v2/overview/test/preview.mjs`
for a loopback-only synthetic preview on port 41947. The existing Vitest
configuration only discovers tests in the shared test directory.
