# Hearth Fit

![Hearth Fit. Strength that fits.](design/brand/art/strength-that-fits.png)

Hearth Fit is a native, local-first iPhone strength log. Pick how you train across days, build a workout around your equipment and time, and log each set in one tap. It is the third app in the Hearth family, after [Hearth Mail](https://github.com/gu-xie/hearth-mail) and [Hearth Money](https://github.com/gu-xie/hearth-money).

**Phase 1 is underway.** [Internal TestFlight builds](Distribution/README.md) use a manual Xcode Cloud workflow. The app runs offline on iPhone and in the simulator, with no account or sample data on first launch. The [v1 requirements](docs/PRD.md) describe the intended release.

[Blue Steel brand guide](design/brand/README.md) · [PDF reference](output/pdf/Hearth-Fit-Blue-Steel.pdf) · [Artwork](design/brand/blue-steel) · [Open the offline guide locally](design/brand/index.html)

<p align="center">
  <img width="29%" src="design/brand/screens/dark-plan.png" alt="Push workout plan with four warm-ups and two exercises">
  <img width="29%" src="design/brand/screens/light-sets.png" alt="Bench press set entry with the active rest timer">
  <img width="29%" src="design/brand/screens/dark-week.png" alt="A seven-day grid of working sets for Push, Pull and Legs">
</p>

*Simulator captures show example sessions from isolated test logs.*

## In the app

- **Training split** offers Full body, Push / Pull / Legs or Upper / Lower. Pick one at setup and switch from Today, Week or Training settings. Each rotation remembers its place. Save a work set to advance from the day you trained. Light day, Fresh muscles and journal replays leave the cycle alone.
- **Equipment** lets you save a different inventory for each gym. Choose individual machines, high and low cables, a long band, dumbbells, kettlebells and barbell equipment. Tap a weight range to record even steps or the exact weights available. Choose a single dumbbell to omit lifts that need a pair.
- **Today** plans five or six lifts for 30 minutes and about eight for 45, usually three work sets each. Tap the estimate to inspect warm-ups, sets, rest and changeovers. Pin a lift, then tap **Mix rest**. Tap any step in the diagram to inspect the planned weight and reps.
- **Preview** plays one rep of each lift in today's order. All 58 exercises have two offline camera angles, a movement path and timed cues. Switch angles while paused, drag through a rep, or repeat it at half speed. Starting a workout puts the current demonstration directly above the set controls. Expand it during rest without losing the countdown or your adjustments. Reduce Motion starts playback paused.
- **Rate** shows thumbs up and down beside each exercise. Tap again for neutral. Tap a name to add a note, exclude the exercise or swap it just for today. Search or filter all 58 exercises in **Training settings → Exercise preferences**.
- **Review weights** shows your previous working set or a first estimate. An optional strength profile lets you enter familiar sets, lifting experience, age range and sex. Confirm or adjust the proposed weights before training. See [how plans and suggestions work](docs/TRAINING.md).
- **While lifting**, see exactly how much weight to add or remove on each side of the bar. Adjust by a gym increment or one rep, or add weight (`+lb`/`+kg`) to bodyweight and pull-up lifts. **Match** copies the previous workout’s corresponding set when it fits today’s equipment, unit and weight limit. Open **Plan** to reorder, add or remove upcoming lifts, or pair adjacent lifts into round-by-round supersets. Log a set, enter optional reps in reserve, undo or skip rest. Finish early and keep your work, or return to the same set after a relaunch.
- **Tiers, loading schemes and training goal** label every exercise as Heavy compound, Secondary compound or Isolation. Choose **Balanced**, **Strength** or **Hypertrophy** in **Training settings**, or override any exercise between **Straight sets**, **Ramp / pyramid**, **Top set + back-off** and **Double progression** (heavy compounds always keep ascending warm-up ramps).
- **Week** shows the current rotation and counts working sets by day toward editable Push, Pull and Legs goals. Tap a day to see which exercises contributed.
- **Muscles** shows front and back together. Select a muscle to inspect the sets behind its recovery estimate, set a 48-hour manual recovery override, or see which exercises at this gym train it. Review personal estimated 1RM **Strength scores** (0–100, zero population comparison) and lift PR trends from completed local sets only.
- **Journal** shows active days, training time, workout counts and a monthly history calendar distinguishing local sessions from Apple Health activities. Filter by 30 days, 12 months or all time. Search for a gym, lift, activity, source or split. **Use again** puts the performed lifts back on Today, checks your current equipment and exclusions, and leaves your defaults alone. **Save routine** keeps a completed session with at least one working set for reuse.
- **Saved routines** adapt to any gym without altering the original routine or your training split. Save a lineup from **Today** or a completed session with at least one working set from **Journal**, pin priority lifts, and pick **Adapt to gym**, **Update weights** (preserving varied reps like 12, 10, 8), or **Keep saved**. Preview every substitution, weight change, or missing-equipment reason and customize substitutions before loading into Today.
- **Workout variety, onboarding replay and reset** live in **Training settings**. Switch between **Consistent**, **Balanced** and **Varied** rotation, replay setup without deleting workouts, or erase all local data after confirmation.
- **[Apple Health](docs/APPLE_HEALTH.md)** is opt-in from Journal or Training settings. Read workout history, save new strength sessions, or choose both. Imported activity can inform the recovery estimate.

Three starter gyms and custom equipment ranges support lb and kg. Plans run from 20 to 60 minutes. The setup bar, day selector, feedback buttons, weights and set tracker move in response to your actions and respect iOS Reduce Motion. Export your full local log as **JSON**, export every logged set as **CSV** (RFC-4180), or import a validated **JSON** backup with a summary preview before replacing your local log. Importing resets Apple Health sync to off so access stays opt-in on each iPhone, and zero imported Apple Health data enters exports. Newly logged sets carry stable UUIDs for future sync.

### Run on a Mac

Open [HearthFit.xcodeproj](HearthFit.xcodeproj) in full Xcode, choose the shared **HearthFit** scheme and an iPhone simulator, then press **⌘R**. The iPhone target is iOS 17 or later. Development has been verified with Xcode 27.3 and the iOS 27.3 runtime. See [Internal TestFlight builds](Distribution/README.md) for device signing and distribution.

For a quick first workout, choose **Bodyweight** and tap **Start workout**. To see a barbell ramp, pick **Push / Pull / Legs**, choose **Full gym**, then tap **Review weights**. Check the estimates or add a familiar lift under **Strength profile**. Tap **Apply** to inspect the plan before you start.

Run these commands at the repository root. Change the destination name if your installed simulator differs. The developer directory override applies to this shell only.

```sh
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
swift test
python3 design/brand/check.py
xcodebuild -project HearthFit.xcodeproj -scheme HearthFit \
  -destination 'platform=iOS Simulator,name=iPhone 18 Pro' \
  -parallel-testing-enabled NO test
```

Use `name=iPhone Duo` for the additional hinge test. [Core tests](Tests/HearthFitCoreTests) use the same Swift sources as the app. [UI tests](HearthFitUITests/WorkoutUITests.swift) use a separate log for each test in Debug builds. The interruption test terminates and relaunches the app 20 times across two workouts. For a faster UI pass, add `-skip-testing:HearthFitUITests/InterruptionChecks` to the command.

### Limits of this build

The app saves a protected JSON snapshot atomically under Application Support. An active workout includes the exact original gym, load targets, completed sets and rest deadline. An unstarted draft stays in memory. JSON export/import and CSV set export are built into **Training settings → Your data**; importing shows a validated summary preview before replacing your local log. Export before deleting the app or resetting a simulator.

Time and starting weights are estimates. Exclusions and equipment can leave fewer lifts. Low weight ceilings can shorten a warm-up ramp or require repeated loads. Recovery uses a provisional primary-muscle calculation described in Muscles. It estimates training load from logged sets, effort and eligible imported activity, with optional 48-hour manual overrides. It cannot measure physiological readiness. Private iCloud sync (CloudKit container and multi-device merge) and Lock Screen Live Activities are deferred until Apple Developer Portal container and Widget Extension IDs are registered.

## The Hearth philosophy

These principles guide the family as the apps develop.

- **Local-first.** Your data lives on your devices, not on a vendor's servers.
- **No subscription lock-in.** Core features are not rented month to month.
- **Bring your own systems.** Sync uses your own private iCloud. Optional smart features later call a model endpoint you choose, with your own key, directly from the device.
- **You own your data.** Full export in open formats, and importers so you can bring history in and take it out again.
- **Open source.** Licensed AGPL-3.0, like Hearth Mail and Hearth Money.

## Planned v1 pillars

1. **Gym and equipment profiles.** Multiple locations (home gym, commercial gym, hotel, bodyweight only), with the weights and increments each one has. Every generated exercise and swap respects the active profile.
2. **Muscle recovery and readiness.** A recovery estimate per muscle group, shown on a body map, that shapes what gets trained next. Two-way Apple Health sync in v1: strength workouts are written out, and cardio or other workouts are pulled in and woven into the log and recovery (a long run lowers leg recovery).
3. **Randomized and sticky routines.** Generate a fresh workout on demand, save the ones you like, pin exercises, and mix a saved template with generated fill. Keep the training method separate from today’s day choice and one-off workouts.
4. **Exercise preferences.** One tap marks an exercise Preferred, Neutral, Deprioritize, or Exclude, with an optional short tag or note. Excluded exercises never appear. Filtering related movements for an injury comes later.
5. **Effort, warm-ups, and progression.** Exercises are tiered as Heavy Compound, Secondary Compound, or Isolation. Heavy compounds get automatic warm-up ramp sets and progressive loading schemes (ramp or pyramid, top set plus back-off, double progression) instead of flat straight sets. Reps in reserve or RPE per set, plate math.
6. **Native iPhone experience.** Fast set logging, rest timer on the Lock Screen and in the Dynamic Island, haptics, full offline use. Apple Watch live logging is deferred to Phase 2.
7. **Data ownership.** Purely iOS: on-device database plus private iCloud sync in v1, no Hearth server, no accounts, no web app, zero external data retention. Open JSON and CSV export and import, importers from other workout apps, and optional own-key coaching later that can never change a prescription without confirmation.
8. **Analytics and Apple Health.** Weekly sets per muscle, strength trends, body metrics, and a combined training log of strength sessions and imported Apple Health activities.

## Documents

| Doc | What it covers |
| --- | --- |
| [Blue Steel identity](design/brand/README.md) | Logo sources, palette, typography, copy, campaign still and iOS asset workflow |
| [Exercise animations](design/motion/README.md) | How to preview a lift, check the bundled clips, and rebuild the Blue Steel figures and paths |
| [docs/VISION.md](docs/VISION.md) | Thesis, philosophy applied to fitness, target user, design principles, anti-goals |
| [docs/COMPETITIVE_ANALYSIS.md](docs/COMPETITIVE_ANALYSIS.md) | Teardown of leading workout apps, comparison matrix, what to take, improve, and cut |
| [docs/CAPABILITIES.md](docs/CAPABILITIES.md) | Full capability inventory by pillar, each marked v1, later, or cut |
| [docs/PRD.md](docs/PRD.md) | Problem, metrics, v1 scope and non-goals, dependencies, risks, acceptance criteria, open questions |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Phased plan ordered by value over effort, with explicit cuts |

## License

[AGPL-3.0](LICENSE).
