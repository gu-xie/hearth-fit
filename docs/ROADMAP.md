# Hearth Fit Roadmap

Ordered by value over effort. Work proceeds by phase. The [current build](../README.md#in-the-app) covers part of Phase 1.

## Phase 0 · Product discovery

- Vision, competitive analysis, capabilities, PRD, roadmap. Done as drafts.
- Discovery identified strength training, exercise preferences, flexible splits and heavy-lift warm-ups as priorities. The owner later replaced the original two-way Health plan with read-only history and independent recording in Apple Fitness.
- The owner chose iOS with on-device storage, private iCloud sync planned for Phase 1, TestFlight first and first-class iPhone Duo support. There is no Hearth server or web app. Optional Live audio is subject to Google’s data terms. Injury-pattern filtering remains deferred past v1.
- Remaining open questions in [PRD.md](PRD.md).
- Turn v1 scope into tracked GitHub issues on this repo.

## Phase 1 · v1 iPhone core (in progress)

[Blue Steel](../design/brand/README.md) is the selected identity. The [native iPhone project](../HearthFit.xcodeproj) now covers an offline loop from gym selection to a saved workout. Today supports pinned lifts, Mix, set diagrams and per-side weight changes. Week shows working sets by day. Muscles pairs front and back estimates with training history. Journal can reuse a session at another gym. The app restores logged sets after interruption. The list below describes the full phase, including upcoming work.

Goal: the owner replaces Fitbod for daily lifting. Strength-first.

Version 0.1.0 (6) adds a personal training profile during setup, a read-only Health check, and a next-day recommendation based on the latest workout you label. Dip bars unlock two new exercises with offline guides.

Version 0.1.0 (5) adds goal and days-per-week setup, customizable equipment, optional bench press, back squat and deadlift sets, guided starts and [Journal reviews](APPLE_HEALTH.md). See [training rules](TRAINING.md) and [offline previews](../design/motion/README.md).

1. On-device data model, exercise library seed, equipment profiles with increments and maximums.
2. Logging: set entry, set types, rest timer, Live Activity, crash safety, offline.
3. Recovery model and body map, including imported Apple Health cardio.
4. Deterministic generation from equipment, recovery, goals, training method, duration and exercise ratings. Allow day choices, one-off light sessions and clear explanations.
5. Sticky routines, pins, locks, equipment-aware swaps, and exercise preferences (Preferred, Neutral, Deprioritize, Exclude) with an optional short tag or note.
6. Exercise tiers, automatic heavy compound warm-up ramps, loading schemes (ramp / pyramid, top set + back-off, double progression), progression targets, plate calculator, PRs, estimated 1RM.
7. Read-only Apple Health history, optional workout metrics, one entry for matched strength sessions and private reviews with effort and per-muscle soreness.
8. Basic analytics, JSON and CSV export, JSON import.
9. On-device storage, purely iOS, no server.
10. Private iCloud sync (CloudKit private database) for workouts, equipment profiles, routines, and preferences, with offline queue and conflict merge.
11. First-class iPhone Duo layouts.

The first [internal TestFlight build](../Distribution/README.md) is version 0.1.0 (1).

Exit: all v1 acceptance criteria in the PRD pass, and the owner logs 4 consecutive weeks in Hearth Fit.

## Phase 2: Apple Watch and migration

Goal: wrist logging and easy switching.

1. Importers for Fitbod, Hevy, and Strong CSV exports. High value for switchers, low effort.
2. HealthKit read for body metrics, sleep, HRV, and resting heart rate.
3. Apple Watch app (deferred by owner from v1): start, log, swap, and finish without the iPhone.
4. Injury-pattern filtering or warnings across related movements (future; owner undecided).
5. Readiness from sleep, HRV, and resting heart rate, bounded and explained.
6. Hybrid sticky-plus-generated mode, weekday scheduling, widgets.
7. Progression rules per exercise, muscle balance analytics.

## Live Coach pilot

The [Gemini Live pilot](LIVE_COACH.md) brings forward voice control from Phase 3. Users enter a personal paid key in Settings. Google receives audio only during an explicit Live session. The local engine validates the request and a tap confirms each edit. Other providers and questions over workout history remain future work.

## Phase 3: Optional own-key coaching

Goal: optional advisory coaching without a Hearth server.

1. Optional coaching that calls the user's chosen model endpoint directly from the device with the user's key.
2. Optional coaching with the user's own model endpoint and key: weekly review, plan critique, questions about history. Advisory only, validated like engine output.
3. Network log for outbound requests.
4. Deload suggestions and per-user recovery tuning.
5. iPad layout.

## Cuts

| Cut | Why |
| --- | --- |
| Social feed, sharing, leaderboards | Needs servers and moderation; no value for a solo lifter who wants ownership. |
| Nutrition and calorie tracking | Separate product problem; dilutes the workout focus. |
| Web app, self-hosted sync server, Android, desktop | Workouts stay on iPhone without a Hearth server. The optional voice service has separate data terms. |
| Injury-pattern filtering in v1 | Owner deferred it; v1 preferences stay simple and reliable. |
| Paid tiers or subscriptions | Contradicts the Hearth no-subscription principle. |
| Generated cardio, HIIT, mobility | Owner: strength-first; do not compete with cardio apps. Cardio is imported from Apple Health. |
| Apple Watch live logging in v1 | Owner: not needed on day one. Phase 2 / future. |
| Third-party wearable integrations beyond Apple Health | Apple Health already aggregates Apple Watch data. |
| Language-model-driven generation | Non-deterministic, needs network, can propose impossible loads. Engine stays deterministic; models advise. |
