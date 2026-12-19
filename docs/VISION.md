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

Primary: the product owner. An iPhone and Apple Watch user who lifts for strength and muscle, trains at more than one place (for example home and a gym, or a hotel while traveling), and likes Fitbod's adaptive workouts but wants to own the data and stop paying a subscription.

Secondary: lifters who already log in Hevy, Strong, or Fitbod and want an adaptive generator without a subscription, with their history intact.

Assumed training focus: strength and hypertrophy lifting. Cardio, mobility, and sport sessions count toward recovery through Apple Health but are not generated in v1. This is an open question in the [PRD](PRD.md).

## What the owner wants (captured so far)

- Equipment-aware workouts. Fitbod asks what equipment you have and tailors the workout to that set. This is the feature called out as the favorite.
- Workouts tailored to different needs: goal, split, duration, experience.
- Muscle recovery tracking.
- Effort-level tracking.
- Randomized routines generated on demand.
- "Sticky" routines: saved routines the user cares about and wants to repeat.
- iOS-centered experience.

## Design principles

1. **Equipment first.** If a movement needs gear the active profile does not have, it is never suggested. Swaps only offer movements the profile supports.
2. **Explain every recommendation.** Each suggested exercise, weight, and swap shows a short reason ("Chest 92% recovered", "Swapped: no cable station in Hotel profile", "Last time 3 x 8 at 60 lb, RIR 3").
3. **Deterministic core.** The workout engine is rule-based and runs on device. Same inputs give the same output, so it is testable and works offline. A language model is optional and advisory.
4. **You stay in control.** Generated is a starting point. Replace, reorder, pin, exclude, or lock anything. Pins and exclusions persist until changed.
5. **Log in seconds.** Logging a set as prescribed takes one tap. Changing weight or reps takes at most two more.
6. **Never lose a set.** Every set is written to disk when logged. A crash, force-quit, or dead battery mid-workout loses nothing.
7. **Weights you can actually load.** Targets are rounded to the increments and capped at the maximums in the active equipment profile.
8. **Native Apple craft.** SwiftUI, HealthKit, Live Activities, Dynamic Island, haptics, widgets. Follows the platform rather than imitating it.

## Anti-goals

- **No social feed, followers, leaderboards, or sharing.** Hevy and Boostcamp compete there. It adds servers and moderation and does nothing for a solo lifter.
- **No nutrition, calorie, or diet tracking.** Out of scope for a workout app.
- **No subscription, ads, or in-app purchase for core features.**
- **No required account or Hearth-run cloud.**
- **No generated coaching advice that changes loads without the user confirming.**
- **No Android, web, or desktop app in the first releases.** iPhone and Apple Watch first.
- **No video production pipeline.** Exercise instructions start as text cues and illustrations; licensed video is a later decision.
- **No medical or injury-rehab claims.** Recovery values are estimates, labeled as such.
