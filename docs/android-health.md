# Android Health data and state

Use `HearthFitApplication.healthSession` to read `state()` and submit `update { current -> ... }` from a coroutine. Each update runs against the latest state. Private atomic storage under the app's no-backup directory restores workout decisions, conflicting choices, effort reviews, the sleep goal and the last undo snapshot. Daily observations, navigation and plan previews are transient. Surface a load failure before allowing edits. No live feed or screen is installed here.

## Vault inputs

Implement `VaultHealthRepository.history(from, through)` for the vault reporting calendar. Use `trends90(through)` for 90 inclusive calendar slots, oldest first. Gaps remain null. Never substitute a phone log on error. Debug builds supply `syntheticVault` and `HealthFixture.Normal.state()`.

Supply `HealthDay` with raw readings and `VaultReadinessComponents` from the vault. HRV history and components use `HrvKey(deviceId, method)`. Count the last 28 days separately for each input. Seven valid days per input are required. Missing readings or components leave readiness unavailable with a reason. The two vault scores contribute 40% and 30%, and sleep goal completion contributes up to 30%. The single goal defaults to 480 minutes. The longest elapsed recording wins an overlap. Keep separate naps.

Strain sums active minutes times effort divided by five, plus steps divided by 1,000. Keep full precision until display. Compare to the previous seven daily loads. Use `review(1..10)` on save only. The default effort is five.

## Decisions

Supply each recording's canonical vault richness score. The local ranking uses that score and deterministic tie breaks. Use `route.timeline` for totals, `route.workouts` for grouped review and `conflicts` for banner state. Only `resolve(choice)` clears an offline conflict. Undo restores both decisions. Feed refresh retains decisions by source IDs and clears the undo snapshot.

## Today's call

Check `WorkoutStore.canUseLighterPlan(readiness, day)` with the score's local date. Only the Use lighter plan tap calls `useLighterPlan(readiness, day)`. It rechecks eligibility and swaps an unstarted automatic draft for the light split. Call `undoLighterPlan()` to restore it, and `expireLighterPlan()` at day change. Previewing and dismissing never edit the plan.

Run `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug :app:connectedDebugAndroidTest` from the Android project with an emulator connected.
