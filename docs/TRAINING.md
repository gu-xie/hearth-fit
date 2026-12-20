# How Hearth Fit plans a session

Your set log stays on this iPhone. [Apple Health](APPLE_HEALTH.md) can receive the timing of finished strength workouts if you choose. The planner reads your equipment, exercise ratings, recent work, available minutes and training split. It never sends a set or a profile to a service.

## Pick a training split

| Split | Order |
| --- | --- |
| Full body | Work across push, pull and legs in the same session. |
| Push / Pull / Legs | Push → Pull → Legs → Push |
| Upper / Lower | Upper → Lower → Upper |

Choose the split during setup. Tap its name on Today, use Change on Week or open Training settings to switch. Each split keeps its own next day. Week shows the order and still counts weekly goals by muscle group, so changing methods leaves the set totals intact.

Tap any day in your current split to train it now. For example, if Pull is due and you pick Legs, saving at least one working set makes Push next. Closing an unstarted draft leaves Pull due. Logging only warm-ups, undoing every work set or discarding an empty session leaves the rotation where it was.

The Standard menu offers two one-off sessions. Fresh muscles favors less fatigued groups. Light day leaves out barbell work and uses two six-rep sets per lift. Both return to the scheduled day. A workout repeated from the journal also leaves the rotation in place.

## Match the gym

Choose **Equipment** on Today or **Choose my equipment** at setup. Save a separate profile per location. Previously saved profiles keep their original equipment. The Full gym preset for a new installation selects all 15 items. Bodyweight movements are always eligible unless excluded. A barbell bench press requires a bench, barbell and rack. A bar alone is sufficient for deadlifts and barbell rows. Choosing **Just one** dumbbell removes exercises requiring a pair.

Tap any highlighted weight range. Use **Even steps** for a regular stack or **Exact weights** for an uneven selection. For a bar, enter all available totals including the empty bar. For a pair of dumbbells, enter the weight of one. Bands use repetitions only. Switching units shows defaults in the new unit. Switching back before saving restores the previous values. Active and completed workouts preserve their original profile.

Availability applies to the initial lineup, mixed and pinned lifts, swaps, replays, warm-ups, suggested weights and set adjustments. The planner rounds suggestions down and skips a proposed increase if the next available weight exceeds the progression cap.

## Where the time goes

| Selected time | Standard plan | Working sets |
| --- | --- | --- |
| 20 minutes | 2 with a full barbell ramp, up to 4 otherwise | 6–12 |
| 30 minutes | 5 with a full ramp, 6 otherwise | 15–18 |
| 45 minutes | 8 | 24 |
| 60 minutes | Up to 11 | Up to 33 |

The planner first reserves room for the entire ramp. A standard lift has three working sets. A 20-minute Full body day favors shorter lifts to cover all three groups. A Light day has fewer lifts and fewer sets. A short list of eligible movements can leave time unused. The planner keeps exclusions, equipment limits and unique exercises ahead of the count.

Tap the colored strip on Today for the breakdown. The estimate allows three seconds per rep and one minute for setup at each station, including the first. The timer allows a minute after each warm-up and 150 seconds between heavy working sets. A regular rest is 60–90 seconds, in five-second steps chosen to fit the session. The last set of a lift starts the changeover to the next station. The final set has no timer.

A full barbell ramp of 10, 6, 4, 2 warm-up reps and 5, 4, 3 working reps takes 11 minutes 42 seconds including setup. Four regular 3 × 10 lifts with one-minute breaks add 18 minutes. That makes **29 minutes 42 seconds**. Shorter ramps and manual replacements update the estimate. If a hand-edited plan runs over, Today flags the extra time. Rest longer whenever you need to.

## Rate, exclude or replace

Tap **Rate** on Today. Thumbs up favors a lift and thumbs down makes it less frequent. Tap the selected reaction again to clear it. The current list stays still so you can finish rating. The next mix or new plan uses those ratings. When there are only enough eligible exercises to fill the plan, a thumbs-down lift may still appear.

Tap an exercise name to choose **Exclude**, add a private note or replace it once. Exclusion removes it from generated plans, replacements and journal replays. To bring it back, filter for **Excluded** in Training settings → Exercise preferences and tap **Restore**. Notes are for your reference. They do not filter related movements.

## Check the top weights

Tap **Review weights** before a new weighted workout. Use the proposed loads, change any weight or choose a different movement. The weight on a bar includes the bar. A pair of dumbbells is labeled per hand. A single dumbbell is the total on that implement. **Apply** returns you to the plan so you can inspect each set before starting. Bodyweight workouts go straight to **Start workout**.

The app uses this order for new estimates.

1. **Your logged work.** Use the heaviest actual working set of the most recent session containing this lift. Warm-ups and unlogged targets never count. Missing the targets or reporting zero reps left can reduce the suggestion. After eight weeks away the default return adjustment is 10% lighter.
2. **A familiar set.** Under **Strength profile**, add a recent comfortable weight and rep count for the lift. Enter as many familiar lifts as you like. These entries do not create journal workouts.
3. **A close variation.** For a few pairs such as bench press and dumbbell floor press, the app can scale a known set of the other lift. It labels the source movement and caps this estimate at three times the basic trial weight. See [the explicit pairs](../HearthFit/Core/StrengthProfile.swift).
4. **A starting estimate.** The app offers low practice weights by exercise. An optional profile can adjust these for lifting experience, age range and sex. Age and sex may both be skipped. These details never change a known working weight. The under-18 option disables first-time and related-lift estimates and automatic increases.

A reviewed weight takes priority for this draft. A replay keeps compatible working weights from the session you chose. Actual history is preserved in the original units. New estimates convert between lb and kg, round down to a load available at this gym and respect its maximum. An estimate below the minimum stays blank. You can choose a weight yourself, edit the gym or swap in an available bodyweight exercise.

### How adjustments work

- If the prior set was short, use the smaller of 90% of that weight and the prior weight multiplied by (30 + completed reps) / (30 + target reps). This adapts the [Epley relationship described by the Royal College of Physicians](https://www.rcplondon.ac.uk/media/j1llw4ul/pr_faqs_v51_aug_2025.pdf#page=18) only in the downward direction. The app never asks for a maximum attempt.
- Zero reps in reserve reduces the next starting point by 5% when the rep target was met. A light day reduces a standard suggestion by 25% once. Repeating a light day does not apply that reduction again.
- On standard schemes, a proposed increase requires two recent, complete standard sessions at the same top weight where every working set meets its target and shows at least two extra reps or three reps in reserve. Under **Double progression**, a load increase is proposed only after completing all working sets at the top of the exercise's rep range across two sessions at the same load (until weight rises, the target holds at the top of the rep range). Add just one available increment, up to 10%, and ask for review. If the increment is larger, keep the old weight.
- The [starter weights and multipliers](../HearthFit/Core/StrengthProfile.swift) and [adjustment rules](../HearthFit/Core/WeightSuggestion.swift) are product heuristics. They have not been validated as a way to predict individual lifting capacity. The [ACSM position stand](https://pubmed.ncbi.nlm.nih.gov/41843416/) supports individualized resistance training. [Research on strength estimation](https://pubmed.ncbi.nlm.nih.gov/35782675/) studied specific exercises and measurements. Neither source supplies these app coefficients. Check that you can control the load and choose a lighter option whenever needed.

## Saved routines and cross-gym adaptation

Save any lineup from **Today → Save routine** or any completed local session with at least one working set from **Journal → Save routine**. Give it a name, pin priority lifts, and pick a default reload mode:

- **Adapt to gym** keeps eligible original lifts (pinned lifts first) and substitutes unavailable or excluded movements with the closest equipment-aware alternatives.
- **Update weights** keeps eligible original lifts and preserves varied rep targets (such as 12, 10, 8), refreshing working weights from your suggestions or history and rebuilding barbell ramps when a heavy top load changes.
- **Keep saved** preserves original lifts and rep targets, snapping each saved load independently down to an available step without rounding up below a gym's minimum.

Opening a routine shows a read-only adaptation preview explaining every substitution, weight change, cap, or missing-equipment reason and letting you customize substitutions before loading into Today. Canceling leaves Today untouched. Loading a routine behaves as a one-off session so your training split rotation and the original saved routine stay intact. Unconfirmed weights stay flagged for review instead of saving placeholder minimums.

## Training goals, loading schemes and supersets

Every exercise belongs to a tier: **Heavy compound**, **Secondary compound** or **Isolation**. In **Training settings → Training goal**, choose a default progression bias:

- **Balanced** uses ascending ramp / pyramid sets on heavy compounds and straight working sets on everything else.
- **Strength** uses top set + back-off on secondary compounds and lower reps (8) on isolation straight sets, keeping heavy compound warm-up ramps intact.
- **Hypertrophy** defaults all tiers to **Double progression** (advancing reps within the tier's range before proposing a load increase) with higher straight-set reps (8 / 10 / 12), while keeping heavy compound warm-up ramps intact.

You can override any exercise individually between **Straight sets**, **Ramp / pyramid**, **Top set + back-off** and **Double progression** from its detail sheet. Bodyweight and pull-up movements accept optional added weight (`2.5 lb` / `1.25 kg` steps up to `200 lb` / `100 kg`) while resistance bands remain reps-only.

During an active workout, tap **Plan** to reorder, add or remove upcoming unstarted lifts, or pair two adjacent upcoming lifts into a **Superset**. Interleaved rounds run warm-ups first, then alternate working sets round by round (`A1 → B1 → A2 → B2`). Started lifts and started superset partners stay locked so logged sets and Undo remain accurate.

## Stable identifiers and deferred sync

Newly logged sets carry stable UUIDs (`LoggedSet.id`) validated for uniqueness alongside session UUIDs (legacy logs omitting `LoggedSet.id` continue to decode cleanly). Private iCloud sync (CloudKit container transport and multi-device merge) and Lock Screen Live Activities are deferred until Apple Developer Portal container and Widget Extension IDs are registered.

## Motion and privacy

The setup plates slide onto the sleeves, the selected training day moves along the row, a thumb reacts to feedback and the bar and set marker follow the current load. iOS **Settings → Accessibility → Motion → Reduce Motion** switches these to immediate state changes. Labels, colors, checkmarks and numeric values carry the same information.

**Today → Preview** shows the current lineup, including replacements, in workout order. Each [exercise example](../design/motion/README.md) takes four seconds and has two views. Reduce Motion starts previews paused. At accessibility text sizes, both cues stay on the screen so you can read them at your own pace. Playback speed never changes planned time or records a rep.

The player uses bundled, silent movies. Watching requires no network, camera, microphone or fitness-data access. During rest the player shows the countdown from the active session. Closing it preserves the next set and any pending edit.

Strength details, familiar sets, saved routines, private notes and workout history are stored together in the protected local log and included in **JSON exports**. **CSV export** writes one chronologically sorted row per logged local set (`date,exercise,set_type,weight,unit,reps,effort`), preserving each session's original unit. **JSON import** validates the file, displays a summary preview before replacing your local log (refused while a workout is active), and resets Apple Health sync to off so it remains strictly opt-in on each iPhone. Imported Apple Health workouts stay strictly in memory and never enter JSON or CSV exports. Clear the optional strength profile in Training settings to remove it without deleting logged sessions. Existing local v1 logs retain their exercises, weights, notes, sessions and active set. A previously saved day selects its matching method. Light and Fresh are now one-off choices.
