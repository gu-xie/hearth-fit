# Hearth Fit Roadmap

Ordered by value over effort. Phases are sequential; items inside a phase can run in parallel when they touch different areas.

## Phase 0: Product discovery (current)

- Vision, competitive analysis, capabilities, PRD, roadmap. Done as drafts.
- Owner answers the open questions in [PRD.md](PRD.md).
- Turn v1 scope into tracked GitHub issues on this repo.

## Phase 1: v1 iPhone core

Goal: the owner replaces Fitbod for daily lifting.

1. On-device data model, exercise library seed, equipment profiles with increments and maximums.
2. Logging: set entry, set types, rest timer, Live Activity, crash safety, offline.
3. Recovery model and body map.
4. Deterministic generation: equipment, recovery, goal, split, duration, variability, explanations.
5. Sticky routines, pins, locks, preferences, equipment-aware swaps.
6. Progression targets, plate calculator, warm-ups, PRs, estimated 1RM.
7. Basic analytics, JSON and CSV export, JSON import.

Exit: all v1 acceptance criteria in the PRD pass, and the owner logs 4 consecutive weeks in Hearth Fit.

## Phase 2: Apple Watch, Apple Health, migration

Goal: wrist-first logging, readiness inputs, and easy switching.

1. Importers for Fitbod, Hevy, and Strong CSV exports. High value for switchers, low effort.
2. HealthKit write (workouts) and read (body metrics, external workouts into recovery).
3. Apple Watch app that can start, log, swap, and finish without the iPhone.
4. iCloud private sync across the owner's devices.
5. Readiness from sleep, HRV, and resting heart rate, bounded and explained.
6. Hybrid sticky-plus-generated mode, weekday scheduling, widgets.
7. Progression rules per exercise, muscle balance analytics.

## Phase 3: Self-hosted sync and optional own-key coaching

Goal: full Hearth ownership story for users who want more than iCloud.

1. Optional self-hosted sync server, aligned with Hearth Money's self-hosted model.
2. Optional coaching with the user's own model endpoint and key: weekly review, plan critique, questions about history. Advisory only, validated like engine output.
3. Network log for outbound requests.
4. Deload suggestions and per-user recovery tuning.
5. iPad layout.

## Cuts

| Cut | Why |
| --- | --- |
| Social feed, sharing, leaderboards | Needs servers and moderation; no value for a solo lifter who wants ownership. |
| Nutrition and calorie tracking | Separate product problem; dilutes the workout focus. |
| Android, web, desktop in early phases | Product is iOS-centered by design. |
| Paid tiers or subscriptions | Contradicts the Hearth no-subscription principle. |
| Generated cardio, HIIT, mobility in v1 | Owner's stated focus is Fitbod-style lifting; revisit after the training-mix question. |
| Video demo library in v1 | Licensing and size cost; text cues first. |
| Third-party wearable integrations beyond Apple Health | Apple Health already aggregates Apple Watch data. |
| Language-model-driven generation | Non-deterministic, needs network, can propose impossible loads. Engine stays deterministic; models advise. |
