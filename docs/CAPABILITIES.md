# Hearth Fit Capabilities

Full inventory by pillar. Each item has a phase: **v1** (first usable release), **P2**, **P3** (see [ROADMAP.md](ROADMAP.md)), or **Cut**. Competitor references point to [COMPETITIVE_ANALYSIS.md](COMPETITIVE_ANALYSIS.md).

## 1. Gym and Equipment Profiles

| Capability | Detail | Phase |
| --- | --- | --- |
| Multiple profiles | Named locations such as Home Gym, Commercial Gym, Hotel, Bodyweight. One tap to switch. Switching regenerates or re-checks the current unstarted workout. | v1 |
| Starter templates | Prefilled profiles: Full commercial gym, Home dumbbells, Hotel gym, Bodyweight only. | v1 |
| Granular inventory | Checklist by category: free weights, bars, benches and racks, cable stations, machines, bands, pull-up bar, cardio machines, accessories. | v1 |
| Weight increments | Per equipment type (dumbbells, kettlebells, plates): list of available weights or min, max, and step. | v1 |
| Maximum weight | Per equipment item, so targets never exceed what the gym has. Fitbod users have asked for this. | v1 |
| Bar and plate setup | Bar weight(s) and plate pairs available, used by plate math and rounding. | v1 |
| Units | lb or kg per profile, with conversion on display. | v1 |
| Equipment-aware swap | Replace suggests only movements the active profile supports, ranked by same primary muscle and similar movement pattern. Shows why each was suggested. | v1 |
| Mid-workout profile change | Switch profile during a workout; remaining unlogged exercises that need missing equipment are flagged and offered swaps. Logged sets are untouched. | P2 |
| Unavailable today | Mark one machine busy or broken for this session only; generator avoids it. | P2 |
| Share a profile | Export a profile as a file to move between devices. Link sharing is out. | P3 |

## 2. Muscle Recovery, Fatigue and Readiness

| Capability | Detail | Phase |
| --- | --- | --- |
| Per-muscle recovery % | 0 to 100% per muscle group, estimated from logged sets weighted by effort and recency, with a configurable recovery window. | v1 |
| Primary and secondary weighting | Each exercise lists primary muscles (full weight) and secondary muscles (partial weight). | v1 |
| Body map | Front and back body figure colored by recovery, tap a muscle for history. | v1 |
| Recovery drives selection | Fresher muscles are favored within the split; recently trained muscles are avoided on consecutive days unless the split requires them. | v1 |
| Manual override | Edit a muscle's recovery for today, for example "still sore". Override expires after the next session or 48 hours. | v1 |
| External activity | Runs, rides, swims, and other workouts read from Apple Health reduce recovery for the muscles they use. | P2 |
| Readiness signal | Optional daily readiness from Apple Health sleep, HRV, and resting heart rate against the user's own baseline. Adjusts suggested volume or intensity within set bounds and shows why. | P2 |
| Deload suggestion | Suggest a lighter week after sustained high effort or stalled progression. | P3 |
| Recovery time tuning | Learn per-user recovery speed from effort and performance trends. | P3 |

## 3. Workout Generation: Randomized and Sticky Routines

| Capability | Detail | Phase |
| --- | --- | --- |
| On-demand generation | Build today's workout from active equipment profile, recovery, goal, split, duration, and history. | v1 |
| Goals | Strength, hypertrophy, general fitness. Rep ranges, rest, and exercise choice follow the goal. | v1 |
| Splits | Full Body, Upper/Lower, Push/Pull/Legs, Fresh Muscle Groups. | v1 |
| Duration | Target minutes; sets and exercise count scale to fit, including warm-up and rest estimates. | v1 |
| Regenerate | New workout with one tap. Per-exercise reroll keeps the rest. | v1 |
| Variability control | Consistent, Balanced, Variable. Controls how many exercises repeat from recent sessions. | v1 |
| Sticky routines | Save any generated or completed workout as a named routine. Load it with: as saved; keep sets and reps, update weights; regenerate sets, reps, and weights. Unlike Fitbod, the weight-update mode keeps varied rep schemes. | v1 |
| Sticky exercises | Pin an exercise so it appears in every generated workout that targets its muscles and fits the equipment. | v1 |
| Lock in place | Lock an exercise in the current generated workout so regenerate keeps it. | v1 |
| Preferences | Prefer more, prefer less, exclude. Excluded never appears. Preferences persist and are listed in one place. | v1 |
| Hybrid mode | Sticky template plus dynamic fill: fixed exercises stay, remaining slots are generated for the target muscles, duration, and equipment. | P2 |
| Scheduled sticky routines | Assign sticky routines to weekdays. | P2 |
| Explanation | Each generated workout shows a short "why this" for muscle choice and each exercise. | v1 |
| Focus lift cycles | A main lift repeated for several weeks with planned progression (Fitbod Focus Exercises). | P3 |
| Circuits and supersets in generation | Generator can pair exercises. | P2 |

## 4. Effort, Autoregulation and Progressive Overload

| Capability | Detail | Phase |
| --- | --- | --- |
| Set types | Warm-up, working, drop set, failure, AMRAP. | v1 |
| RIR / RPE | Optional effort per set or per exercise, RIR 0 to 4+ or RPE 6 to 10. Prompt can be turned off. | v1 |
| Weight and rep targets | Next target from last performance, estimated 1RM, goal rep range, and logged effort. Rounded to the profile's increments and capped at its maximum. | v1 |
| Increment-aware progression | When the next weight jump is too large, add reps first (RP approach). | v1 |
| Rep ranges | Target range per exercise; double progression within the range. | v1 |
| Previous values inline | Last session's weight, reps, and effort shown on each set row. | v1 |
| Plate calculator | Plates per side for the profile's bar and plates. | v1 |
| Warm-up sets | Suggested warm-up ramp before working sets. | v1 |
| Personal records | Best weight, reps, volume, estimated 1RM; flagged when hit. | v1 |
| Estimated 1RM | From weight and reps (formula documented in code and tests). | v1 |
| Progression rules | Named rules per exercise: linear, double progression, deload after N failures (Liftin' approach). | P2 |
| Effort-based targets | Prescribe an RIR target and let reps flex. | P2 |

## 5. Native iPhone and Apple Watch In-Gym Experience

| Capability | Detail | Phase |
| --- | --- | --- |
| Fast set logging | One tap to complete a set as prescribed. Numeric keypad for edits. | v1 |
| Rest timer | Starts automatically after a set; per-exercise default; adjustable. | v1 |
| Live Activity and Dynamic Island | Rest timer and current exercise on Lock Screen and Dynamic Island. | v1 |
| Haptics | Rest complete, PR, set logged. | v1 |
| Offline-first | All features work with no network. | v1 |
| Crash safety | Each set persisted on entry; in-progress workout restored after crash or force-quit. | v1 |
| Supersets and circuits | Group exercises; rest after the group. | v1 |
| Reorder, add, remove | During a workout. | v1 |
| Exercise library | Built-in library with muscles, equipment, movement pattern, text cues. Size target in PRD. License of any third-party dataset must be checked before use. | v1 |
| Custom exercises | User-defined, with muscles and equipment. | v1 |
| Exercise history | Per-exercise log, charts, PRs. | v1 |
| Illustrations or video demos | Form media. Depends on licensing. | P2 or later |
| Apple Watch app | Start, log, edit, swap, rest timer, finish from the wrist; works without the iPhone nearby; heart rate. | P2 |
| Widgets | Today's suggested workout, recovery summary, streak. | P2 |
| iPad layout | Adaptive layout. | P3 |

## 6. Data Ownership, BYO Sync and BYO Options

| Capability | Detail | Phase |
| --- | --- | --- |
| On-device database | All data stored locally; optional encryption at rest consistent with other Hearth apps. | v1 |
| No account | Usable from first launch without sign-in. | v1 |
| Full export | JSON (complete: workouts, sets, routines, profiles, preferences, settings) and CSV (one row per set). | v1 |
| Full import | Restore from Hearth Fit JSON with no loss. | v1 |
| Fitbod importer | Fitbod CSV export: date, exercise, reps, weight, warm-up flag, notes. | P2 |
| Hevy and Strong importers | Their CSV exports. | P2 |
| iCloud sync | Private iCloud database across the user's own devices. | P2 |
| Self-hosted sync | Optional sync server the user runs, matching Hearth Money's self-hosted model. | P3 |
| Optional own-key coaching | User supplies a model endpoint and key. Used for plan critique, weekly review, and plain-language questions about history. Output is advisory; any change to a workout needs confirmation and passes the same equipment and increment checks as the engine. | P3 |
| Network log | List of outbound requests, as in Hearth Money's "What Left My Server". Only needed once sync or own-key features exist. | P3 |
| Social, sharing, feeds | | Cut |
| Nutrition | | Cut |

## 7. Analytics and Apple Health

| Capability | Detail | Phase |
| --- | --- | --- |
| Weekly sets per muscle | Sets per muscle group per week, with trend. Volume landmarks are a later addition and need a sourced reference. | v1 (basic), P2 (landmarks) |
| Strength progression | Per-exercise estimated 1RM and working weight over time. | v1 |
| Workout history and calendar | Past workouts by date. | v1 |
| Consistency | Workouts per week, streak. | v1 |
| Muscle balance | Push vs pull, upper vs lower distribution. | P2 |
| Body metrics | Weight, body fat from Apple Health or manual entry. | P2 |
| HealthKit write | Completed workouts with duration and energy to Apple Health. | P2 |
| HealthKit read | Body metrics, external workouts, sleep, HRV, resting heart rate. | P2 |
