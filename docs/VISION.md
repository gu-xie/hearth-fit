# Hearth Fit Vision

December 2026 draft. The [current iPhone build](../README.md#in-the-app) implements part of this vision. [Blue Steel](../design/brand/README.md) is the selected visual identity.

## Thesis

A lifter should get workouts tailored to their equipment, recovery, and effort without renting them. The best adaptive workout generator on iPhone today, Fitbod, is subscription-only: $15.99 per month or $95.99 per year on its US website, with a 7-day trial and no free plan (see [COMPETITIVE_ANALYSIS.md](COMPETITIVE_ANALYSIS.md)). The free and self-hosted alternatives are loggers or web apps, not adaptive native iPhone apps.

Hearth Fit is a training journal that knows what you can lift at each gym. Pin what you want to train, mix the rest and see the weight change at each set. The journal lives on the phone, works offline and costs nothing to keep using.

## The Hearth philosophy, applied to fitness

| Hearth principle | What it means in Hearth Fit |
| --- | --- |
| Local-first | Workout history, equipment profiles, recovery state, and routines are stored in an on-device database. Every core feature works in airplane mode. |
| No subscription lock-in | Generation, recovery tracking, saved routines, analytics, and export are all included. Nothing core sits behind a paywall. |
| Bring your own systems | Cross-device sync uses your private iCloud. Optional coaching calls a model endpoint you choose with your own key, directly from the device. |
| You own your data | One-tap export of everything to open JSON and CSV. Import history from Fitbod, Hevy, and Strong CSV exports. |
| No telemetry by default | No analytics SDKs, no tracking, no account required to use the app. |

## Target user

Primary: the product owner. An iPhone user who lifts for strength and muscle, trains at more than one place (for example home and a gym, or a hotel while traveling), and likes Fitbod's adaptive workouts but wants to own the data and stop paying a subscription.

Secondary: lifters who already log in Hevy, Strong, or Fitbod and want an adaptive generator without a subscription, with their history intact.

Hearth Fit focuses on strength training. A lifter can track in Apple Fitness or Workout on Apple Watch, log sets in Hearth Fit and review the session in one place. Optional read-only Apple Health history brings in other activities. A recent run, for example, can lower the estimate for the legs.

## What the owner wants (captured so far)

- Equipment-aware workouts. Fitbod asks what equipment you have and tailors the workout to that set. This is the feature called out as the favorite.
- Workouts tailored to different needs: goal, split, duration, experience.
- Muscle recovery tracking.
- Effort-level tracking.
- Randomized routines generated on demand.
- "Sticky" routines: saved routines the user cares about and wants to repeat.
- iOS-centered experience.
- The lifter controls [read-only Apple Health access](APPLE_HEALTH.md) and whether imports influence recovery. A separate Hearth Fit Watch app is deferred.
- Fix three Fitbod pain points, each a first-class v1 differentiator:
  1. **Hated exercises keep coming back.** Easy controls to say which exercises you like and which you avoid, with an optional short tag or note (for example injury, incompatibility, or dislike).
  2. **Flexible training splits.** Match the rotation to available days. One day means Full body, two mean Upper / Lower, and three or more mean Push / Pull / Legs. Each rotation remembers the next session.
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
9. **Train the day you choose.** Keep the training split separate from today’s day choice. A one-off light or recovery-based workout preserves the rotation.
10. **Show the reasoning.** Explain starting loads from logged work, optional familiar sets and available equipment. Make every estimate editable. Let the lifter preview the exact routine before starting.
11. **Native Apple craft.** SwiftUI, HealthKit, Live Activities, Dynamic Island, haptics, widgets. Follows the platform rather than imitating it.

## Anti-goals

- **No social feed, followers, leaderboards, or sharing.** Hevy and Boostcamp compete there. It adds servers and moderation and does nothing for a solo lifter.
- **No nutrition, calorie, or diet tracking.** Out of scope for a workout app.
- **No subscription, ads, or in-app purchase for core features.**
- **No required account or Hearth-run cloud.**
- **No generated coaching advice that changes loads without the user confirming.**
- **No web app, Android, or desktop app.** Purely iOS by decision; iPhone first, Apple Watch later.
- **No Hearth server or account.** No external data retention.
- **No competition with cardio or running apps.** No generated cardio, pace, or route tracking. Cardio enters through Apple Health.
- **Offline exercise guidance.** Original 3D demonstrations and short cues ship with the app. Playback needs no account, camera access or network connection.
- **No medical or injury-rehab claims.** Recovery values are estimates, labeled as such.

## Architecture (locked): purely iOS, zero server

Decided by the owner: Hearth Fit is a purely iOS app, native Apple only. There is no web app and no Hearth server.

| Layer | Decision |
| --- | --- |
| Data home | Local-first on-device database on the iPhone. |
| Sync | Private iCloud (CloudKit) in v1, in the user's own iCloud account, for workouts, equipment profiles, routines, and preferences. Preferences stay on the device or in the user's iCloud, nowhere else. |
| Server, accounts, web | None. No Hearth backend, no sign-in, no browser app, zero external data retention. |
| Apple Health | Read permitted workouts and optional metrics on device. Keep imported workouts and private reviews out of exports. |
| Export | Full open JSON and CSV export and import, so data can leave at any time. |
| Optional own-key coaching (Phase 3) | Calls the user's chosen model endpoint directly from the device with the user's key. No middleman server. |
| Devices | iPhone, including first-class iPhone Duo layouts. Apple Watch later. |

Why: a purely iOS app keeps privacy intact with no further data retention. HealthKit is on device anyway, and most workout use happens on the phone in the gym. Giving up a web app and Android does not cost the core experience.
