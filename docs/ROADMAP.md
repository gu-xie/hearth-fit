# Hearth Fit Roadmap

Ordered by value over effort. Phases are sequential; items inside a phase can run in parallel when they touch different areas.

## Phase 0: Product discovery (current)

- Vision, competitive analysis, capabilities, PRD, roadmap. Done as drafts.
- Owner answered the first grilling questions: strength-first; two-way Apple Health in v1; Apple Watch deferred; three Fitbod pain points (hated exercises, split switching, heavy-lift warm-ups and loading) are v1 differentiators.
- Owner locked: purely iOS with on-device storage and private iCloud sync (no server, no web app, zero external data retention); injury-pattern filtering deferred past v1; TestFlight first; first-class iPhone Duo support; private iCloud sync in Phase 1 / v1.
- Remaining open questions in [PRD.md](PRD.md).
- Turn v1 scope into tracked GitHub issues on this repo.

## Phase 1: v1 iPhone core

Goal: the owner replaces Fitbod for daily lifting. Strength-first.

**First-class differentiators in v1:** exercise preferences with optional tag or note; one-tap session split and mood switch; heavy compound warm-up ramps and loading schemes.

1. On-device data model, exercise library seed, equipment profiles with increments and maximums.
2. Logging: set entry, set types, rest timer, Live Activity, crash safety, offline.
3. Recovery model and body map, including imported Apple Health cardio.
4. Deterministic generation: equipment, recovery, goal, split, duration, variability, explanations, and one-tap session split and mood switch (including Light / Recovery day).
5. Sticky routines, pins, locks, equipment-aware swaps, and exercise preferences (Preferred, Neutral, Deprioritize, Exclude) with an optional short tag or note.
6. Exercise tiers, automatic heavy compound warm-up ramps, loading schemes (ramp / pyramid, top set + back-off, double progression), progression targets, plate calculator, PRs, estimated 1RM.
7. Two-way Apple Health sync: write strength workouts, read cardio and other workouts into the log and recovery.
8. Basic analytics, JSON and CSV export, JSON import.
9. On-device storage, purely iOS, no server.
10. Private iCloud sync (CloudKit private database) for workouts, equipment profiles, routines, and preferences, with offline queue and conflict merge.
11. First-class iPhone Duo layouts.

Distribution: TestFlight.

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
| Web app, self-hosted sync server, Android, desktop | Owner decided purely iOS with no server, so no external data retention. |
| Injury-pattern filtering in v1 | Owner deferred it; v1 preferences stay simple and reliable. |
| Paid tiers or subscriptions | Contradicts the Hearth no-subscription principle. |
| Generated cardio, HIIT, mobility | Owner: strength-first; do not compete with cardio apps. Cardio is imported from Apple Health. |
| Apple Watch live logging in v1 | Owner: not needed on day one. Phase 2 / future. |
| Video demo library in v1 | Licensing and size cost; text cues first. |
| Third-party wearable integrations beyond Apple Health | Apple Health already aggregates Apple Watch data. |
| Language-model-driven generation | Non-deterministic, needs network, can propose impossible loads. Engine stays deterministic; models advise. |
