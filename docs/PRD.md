# Hearth Fit PRD: v1 iPhone Core

Status: Draft for review. December 2026. Product discovery.
Repo copy: `docs/PRD.md` in `gu-xie/hearth-fit`.

## 1. Problem

Adaptive workout apps that tailor sessions to equipment, recovery, and effort are subscription products. Fitbod, the reference app, is subscription-only at $15.99 per month or $95.99 per year on its US website, with no free plan. Free loggers such as Hevy and Strong are fast but do not generate equipment-aware workouts. Self-hosted open-source tools such as wger and Ryot give data ownership but not a native iPhone in-gym experience or adaptive generation.

The owner wants Fitbod's strengths (equipment-tailored workouts, recovery tracking, effort tracking, randomized generation, sticky saved routines) in an app that is local-first, subscription-free, and fully exportable.

## 2. Target user

- Primary: the owner, an iPhone lifter training for strength and muscle at more than one location.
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
| Exclusion respected | 0 appearances of an excluded exercise | Property test |
| Data loss on crash | 0 logged sets lost after force-quit or crash mid-workout, across 20 trials | Manual and automated kill test |
| Offline | 100% of v1 features work in airplane mode | Manual checklist in airplane mode |
| Export round trip | Export then import restores 100% of workouts, sets, routines, profiles, and preferences | Automated round-trip test comparing record counts and field values |
| Recovery accuracy vs spec | Recovery values match the documented formula for all fixture histories | Unit tests on fixtures |
| Owner adoption | Owner logs every workout in Hearth Fit for 4 consecutive weeks and does not renew another workout subscription | Owner report after 4 weeks of dogfooding |

## 4. v1 scope

1. **Equipment profiles:** multiple named profiles, starter templates, granular inventory, per-equipment increments and maximums, bar and plate setup, lb/kg.
2. **Workout generation:** on-demand workout from profile, recovery, goal, split, duration, and history; regenerate and per-exercise reroll; variability control; "why this" explanation.
3. **Sticky routines and exercises:** save routines with three reload modes (weight-update mode keeps varied reps); pin exercises; lock exercises within a generated workout; prefer more, prefer less, exclude.
4. **Recovery:** per-muscle recovery percentage with primary and secondary weighting, front and back body map, manual override, recovery-aware muscle selection that avoids consecutive-day repeats unless the split requires them.
5. **Logging:** fast set logging, set types, optional RIR/RPE, previous values inline, auto rest timer with Live Activity and Dynamic Island, haptics, supersets, reorder/add/remove, crash-safe persistence, full offline use.
6. **Progression:** targets from history and effort, increment-aware progression, rep ranges, warm-up sets, plate calculator, PRs, estimated 1RM.
7. **Library:** built-in exercises with muscles, equipment, movement pattern, and text cues; custom exercises.
8. **Analytics:** history calendar, weekly sets per muscle, per-exercise strength trend, consistency.
9. **Data ownership:** on-device database, no account, full JSON export and import, CSV export.

## 5. Non-goals for v1

- Apple Watch app (P2).
- HealthKit read and write, readiness from sleep and HRV (P2).
- Importers from Fitbod, Hevy, Strong (P2).
- iCloud sync (P2). Self-hosted sync (P3).
- Optional own-key coaching (P3).
- Hybrid sticky-plus-generated mode and weekday scheduling (P2).
- Generated cardio, mobility, or HIIT sessions.
- Social features, sharing, nutrition, Android, web, desktop.
- Video demos.
- Any subscription, ads, account, or telemetry.

## 6. Dependencies

| Dependency | Use | v1? |
| --- | --- | --- |
| iOS, SwiftUI | App | Yes |
| ActivityKit | Live Activity and Dynamic Island rest timer | Yes |
| On-device database (for example SwiftData or SQLite) | Local storage | Yes; choice is engineering's |
| Exercise dataset | Library seed | Yes; license must allow AGPL-3.0 distribution, to be checked before use |
| Apple Developer Program | Device builds, TestFlight, Live Activities on device | Yes |
| HealthKit | Workouts, body metrics, sleep, HRV | P2 |
| watchOS | Watch app | P2 |
| CloudKit (private database) | iCloud sync | P2 |
| Self-hosted sync server | Optional sync | P3 |
| User-supplied model endpoint and key | Optional coaching | P3 |

No Hearth-run server is required for v1.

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
| Sync conflict (P2/P3) | Overwritten history | Append-only set records; last-write-wins only on editable metadata; keep conflict copies |
| Unsafe changes from optional coaching (P3) | Dangerous weight jumps | Advisory only; confirmation required; same equipment and increment validation as the engine; cap increase per session |
| Exercise dataset license | Cannot distribute under AGPL-3.0 | Check license before bundling; otherwise build the library in-house |
| Scope creep | Late v1 | Non-goals above; cuts in roadmap |

## 8. Acceptance criteria

v1 is accepted when all are true:

1. First launch works with no account and no network; user picks or edits a starter equipment profile.
2. User can create at least 3 profiles and switch between them; the generated workout changes to fit the new profile.
3. Across 1,000 generated workouts on starter and custom profiles, zero exercises require missing equipment, and zero targets are off-increment or above maximum.
4. Generation finishes in under 1 second on device for 50 consecutive generations.
5. User can set goal, split, duration, and variability, and each changes the generated workout in the documented direction.
6. An excluded exercise never appears; a pinned exercise appears whenever its muscles are trained and the profile supports it; a locked exercise survives regenerate.
7. A saved routine loads in all three modes; the weight-update mode preserves a 12, 10, 8 rep scheme.
8. Body map shows per-muscle recovery; editing a muscle's recovery changes the next generated workout's muscle choice and is labeled as manual.
9. Logging a prescribed set takes 1 tap; completing a set starts the rest timer; the timer appears as a Live Activity.
10. After force-quit mid-workout, reopening restores the workout with every logged set, in 20 of 20 trials.
11. All v1 features pass a manual checklist in airplane mode.
12. JSON export then import restores all data; CSV export has one row per set with date, exercise, set type, weight, unit, reps, and effort.
13. No analytics or tracking SDK is present; the app makes no network requests in v1.
14. README and docs describe only shipped behavior.

## 9. Assumptions

Marked as assumptions until the owner confirms.

- A1. Strength and hypertrophy lifting first. Cardio and mobility are not generated in v1.
- A2. iPhone first; Apple Watch and HealthKit in P2.
- A3. Data lives on device in v1. iCloud sync in P2, self-hosted sync in P3.
- A4. Workout engine is deterministic and on device. Optional own-key coaching is P3 and advisory only.
- A5. License AGPL-3.0, matching Hearth Mail and Hearth Money.
- A6. Free and open source, no paid tier.
- A7. Repo is public, like the other Hearth repos, so docs contain no personal details.

## 10. Open questions

1. Training mix: mostly lifting, or should running, HIIT, and mobility be generated workouts too?
2. Apple Watch and Apple Health: must live Watch logging and two-way Health sync be in v1, or is P2 acceptable?
3. Data home: on device plus iCloud, or is a self-hosted backend with an own-key model wanted earlier?
4. Fitbod friction: what is the most annoying thing Fitbod or other apps do during a set?
5. Which equipment profiles does the owner actually use (home, gym, hotel), and what increments and maximums does each have?
6. Exercise media: are text cues enough for v1?
7. Distribution: TestFlight only for the owner, or App Store release?
