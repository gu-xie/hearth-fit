# Android Health data and state

Use `HearthFitApplication.healthSession` to read `state()` and submit `update { current -> ... }` from a coroutine. Each update runs against the latest state. Private atomic storage under the app's no-backup directory restores workout decisions, conflicting choices, effort reviews, the sleep goal and the last undo snapshot. Daily observations, navigation and plan previews are transient. Surface a load failure before allowing edits. No live feed or screen is installed here.

## Vault inputs

Implement `VaultHealthRepository.history(from, through)` for the vault reporting calendar. Use `trends90(through)` for 90 inclusive calendar slots, oldest first. Gaps remain null. Never substitute a phone log on error. Debug builds supply `syntheticVault` and `HealthFixture.Normal.state()`.

Supply `HealthDay` with raw readings and `VaultReadinessComponents` from the vault. HRV history and components use `HrvKey(deviceId, method)`. Count the last 28 days separately for each input. Seven valid days per input are required. Missing readings or components leave readiness unavailable with a reason. The vault supplies HRV, resting heart rate, sleep and final readiness scores. Use `readinessText` and `missingReason(Metric.Readiness)` for a dash and the missing-input explanation. Changing the goal waits for a matching vault snapshot. The single goal defaults to 480 minutes. Overlaps prefer stages present, then minutes asleep, watch, primary watch, earlier start and stable ID. Keep separate naps.

Pass an authenticated, decrypted canonical feed response to `HealthDay.withCanonicalReadiness(payload, date)` with the matching vault calendar date. It reads `health_summary.readiness`, including the three component scores, the final score, sleep goal, HRV series and missing reasons. Scores round to whole points for display. The caller supplies the paired transport and corresponding daily history.

Strain sums active minutes times effort divided by five, plus steps divided by 1,000. Keep full precision until display. Compare to the previous seven daily loads. Use `review(1..10)` on save only. The default effort is five.

## Decisions

Supply each recording's canonical vault richness score. The local ranking uses that score and deterministic tie breaks. Use `route.timeline` for totals, `route.workouts` for grouped review and `conflicts` for banner state. Only `resolve(choice)` clears an offline conflict. Undo restores both decisions. Feed refresh retains decisions by source IDs and clears the undo snapshot.

## Vault conflict banner

Create one `VaultConflictInbox` per paired device using the HTTPS vault base and a device token provider. Call `refresh()` on connection and after a sync conflict. Collect `inbox.conflicts` as a StateFlow. Each open triage item carries the pair key, both decisions and the device IDs. Use the list size for the banner. Send `resolve` only for an explicit choice of the accepted or incoming decision. The device API acknowledges the choice before the inbox removes it. On failure keep the banner and refresh before retrying. Reload the canonical feed after success. Local undo does not reverse an acknowledged vault decision.

## Today's call

Check `WorkoutStore.canUseLighterPlan(readiness, day)` with the score's local date. Only the Use lighter plan tap calls `useLighterPlan(readiness, day)`. It rechecks eligibility and swaps an unstarted automatic draft for the light split. Call `undoLighterPlan()` to restore it, and `expireLighterPlan()` at day change. Previewing and dismissing never edit the plan.

Run `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:connectedDebugAndroidTest` from the Android project with an emulator connected.

## Imported cardio detail

Today, Week and Journal open a local report built from the Health Connect session and its authorized samples. The report uses a bundled document with network loads, file access and content access disabled. A foreground request for a route uses the exact session ID with the Health Connect consent contract. No map tiles or coordinates are sent to a map provider. The detail keeps route points in memory.

The maximum heart rate override uses the existing health settings. Effort uses the private review store. Local removal and choices about overlapping records persist in the private import edits store using opaque keys. Undo reverses those choices. Neither operation writes to Health Connect or deletes either source.
