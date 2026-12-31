# Health state on iPhone and Duo

The shared Swift data layer is independent of navigation and screens. Debug fixtures and tests use synthetic nights and workouts. No new tab is installed.

## Reading the estimates

Readiness needs at least seven valid days for each input in the previous 28 days, today's sleep, HRV and resting heart rate, and normalized scores for both vital signs. The dashboard reports a dash and a reason when a requirement is missing. Each input can qualify on different days. HRV histories and scores stay separate for every device and method pair.

The vault supplies HRV, resting heart rate, sleep and final readiness scores. Use `readinessText` and `readinessReason` for a dash and the missing-input explanation. Changing the goal waits for a matching vault snapshot. The sleep goal starts at eight hours. Readiness and Sleep use the same local preference, adjustable from six to ten hours in 15-minute increments.

Pass an authenticated, decrypted canonical feed response to `HealthMeasurements.applyCanonicalReadiness(_:forDate:)` with the matching vault calendar date. It reads `health_summary.readiness`, including the three component scores, the final score, sleep goal, HRV series and missing reasons. Scores round to whole points for display. The caller supplies the paired transport and corresponding daily history.

Strain adds steps divided by 1,000 to each counted workout's active minutes multiplied by effort and divided by five. An unreviewed workout uses 5/10. The comparison requires all seven preceding daily loads. For example, 52 and 30 active minutes at default effort with 9,420 steps give 91.42 load, displayed as 91.4.

## Vault history

`VaultHealthRepository.trends90(through:)` returns 90 calendar days in the vault time zone, oldest first, including the requested date. A day with no record has no readings. A measured zero remains zero. The synthetic repository supplies test data only.

Overlapping sleep sessions form a single entry. A staged record wins over an unstaged one. Next compare minutes asleep, watch, primary watch, earlier start and stable ID. The dashboard uses the winning session's sleep minutes and keeps distinct naps separate.

## Reviewing recordings

The vault supplies workout richness scores. Merged sources count once. When primary minutes are absent, the state identifies the source of the fallback minutes. Unresolved pairs stay separate. A conflict retains the two proposed decisions until you select one. Undo restores the conflict and pending count.

Use one `HealthDecisionStore(file:)` per private log. Load at startup and save after edits on a serialized background queue. Pass a protected file URL and handle read or write errors before acknowledging changes. The atomic snapshot stores the goal, effort reviews, workout groups, conflict choices and undo history. Supply daily readings separately after loading. The store does not connect a live vault or synchronize preferences across devices. Screen bindings and the application lifecycle remain separate integration work.

Run `swift test` for the calculation, source selection and conflict tests.

## Vault conflict banner

Create one `VaultConflictInbox` per paired device using the HTTPS vault base and a device token provider. Call `refresh()` on connection and after a sync conflict. Read `await inbox.conflicts`. Each open triage item carries the pair key, both decisions and the device IDs. Use the list size for the banner. Send `resolve` only for an explicit choice of the accepted or incoming decision. The device API acknowledges the choice before the inbox removes it. On failure keep the banner and refresh before retrying. Reload the canonical feed after success. Local undo does not reverse an acknowledged vault decision.

## Today's call

Read `canUseLighterPlan(readiness:day:)` on the workout store. Only the explicit Use lighter plan action should call `useLighterPlan(readiness:day:)`. Pass the date of the score. A score below 55 can switch an unstarted automatic draft to the existing light split. Preview and dismissal leave the plan alone. Call `undoLighterPlan()` to restore the exact lineup, and `expireLighterPlan()` on a day change. The store rechecks eligibility on tap and before starting an expired suggestion.
