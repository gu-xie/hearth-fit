# Hearth Fit PRD: v1 iPhone Core

December 2026 draft for review. Phase 1 is in progress. The [current build](../README.md#in-the-app) lists what works today. This document describes the full v1 goals and acceptance criteria.

## 1. Problem

Adaptive workout apps that tailor sessions to equipment, recovery, and effort are subscription products. Fitbod, the reference app, is subscription-only at $15.99 per month or $95.99 per year on its US website, with no free plan. Free loggers such as Hevy and Strong are fast but do not generate equipment-aware workouts. Self-hosted open-source tools such as wger and Ryot give data ownership but not a native iPhone in-gym experience or adaptive generation.

The owner wants Fitbod's strengths (equipment-tailored workouts, recovery tracking, effort tracking, randomized generation, sticky saved routines) in an app that is local-first, subscription-free, and fully exportable.

The owner also named three Fitbod pain points. Each becomes a first-class v1 differentiator:

1. **Hated exercises.** Fitbod often recommends exercises the owner hates. Hearth Fit needs easy controls for liked and avoided exercises, with an optional short tag or note such as injury or incompatibility.
2. **Hard split switching.** Switching between Push/Pull/Legs, Upper/Lower, Full Body, or a light day is not easy. "Sometimes you're just in the mood with certain things."
3. **Heavy lifts without warm-up or progressive loading.** Heavy lifts such as squats, deadlifts, and bench press need warm-up ramps and progressively increasing weights. The owner reports Fitbod giving the first exercise of the day as 200 lb for four straight sets with no warm-up.

## 2. Target user

- Primary: the owner, an iPhone lifter focused on strength training, training at more than one location. Cardio is tracked through Apple Health, not generated.
- Secondary: lifters switching from Fitbod, Hevy, or Strong who want adaptive workouts without a subscription.

## 3. Success metrics

Targets are proposed acceptance bars for v1, not measured benchmarks. Each is measured on a release build on a current iPhone.

| Metric | Target | How to verify |
| --- | --- | --- |
| Log a set as prescribed | 1 tap | UI test counts taps |
| Change weight or reps and log | 3 taps or fewer | UI test |
| Workout generation time | Under 1 second from tap to full workout on device | Instrumented timing over 50 generations |
| Equipment violations | 0 generated or suggested exercises needing equipment missing from the active profile | Property test: 1,000 generated workouts across all starter profiles |
| Load violations | 0 targets off the profile's increments or above its maximum | Property test over the same 1,000 workouts |
| Exclusion respected | 0 appearances of an excluded exercise in generated workouts, regenerations, rerolls, swap suggestions, sticky routine reloads, and hybrid fill | Property test over 1,000 generations plus swap lists |
| Preference tap cost | Set a preference level in 1 tap; add an optional tag or note in 1 more tap | UI test |
| Training split and day | Three distinct methods. One tap changes the day within the active method. Switching methods remembers where each left off. | UI test plus state comparison before and after |
| Heavy compound warm-up | 100% of Heavy Compound exercises that are first of the day or first for a cold muscle group have at least 3 warm-up ramp sets below the working weight, in ascending order | Property test over 1,000 generations |
| Non-flat loading | Heavy Compound working sets use the assigned loading scheme; for ramp / pyramid and top set + back-off, working-set weights are not all identical | Unit and property tests per scheme |
| Apple recording | Zero HealthKit write requests, saved workouts or retried writes, including on upgrades | Verify the native permission prompt and compare Health before and after a local workout |
| Apple Health history | Show permitted entries once per Health ID. A clear strength match counts once in Journal and recovery. | Isolated full, limited and denied access checks plus synthetic overlapping workouts |
| Next training day | On Push / Pull / Legs, a recent Push review suggests Pull. Relabeling it Pull suggests Legs. Older edits cannot override newer work. | Setup, Journal, relaunch, local completion and recovery opt-out tests |
| Tab reach | Each of the 4 tabs reachable in 1 tap from any other tab, on standard iPhone and iPhone Duo | UI test |
| Weekly target accuracy | Displayed completed, target, and remaining sets match fixture logs exactly | Unit tests on fixtures |
| Cardio affects recovery | A seeded run in Apple Health lowers leg recovery versus the same history without the run | Fixture test |
| Data loss on crash | 0 logged sets lost after force-quit or crash mid-workout, across 20 trials | Manual and automated kill test |
| Offline | Planning, logging and review work in airplane mode or signed out of iCloud. Sync and optional Live voice need a connection. | Manual checklist in airplane mode and signed out of iCloud |
| Export round trip | Restore local workouts, sets, local reviews, routines, profiles and preferences. Exclude Health records and private imported reviews. | Automated record and field comparison |
| Recovery accuracy vs spec | Recovery values match the documented formula for all fixture histories | Unit tests on fixtures |
| Owner adoption | Owner logs every workout in Hearth Fit for 4 consecutive weeks and does not renew another workout subscription | Owner report after 4 weeks of dogfooding |

## 4. v1 scope

1. **Equipment profiles.** Support multiple named gyms, starter templates, a precise inventory, per-equipment increments and maximums, bar and plate setup and lb/kg. A dip bar enables chest and triceps dips. Track only the weight added to bodyweight. Preserve existing inventories on upgrade.
2. **Workout generation:** on-demand workout from profile, recovery, goal, split, duration, and history; regenerate and per-exercise reroll; variability control; "why this" explanation.
   - **Training profile.** Offer a preferred name, lifting experience and optional age range and sex. Allow edits later. Familiar sets and actual training history take precedence over starter estimates. Include the profile in local JSON backups and explain this at entry.
   - **Training methods.** Ask for the goal, days per week and duration. Assign Full body for 1 day, Upper / Lower for 2 and Push / Pull / Legs for 3–7. Keep a next day for each method across weeks. Allow manual changes and one-off Light day or Fresh muscles sessions.
   - **Duration.** Target five to six exercises at 30 minutes and about eight at 45 minutes, centered on three working sets per exercise. Reserve time for a barbell ramp. Show how work, warm-ups, rest and setup add up.
   - **Starting weights.** Ask for optional comfortable bench press, back squat and deadlift sets with weight, unit and reps. Prefer logged work, then familiar sets, related lifts and starter estimates. Show the source. Let the lifter start with displayed weights or review them separately. Missing weights always require a choice. See [training rules](TRAINING.md).
3. **Saved routines and exercises.** Keep the three reload modes, including varied reps in Update weights. Allow pins, equipment-aware swaps and review of changes. Start a ready adaptation from its preview or load it into Today for editing. Preserve the original.
   - **Exercise preferences.** A thumb up requests more of a lift. A thumb down requests less. Tap again for neutral. Keep Exclude separate. Support an optional note and a searchable manager. Exclusions apply to plans and swaps. Store feedback on device with private iCloud sync planned for v1.
4. **iPhone Duo:** first-class layouts for iPhone Duo postures.
5. **Recovery.** Show per-muscle estimates on a front and back body map. Use recent work, effort and individual soreness responses. Offer manual overrides. Users can exclude imported activity from recovery while keeping it in Journal.
6. **Logging:** fast set logging, set types, optional RIR/RPE, previous values inline, auto rest timer with Live Activity and Dynamic Island, haptics, supersets, reorder/add/remove, crash-safe persistence, full offline use.
7. **Progression:** targets from history and effort, increment-aware progression, rep ranges, plate calculator, PRs, estimated 1RM.
   - **Differentiator: heavy compound warm-ups and loading schemes.** Every exercise has a tier: Heavy Compound (squat, deadlift, bench press, overhead press, barbell row), Secondary Compound, or Isolation / Accessory. Heavy Compounds automatically get structured warm-up ramp sets (empty bar or lightest load, about 40%, about 60%, about 80%, reps decreasing as weight rises), always when the lift is first of the day or first for a cold muscle group. Working sets follow a loading scheme: straight, ramp / pyramid, top set + back-off, or double progression, chosen by tier and goal, overridable per exercise. Ramp weights respect profile increments.
8. **Library.** Built-in exercises include primary muscles, equipment, movement patterns, timed text cues and offline animated demonstrations. Custom exercises can supply their own details.
9. **Analytics:** history calendar, weekly sets per muscle, per-exercise strength trend, consistency.
10. **Data ownership:** on-device database, no account, full JSON export and import, CSV export.
11. **Read-only Apple Health.** Check read access during plan review. Wait for the lifter to connect before requesting workouts. Describe visible history and sharing limits without claiming a denial when no samples are visible. Show an optional reminder to track with Apple Fitness. Import permitted history and separately request optional heart rate, active energy and effort. Match overlapping strength workouts to local sessions. Keep imports and private imported reviews out of exports. See [Apple Health](APPLE_HEALTH.md).
12. **Private iCloud sync (v1):** CloudKit private database syncs workouts, logged sets, equipment profiles, routines, and exercise preferences across the user's own Apple devices. Local-first: every change is written on device first and synced later. Works fully offline, signed out of iCloud, or in airplane mode.
13. **Training journal.** Four native tabs keep the same names and order on iPhone and iPhone Duo. Use the extra width for the plan or set diagram beside the controls. See [CAPABILITIES.md](CAPABILITIES.md) section 8.
   - **Today** puts gym, time and split above a numbered list. Pin lifts, mix the rest, and inspect the weight and reps of any set. Keep the next action within reach. Group supersets by round.
   - **Week** shows a seven-day grid of working sets for Push, Pull and Legs. Tap a day for the lifts behind its counts. Show each group’s progress and what remains.
   - **Muscles** pairs front and back illustrations with the time and estimated recovery for each muscle. Show the underlying sessions on demand. Strength scores, regional trends and benchmark lift estimates belong in deeper views.
   - **Journal** combines searchable local sessions and imported activities in a calendar and timeline. Allow reviews with a split or custom muscles, effort, soreness and notes. Reuse recorded local lifts at the current gym.
14. **Set entry and exercise detail.** Adjust weight and reps inline. Show how much to add or remove on each side of the bar based on the last recorded set. Keep the rest clock beside the action. Offer history, an equipment-aware replacement, preferences and an optional note on the exercise sheet. Explain changes from the last session with local training facts and save feedback on device. Support added weight for bodyweight movements.

## 5. Non-goals for v1

- Apple Watch live logging and Watch app (Phase 2 / future; owner says not needed on day one).
- Readiness from sleep and HRV (P2). Workout read and write, and body composition read, are in v1.
- Year-in-review / recap cards and milestone badges (P2, nice to have).
- Importers from Fitbod, Hevy, Strong (P2).
- Injury-pattern filtering or warnings across related movements (Phase 2 / future).
- Any Hearth server, account, or web app.
- History-wide coaching and other model endpoints (P3). The pilot includes opt-in Gemini Live voice controls.
- Hybrid sticky-plus-generated mode and weekday scheduling (P2).
- Generated cardio, mobility, or HIIT sessions, and competing with dedicated cardio or running apps.
- Social features, sharing, nutrition, Android, web, desktop.
- Any subscription, ads, account, or telemetry.

## 6. Dependencies

| Dependency | Use | v1? |
| --- | --- | --- |
| iOS, SwiftUI | App | Yes |
| ActivityKit | Live Activity and Dynamic Island rest timer | Yes |
| On-device database (for example SwiftData or SQLite) | Local storage | Yes; choice is engineering's |
| Exercise dataset | Library seed | Yes; license must allow AGPL-3.0 distribution, to be checked before use |
| Apple Developer Program | Device builds, TestFlight, Live Activities on device | Yes |
| HealthKit | Read shared workouts and optional workout metrics | Yes |
| HealthKit | Body metrics, sleep, HRV, resting heart rate | P2 |
| watchOS | Watch app | P2 |
| CloudKit (private database) | Private iCloud sync | Yes |
| User-supplied model endpoint and key | Optional coaching | P3 |

The iPhone app has no Hearth-run training service. The [public website](https://hearthfit.app/) serves product information independently.

## 6a. Architecture (locked): purely iOS, zero server

Decided by the owner. Hearth Fit is purely iOS, native Apple only.

- **Data home:** local-first on-device database (SQLite or SwiftData).
- **Sync:** private iCloud (CloudKit) in the user's own account for workouts, equipment profiles, routines, and preferences. Preferences stay on the device or in iCloud.
- **No Hearth server, account or web app.** Optional Live audio uses Google’s paid service and retention terms.
- **Data portability.** Open JSON backup and restore for local training data, plus one CSV row per local set. Imported Health records, metrics and reviews remain excluded.
- **[Live Coach](LIVE_COACH.md)** connects directly to Gemini with a personal key in the device-only Keychain. The local engine checks each proposed change and requires confirmation.
- **Devices:** iPhone with first-class iPhone Duo support. Apple Watch in Phase 2.

## 6b. Distribution (locked)

v1 ships through **TestFlight**.

## 7. Risks and failure modes

| Risk | Impact | Mitigation |
| --- | --- | --- |
| Crash, force-quit, or dead battery mid-workout | Lost sets, lost trust | Persist each set on entry; restore in-progress workout on launch; kill test in acceptance |
| Bad equipment swap | Suggests a movement the user cannot do | Swap candidates filtered by active profile; property tests for zero violations |
| Impossible loads | Target weight not loadable or above gym maximum | Round to profile increments, cap at maximum, add reps instead of jumping weight |
| Recovery model feels wrong | User distrusts generation | Show "why this"; manual override; label recovery as an estimate; keep formula documented and adjustable |
| Repetitive generation | Same complaint users raise about Fitbod | Variability control; consecutive-day muscle check; tests that excluded and "less often" preferences change output |
| Stale HealthKit readiness (P2) | Wrong volume adjustment from old sleep data | Use only data from the current morning; if missing, do not adjust; show data age |
| Watch and iPhone conflict (P2) | Duplicate or lost sets | One source of truth per set with stable IDs; merge by ID, never by position |
| iCloud sync conflict between devices (v1) | Lost or overwritten logged sets, duplicated workouts | Logged sets are append-only records with stable IDs; merge by ID, never by position, so sets logged on two devices both survive. Deletions are tombstones. Last-write-wins only on editable metadata (routine names, profile settings, preference levels), by modification time. Same inputs give the same merged result regardless of sync order |
| Signed out of iCloud, iCloud storage full, or offline | Sync stalls; user fears data loss | Local writes always succeed; changes queue and sync when iCloud is available; sync status shows the problem; no data is deleted locally because sync failed |
| Same workout logged on two devices offline | Duplicate workouts after sync | Workouts carry stable IDs; duplicates are detected by ID, not merged by time |
| Unsafe changes from optional coaching (P3) | Dangerous weight jumps | Advisory only; confirmation required; same equipment and increment validation as the engine; cap increase per session |
| Exercise dataset license | Cannot distribute under AGPL-3.0 | Check license before bundling; otherwise build the library in-house |
| HealthKit permission denied or partial | Missing history or metrics | Show the shared time range and neutral empty state. Keep local planning and logging available. |
| Duplicate workouts from Health | Inflated fatigue and training time | Ignore legacy Hearth Fit samples, deduplicate Health IDs and link only clear one-to-one strength matches. |
| Wrong muscle mapping for imported cardio | Wrong recovery values | Documented activity-to-muscle table; editable; show imported activity's effect on the body map |
| Exclusion bypass through sticky routine | Hated exercise reappears | Sticky reload checks exclusions and offers a swap |
| A temporary change advances the wrong split | Save the method independently. Only a logged work set in a standard, saved session advances its cycle. Test warm-ups, discards, replays and method switches. |
| Warm-up ramp overshoots or ignores increments | Unloadable warm-up weights | Ramp weights rounded down to profile increments; never above first working weight |
| Scope creep | Late v1 | Non-goals above; cuts in roadmap |

## 8. Acceptance criteria

v1 is accepted when all are true:

1. First launch works offline without an account. Create or skip a personal profile. Choose a goal, days per week and minutes. Edit a gym, enter or skip familiar sets and see the first plan. Replay setup without losing history or saved routines.
2. User can create at least 3 profiles and switch between them; the generated workout changes to fit the new profile.
3. Across 1,000 generated workouts on starter and custom profiles, zero exercises require missing equipment, and zero targets are off-increment or above maximum.
4. Generation finishes in under 1 second on device for 50 consecutive generations.
5. User can set goal, split, duration, and variability, and each changes the generated workout in the documented direction.
6. An excluded exercise never appears in generated workouts, regenerations, rerolls, swap suggestions, or sticky routine reloads; a pinned exercise appears whenever its muscles are trained and the profile supports it; a locked exercise survives regenerate.
7. A saved routine loads in all three modes. Update weights preserves a 12, 10, 8 rep scheme. The guide and active workout agree on the adapted lifts and loads. Cancel preserves the current draft.
8. Body map shows per-muscle recovery; editing a muscle's recovery changes the next generated workout's muscle choice and is labeled as manual.
9. Logging a prescribed set takes 1 tap; completing a set starts the rest timer; the timer appears as a Live Activity.
10. After force-quit mid-workout, reopening restores the workout with every logged set, in 20 of 20 trials.
11. All v1 features pass a manual checklist in airplane mode.
12. A JSON round trip restores the local training log and resets Health access in the app. CSV has one row per local set with date, exercise, set type, weight, unit, reps and effort. Neither export contains imported workouts, metrics or private imported reviews.
13. No analytics or tracking SDK is present. The optional Gemini connection opens only after a user starts Live. The app never attaches Health records or the training log.
14. README and docs describe only shipped behavior.
15. **Exercise preferences:** any exercise can be set to Preferred / Favorite, Neutral, Deprioritize, or Exclude / Never Recommend in one tap, with an optional short tag or note. Preferred exercises appear more often than Neutral and Deprioritize less often, measured over 1,000 seeded generations. The preference manager lists every preference with its level and tag or note. v1 does not warn about or filter related movements.
16. **Split and day selection.** Switch among three methods without losing the next day in any rotation. Saving working sets advances the selected method from the day performed. An abandoned draft, warm-up-only workout, journal replay, Light day or Fresh muscles session preserves the rotation. A Light day uses fewer work sets without heavy barbell lifts. When recovery is enabled, labeling the latest eligible imported workout in setup or Journal should also guide the next day. Editing a label updates the recommendation while preserving an active workout, manual selection or customized draft.
17. **Heavy compound warm-ups:** every library exercise has a tier (Heavy Compound, Secondary Compound, Isolation / Accessory). Squat, deadlift, bench press, overhead press, and barbell row are Heavy Compound. When a Heavy Compound is first of the day or first for a cold muscle group, it has at least 3 warm-up ramp sets in ascending weight below the first working set (for example empty bar, about 40%, about 60%, about 80%), rounded to profile increments. A generated 200 lb heavy compound is never prescribed as straight working sets with no ramp.
18. **Loading schemes:** each exercise's working sets follow its scheme. Ramp / pyramid sets ascend in weight; top set + back-off has one heaviest set followed by lighter sets; double progression adds reps within the range before adding weight. The user can change the scheme per exercise.
19. **Apple Health.** Request read access only. Optional metric access is independent of basic workout history. Respect the shared window, show cleared or revoked history after refresh and keep logging usable without permission. The tracking reminder starts no recording and sends no notification.
20. **iPhone Duo:** every v1 screen is usable on iPhone Duo in its supported postures, with no clipped controls or unreadable layouts, checked on the Duo simulator or device.
21. **No workout server.** During a session the app makes no requests to a Hearth-run server. Training records leave the app only through user-initiated export or planned private iCloud sync.
22. **Private iCloud sync:** with two devices signed into the same iCloud account, a workout with all its sets, an equipment profile, a saved routine, and an exercise preference created or changed on one device appear on the other with identical contents, with 0 lost logged sets and 0 duplicate workouts, across 20 trials.
23. **Offline and signed out.** Signed out of iCloud or in airplane mode, every v1 feature except syncing and optional Live voice works. Changes made offline sync after reconnecting with 0 lost sets.
24. **Conflict merge:** when both devices log sets in the same workout while offline, reconnecting keeps every set from both devices, and both devices end with the same data.
25. **Navigation.** Today, Week, Muscles and Journal show the information in scope item 13. Opening or closing iPhone Duo preserves the active set, its unlogged edits and the rest deadline.
26. **Today.** Gym and time changes regenerate within the current method. Pick a day, rate or pin lifts in place and mix without losing pins. Show the estimated minutes and work sets, accounting for warm-ups and rest. Keep the primary action visible during scrolling.
27. **Explanations.** Identify the split, muscle recovery and preference facts behind a choice. A lift’s progression explains the change and rule applied since the prior session. Identical inputs produce identical text offline. Feedback is saved locally.
28. **Week.** Count work sets by their local log date, including those in the active session. Show extra sets in the group that earned them. Overall completion is the sum of credits capped at each group’s goal divided by the sum of goals. Tapping a day reveals the exercises behind its counts.
29. **Journal.** Search by lift, gym, source, split, muscle or review note. A unique strength match covering at least 60% of the longer interval counts once. Keep ambiguous matches separate. Classify, rate, edit and clear reviews without rewriting the original workout. Test Fine, Sore, 48-hour decay and independent recovery opt-out.
30. **Benchmark lifts and strength scores.** Each lift’s estimated 1RM and trend match its history. Overall and Push, Pull and Legs scores from 0 to 100 match the documented formula on fixtures.
31. **Exercise detail.** The sheet gives direct access to history, preferences, rest settings and eligible replacements. Effort and the next set are editable during a workout.
32. **Added weight.** A bodyweight exercise logs added weight. Zero displays as bodyweight only. Progression and estimated 1RM use the documented formula.
33. **Set diagrams.** Inspecting another set leaves the active set unchanged. The first barbell adjustment starts at the gym’s empty bar. Later adjustments use the last actual load on that lift, including edits. The same values are available as text.
34. **Use again.** Reuse only lifts actually performed. Surface exclusions and unavailable gear before returning to Today. Reuse compatible working weights, ask for missing ones and leave history, defaults and any active workout intact.
35. **Starting weights.** Actual work outranks estimates. Match the gym’s units, increments and ceiling. Never force an estimate up to a minimum. Require two qualifying sessions for an increase. High local effort or soreness can hold an increase. Apple metrics never prescribe weights.
36. **Motion.** Use motion to connect changes in training day, ratings, loading and set completion. With Reduce Motion enabled, provide the same information and actions without those movements.
37. **Exercise demonstrations.** Preview the actual draft in order or loop one lift from exercise details, training settings or a session. Each built-in exercise has two local camera angles, a synchronized path, and cues for both phases. Support pause, scrubbing, half speed and repeat. Preserve rep position across camera changes. Opening a preview never records progress, changes the draft, or resets the rest deadline. Start paused with Reduce Motion.

## 9. Assumptions

Marked as assumptions until the owner confirms.

- A1. Confirmed by owner: strength training first; cardio is imported from Apple Health, not generated.
- A2. The owner chose Apple Fitness for recording and read-only HealthKit access in Hearth Fit, superseding the initial two-way plan. Live logging in a separate Hearth Fit Watch app remains deferred.
- A3. The owner chose iOS, on-device storage and planned private iCloud sync. There is no Hearth server, account or web app. Users who enable Live send audio directly to Google under its data terms.
- A8. Locked by owner: injury-pattern filtering deferred past v1.
- A9. Locked by owner: v1 distribution is TestFlight; iPhone Duo support is first class.
- A10. Strength score formula (Overall and Push / Pull / Legs, 0 to 100) is defined during design from the user's own estimated 1RM history, with no population comparison. Assumption until reviewed.
- A11. Moving body composition from P2 to v1 remains a proposal. The current workout metrics cover heart rate, active energy and Apple effort when shared.
- A4. Workout engine is deterministic and on device. The Live Coach pilot brings voice controls forward from Phase 3. It remains advisory and requires explicit confirmation.
- A5. License AGPL-3.0, matching Hearth Mail and Hearth Money.
- A6. Free and open source, no paid tier.
- A7. Repo is public, like the other Hearth repos, so docs contain no personal details.

## 10. Open questions

1. Default loading scheme per tier and goal: which scheme should Heavy Compounds use by default for strength vs hypertrophy?
2. Light / Recovery day: fixed reduction (for example about half the working sets), or scaled by recovery?
3. Which equipment profiles does the owner actually use (home, gym, hotel), and what increments and maximums does each have?
