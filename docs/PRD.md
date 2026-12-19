# Hearth Fit PRD: v1 iPhone Core

Status: Draft for review. December 2026. Product discovery.
Repo copy: `docs/PRD.md` in `gu-xie/hearth-fit`.

## 1. Problem

Adaptive workout apps that tailor sessions to equipment, recovery, and effort are subscription products. Fitbod, the reference app, is subscription-only at $15.99 per month or $95.99 per year on its US website, with no free plan. Free loggers such as Hevy and Strong are fast but do not generate equipment-aware workouts. Self-hosted open-source tools such as wger and Ryot give data ownership but not a native iPhone in-gym experience or adaptive generation.

The owner wants Fitbod's strengths (equipment-tailored workouts, recovery tracking, effort tracking, randomized generation, sticky saved routines) in an app that is local-first, subscription-free, and fully exportable.

The owner also named three Fitbod pain points. Each becomes a first-class v1 differentiator:

1. **Hated exercises.** Fitbod often recommends exercises the owner hates. Hearth Fit needs easy controls for liked and avoided exercises, with reasons such as injury or incompatibility.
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
| Preference tap cost | Set a preference level in 1 tap; add a reason in 1 more tap | UI test |
| Session split switch | Switch today's split or mood in 1 tap from the generator screen; 0 changes to default split, equipment profile, preferences, or recovery history | UI test plus state comparison before and after |
| Heavy compound warm-up | 100% of Heavy Compound exercises that are first of the day or first for a cold muscle group have at least 3 warm-up ramp sets below the working weight, in ascending order | Property test over 1,000 generations |
| Non-flat loading | Heavy Compound working sets use the assigned loading scheme; for ramp / pyramid and top set + back-off, working-set weights are not all identical | Unit and property tests per scheme |
| Apple Health write | 100% of completed Hearth Fit strength workouts appear in Apple Health | Device test with Health permissions granted |
| Apple Health read | 100% of new external workouts in Apple Health appear in the Hearth Fit log after sync, with 0 duplicates of Hearth Fit's own workouts | Device test with seeded Health workouts |
| Cardio affects recovery | A seeded run in Apple Health lowers leg recovery versus the same history without the run | Fixture test |
| Data loss on crash | 0 logged sets lost after force-quit or crash mid-workout, across 20 trials | Manual and automated kill test |
| Offline | 100% of v1 features work in airplane mode | Manual checklist in airplane mode |
| Export round trip | Export then import restores 100% of workouts, sets, routines, profiles, and preferences | Automated round-trip test comparing record counts and field values |
| Recovery accuracy vs spec | Recovery values match the documented formula for all fixture histories | Unit tests on fixtures |
| Owner adoption | Owner logs every workout in Hearth Fit for 4 consecutive weeks and does not renew another workout subscription | Owner report after 4 weeks of dogfooding |

## 4. v1 scope

1. **Equipment profiles:** multiple named profiles, starter templates, granular inventory, per-equipment increments and maximums, bar and plate setup, lb/kg.
2. **Workout generation:** on-demand workout from profile, recovery, goal, split, duration, and history; regenerate and per-exercise reroll; variability control; "why this" explanation.
   - **Differentiator: one-tap session split and mood switch.** On the generator screen, switch today's session between Push, Pull, Legs, Upper, Lower, Full Body, Fresh Muscle Groups, or Light / Recovery day. Applies to today only and never resets the long-term default split, equipment profile, preferences, or recovery history.
3. **Sticky routines and exercises:** save routines with three reload modes (weight-update mode keeps varied reps); pin exercises; lock exercises within a generated workout.
   - **Differentiator: exercise preferences with reasons.** One tap sets Preferred / Favorite, Neutral, Deprioritize, or Exclude / Never Recommend, with an optional structured reason: Injury / joint pain, Equipment / setup incompatibility, or Personal dislike. Excluded exercises never appear in generated routines or swap suggestions. Injury reasons can optionally warn about or filter exercises with related movement patterns. One screen manages all preferences.
4. **Recovery:** per-muscle recovery percentage with primary and secondary weighting, front and back body map, manual override, recovery-aware muscle selection that avoids consecutive-day repeats unless the split requires them. Cardio and other workouts imported from Apple Health reduce recovery for the muscles they use and add systemic fatigue.
5. **Logging:** fast set logging, set types, optional RIR/RPE, previous values inline, auto rest timer with Live Activity and Dynamic Island, haptics, supersets, reorder/add/remove, crash-safe persistence, full offline use.
6. **Progression:** targets from history and effort, increment-aware progression, rep ranges, plate calculator, PRs, estimated 1RM.
   - **Differentiator: heavy compound warm-ups and loading schemes.** Every exercise has a tier: Heavy Compound (squat, deadlift, bench press, overhead press, barbell row), Secondary Compound, or Isolation / Accessory. Heavy Compounds automatically get structured warm-up ramp sets (empty bar or lightest load, about 40%, about 60%, about 80%, reps decreasing as weight rises), always when the lift is first of the day or first for a cold muscle group. Working sets follow a loading scheme: straight, ramp / pyramid, top set + back-off, or double progression, chosen by tier and goal, overridable per exercise. Ramp weights respect profile increments.
7. **Library:** built-in exercises with muscles, equipment, movement pattern, and text cues; custom exercises.
8. **Analytics:** history calendar, weekly sets per muscle, per-exercise strength trend, consistency.
9. **Data ownership:** on-device database, no account, full JSON export and import, CSV export.
10. **Two-way Apple Health sync:** write completed strength workouts to Apple Health; read cardio and other workouts from Apple Health into the training log and recovery model. Strength-first: no generated cardio.

## 5. Non-goals for v1

- Apple Watch live logging and Watch app (Phase 2 / future; owner says not needed on day one).
- Readiness from sleep and HRV, body metrics from HealthKit (P2). Workout read and write are in v1.
- Importers from Fitbod, Hevy, Strong (P2).
- Cross-device sync of any kind in v1. iCloud sync and self-hosted sync depend on the architecture decision in section 6a.
- Optional own-key coaching (P3).
- Hybrid sticky-plus-generated mode and weekday scheduling (P2).
- Generated cardio, mobility, or HIIT sessions, and competing with dedicated cardio or running apps.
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
| HealthKit | Write strength workouts; read external workouts (cardio and other) | Yes |
| HealthKit | Body metrics, sleep, HRV, resting heart rate | P2 |
| watchOS | Watch app | P2 |
| CloudKit (private database) | iCloud sync, architecture Option A | P2, pending decision |
| Self-hosted sync server | Optional sync, architecture Option B | P3, pending decision |
| User-supplied model endpoint and key | Optional coaching | P3 |

No Hearth-run server is required for v1.

## 6a. Architecture: on device and bring your own (open decision)

The owner wants to think through what on-device and bring-your-own / self-hosted mean for an iPhone-first app. Not locked.

**Shared base (v1, both options):** on-device database (SQLite or SwiftData), all core features offline, full JSON and CSV export, JSON import, two-way Apple Health sync, no account.

| | Option A: On device + private iCloud | Option B: On device + optional self-hosted Hearth sync server |
| --- | --- | --- |
| Sync | Private iCloud database across the user's Apple devices | Optional server the user runs, as in Hearth Money's self-hosted edition |
| Extra value | Nothing to host | Web or desktop view, larger-screen analytics, non-Apple devices, user controls where data sits |
| Build cost | Lower | Higher: server, auth, conflicts, deployment |
| Main risks | Depends on Apple ID and iCloud | Server operations and exposure |

Sequencing recommendation, not a decision: ship the shared base in v1 and decide A, B, or A then B before Phase 2 sync work. Optional own-key coaching is independent of this choice and stays P3.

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
| HealthKit permission denied or partial | Missing imports or writes | App works fully without Health access; show sync status; retry imports when permission is granted |
| Duplicate workouts from Health | Inflated recovery fatigue and history | Tag workouts Hearth Fit writes; ignore those on read; dedupe external workouts by HealthKit UUID |
| Wrong muscle mapping for imported cardio | Wrong recovery values | Documented activity-to-muscle table; editable; show imported activity's effect on the body map |
| Exclusion bypass through sticky routine | Hated exercise reappears | Sticky reload checks exclusions and offers a swap |
| Session split switch leaks into plan | Long-term split changes unexpectedly | Session override stored separately from the default split; state comparison test |
| Warm-up ramp overshoots or ignores increments | Unloadable warm-up weights | Ramp weights rounded down to profile increments; never above first working weight |
| Scope creep | Late v1 | Non-goals above; cuts in roadmap |

## 8. Acceptance criteria

v1 is accepted when all are true:

1. First launch works with no account and no network; user picks or edits a starter equipment profile.
2. User can create at least 3 profiles and switch between them; the generated workout changes to fit the new profile.
3. Across 1,000 generated workouts on starter and custom profiles, zero exercises require missing equipment, and zero targets are off-increment or above maximum.
4. Generation finishes in under 1 second on device for 50 consecutive generations.
5. User can set goal, split, duration, and variability, and each changes the generated workout in the documented direction.
6. An excluded exercise never appears in generated workouts, regenerations, rerolls, swap suggestions, or sticky routine reloads; a pinned exercise appears whenever its muscles are trained and the profile supports it; a locked exercise survives regenerate.
7. A saved routine loads in all three modes; the weight-update mode preserves a 12, 10, 8 rep scheme.
8. Body map shows per-muscle recovery; editing a muscle's recovery changes the next generated workout's muscle choice and is labeled as manual.
9. Logging a prescribed set takes 1 tap; completing a set starts the rest timer; the timer appears as a Live Activity.
10. After force-quit mid-workout, reopening restores the workout with every logged set, in 20 of 20 trials.
11. All v1 features pass a manual checklist in airplane mode.
12. JSON export then import restores all data; CSV export has one row per set with date, exercise, set type, weight, unit, reps, and effort.
13. No analytics or tracking SDK is present; the app makes no network requests in v1 other than Apple Health and system services.
14. README and docs describe only shipped behavior.
15. **Preferences with reasons:** any exercise can be set to Preferred / Favorite, Neutral, Deprioritize, or Exclude / Never Recommend in one tap, with an optional reason of Injury / joint pain, Equipment / setup incompatibility, or Personal dislike. Preferred exercises appear more often than Neutral and Deprioritize less often, measured over 1,000 seeded generations. With an injury reason, related movement patterns show a warning, and filtering them removes them from generation and swaps. The preference manager lists every preference with level and reason.
16. **Session split and mood switch:** from the generator screen, one tap switches today's session to Push, Pull, Legs, Upper, Lower, Full Body, Fresh Muscle Groups, or Light / Recovery day, and the workout regenerates for that choice. Default split, equipment profile, preferences, and recovery history are unchanged afterward. The next new session uses the default split. A Light / Recovery day has fewer working sets and higher target RIR than a normal day for the same inputs.
17. **Heavy compound warm-ups:** every library exercise has a tier (Heavy Compound, Secondary Compound, Isolation / Accessory). Squat, deadlift, bench press, overhead press, and barbell row are Heavy Compound. When a Heavy Compound is first of the day or first for a cold muscle group, it has at least 3 warm-up ramp sets in ascending weight below the first working set (for example empty bar, about 40%, about 60%, about 80%), rounded to profile increments. A generated 200 lb heavy compound is never prescribed as straight working sets with no ramp.
18. **Loading schemes:** each exercise's working sets follow its scheme. Ramp / pyramid sets ascend in weight; top set + back-off has one heaviest set followed by lighter sets; double progression adds reps within the range before adding weight. The user can change the scheme per exercise.
19. **Two-way Apple Health:** with permission granted, each completed Hearth Fit strength workout is written to Apple Health; new cardio and other workouts in Apple Health appear in the Hearth Fit log and reduce recovery for the mapped muscles; Hearth Fit's own workouts are not re-imported. With permission denied, all other features work.

## 9. Assumptions

Marked as assumptions until the owner confirms.

- A1. Confirmed by owner: strength training first; cardio is imported from Apple Health, not generated.
- A2. Confirmed by owner: two-way Apple Health sync in v1; Apple Watch live logging deferred to Phase 2 / future.
- A3. Data lives on device in v1. Sync architecture (iCloud vs self-hosted) is an open decision, see 6a.
- A4. Workout engine is deterministic and on device. Optional own-key coaching is P3 and advisory only.
- A5. License AGPL-3.0, matching Hearth Mail and Hearth Money.
- A6. Free and open source, no paid tier.
- A7. Repo is public, like the other Hearth repos, so docs contain no personal details.

## 10. Open questions

1. **Key open decision: architecture.** Option A (on device + private iCloud) or Option B (on device + optional self-hosted Hearth sync server), or A then B? See section 6a.
2. Injury reason behavior: warn by default, or filter related movements by default?
3. Default loading scheme per tier and goal: which scheme should Heavy Compounds use by default for strength vs hypertrophy?
4. Light / Recovery day: fixed reduction (for example about half the working sets), or scaled by recovery?
5. Which equipment profiles does the owner actually use (home, gym, hotel), and what increments and maximums does each have?
6. Exercise media: are text cues enough for v1?
7. Distribution: TestFlight only for the owner, or App Store release?
