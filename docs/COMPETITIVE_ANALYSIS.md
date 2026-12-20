# Hearth Fit Competitive Analysis

Research date: December 19, 2026. Every feature and price below comes from the source linked in its section, checked on that date. Prices are US list prices and can vary by region, promotion, or store. Where a detail could not be verified, it says so.

## Summary

| App | Model | Adaptive generation | Equipment profiles | Recovery | Saved routines | Apple Watch | US price (source) |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Fitbod | Subscription | Yes, per workout | Yes, multiple locations | Per-muscle %, body heat map | Yes, 3 reload modes | Companion; start, swap, and save need iPhone | $15.99/mo, $95.99/yr (website) |
| Hevy | Freemium | Trainer (Pro) builds a program | Trainer uses available equipment | Not verified | Routines, 4 free | Yes, logs sets and finishes without phone | Free; Pro $2.99/mo, $23.99/yr, $74.99 lifetime |
| Strong | Freemium | No | Not verified | No | Templates, 3 free | Yes, works without iPhone | Free; PRO $4.99/mo, $29.99/yr, $99.99 lifetime |
| RP Hypertrophy | Subscription | Mesocycle plans | You pick exercises to fit equipment | Adjusts weekly volume from pump, soreness, workload | Templates / mesocycles | None listed | $249.99/yr or $24.99/mo on RP page; a Nov 2026 review lists $299.99/yr, $34.99/mo |
| Boostcamp | Freemium | Personalized programs (Pro) | Programs filter by equipment | Not verified | Programs | Listed on iPhone, iPad, Apple Watch | Free; Pro $59.99/yr, $14.99/mo |
| Liftin' | Freemium | Program generation (optional) | Not verified | Not verified | Programs and routines | Yes, full workout on wrist | Free up to 5 workouts/month; $2.99/mo, $24.99/yr, $99.99 lifetime |
| Alpha Progression | Freemium | Plan and workout generator (Pro) | Yes, multiple gym profiles (Pro) | Not verified | Plans | Not verified | Free; Pro $12.99/mo, $79.99/yr |
| Bevel | Freemium | Training plans (Pro) | Not verified | Daily recovery score from Health data | Strength routines | Yes | Free; Pro $14.99/mo, $99.99/yr |
| WHOOP | Membership + band | Coaching | n/a | Recovery score | n/a | Own band | $199 to $359 per year |
| wger | Open source, self-hosted | No (progression rules) | Not verified | No | Routines | No Watch app listed | Free, AGPL-3.0 |
| Workout.cool | Open source, web | Plans | Not verified | Not verified | Plans | No | Free, MIT |
| Ryot | Open source, self-hosted | No | Not verified | No | Not verified | PWA | Free, GPL-3.0 |

"Not verified" means the sources checked did not state it either way. It is not a claim that the app lacks the feature.

## Fitbod (primary reference)

Sources: [How Fitbod Creates Your Workout](https://help.fitbod.me/hc/en-us/articles/360004429814-How-Fitbod-Creates-Your-Workout), [Muscle Recovery](https://help.fitbod.me/hc/en-us/articles/360006269014-Muscle-Recovery), [My Plan](https://help.fitbod.me/hc/en-us/articles/34336407191191-My-Plan), [Save a Workout](https://help.fitbod.me/hc/en-us/articles/6259258835863-Save-a-Workout), [Reps in Reserve](https://fitbod.zendesk.com/hc/en-us/articles/360033133174-Reps-in-Reserve-RiR-Formerly-Exertion-Rating-RPE), [Apple Watch](https://help.fitbod.me/hc/en-us/articles/360006499194-Apple-Watch), [Apple Health](https://help.fitbod.me/hc/en-us/articles/360047357794-Apple-Health), [Sharing & Gym Locations](https://fitbod.zendesk.com/hc/en-us/articles/360006427453-Sharing-a-Workout-Gym-Profile-Settings), [App Store listing](https://apps.apple.com/us/app/fitbod-strength-training-plans/id1041517543), [price summary](https://www.thepricer.org/how-much-does-fitbod-cost/).

**Equipment and locations.** Available Equipment decides which exercises can be recommended. For dumbbells, kettlebells, and barbells you can specify which weight increments you own. Bodyweight-Only mode exists. You can create multiple gym locations (for example "Home" and a gym name), each with its own equipment, and switch between them. Locations can be shared by link.

**Generation inputs.** Fitness goal (Build Muscle, Get Lean, Get Stronger, Reduce Bodyweight, Improve Fitness), experience level, available equipment, training split (Push/Pull/Legs, Upper/Lower, Full Body, Fresh Muscle Groups), workout duration (15 minutes to 1 hour 30 minutes, or custom), workouts per week, and preferences such as cardio, stretching, warm-up sets, circuits, and supersets.

**Variability.** Exercise Variability has three settings: More Consistent, Balanced (default), More Variable. Exercises can be marked Recommend More, Recommend Less, or Exclude. Focus Exercises add a primary strength movement that repeats weekly for four weeks with structured progression.

**Recovery.** Each muscle group gets a recovery percentage from 0% to 100%, estimated from logged sets, reps, and weight, shown as a heat map on a rotatable body avatar in the Body tab. The two help articles differ on timing: one says muscles are fully recovered after six days, the other says full recovery typically takes up to 7 days depending on intensity. Users can manually edit recovery percentages and tap a muscle to see its history. Workouts imported from Apple Health, Health Connect, or Strava (runs, swimming, rowing) also affect recovery. Recovery weight depends on the split: largest for Fresh Muscle Groups, smaller when a fixed split sets the day's muscles.

**Effort.** Reps in Reserve, logged per exercise when prompted, feeds future weight and rep recommendations. Fitbod estimates strength with its mStrength technology and schedules Max Effort Days.

**Saved ("sticky") workouts.** Save the current or a past workout. When loading, choose: maintain sets, reps, and weight; generate new sets, reps, and weight; or generate new weight only. The weight-only mode flattens varied rep schemes (12, 10, 8 becomes 10, 10, 10). Fitbod has no built-in weekly planner; its help suggests naming saved workouts by day.

**Apple Watch.** Companion only. Start a workout, swap or add exercises, and save all require the iPhone. The Watch logs sets, edits reps and weight, adjusts up to 9 sets per exercise, shows the rest timer with haptics, and shows heart rate. Always On display is not supported; the rest timer pauses when the screen dims. Requires iOS 18 and watchOS 10 or later.

**Apple Health.** Writes workouts, active energy, heart rate. Reads workouts, heart rate, and body composition (weight, body fat, lean mass, BMI, waist, height). Past workouts can only be resent to Health on the same day.

**Library.** 1,000+ exercises with multi-angle videos, per the App Store listing. Strava and Fitbit integrations.

**Pricing.** Subscription only, 7-day trial, no free plan. US website: $15.99/month or $95.99/year. US App Store in-app purchases list monthly at $12.99 and $15.99 and yearly at $79.99 and $95.99, plus legacy prices.

**Export.** Log tab, Settings, Export Workout Data produces a CSV. Third-party importers report it carries date, exercise, sets, reps, weight, warm-up flag, and notes; generated routines are not exported. ([WorkSet](https://workset.district79.info/switch/from-fitbod/), [Gript](https://griptapp.com/help/import-from-fitbod))

**User complaints (Reddit, anecdotal).**
- Repetition: a user reports two routines about 90% the same, dumbbells only despite other listed equipment, and "suggest less often" not sticking ([r/fitbod](https://www.reddit.com/r/fitbod/comments/1iini9d/same_workouts_over_and_over_again/)).
- Back-to-back repeats: a user reports a lower-body day followed by another lower-body day with two identical exercises ([r/fitbod](https://www.reddit.com/r/fitbod/comments/1xr9pfw/rant_cant_keep_using_this_app/)).
- No max weight per equipment: a user at a gym with capped machines asks to set a maximum so the app stops prescribing above it ([r/fitbod](https://www.reddit.com/r/fitbod/comments/1m5yne6/feature_to_set_max_equipment_weight_at_my_gym/)).

## Hevy

Sources: [Hevy features](https://www.hevyapp.com/features/), [App Store listing](https://apps.apple.com/us/app/hevy-gym-tracker-workout-log/id1458862350), [Hevy help: Pro to free](https://help.hevyapp.com/hc/en-us/articles/38279350428695-What-will-happen-to-my-account-if-I-switch-from-Pro-to-the-free-version), [Gript Hevy review](https://griptapp.com/compare/hevy-review).

- Logging: weights, reps, duration, RPE "in seconds"; previous session values shown inline; supersets, drop sets, warm-ups, failure sets; automatic rest timer; live PR notification; Live Activity; plate calculator; warm-up calculator; heart rate over Bluetooth.
- Apple Watch: log sets, start rest timers, finish without touching the phone; heart rate; complications; saves when the watch reconnects.
- Progress: sets per muscle group per week, muscle distribution, muscle group chart, measurements, progress photos, streaks, monthly report.
- Social: feed, leaderboards, routine sharing, Strava.
- Hevy Trainer (Pro) builds a program from experience, goal, available equipment, and preferences, and guides progressive overload.
- Free limits: 4 routines, 7 custom exercises, stats history 30 days or 3 months, only body weight and waist measurements.
- Offline workouts; syncs across devices.
- Price: free with no ads; Pro $2.99/month, $23.99/year, $74.99 lifetime (US App Store).
- Not verified: CSV export details, per-muscle recovery.

## Strong

Sources: [strong.app](https://www.strong.app/), [App Store listing](https://apps.apple.com/us/app/strong-workout-tracker-gym-log/id464254577), [Gript Strong review](https://griptapp.com/compare/strong-app-review).

- Minimalist logger. Routines, auto rest timer (Live Activity on Lock Screen and Dynamic Island since 6.5.0, per Gript), set tags for warm-up, failure, drop set, supersets, 1RM and volume graphs, plate and warm-up calculators, body measurements with Apple Health, cloud backup, CSV export on any tier. Gript reports Strong imports nothing, not even its own export.
- Apple Watch app logs with or without the iPhone.
- No generator, no progression suggestions (per Gript).
- Free: unlimited logging, 3 templates, no exercise charts. PRO adds unlimited templates, charts, calculators, measurements.
- Price: PRO $4.99/month, $29.99/year, $99.99 lifetime (US App Store; other price points also listed).
- "Stagnation" is a common framing in reviews but was not independently verified here.

## RP Hypertrophy

Sources: [RP overview](https://rpstrength.com/pages/rp-hypertrophy-app-overview), [GymGod RP review](https://gymgod.app/blog/rp-hypertrophy-app-review).

- Mesocycles: blocks of training weeks ending in a deload. 45+ premade templates on RP's FAQ (RP's page also says 100+). Meso Builder builds a block around muscles to emphasize, grow, or maintain.
- Each set shows a target RIR. After training the app asks about pump, soreness, and workload, then adjusts sets for the next week. Weight rises a few percent per week; if the jump is too big for the available increment, it adds a rep instead.
- Equipment: you choose exercises, so limited equipment is handled by manual choice.
- Web app saved to the home screen; GymGod reports native iPhone and Android apps and no Apple Watch app listed.
- Price conflict: RP's overview page shows annual $249.99 and monthly $24.99 (with struck-through higher figures). GymGod (November 2026) lists $34.99/month and $299.99/year. Current price not settled from these sources.
- Strength worth taking: increment-aware progression (add reps when the next weight jump is too large) and planned deloads.

## Boostcamp

Sources: [Is Boostcamp Free](https://www.boostcamp.app/is-boostcamp-free), [Boostcamp features](https://www.boostcamp.app/features), [App Store listing](https://apps.apple.com/us/app/boostcamp-workout-tracker/id1529354455).

- Free: 14,000+ program library, tracker, demos, RPE 6 to 10 with RIR hint, rest timers with Lock Screen countdown, PR boards, Weekly Report, program builder, supersets, drop sets, warmup templates, Swap Exercise that keeps the prescription.
- Pro: Personalized Programs from goal, schedule, equipment, injuries; Auto Progression (linear, double progression, missed-rep adjustments); Muscle Tracker (weekly sets per muscle as heatmap, radar, or table); exercise analytics and estimated 1RM charts.
- Plate calculator: 10 free uses.
- Apple Health: save workouts, bodyweight sync both ways.
- Price: Pro $59.99/year or $14.99/month, 7-day trial on annual.

## Liftin'

Sources: [liftinapp.co](https://liftinapp.co/), [App Store listing](https://apps.apple.com/us/app/liftin-gym-workout-tracker/id1445041669).

- Native iPhone, iPad, Mac, Apple Watch; sync through iCloud. Reviewers on its site describe it as feeling made by Apple.
- Log a set with one tap. Progression rules per exercise: linear, 5/3/1 training max, double progression, deloads after failed sets. Built-in programs: 5x5, 5/3/1, nSuns, GZCLP, PPL, Upper/Lower, PHUL.
- Live Activity and Dynamic Island show current set and rest timer; widgets; rest timer haptics on wrist; plate math; warmup calculator; supersets; rep ranges and AMRAP; RPE or RIR targets; Apple Health including Effort and body measurements; Strava.
- Optional program generation and assistant integrations that read history and write programs.
- Price: free up to 5 workouts a month; Unlimited $2.99/month, $24.99/year, $99.99 lifetime (US App Store).

## Alpha Progression

Sources: [Pro worth it](https://alphaprogression.com/en/blog/alpha-progression-pro-worth-it), [Plan generator](https://alphaprogression.com/en/blog/alpha-progression-workout-plan-generator).

- Generator (Pro) builds split, exercises, order, sets, reps, dropsets from experience, goal, frequency, duration, equipment, and muscle priorities; optional RIR targets, periodization, deload. Result is editable.
- Gym setup includes weight ranges, increments, or bar and plates, used for practical progression. Exercises can be excluded per gym.
- Multiple gym profiles are Pro.
- Free: unlimited logging, manual plans, 795 exercises, rest timer, PRs, CSV export.
- Price: Pro $12.99/month or $79.99/year, 14-day trial on yearly.

## Bevel and WHOOP (readiness)

Sources: [Bevel pricing](https://help.bevel.health/en/articles/11583937), [Bevel recovery FAQ](https://help.bevel.health/en/articles/11258177), [WHOOP cost summary](https://askgabriel.com/guides/whoop-cost).

- Bevel computes a daily Recovery Score (1 to 100%) each morning from Sleep Score, HRV measured during sleep, resting heart rate, wrist or body temperature, respiratory rate, and blood oxygen. Recovery tracking is free; Pro adds coaching features and training plans. Apple Watch app included.
- WHOOP: membership $199 (One), $239 (Peak), $359 (Life) per year in the US, band included, as of October 2026.
- Lesson for Hearth Fit: a readiness signal can be computed from data Apple Health already holds (sleep, HRV, resting heart rate) without a separate wearable subscription. Readiness should adjust volume or intensity modestly, and the user should see why.

## Self-hosted and open-source options

Sources: [wger](https://github.com/wger-project/wger), [wger iOS listing](https://apps.apple.com/us/app/wger-workout-manager/id6502226792), [Workout.cool](https://github.com/Snouzy/workout-cool), [Ryot](https://github.com/IgnisDa/ryot).

- **wger** (AGPL-3.0, about 7.4k stars): self-hosted Django server, custom routines with automatic weight progression rules, exercise wiki, nutrition, REST API. Cross-platform Flutter app on Android and iOS. The iOS listing says Apple Health data is read only and nothing is written back; it lists iPhone and iPad only, no Apple Watch. 3.8 from 4 ratings.
- **Workout.cool** (MIT, about 8.8k stars): Next.js and PostgreSQL web app for plans and an exercise database. No native iOS app indicated by its topics (webapp).
- **Ryot** (GPL-3.0, about 3.7k stars): self-hosted tracker for media and fitness, workout logging, measurements, GraphQL API, PWA for mobile.
- **Why they fall short for this product:** they solve ownership and hosting, not the in-gym experience. None of the sources describe adaptive per-workout generation from equipment and recovery, a native Apple Watch logger, or Live Activities. They are server-and-browser first; the phone is a client of a server, not the home of the data.

## Owner's Fitbod pain points vs Hearth Fit

The owner named three things Fitbod does badly. Each is a first-class v1 differentiator for Hearth Fit.

| Pain point (owner) | What Fitbod offers (from its help center) | Gap | Hearth Fit v1 answer |
| --- | --- | --- | --- |
| "It oftentimes recommends workouts that I absolutely hate." Wants easy ways to mark likes and avoids, by reason such as injury or incompatibility. | Recommend More, Recommend Less, Exclude per exercise, managed under My Plan. No reason field is documented. | A Reddit user reports "suggest less often" not sticking, with the exercise returning every other workout (anecdotal, linked above). No way to record why an exercise is avoided, so injury-related avoidance cannot protect related movements. | One-tap Preferred / Favorite, Neutral, Deprioritize, Exclude / Never Recommend, with optional reason: Injury / joint pain, Equipment / setup incompatibility, Personal dislike. Excluded never appears in generation or swaps. Injury reasons can warn about or filter related movement patterns. |
| "I can't easily swap between" Push/Pull/Legs, Upper/Lower, Full Body, or a light day. "Sometimes you're just in the mood." | Training split is a My Plan setting. Generated workouts can be swapped or replaced. | Changing the split means changing a plan setting; a per-session mood change is not a documented one-tap action on the generator. Whether Fitbod offers a session-level split switch was not verified. | One-tap session split and mood switch on the generator screen: Push, Pull, Legs, Upper, Lower, Full Body, Fresh Muscle Groups, Light / Recovery day. Today's choice only; long-term profile, equipment, and recovery history stay as they are. |
| Heavy lifts such as squats, deadlifts, and bench press need warm-ups and progressive loading. Owner reports Fitbod giving the first exercise of the day as 200 lb for four straight sets with no warm-up. | Warm-Up Sets is an optional toggle in My Plan. Fitbod varies rep ranges and weights between workouts and supports Focus Exercises with structured progression. | When warm-ups are off, or not applied to the first heavy lift, the user is sent straight into working weight. Flat straight sets are common in generated output. Whether warm-ups are tier-aware was not verified. | Exercises are tiered Heavy Compound, Secondary Compound, Isolation. Heavy compounds automatically get ramp sets (empty bar, about 40%, 60%, 80%) when first of the day or first for a cold muscle group, and working sets use a loading scheme: ramp / pyramid, top set + back-off, or double progression. |

The initial brief prioritized strength training and deferred live logging in a separate Watch app. The owner later chose to record in Apple Fitness and use [read-only Apple Health access](APPLE_HEALTH.md) in Hearth Fit. The combined training log can include imported workouts in recovery estimates.

## Takeaways

**Take (proven, users value it):**
1. Fitbod's equipment profiles with per-equipment weight increments, and multiple locations.
2. Fitbod's per-muscle recovery percentage and body heat map, with manual edit.
3. Fitbod's saved workouts with three reload modes. Improve the weight-only mode so it keeps varied rep schemes.
4. Fitbod's variability setting and Recommend More / Less / Exclude.
5. Hevy and Strong logging speed: previous values inline, one-tap set completion, auto rest timer, Live Activity.
6. Liftin' Apple-native details: Watch-first logging, Dynamic Island rest timer, progression rules, iCloud sync.
7. RP's increment-aware progression: add reps when the next load jump is too big for the available weights.
8. Boostcamp and Hevy weekly sets per muscle.

**Improve (gaps and complaints):**
0. The owner's three Fitbod pain points above: preference reasons, one-tap split switching, heavy-compound warm-ups and loading schemes.
1. Explain recommendations. Repetition complaints suggest users cannot see why the same movements return.
2. Make "less often" and "exclude" stick, and verify it with tests.
3. Avoid training the same muscles on consecutive days unless the split requires it.
4. Per-equipment maximum weight, not only increments.
5. Watch independence: start, swap, and finish a workout on the Watch.
6. Data portability: full export including routines, profiles, and settings, not only logged sets.

**Cut (does not earn its cost for a solo, local-first lifter):**
- Social feeds, leaderboards, sharing links.
- Nutrition tracking.
- Coach marketplaces and paid program libraries.
- Wearable hardware integrations beyond Apple Health in v1.
- Android and web clients in early phases.
