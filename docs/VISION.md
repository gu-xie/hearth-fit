# Hearth Fit Vision

Status: Product Discovery, draft for review. December 2026.

## Thesis

A lifter should get workouts tailored to their equipment, recovery, and effort without renting them. The best adaptive workout generator on iPhone today, Fitbod, is subscription-only: $15.99 per month or $95.99 per year on its US website, with a 7-day trial and no free plan (see [COMPETITIVE_ANALYSIS.md](COMPETITIVE_ANALYSIS.md)). The free and self-hosted alternatives are loggers or web apps, not adaptive native iPhone apps.

Hearth Fit combines Fitbod-style adaptive generation with full data ownership. It runs on the phone, works offline, and costs nothing to keep using.

## The Hearth philosophy, applied to fitness

| Hearth principle | What it means in Hearth Fit |
| --- | --- |
| Local-first | Workout history, equipment profiles, recovery state, and routines are stored in an on-device database. Every core feature works in airplane mode. |
| No subscription lock-in | Generation, recovery tracking, saved routines, analytics, and export are all included. Nothing core sits behind a paywall. |
| Bring your own systems | Cross-device sync uses iCloud or a server you host. Optional coaching uses a model endpoint you choose with your own key. |
| You own your data | One-tap export of everything to open JSON and CSV. Import history from Fitbod, Hevy, and Strong CSV exports. |
| No telemetry by default | No analytics SDKs, no tracking, no account required to use the app. |

## Target user

Primary: the product owner. An iPhone user who lifts for strength and muscle, trains at more than one place (for example home and a gym, or a hotel while traveling), and likes Fitbod's adaptive workouts but wants to own the data and stop paying a subscription.

Secondary: lifters who already log in Hevy, Strong, or Fitbod and want an adaptive generator without a subscription, with their history intact.

Training focus, confirmed by the owner: **strength training first**. Hearth Fit does not try to compete with dedicated cardio or running apps. Cardio and other activities are pulled in from Apple Health and woven into the training log and the muscle and systemic recovery model (for example, a 5-mile run lowers leg recovery). Hearth Fit does not generate cardio sessions.

## What the owner wants (captured so far)

- Equipment-aware workouts. Fitbod asks what equipment you have and tailors the workout to that set. This is the feature called out as the favorite.
- Workouts tailored to different needs: goal, split, duration, experience.
- Muscle recovery tracking.
- Effort-level tracking.
- Randomized routines generated on demand.
- "Sticky" routines: saved routines the user cares about and wants to repeat.
- iOS-centered experience.
- Strength-first, with two-way Apple Health sync in v1. Apple Watch live logging is not needed on day one.
- Fix three Fitbod pain points, each a first-class v1 differentiator:
  1. **Hated exercises keep coming back.** Easy controls to say which exercises you like and which you avoid, with reasons: injury, incompatibility, or dislike.
  2. **Hard to switch splits.** One-tap switching between Push/Pull/Legs, Upper/Lower, Full Body, or a light day, because sometimes you are just in the mood for something different.
  3. **Heavy lifts get no warm-up and flat loading.** Squats, deadlifts, and bench press need warm-up ramp sets and progressively increasing weights. The owner reports Fitbod giving the first exercise of the day as, for example, 200 lb for four straight sets with no warm-up.

## Design principles

1. **Equipment first.** If a movement needs gear the active profile does not have, it is never suggested. Swaps only offer movements the profile supports.
2. **Explain every recommendation.** Each suggested exercise, weight, and swap shows a short reason ("Chest 92% recovered", "Swapped: no cable station in Hotel profile", "Last time 3 x 8 at 60 lb, RIR 3").
3. **Deterministic core.** The workout engine is rule-based and runs on device. Same inputs give the same output, so it is testable and works offline. A language model is optional and advisory.
4. **You stay in control.** Generated is a starting point. Replace, reorder, pin, exclude, or lock anything. Pins and exclusions persist until changed.
5. **Log in seconds.** Logging a set as prescribed takes one tap. Changing weight or reps takes at most two more.
6. **Never lose a set.** Every set is written to disk when logged. A crash, force-quit, or dead battery mid-workout loses nothing.
7. **Weights you can actually load.** Targets are rounded to the increments and capped at the maximums in the active equipment profile.
8. **Respect heavy lifts.** A heavy compound is never prescribed cold. Warm-up ramp sets come first, and working sets follow a loading scheme rather than one flat weight.
9. **Today's mood is not a settings change.** Switching today's split or intensity never resets the long-term profile, equipment, or recovery history.
10. **Native Apple craft.** SwiftUI, HealthKit, Live Activities, Dynamic Island, haptics, widgets. Follows the platform rather than imitating it.

## Anti-goals

- **No social feed, followers, leaderboards, or sharing.** Hevy and Boostcamp compete there. It adds servers and moderation and does nothing for a solo lifter.
- **No nutrition, calorie, or diet tracking.** Out of scope for a workout app.
- **No subscription, ads, or in-app purchase for core features.**
- **No required account or Hearth-run cloud.**
- **No generated coaching advice that changes loads without the user confirming.**
- **No Android, web, or desktop app in the first releases.** iPhone first; Apple Watch later.
- **No competition with cardio or running apps.** No generated cardio, pace, or route tracking. Cardio enters through Apple Health.
- **No video production pipeline.** Exercise instructions start as text cues and illustrations; licensed video is a later decision.
- **No medical or injury-rehab claims.** Recovery values are estimates, labeled as such.

## Architecture options: on device and bring your own (open decision)

The owner wants to think through what "on device" and "bring your own / self-hosted" mean for an iPhone-first app. This stays an **open product decision**. Both options share the same base: the phone holds the data, every core feature works offline, and full JSON/CSV export is always available.

| | Option A: On device + private iCloud | Option B: On device + optional self-hosted Hearth sync server |
| --- | --- | --- |
| Data home | On-device database (SQLite or SwiftData) | Same on-device database |
| Sync | Private iCloud (CloudKit) across the user's own Apple devices | Optional server the user runs (Mac mini, NAS, Docker), like Hearth Money's self-hosted edition; can coexist with or replace iCloud |
| Export | Open JSON and CSV, full import | Same, plus server-side API access to your own data |
| Optional smart features | Optional own-key model endpoint for coaching | Same |
| Extra value | Nothing to host; Apple handles sync | Web view, analytics on a bigger screen, non-Apple devices, full control of where data sits |
| Cost to build | Lower | Higher: server, auth, conflict handling, deployment |
| Cost to user | None beyond iCloud | Running and maintaining a server |
| Main risks | Tied to Apple ID and iCloud availability; CloudKit limits | Operational burden; security of an exposed server |

Product recommendation for sequencing (not a decision): build the shared base in v1 (on-device database, export, import, Apple Health). Decide between A, B, or A then B before Phase 2 sync work starts. Apple Health already gives a second copy of completed workouts in Apple's store, which lowers the cost of having no sync in v1.
