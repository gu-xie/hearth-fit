# Hearth Fit Capabilities

Full inventory by pillar. Sections marked **Differentiator** are the three Fitbod pain points the owner named; they are first-class v1 scope. Each item has a phase: **v1** (first usable release), **P2**, **P3** (see [ROADMAP.md](ROADMAP.md)), or **Cut**. Competitor references point to [COMPETITIVE_ANALYSIS.md](COMPETITIVE_ANALYSIS.md).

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
| External activity | Runs, rides, swims, and other workouts read from Apple Health reduce recovery for the muscles they use (for example, a 5-mile run lowers leg recovery) and appear in the training log. | v1 |
| Systemic fatigue | Imported cardio also adds a systemic fatigue factor that slightly lowers overall readiness for the next strength session, scaled by duration and intensity. | v1 |
| Readiness signal | Optional daily readiness from Apple Health sleep, HRV, and resting heart rate against the user's own baseline. Adjusts suggested volume or intensity within set bounds and shows why. | P2 |
| Deload suggestion | Suggest a lighter week after sustained high effort or stalled progression. | P3 |
| Recovery time tuning | Learn per-user recovery speed from effort and performance trends. | P3 |

## 3. Workout Generation: Randomized and Sticky Routines

| Capability | Detail | Phase |
| --- | --- | --- |
| On-demand generation | Build today's workout from active equipment profile, recovery, goal, split, duration, and history. | v1 |
| Goals | Strength, hypertrophy, general fitness. Rep ranges, rest, and exercise choice follow the goal. | v1 |
| Splits | Full Body, Upper/Lower, Push/Pull/Legs, Fresh Muscle Groups. Default split lives in the long-term plan. | v1 |
| **One-tap session split and mood switch (Differentiator)** | On the workout generator screen, switch today's session between Push, Pull, Legs (PPL), Upper, Lower, Full Body, Fresh Muscle Groups, or Light / Recovery day. Applies to today only. Does not change the long-term default split, equipment profile, preferences, or recovery history. Next session returns to the plan unless changed again. | v1 |
| Light / Recovery day | Lower volume and intensity: fewer working sets, higher target RIR, no heavy top sets, optional mobility. Still respects equipment and exclusions. | v1 |
| Duration | Target minutes; sets and exercise count scale to fit, including warm-up and rest estimates. | v1 |
| Regenerate | New workout with one tap. Per-exercise reroll keeps the rest. | v1 |
| Variability control | Consistent, Balanced, Variable. Controls how many exercises repeat from recent sessions. | v1 |
| Sticky routines | Save any generated or completed workout as a named routine. Load it with: as saved; keep sets and reps, update weights; regenerate sets, reps, and weights. Unlike Fitbod, the weight-update mode keeps varied rep schemes. | v1 |
| Sticky exercises | Pin an exercise so it appears in every generated workout that targets its muscles and fits the equipment. | v1 |
| Lock in place | Lock an exercise in the current generated workout so regenerate keeps it. | v1 |
| **Exercise preferences with reasons (Differentiator)** | One tap on any exercise (in a workout, swap list, or library) sets Preferred / Favorite, Neutral, Deprioritize, or Exclude / Never Recommend. Preferred appears more often and is favored for sticky slots; Deprioritize appears less often; Exclude never appears. | v1 |
| Preference tag or note | Optional short tag or free-text note on a preference (for example injury, setup, dislike). Informational only in v1. | v1 |
| Injury-pattern filtering | Warn about or filter exercises that share a movement pattern or joint with an exercise avoided for injury. Deferred by the owner: maybe later, or handled through plain exercise preferences. | P2 (Future) |
| Preference manager | One screen lists every preference with its level and tag or note; change or clear any of them. Stored on device and in private iCloud. | v1 |
| Preferences respected everywhere | Generation, regenerate, per-exercise reroll, swap suggestions, sticky routine reloads, and hybrid fill all honor exclusions. A sticky routine that contains an excluded exercise flags it and offers a swap. | v1 |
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
| **Exercise tiers (Differentiator)** | Every exercise is classified Heavy Compound (for example squat, deadlift, bench press, overhead press, barbell row), Secondary Compound, or Isolation / Accessory. Tier is editable per exercise, including custom exercises. | v1 |
| **Automatic warm-up ramps (Differentiator)** | Heavy Compounds get structured warm-up ramp sets automatically, progressing toward the working weight: empty bar (or lightest load), about 40%, about 60%, about 80%, with reps decreasing as weight rises. Always applied when the heavy compound is the first movement of the day or the first movement for a cold muscle group. Ramp weights round to the profile's increments. Secondary compounds get a shorter ramp; isolation gets none by default. Ramp sets are logged as warm-up sets and excluded from working volume and PRs. | v1 |
| **Loading schemes (Differentiator)** | Working sets follow a scheme instead of one flat weight by default: Straight sets, Ramp / pyramid (ascending weight, descending reps), Top set + back-off sets, Double progression (add reps within a range, then add weight). Default scheme depends on tier and goal; user can override per exercise. | v1 |
| Warm-up ramp settings | Number of ramp steps and percentages configurable; option to skip ramps for a session. | P2 |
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
| Apple Watch app | Deferred by the owner: not needed on day one. Start, log, edit, swap, rest timer, finish from the wrist; works without the iPhone nearby; heart rate. | P2 (Future) |
| Widgets | Today's suggested workout, recovery summary, streak. | P2 |
| iPhone Duo layouts | First-class layouts for iPhone Duo, including open, closed, and fold postures. Owner requirement. | v1 |
| iPad layout | Adaptive layout. | P3 |

## 6. Data Ownership and Private iCloud Sync

| Capability | Detail | Phase |
| --- | --- | --- |
| On-device database | All data stored locally; optional encryption at rest consistent with other Hearth apps. Purely iOS, no server. | v1 |
| No account | Usable from first launch without sign-in. | v1 |
| Full export | JSON (complete: workouts, sets, routines, profiles, preferences, settings) and CSV (one row per set). | v1 |
| Full import | Restore from Hearth Fit JSON with no loss. | v1 |
| Fitbod importer | Fitbod CSV export: date, exercise, reps, weight, warm-up flag, notes. | P2 |
| Hevy and Strong importers | Their CSV exports. | P2 |
| iCloud sync | Private iCloud database across the user's own Apple devices: workouts, equipment profiles, routines, preferences. Locked architecture; owner moved it into Phase 1. Works offline and catches up when connected. | v1 |
| iCloud sync status | Shows last sync time and errors (signed out, iCloud storage full, offline). Never blocks logging. | v1 |
| Self-hosted sync or web app | | Cut |
| Optional own-key coaching | Calls the chosen endpoint directly from the device, no middleman server. User supplies a model endpoint and key. Used for plan critique, weekly review, and plain-language questions about history. Output is advisory; any change to a workout needs confirmation and passes the same equipment and increment checks as the engine. | P3 |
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
| Body metrics | Weight, body fat, BMI from Apple Health or manual entry, shown under Body › Results › Body Composition. Moved into v1 with the Body tab. | v1 |
| HealthKit write | Completed strength workouts with duration and energy to Apple Health. Two-way sync is in v1 per the owner. | v1 |
| HealthKit read: workouts | Cardio and other workouts from Apple Health, including those recorded by Apple Watch or other apps, imported into the training log and recovery model. Duplicates of Hearth Fit's own workouts are ignored. | v1 |
| HealthKit read: body and readiness | Body metrics; sleep, HRV, resting heart rate for readiness. | P2 |
| Imported activity mapping | Map each Apple Health activity type to muscles and a fatigue weight (running: legs high; cycling: legs medium; swimming: upper and full body). Editable. | v1 |

## 8. Information Architecture and Screen Patterns (v1)

Anonymized product patterns drawn from a review of a leading strength app's current iOS screens. Only the patterns are recorded here; no screenshots, personal data, or user numbers.

### 8.1 Four-tab structure

Bottom tab bar on standard iPhone; side rail on iPhone Duo. Four tabs:

| Tab | Contents | Phase |
| --- | --- | --- |
| **Workout** (today's plan) | Split title with a one-tap **Switch** button (the session split and mood switch). Quick-pick pills on the workout card for **Duration** and **Gym / Equipment Profile**. Inline **"Why this workout"** card. Exercise list with superset grouping labeled "Superset · N Rounds". Sticky **Start Workout** button. | v1 |
| **Body** | Segmented control: **Results** and **Recovery**. | v1 |
| Body › Recovery | Days since last workout, count of fresh muscle groups, rotatable front and back muscle recovery heatmap, manual recovery edit. | v1 |
| Body › Results | **Overall Strength** score (0 to 100) on a segmented bar, with per-region scores for Push, Pull, and Legs and trend indicators. **Benchmark Lifts** carousel: estimated 1RM per benchmark lift with a trend line. **Body Composition** read from Apple Health (weight, body fat, BMI where available). | v1 |
| **Targets** (weekly set targets) | Current week date range. Completion shape showing percent of weekly targets complete, with segments color-coded by Push, Pull, and Legs. Per-group rows: completed vs target sets, remaining sets ("N to go"), completion check. Tap a group for its muscles. | v1 |
| **Log** (calendar and past workouts) | Lifetime workout count, weekly goal (days done / days planned), current streak. Expandable weekly or monthly calendar showing workout minutes per day. **Past Workouts** timeline. | v1 |
| Log › Past Workouts timeline | Hearth Fit strength workouts and Apple Health imported cardio or other workouts in one time-ordered list. Each entry shows duration, exercises or activity type, total volume for strength, active calories where available, and a small diagram of targeted muscles. Add a past workout manually. | v1 |

### 8.2 Rationale cards (deterministic in v1)

| Capability | Detail | Phase |
| --- | --- | --- |
| "Why this workout" | On the Workout tab. Built from templates filled with engine facts: which muscles are freshest, the chosen split, and why key lifts were chosen (preference level, pinned, equipment, recovery). No language model in v1. | v1 |
| "Why this progression" | On the exercise sheet. Compares today's sets, reps, and load with the prior session and states the rule applied (for example double progression, added reps, ramp scheme). | v1 |
| Rationale feedback | Thumbs up / thumbs down on each rationale card. Stored on device. Used to review wording quality; does not change generation in v1. | v1 |

### 8.3 Exercise sheet

| Capability | Detail | Phase |
| --- | --- | --- |
| Quick-action pill bar | Under the exercise title: **Rest Timer** (shows and edits rest), **History**, **Replace** (equipment-aware swap), **More**. | v1 |
| Preferences in More | **More** holds Preferred / Favorite, Neutral, Deprioritize, Exclude / Never Recommend, with optional tag or note, plus lock and notes. | v1 |
| How-to | Text cues for the exercise. | v1 |
| **Added Weight** | Bodyweight movements (for example pull-ups, dips) log added weight separately from bodyweight. 0 means bodyweight only. Estimated 1RM, volume, and progression for these movements account for added weight; how bodyweight is counted is documented in the formula. | v1 |
| Assisted movements | Assisted pull-up or dip machines log assistance as a negative or separate assistance value. | P2 |

### 8.4 Weekly set targets

| Capability | Detail | Phase |
| --- | --- | --- |
| Target calculation | Weekly set target per group (Push, Pull, Legs) from workouts per week, duration, goal, and split. Working sets only; warm-up sets excluded. Secondary muscles count partially, consistent with recovery weighting. | v1 |
| Progress | Completed sets vs target, percent complete, remaining sets. Week start day follows settings. | v1 |
| Targets adapt to session switch | A session split switch changes today's workout but not the weekly targets. | v1 |

### 8.5 Later

| Capability | Detail | Phase |
| --- | --- | --- |
| Year-in-review / recap cards | Yearly or weekly recap cards. Nice to have. | P2 |
| Milestone badges | Workout-count and streak milestones. Nice to have. | P2 |
| Population comparisons | Ranking against other lifters. Needs outside data and conflicts with no-server design. | Cut |

## 8. Information Architecture and Screen Patterns (v1)

Anonymized product patterns drawn from a review of a leading strength app's current iOS screens. Only the patterns are recorded here; no screenshots, personal data, or user numbers.

### 8.1 Four-tab structure

Bottom tab bar on standard iPhone; side rail on iPhone Duo. Four tabs:

| Tab | Contents | Phase |
| --- | --- | --- |
| **Workout** (today's plan) | Split title with a one-tap **Switch** button (the session split and mood switch). Quick-pick pills on the workout card for **Duration** and **Gym / Equipment Profile**. Inline **"Why this workout"** card. Exercise list with superset grouping labeled "Superset · N Rounds". Sticky **Start Workout** button. | v1 |
| **Body** | Segmented control: **Results** and **Recovery**. | v1 |
| Body › Recovery | Days since last workout, count of fresh muscle groups, rotatable front and back muscle recovery heatmap, manual recovery edit. | v1 |
| Body › Results | **Overall Strength** score (0 to 100) on a segmented bar, with per-region scores for Push, Pull, and Legs and trend indicators. **Benchmark Lifts** carousel: estimated 1RM per benchmark lift with a trend line. **Body Composition** read from Apple Health (weight, body fat, BMI where available). | v1 |
| **Targets** (weekly set targets) | Current week date range. Completion shape showing percent of weekly targets complete, with segments color-coded by Push, Pull, and Legs. Per-group rows: completed vs target sets, remaining sets ("N to go"), completion check. Tap a group for its muscles. | v1 |
| **Log** (calendar and past workouts) | Lifetime workout count, weekly goal (days done / days planned), current streak. Expandable weekly or monthly calendar showing workout minutes per day. **Past Workouts** timeline. | v1 |
| Log › Past Workouts timeline | Hearth Fit strength workouts and Apple Health imported cardio or other workouts in one time-ordered list. Each entry shows duration, exercises or activity type, total volume for strength, active calories where available, and a small diagram of targeted muscles. Add a past workout manually. | v1 |

### 8.2 Rationale cards (deterministic in v1)

| Capability | Detail | Phase |
| --- | --- | --- |
| "Why this workout" | On the Workout tab. Built from templates filled with engine facts: which muscles are freshest, the chosen split, and why key lifts were chosen (preference level, pinned, equipment, recovery). No language model in v1. | v1 |
| "Why this progression" | On the exercise sheet. Compares today's sets, reps, and load with the prior session and states the rule applied (for example double progression, added reps, ramp scheme). | v1 |
| Rationale feedback | Thumbs up / thumbs down on each rationale card. Stored on device. Used to review wording quality; does not change generation in v1. | v1 |

### 8.3 Exercise sheet

| Capability | Detail | Phase |
| --- | --- | --- |
| Quick-action pill bar | Under the exercise title: **Rest Timer** (shows and edits rest), **History**, **Replace** (equipment-aware swap), **More**. | v1 |
| Preferences in More | **More** holds Preferred / Favorite, Neutral, Deprioritize, Exclude / Never Recommend, with optional tag or note, plus lock and notes. | v1 |
| How-to | Text cues for the exercise. | v1 |
| **Added Weight** | Bodyweight movements (for example pull-ups, dips) log added weight separately from bodyweight. 0 means bodyweight only. Estimated 1RM, volume, and progression for these movements account for added weight; how bodyweight is counted is documented in the formula. | v1 |
| Assisted movements | Assisted pull-up or dip machines log assistance as a negative or separate assistance value. | P2 |

### 8.4 Weekly set targets

| Capability | Detail | Phase |
| --- | --- | --- |
| Target calculation | Weekly set target per group (Push, Pull, Legs) from workouts per week, duration, goal, and split. Working sets only; warm-up sets excluded. Secondary muscles count partially, consistent with recovery weighting. | v1 |
| Progress | Completed sets vs target, percent complete, remaining sets. Week start day follows settings. | v1 |
| Targets adapt to session switch | A session split switch changes today's workout but not the weekly targets. | v1 |

### 8.5 Later

| Capability | Detail | Phase |
| --- | --- | --- |
| Year-in-review / recap cards | Yearly or weekly recap cards. Nice to have. | P2 |
| Milestone badges | Workout-count and streak milestones. Nice to have. | P2 |
| Population comparisons | Ranking against other lifters. Needs outside data and conflicts with no-server design. | Cut |
