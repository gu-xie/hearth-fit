# Hearth Fit Capabilities

Full inventory by pillar. Sections marked **Differentiator** are the three Fitbod pain points the owner named; they are first-class v1 scope. Each item has a phase: **v1** (first usable release), **P2**, **P3** (see [ROADMAP.md](ROADMAP.md)), or **Cut**. Competitor references point to [COMPETITIVE_ANALYSIS.md](COMPETITIVE_ANALYSIS.md).

## 1. Gym and Equipment Profiles

| Capability | Detail | Phase |
| --- | --- | --- |
| Multiple profiles | Named locations such as Home Gym, Commercial Gym, Hotel, Bodyweight. One tap to switch. Switching regenerates or re-checks the current unstarted workout. | v1 |
| Training profile | Set a preferred name, lifting experience and optional age range and sex in setup or Settings. Familiar sets and local history take priority. | v1 |
| Dip bar | Select parallel bars for chest or triceps dips. Track added resistance independently per exercise. | v1 |
| Starter templates | Full gym, Home gym and Bodyweight, plus custom named profiles. Customize the selected inventory during setup. | v1 |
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
| External activity | Optional imported activity and private reviews can influence muscle estimates for up to 48 hours. Keep the Journal history when recovery is off. | v1 |
| Systemic fatigue | Planned exploration of duration and intensity beyond current per-muscle estimates. | v1 |
| Workout feedback | Rate effort from 1–10. Mark individual muscles Auto, Fine or Sore. Fine removes only this workout’s contribution. | v1 |
| Readiness signal | Optional daily readiness from Apple Health sleep, HRV, and resting heart rate against the user's own baseline. Adjusts suggested volume or intensity within set bounds and shows why. | P2 |
| Deload suggestion | Suggest a lighter week after sustained high effort or stalled progression. | P3 |
| Recovery time tuning | Learn per-user recovery speed from effort and performance trends. | P3 |

## 3. Workout Generation: Randomized and Sticky Routines

| Capability | Detail | Phase |
| --- | --- | --- |
| On-demand generation | Build today's workout from active equipment profile, recovery, goal, split, duration, and history. | v1 |
| Goals | Balanced, Build strength and Build muscle select default rep targets and loading schemes. | v1 |
| Training split | Use Full body for 1 day a week, Upper / Lower for 2 and Push / Pull / Legs for 3–7. Remember each method’s next day when switching. | v1 |
| **Day and one-off choices** | Today shows only days in the selected method. Pick a day directly. Saving working sets advances the rotation from the day performed. Fresh muscles, Light day, saved routines and Journal replays leave the next day alone. | v1 |
| Light / Recovery day | Lower volume and intensity: fewer working sets, higher target RIR, no heavy top sets, optional mobility. Still respects equipment and exclusions. | v1 |
| Duration | Allow for work, warm-ups, rest and changes. About 5–6 lifts in 30 minutes and 8 in 45 minutes, usually 3 work sets each. Explain the estimate on tap. | v1 |
| Regenerate | New workout with one tap. Per-exercise reroll keeps the rest. | v1 |
| Variability control | Consistent, Balanced, Variable. Controls how many exercises repeat from recent sessions. | v1 |
| Saved routines | Adapt to gym, Update weights or Keep saved. Preview the exact substitutions, retain varied rep targets when updating weights, and start a ready routine without changing its original. | v1 |
| Sticky exercises | Pin an exercise so it appears in every generated workout that targets its muscles and fits the equipment. | v1 |
| Lock in place | Lock an exercise in the current generated workout so regenerate keeps it. | v1 |
| **Exercise preferences with reasons** | Rate in place with thumbs up or down. Tap a selected thumb again for neutral. Keep Exclude separate so avoiding a movement completely takes a deliberate choice. | v1 |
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
| Weight and rep targets | Prefer actual sets. Offer optional bench press, back squat and deadlift references during setup. Estimate from related lifts or practice weights and round down to inventory. Require review for missing loads. See [training logic](TRAINING.md). | v1 |
| Increment-aware progression | After two qualifying sessions, suggest one available step up to 10%. Hold for high effort or soreness in a local review. | v1 |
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
| Offline-first | Planning, logging, recovery, rest timers and demos work offline. Live voice needs a network connection. | v1 |
| Crash safety | Each set persisted on entry; in-progress workout restored after crash or force-quit. | v1 |
| Supersets and circuits | Group exercises; rest after the group. | v1 |
| Reorder, add, remove | During a workout. | v1 |
| Exercise library | Built-in library with muscles, equipment, movement pattern, text cues. Size target in PRD. License of any third-party dataset must be checked before use. | v1 |
| Custom exercises | User-defined, with muscles and equipment. | v1 |
| Exercise history | Per-exercise log, charts, PRs. | v1 |
| Exercise demonstrations | Guide the entire plan or loop one lift. All 100 movements have two offline angles, timed cues and a motion path. Support scrubbing, half speed and starting a ready workout directly from its guide. | v1 |
| Apple Watch app | Deferred by the owner: not needed on day one. Start, log, edit, swap, rest timer, finish from the wrist; works without the iPhone nearby; heart rate. | P2 (Future) |
| Widgets | Today's suggested workout, recovery summary, streak. | P2 |
| iPhone Duo layouts | First-class layouts for iPhone Duo, including open, closed, and fold postures. Owner requirement. | v1 |
| iPad layout | Adaptive layout. | P3 |

## 6. Data Ownership and Private iCloud Sync

| Capability | Detail | Phase |
| --- | --- | --- |
| On-device database | All data stored locally; optional encryption at rest consistent with other Hearth apps. Purely iOS, no server. | v1 |
| No account | Usable from first launch without sign-in. | v1 |
| Local export | JSON for the local training log, including reviews of local workouts. CSV for logged sets. Exclude Health records, metrics and private imported reviews from both. | v1 |
| Local import | Validate and preview a Hearth Fit JSON replacement. Reset Health access in the app and remove private imported reviews. | v1 |
| Fitbod importer | Fitbod CSV export: date, exercise, reps, weight, warm-up flag, notes. | P2 |
| Hevy and Strong importers | Their CSV exports. | P2 |
| iCloud sync | Private iCloud database across the user's own Apple devices: workouts, equipment profiles, routines, preferences. Locked architecture; owner moved it into Phase 1. Works offline and catches up when connected. | v1 |
| iCloud sync status | Shows last sync time and errors (signed out, iCloud storage full, offline). Never blocks logging. | v1 |
| Self-hosted sync or web app | | Cut |
| [Live Coach](LIVE_COACH.md) | Personal Gemini key, explicit audio controls and local review of voice requests. No log, rack photo or Health attachments. | Internal pilot |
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
| Body metrics | Proposed weight, body fat and BMI from Apple Health or manual entry in Muscles › Body composition. | v1 |
| Apple Fitness tracking | Optional in-app tracking reminder. The user records in Fitness or Workout. Hearth Fit requests no HealthKit write access. | v1 |
| HealthKit workout history | Read shared workouts and optionally active energy, heart rate and effort. Link unambiguous matched strength sessions and count them once. | v1 |
| HealthKit body and readiness | Body metrics are proposed for v1. Sleep, HRV and resting heart rate remain later readiness inputs. | v1 / P2 |
| Workout access and next day | Setup checks read access and visible history. The latest labeled workout can guide the next training day. Import and use for planning are optional. | v1 |
| Imported activity mapping | Default muscles by activity. Let the lifter choose a split or specific muscles, mark soreness and add notes. See [Apple Health](APPLE_HEALTH.md). | v1 |

## 8. The training journal

The [Blue Steel guide](../design/brand/README.md) defines typography, color and the shape of a set. One small diagram follows a lift from the plan through logging and into history. A lifter can see the next change in load without opening a new screen. The tables describe v1 scope. The [current build](../README.md) covers the first working subset.

### 8.1 Navigation

Use native tabs and keep their order across iPhone sizes. Use a second column on an open Duo when the controls fit, then return to reading order when it closes or text size increases. Preserve session, edits, selected tab and rest time.

| Tab | Main interaction | Further detail |
| --- | --- | --- |
| **Today** | Pick a method, then a day within it. Choose the gym and minutes. Rate and pin lifts and mix the remaining slots. | Preview warm-ups and work sets in lifting order. Keep Review weights, Start workout or Log set above the tabs. |
| **Week** | Tap a day to see its lifts. View or change the upcoming rotation. Page back through weeks. | Show weekly targets, group totals, remaining sets, completed goals and muscle detail. |
| **Muscles** | Compare front and back simultaneously. Select a muscle by name to see its training history or available exercises. | Time since last work, estimated recovery, manual adjustment, number of fresh groups, overall and regional strength trends, benchmark lifts and body composition. |
| **Journal** | Search by lift, gym, split, source, muscle or note. Review local and imported workouts. | Show a calendar, duration, sets and permitted metrics. Keep imported reviews separate from the local training log. |

### 8.2 Explanations and reuse

| Capability | Detail | Phase |
| --- | --- | --- |
| Why these lifts | Put a short reason near the plan. Use deterministic templates filled with split, recovery, pinned lifts, preferences and available equipment. | v1 |
| Why this weight | Explain the change in reps, sets or weight from the previous session and the rule that produced it. Collect optional feedback on clarity locally. | v1 |
| Use again | Build an editable draft from the lifts actually performed. Omit excluded or unsupported lifts and list them. Carry over a working weight only if its unit, range and increment fit the current profile. Keep defaults and history intact. | v1 |

### 8.3 Sets and exercise details

| Capability | Detail | Phase |
| --- | --- | --- |
| Set diagram | One cut-corner bar per weighted set in lifting order. Height follows load. Pair it with numbers, rep counts, selected and logged indicators. Tapping inspects without advancing. Offer a text layout at larger sizes. | v1 |
| Bar changes | Show half the difference from the last logged bar weight on this exercise or from the empty bar on its first set. Give a direction and unit. The drawing is symbolic until the exact plate inventory is known. | v1 |
| Quick changes | Increase or decrease by one equipment increment or one rep. Match the same working set from the last session when it fits the current gym and chosen ceiling. Offer direct entry, effort, rest adjustment and undo. Keep the rest timer and the log action together. | v1 |
| Lift detail | Show guidance, history, a compatible replacement, pin, preference and optional note. Choose Preferred, Neutral, Less often or Exclude directly. | v1 |
| Added weight | Track weight added to bodyweight separately. Zero means bodyweight only. Document the contribution of bodyweight to estimated 1RM, volume and progression. | v1 |
| Assisted movements | Track assistance on pull-up or dip machines as a separate value. | P2 |

### 8.4 Weekly set targets

| Capability | Detail | Phase |
| --- | --- | --- |
| Goals | Editable targets for Push, Pull and Legs. Suggest defaults from frequency, duration, goal and split. A temporary split change leaves the goals intact. | v1 |
| Counts | Credit working sets on the local day they are logged, including during active workouts. Exclude warm-ups. Keep any secondary-muscle weighting consistent with recovery. | v1 |
| Progress | Follow the local start of week. Cap each group’s contribution to the overall percentage at its own goal. Show full counts for each group and remaining sets. | v1 |

### 8.5 Later

| Capability | Detail | Phase |
| --- | --- | --- |
| Year-in-review / recap cards | Yearly or weekly recap cards. Nice to have. | P2 |
| Milestone badges | Workout-count and streak milestones. Nice to have. | P2 |
| Population comparisons | Ranking against other lifters. Needs outside data and conflicts with no-server design. | Cut |
