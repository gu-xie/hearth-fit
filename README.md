# Hearth Fit

![Hearth Fit. Strength that fits.](design/brand/art/strength-that-fits.png)

Hearth Fit is a native, local-first iPhone strength log. Pick how you train across days, build a workout around your equipment and time, and log each set in one tap. It is the third app in the Hearth family, after [Hearth Mail](https://github.com/gu-xie/hearth-mail) and [Hearth Money](https://github.com/gu-xie/hearth-money).

**Phase 1 is underway.** [Internal TestFlight builds](Distribution/README.md) use a manual Xcode Cloud workflow. The app runs offline on iPhone and in the simulator, with no account or sample data on first launch. The [v1 requirements](docs/PRD.md) describe the intended release.

[Hearth Fit website](https://hearthfit.app/) · [Blue Steel brand guide](design/brand/README.md) · [PDF reference](output/pdf/Hearth-Fit-Blue-Steel.pdf) · [Artwork](design/brand/blue-steel) · [Open the offline guide locally](design/brand/index.html)

<p align="center">
  <img width="29%" src="design/brand/screens/dark-plan.png" alt="Push workout plan with five lifts and four bench press warm-ups">
  <img width="29%" src="design/brand/screens/light-sets.png" alt="Guided bench press warm-up with the empty bar and Log set control">
  <img width="29%" src="design/brand/screens/dark-week.png" alt="A seven-day grid of working sets for Push, Pull and Legs">
</p>

*Simulator captures show example sessions from isolated test logs.*

## In the app

You can take screenshots of workouts and Health details on Android, iPhone and iPhone Duo. App-switcher privacy covers remain separate. Check screenshots for private details before sharing them.

- **[Live Coach](docs/LIVE_COACH.md)** adds optional voice controls to Today, the active workout and the recap. Use your own paid Gemini project in **Training settings → Live Coach**. The mic stays off until you start Live. Review each proposed change on your phone. [Try the eight offline examples](design/hearth-fit-coach-concept.html) by opening the HTML file locally.
- **Setup** shows the first lift and workout size for Full gym, Home gym and Bodyweight. Pick one to review a 30-minute Full body workout on Today. **Personalize my plan** lets you set your profile, goal, days per week, duration, equipment and starting weights first. One day a week gives Full body, two give Upper / Lower and three to seven give Push / Pull / Legs.
- **Training split** remembers where you left off, even across weeks. Switch from Today, Week or Training settings. Save a work set for a split group to advance from the day you trained. Core-only sessions, Light day, Fresh muscles, saved routines and journal replays leave the cycle alone.
- **Equipment** lets you save a different inventory for each gym. Choose individual machines, high and low cables, a long band, dumbbells, kettlebells and barbell equipment. A dip bar unlocks chest and triceps dips with optional added weight. Tap a weight range to record even steps or the exact weights available. Choose a single dumbbell to omit lifts that need a pair.
- **Today** is the default tab. When linked with Health data, it renders the chronological **Day Rail** (`Wake` with split-collision-free guidance, labeled readiness gauge or 7-block First Week calibration bar, and local **Why?** / **Why no score yet?** sheet → live `NOW` divider → `Workout` with 1-tap inline split, mode, mix, pin, swap + Undo, like/avoid reasons, collapsible ascending warm-up ramps, and non-binding low-readiness lighter-plan swap → optional local first-morning reminder prompt after the workout stop → collapsed PM review row for `>=3` alerts → `Bedtime` with editable `6.0h–10.0h` sleep goal sheet → `Tomorrow` preview with 0-tap Evening visibility, plus dedicated Rest, Two-Workout, Missed, and Travel edge days). Unlinked installs and **Full view** preserve the full workout planner directly: five or six lifts for 30 minutes and about eight for 45, usually three work sets each, with **Edit plan → Make first**, **Undo**, **Pin** / **Mix unpinned**, **Swap**, **Guide**, and **Start workout**.
- **Health details on iPhone and Duo** open on the latest completed Readiness, Sleep, HRV and resting heart rate readings. Each shows its own date. Older readings never change today’s plan. First-run setup opens inline, and Day Rail prompts follow the wake verdict.
- **Guide** previews the lifts in order, including the first set, working targets and rest. Start directly from the guide when weights are ready. All 100 exercises have two offline camera angles, a movement path and timed cues. Pause, scrub or repeat at half speed. The current demonstration stays above the set controls during a workout. Expand it during rest without losing the countdown or edits. Reduce Motion starts playback paused.
- **Edit plan → Rate** shows thumbs up and down beside each exercise. Tap again for neutral. Tap a name to add a note, exclude the exercise or swap it just for today. Search or filter all 100 exercises in **Training settings → Exercise preferences**.
- **Starting weights** use logged work first, then familiar lifts and conservative estimates. With **Start with shown weights** on, tap **Start workout** to accept the displayed plan or **Edit plan → Weights** to edit it. Missing loads still require review. [How the planner works](docs/TRAINING.md) explains the estimates, progressions and equipment limits.
- **While lifting**, see exactly how much weight to add or remove on each side of the bar. Adjust by a gym increment or one rep, or add weight (`+lb`/`+kg`) to bodyweight and pull-up lifts. **Match** copies the previous workout’s corresponding set when it fits today’s equipment, unit and weight limit. Open **Plan** to reorder, add or remove upcoming lifts, or pair adjacent lifts into round-by-round supersets. Finish early and keep your work, or return to the same set after a relaunch.
- **After logging**, tap **Edit** on the last set to correct weight, reps or reps in reserve. Tap **Adjust** beside the next set to prepare its weight and reps. Your countdown keeps running. Adjust rest (`-15s` / `+15s`), skip it or tap **Alert me** to allow notifications. Active rest timers also appear on the Lock Screen and Dynamic Island via a Live Activity.
- **Tiers, loading schemes and training goal** label every exercise as Heavy compound, Secondary compound or Isolation. Choose **Balanced**, **Strength** or **Hypertrophy** in **Training settings**, or override any exercise between **Straight sets**, **Ramp / pyramid**, **Top set + back-off** and **Double progression** (heavy compounds always keep ascending warm-up ramps).
- **Recap** separates warm-ups from work sets, shows your logged weights and reps, and tracks weekly progress. Your first strength score sets a baseline for later comparisons.
- **Week** shows the current rotation and counts working sets by day toward editable Push, Pull and Legs goals. Core sets have their own count. Tap a day to see which exercises contributed.
- **Muscles** shows recovery estimates for ten muscles. Tap the abs or obliques on the front view to see **Core**. Tap any tracked muscle or its row to inspect recent sets, adjust the estimate for up to 48 hours or see exercises available at this gym. Enlarge the map to focus on one side. Warm colors show lower estimates, blue shows higher estimates and gray means no estimate. Sort by group, lowest recovery or most recent activity. **Strength scores** and personal records come from completed local sets.
- **Training settings → Strength profile → Sex** selects the male or female anatomy for both views and the detail portraits. **Skip** uses a neutral figure. All three figures use the same recovery calculations and history.
- **Imported cardio** opens from Today, a selected Week day or Journal. Switch miles and kilometers, scrub heart rate and tap a split to highlight it on the chart and any authorized route. The report uses bundled fonts and draws routes locally. Duplicate choices and removal from Hearth Fit are reversible and leave the source untouched. Tomorrow shows Week’s current suggestion when available.
- **Journal** shows active days, training time, workout counts and a monthly history calendar distinguishing local sessions from Apple Health activities. Filter by 30 days, 12 months or all time. Search for a gym, lift, activity, source or split. **Use again** puts the performed lifts back on Today, checks your current equipment and exclusions, and leaves your defaults alone. **Save routine** keeps a completed session with at least one working set for reuse.
- **Health** provides a dedicated Body & Recovery Drill-Down with Readiness (labeled gauge, color-blind-safe badges, local **Why?** breakdowns hidden when unlinked, and editable global sleep goal from `6.0h` to `10.0h` in `0.5h` steps), Sleep (plain-language primary session selection and separate daytime naps), Heartbeat spacing / HRV (Apple Watch `SDNN` and `RMSSD` strictly separate), Resting heart rate, raw additive Daily activity load (`1–10` post-workout effort rating with live recalculation and **Undo merge**), vault-backed `7D` / `30D` / `90D` Trends, and a non-destructive Review queue for duplicate triage and offline device conflicts.
- **iPhone Duo wide layout** (`>= 720pt`) pairs a 100% opaque full-width 5-tab bottom bar (`Today`, `Week`, `Muscles`, `Journal`, `Health`, with conflict `!` and pending review count badges and `>= 16pt` bottom clearance) with independent 45%/55% split panes across all five tabs: **Today** embeds the chronological Day Rail alongside live Workout Controls, Post-Workout Summary, Bedtime & Sleep Goal, Tomorrow, and Review inspectors; **Health** embeds the Body & Recovery Drill-Down alongside live detail, triage, and trends inspectors; **Week**, **Muscles**, and **Journal** preserve their wide inspectors; and **AX3** Dynamic Type reflows cleanly into a single column with zero horizontal overflow.
- **Routines** lists your scheduled days, one-off options and saved workouts. Save a lineup from Today, the saved workout recap or Journal. When you change the time on a loaded routine, your lifts stay in place. Switching gyms lets you review substitutions and adjust weights before accepting. On reload, compare **Adapt to gym**, **Update weights** and **Keep saved**. Check each substitution and play the adapted guide. Start a ready routine directly or load it into Today to edit. The original routine stays intact.
- **Workout variety, onboarding replay and reset** live in **Training settings**. Switch between **Consistent**, **Balanced** and **Varied** rotation, replay setup without deleting workouts, or erase all local data after confirmation.
- **Sleep on iPhone and Duo** opens the latest completed night from Today or Health. Choose a past day in Week to open its night. Tap or drag the timeline to inspect stages and overnight heart rate together. **Recorded by** explains which recording was used. **Sleep goal** measures time asleep only, capped at 100%. Naps stay separate. The 30-day comparison uses the previous 30 calendar days, shows the number of recorded nights, and needs at least seven. Trends shows 7, 30 or 90 days, with gaps for missing nights. Paired phones can reopen the last synced report offline.
- **[Apple Health](docs/APPLE_HEALTH.md) and Health Connect** are strictly read-only and optional—Hearth Fit performs zero writes to Apple Health or Android Health Connect. Connect in personalized setup, Journal or Training settings. On iPhone and Duo, **Apple Health → Connect Apple Health to vault** separately enables encrypted sync of workouts, activity, sleep, heart and breathing readings, oxygen, temperature, fitness, blood pressure and body measurements to your paired Mac. **Data by type** lists sources, dates and counts. GPS routes require a separate foreground action each time. Missing measurements are always shown as missing, never zero, and HRV baselines are kept separate per measurement method and device. A clear strength-session match appears once alongside your local sets.
- **Recent history first.** iPhone sends daily activity totals for the last 90 days, workouts, sleep and readiness data before older history. High-frequency samples follow. Up to four independent queries and encrypted uploads run while the app is active. Each date window has an atomic receipt checkpoint. Older anchors with different predicates replay by stable origin.
- **[Phone batch protocol](docs/HEALTH_BATCH.md)** compresses large health pages on the phone before end-to-end encryption. Existing uncompressed clients still work.
- **Bulk imports** commit one encrypted page at a time. The Mac builds passive activity reports from the indexed local rows when requested. Run `cargo run --release -p pulsebridge-core --example backfill -- 5000000 2000` from `vault/` for an isolated synthetic import and restart check.
- **User-owned Mac mini Vault (`vault/`)** serves as the optional local encrypted system of record for combined training and multi-source health history across iOS and Android. The `hearth-dedupe` workspace crate reconciles any number of distinct sources without double-counting, and phones receive updates over a mandatory v2 end-to-end encrypted canonical feed—never through a cloud dashboard path or third-party health server. Offline triage conflicts never auto-resolve silently: both conflicting proposals remain visible to both phones until explicitly resolved.
- **Classify & rate** in Journal records a split or custom muscles, effort, soreness and notes. Effort and soreness can inform recovery for 48 hours. Label an imported strength session **Push** and the Push / Pull / Legs plan suggests **Pull**. The most recent compatible workout guides Today. Turn off **Use for recovery** to keep imports in Journal only.
- **[Android Day Rail & Health v5](android/README.md)** runs a 5-tab opaque Material 3 shell (`Today`, `Week`, `Muscles`, `Journal`, `Health`) with Blue Steel tokens (zero circular gauges, Dark and Light themes, full TalkBack semantics, and 200% Android font scaling). `Today` becomes a chronological **Day Rail** with a split-collision-free Wake verdict and color-blind-safe readiness gauge, live `NOW` line, `Workout` anchor with one-tap `Customize` (splits, modes, mix, pin, swap + Undo, like/avoid + reasons, warm-up ramps, and non-binding lighter-day opt-in + Undo), First-Morning quiet reminder prompt, Post-Workout Summary, collapsed `3+` PM alerts row, `Bedtime` (`Based on your wake time`) with a single global sleep goal sheet, and zero-tap `Tomorrow` preview. `Health` focuses on **Body & Recovery Drill-Down**—honest 7-night First-Week onboarding (`—` readiness until night 7), Edge Days (Rest, Two workouts, Missed workout, Travel timezone change, 3+ alerts), Sleep with plain-language primary selection and separate naps, separate HRV SDNN/RMSSD and Resting HR, raw additive Daily Activity Load with 1–10 effort review, 7D/30D/90D vault-backed Trends (empty in release builds until connected; synthetic fixtures in `src/debug/`), Review queue synced with Today with offline conflict preservation, and Recorded sources with collapsed **Why this source?**. An optional local-only `"Your day is ready"` morning notification keeps health numbers off the lock screen, Health Connect stays strictly read-only (never writes back), and Android OS widgets / Live Activity equivalents are out of v1 scope.

Three starter gyms and custom profiles support lb and kg. Export the local log as JSON or each logged set as CSV. You can preview a validated JSON backup before restoring it. Health workouts and private reviews of imported workouts stay out of both exports. Restoring a backup removes those private reviews and turns import off. Reviews of local sessions are included in JSON.

For full cross-device data controls in the companion [PulseBridge Vault](vault/README.md), encrypted backup/restore and full vault export are explicit and separate from training-only exports:

- **Encrypted local backup & clean-vault restore:** Run `pulsebridge-vault backup --out DIR [--data-dir PATH] [--json]` to create a verified encrypted SQLCipher backup (`pulsebridge.db`, `backup_manifest.json` with SHA-256 database and per-table digests, and optional `vault.json`) while strictly excluding plaintext keys (`master.key`, `relay.token`). Run `pulsebridge-vault restore --backup-dir DIR [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` to verify manifest integrity, the SQLCipher key, `PRAGMA integrity_check`, and per-table digests before restoring onto a clean vault directory (refusing to overwrite an existing database or stored master key unless `--force` is given), reproducing identical canonical workouts, health records, training logs, reviews, conflicts, and policy history.
- **User-initiated full vault export:** Run `pulsebridge-vault export --out FILE [--data-dir PATH] [--recovery-key-file PATH] [--force] [--json]` (atomic JSON created with `0600` permissions before writing plaintext; refuses to overwrite an existing export unless `--force` is given) or call owner-authenticated `POST /api/v1/export/full` (local/admin only, `Cache-Control: no-store`, counts-only audit event with zero health values or GPS coordinates) to export all vault data types: canonical workouts, reconciled passive intervals, reconciled sleep sessions, raw workouts/streams/samples/sleep/HRV/RHR (including Schema v6 `source_revision` fields), Hearth Fit gyms/routines/workouts/sets/preferences/reviews/links, dedupe engine state, triage items/decisions/conflicts, sync conflicts, mirror maps, policies, tombstones, `training_tombstones`, and `health_sample_tombstones`. Plaintext exports strictly omit `secrets`, `api_token_hash`, `e2ee_public_key_hex`, `pairing_sessions`, `owner_token`, and `master_key`.

### Connect your devices

Sign in at [Hearth Fit](https://app.hearthfit.app), install Hearth Fit Vault and choose **Continue with Google** on the Mac. Choose **Connect** in the browser. Sign in with the same account on each phone, before or after the Mac. Returning users can do this from Settings. Local workouts remain on the phone while it waits. Phone sync uses end-to-end encryption through the account service. Review or revoke linked devices in Account. [See how enrollment and key pinning work](docs/ACCOUNT_API.md).

### Run on a Mac

Open [HearthFit.xcodeproj](HearthFit.xcodeproj) in full Xcode, choose the shared **HearthFit** scheme and an iPhone simulator, then press **⌘R**. The iPhone target is iOS 17 or later. Development has been verified with Xcode 27.3 and the iOS 27.3 runtime. See [Internal TestFlight builds](Distribution/README.md) for device signing and distribution.

For a quick first workout, choose **Bodyweight**, review Today and tap **Start workout**. After your first set, tap **Log set**. To inspect a barbell ramp, try **Personalize my plan**, **3** days and **Full gym**. Enter a familiar bench press weight including the bar and the reps you performed. You can return to personalized setup from **Training settings → Replay setup** without clearing your log.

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

The app saves a protected JSON snapshot atomically under Application Support. An active workout includes the exact original gym, load targets, completed sets and rest deadline. An unstarted draft stays in memory. Use **Training settings → Your data** to export before deleting the app or resetting a simulator.

Time and starting weights are estimates. Exclusions and equipment can leave fewer lifts. Low weight ceilings can shorten a warm-up ramp or require repeated loads. Recovery uses a provisional primary-muscle calculation described in Muscles. It estimates training load from logged sets, effort and eligible imported activity, with optional 48-hour manual overrides. It cannot measure physiological readiness. The [private iCloud replica](docs/PRIVATE_REPLICA.md) is off by default. Once provisioned and enabled, it copies only vault-confirmed native Hearth Fit training revisions and deletion markers to the user’s private CloudKit database. The Mac mini vault remains authoritative. GPS routes, imported-workout reviews and triage decisions are excluded. Local logging works without iCloud. Container provisioning and app activation are pending. Register the `app.hearthfit.ios.widgets` Widget Extension App ID in Apple Developer Portal before the next TestFlight release.

## The Hearth philosophy

These principles guide the family as the apps develop.

- **Local-first.** You can plan, log and review workouts offline without an account. Phone sync with your Mac Vault stays end-to-end encrypted.
- **Read-only web dashboard.** Health and workout summaries travel over TLS through Cloudflare and the Hearth relay. Both can read the summaries in transit. Dashboard summaries are not end-to-end encrypted.
- **No subscription lock-in.** Core features are not rented month to month.
- **Bring your own systems.** Live Coach connects directly to Google with your personal key. Google receives live audio and brief tool acknowledgments. Your project pays for API usage. For synced AI keys, the Mac Vault is the source of truth. Paired phones keep a 7-day device-only cache. The relay and web dashboard see only key metadata.
- **You own your data.** Full export in open formats, and importers so you can bring history in and take it out again.
- **Open source.** Licensed AGPL-3.0, like Hearth Mail and Hearth Money.

## Planned v1 pillars

1. **Gym and equipment profiles.** Multiple locations (home gym, commercial gym, hotel, bodyweight only), with the weights and increments each one has. Every generated exercise and swap respects the active profile.
2. **Muscle recovery and readiness.** Per-muscle estimates on the body map shape what gets trained next. Optional read-only Apple Health history and your workout reviews add context to the logged sets.
3. **Randomized and sticky routines.** Generate a fresh workout on demand, save the ones you like, pin exercises, and mix a saved template with generated fill. Keep the training method separate from today’s day choice and one-off workouts.
4. **Exercise preferences.** One tap marks an exercise Preferred, Neutral, Deprioritize, or Exclude, with an optional short tag or note. Excluded exercises never appear. Filtering related movements for an injury comes later.
5. **Effort, warm-ups, and progression.** Exercises are tiered as Heavy Compound, Secondary Compound, or Isolation. Heavy compounds get automatic warm-up ramp sets and progressive loading schemes (ramp or pyramid, top set plus back-off, double progression) instead of flat straight sets. Reps in reserve or RPE per set, plate math.
6. **Native iPhone experience.** Fast set logging, rest timer on the Lock Screen and in the Dynamic Island, haptics, full offline use. Apple Watch live logging is deferred to Phase 2.
7. **Data ownership.** On-device storage paired with an optional user-owned local Mac mini Vault (`vault/`) as the encrypted system of record for combined training and health history. Local use requires no account. The private iCloud replica is off by default and covers only native Hearth Fit training data. Open JSON backup and restore, CSV set export, future importers for other workout apps and optional own-key coaching.
8. **Analytics and read-only health.** Weekly sets per muscle, strength trends, multi-source deduplicated workouts (`hearth-dedupe`), and opt-in read-only Apple Health and Health Connect history (sleep, HRV with separate baselines per method and device, and resting heart rate—with zero writes to OS health stores and missing data never shown as zero).

## Documents

| Doc | What it covers |
| --- | --- |
| [Blue Steel identity](design/brand/README.md) | Logo sources, palette, typography, copy, campaign still and iOS asset workflow |
| [Exercise animations](design/motion/README.md) | How to preview a lift, check the bundled clips, and rebuild the Blue Steel figures and paths |
| [Workout walkthrough](design/hearth-fit-workout-ux.html) | Open locally to compare first workouts, reorder lifts, correct sets and adjust targets during rest. Includes iPhone Duo and large-text examples. |
| [Live Coach](docs/LIVE_COACH.md) | Personal key setup, voice requests, data handling and pilot checks |
| [Training guide](docs/TRAINING.md) | Setup, routines, weight estimates, progression and controls |
| [Apple Health](docs/APPLE_HEALTH.md) | Read permissions, linked workouts, reviews, soreness and privacy |
| [Android app](android/README.md) | Kotlin / Jetpack Compose build, Today Day Rail & Health v5 drill-down, read-only Health Connect, and offline media |
| [Mac mini Vault](vault/README.md) | User-owned local SQLCipher Vault, `hearth-dedupe` workspace crate, Schema v5, read-only health ingestion, and E2EE canonical phone feed |
| [docs/VISION.md](docs/VISION.md) | Thesis, philosophy applied to fitness, target user, design principles, anti-goals |
| [docs/COMPETITIVE_ANALYSIS.md](docs/COMPETITIVE_ANALYSIS.md) | Teardown of leading workout apps, comparison matrix, what to take, improve, and cut |
| [docs/CAPABILITIES.md](docs/CAPABILITIES.md) | Full capability inventory by pillar, each marked v1, later, or cut |
| [docs/PRD.md](docs/PRD.md) | Problem, metrics, v1 scope and non-goals, dependencies, risks, acceptance criteria, open questions |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Phased plan ordered by value over effort, with explicit cuts |

## License

[AGPL-3.0](LICENSE).
