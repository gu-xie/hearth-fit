# Health state on iPhone and Duo

The shared Swift data layer is independent of navigation and screens. Debug fixtures and tests use synthetic nights and workouts. No new tab is installed.

## Reading the estimates

Readiness needs at least seven valid days for each input in the previous 28 days, today's sleep, HRV and resting heart rate, and normalized scores for both vital signs. The dashboard reports a dash and a reason when a requirement is missing. Each input can qualify on different days. HRV histories and scores stay separate for every device and method pair.

The calculation uses 40% HRV, 30% resting heart rate and 30% sleep goal completion, capped at the goal. The vault supplies the two normalized scores through `VaultReadinessComponents`. The dashboard does not interpret raw milliseconds or beats per minute as scores. The sleep goal starts at eight hours. Readiness and Sleep use the same local preference, adjustable from six to ten hours in 15-minute increments.

Strain adds steps divided by 1,000 to each counted workout's active minutes multiplied by effort and divided by five. An unreviewed workout uses 5/10. The comparison requires all seven preceding daily loads. For example, 52 and 30 active minutes at default effort with 9,420 steps give 91.42 load, displayed as 91.4.

## Vault history

`VaultHealthRepository.trends90(through:)` returns 90 calendar days in the vault time zone, oldest first, including the requested date. A day with no record has no readings. A measured zero remains zero. The synthetic repository supplies test data only.

Overlapping sleep sessions form a single entry. The longest recorded interval wins regardless of stage count. The dashboard uses the winning session's sleep minutes and keeps distinct naps separate.

## Reviewing recordings

The vault supplies workout richness scores. Merged sources count once. When primary minutes are absent, the state identifies the source of the fallback minutes. Unresolved pairs stay separate. A conflict retains the two proposed decisions until you select one. Undo restores the conflict and pending count.

Use one `HealthDecisionStore(file:)` per private log. Load at startup and save after edits on a serialized background queue. Pass a protected file URL and handle read or write errors before acknowledging changes. The atomic snapshot stores the goal, effort reviews, workout groups, conflict choices and undo history. Supply daily readings separately after loading. The store does not connect a live vault or synchronize preferences across devices. Screen bindings and the application lifecycle remain separate integration work.

Run `swift test` for the calculation, source selection and conflict tests.

## Today's call

Read `canUseLighterPlan(readiness:day:)` on the workout store. Only the explicit Use lighter plan action should call `useLighterPlan(readiness:day:)`. Pass the date of the score. A score below 55 can switch an unstarted automatic draft to the existing light split. Preview and dismissal leave the plan alone. Call `undoLighterPlan()` to restore the exact lineup, and `expireLighterPlan()` on a day change. The store rechecks eligibility on tap and before starting an expired suggestion.
