# Hearth Fit · Gemini Neon handoff

> **Historical handoff · December 19, 2026.** The prompt and test results below describe work in progress after build 1. Hearth Fit now reads Apple Health data only. For current instructions, see the [training guide](TRAINING.md), [Apple Health guide](APPLE_HEALTH.md) and [release guide](../Distribution/README.md).

**Start here.** Use this file as the prompt for Gemini Neon. It is self-contained and requires no previous chat. The repository is [gu-xie/hearth-fit](https://github.com/gu-xie/hearth-fit), branch `main`. This is a native SwiftUI iPhone app with a shared Swift core, built for iOS 17 and later. Keep the compact Blue Steel design, independent exercise animations and local-first architecture.

## Prompt for Gemini Neon

> Gemini Neon, lead the next build of Hearth Fit. Own planning, integration, verification and the release decision. Assign bounded implementation and test work to Gemini Helium. Assign independent review to Astra. Keep those roles fixed and report any unavailable model. Do not silently substitute another model.
>
> Start by reading this document and inspecting the checkout, the latest commit and any work in progress. Preserve existing edits. If another builder is still working, begin with a read-only review and wait for the integration checkpoint before editing shared files. Never start a second upload for a build already in flight.
>
> Reproduce outstanding issues on isolated simulators. Give Helium a concrete acceptance test and separate file ownership for each task. Have Astra review the actual integrated diff and test evidence, report defects by severity with file and line references, then recheck each fix. Resolve high-impact findings before release. Report the commit, tests run, remaining risks and what the owner can try on an iPhone.
>
> Once this milestone is verified, compare the implementation with the PRD. Prioritize saving a routine and reusing it at a different gym. Preserve pinned exercises when possible, explain unavailable equipment, and let the lifter approve substitutions and weights. Keep the training split and past sessions unchanged. Confirm priorities with any newer direction from the owner.

## Current checkpoint

The previous shipped build is 0.1.0 (1), based on the existing app at `01c70c8`. The next build is in the shared working tree. An integration commit and internal TestFlight delivery are still pending. Inspect the checkout before making edits.

- **Gym profiles** now support 15 equipment choices. From setup choose **Choose my equipment**, or use **Today → Equipment**. Tap a selected range to configure even steps or exact weights. A single dumbbell filters out pair-only exercises. Older gyms keep their equipment.
- **Active workout** puts the current lift above the set controls. Pause, switch cameras, slow the rep or expand the player. The film follows exercise changes and Undo. The rest timer and Log set stay available. Reduce Motion starts paused.
- **Motion library** has 58 exercises, 116 silent offline movies and 58 covers. Twelve new exercises use kettlebells, resistance bands, cables and machines. Each clip is a four-second, 30 fps loop with projected paths and timed cues.
- **Journal → Apple Health** offers independent workout history and new-workout saving. Permissions are optional. The journal combines sessions and visible external workouts. The selectable recovery estimate never adds imported sets. No phone data or sign-in is required to run the tests.

## Who owns what

| Role | Responsibilities | Output |
| --- | --- | --- |
| **Gemini Neon** | Define one milestone, allocate work, resolve shared-file conflicts, run integration and manage the existing beta workflow. | One verified commit and release report. |
| **Gemini Helium** | Implement each assigned slice with tests. Use separate non-overlapping file sets if running more than one worker. | Focused diffs, reproducible checks and limitations. |
| **Astra** | Independently examine the integrated diff, persistence, privacy, accessibility, regression risks and actual test results. | Findings with severity, reproduction steps and a second review after fixes. |

Neon owns shared changes to the Xcode project, app root, store and persistence schema. Agree on those interfaces before Helium edits dependent views. Keep the exercise IDs shared between Swift, Blender and the motion manifest.

## Evidence and remaining checks

- Passed 50 core tests in Debug and Release. The renderer checks passed for all 58 exercises and 116 distinct angles. New videos also matched the source frames.
- Passed focused simulator checks for exact weights, one dumbbell, a machine-only workout, demo playback, Undo, full-screen rest, fixture imports, search and recovery. The 20-restart check retained each active set and rest timer.
- An isolated simulator saved a real HealthKit strength workout and imported a synthetic run from a separate app. The 30-day permission window excluded a 60-day-old run. Check both permission orders and unrestricted history before declaring two-way verification complete.
- Full UI regression is still running. Investigate the preview contrast audit. A physical iPhone check remains necessary before treating the beta as device-verified.

## Reproduce the build

Use full Xcode. Development here uses Xcode 27.3 with the iOS 27.3 Simulator. Pick a destination returned by `xcrun simctl list devices available`. Run from the repository root.

```sh
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
git status --short --branch
git log -1 --oneline
swift test
swift test -c release
xcodebuild -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug \
  -destination 'platform=iOS Simulator,name=iPhone 18 Pro' \
  -parallel-testing-enabled NO test
xcodebuild -project HearthFit.xcodeproj -scheme HearthFit -configuration Release \
  -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
```

The generic build checks compilation. Distribution still requires signing. Use the iPhone Duo simulator for the hinge tests. UI tests use UUID-scoped Debug logs. Keep the owner's preview simulator and its data intact. The [motion guide](../design/motion/README.md) covers offline media verification, Blender dependencies and rebuilding selected exercises.

## Release and privacy

The existing App Store Connect record is [Hearth Fit: Strength Training](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios), bundle `app.hearthfit.ios`. The Home Screen label is **Hearth Fit**. The configured Xcode Cloud workflow **Internal TestFlight** starts manually from `main`, archives for internal iOS testing and targets **Hearth Fit Pilot Group** only. Check the latest commit, build number, processing state and group assignment before starting another build. See the [release guide](../Distribution/README.md) and [tester notes](../TestFlight/WhatToTest.en-US.txt).

Keep signing material, authorization tokens, local profiles, private logs and personal Health screenshots out of Git. Never grant Health access on the owner's behalf. Use synthetic records in a disposable simulator. Health imports stay in memory and out of exported JSON. Save only the timing and stable ID of newly finished strength workouts. Keep local logging usable when access is denied.

## Source map

| Area | Read first |
| --- | --- |
| Product direction | [Vision](VISION.md), [PRD](PRD.md), [roadmap](ROADMAP.md), [training rules](TRAINING.md) |
| Gym and planner | [Equipment](../HearthFit/Core/Equipment.swift), [gym editor](../HearthFit/UI/GymEditor.swift), [exercises](../HearthFit/Core/Exercises.swift), [planner](../HearthFit/Core/Planner.swift) |
| Workout and media | [Active workout](../HearthFit/UI/ActiveWorkoutView.swift), [inline player](../HearthFit/UI/ActiveMovement.swift), [motion sources](../design/motion/), [brand](../design/brand/README.md) |
| Health and journal | [HealthKit adapter](../HearthFit/AppleHealthClient.swift), [sync](../HearthFit/Core/HealthSync.swift), [timeline](../HearthFit/Core/TrainingJourney.swift), [Journal](../HearthFit/UI/JournalView.swift) |
| Persistence and tests | [Training log](../HearthFit/Core/TrainingLog.swift), [store](../HearthFit/Core/WorkoutStore.swift), [core tests](../Tests/HearthFitCoreTests/), [simulator tests](../HearthFitUITests/) |
