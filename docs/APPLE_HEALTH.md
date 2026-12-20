# Apple Health in Hearth Fit

Apple Health integration is completely opt-in. Open **Apple Health** from **Journal** or **Training settings → Your data** to choose what Hearth Fit reads and writes. You can enable workout history import on its own, saving new strength workouts on its own, or both together in either order.

## What you can turn on

- **Connect both ways** requests read and write access to Workouts in one step when both options are off.
- **Import workout history** reads workouts from Apple Health into **Journal** as a read-only snapshot. Hearth Fit replaces the snapshot on refresh so deletions, edits, and permission changes stay accurate.
- **Save new workouts** saves newly finished Hearth Fit sessions that contain at least one logged set to Apple Health as Traditional Strength Training.
- **Use for recovery** (shown when import is enabled) lets recent imported activity contribute to the **Muscles** recovery estimate. Turning it off removes imported fatigue from Muscles and future unedited drafts while keeping Health workouts visible in Journal.

When you turn on a second direction later, Hearth Fit requests both selected Workout scopes so Apple Health keeps your earlier authorization.

## History window and denied access

iOS lets you limit read access to a recent window (such as 30 days) or share **All Recorded Data**. When Apple Health reports an earliest authorized sample date on iOS 27 and later, Hearth Fit shows that date in Apple Health settings and notes how to expand it in Health.

If Health access is denied or unavailable on the device:

- Hearth Fit remains fully usable for planning and local set logging.
- If saving workouts is denied, **Save new workouts** stays off (or pauses pending writes) and displays a status message in Apple Health settings.
- Apple Health does not tell apps whether read access was denied or simply has no matching workouts, so an empty result explains where to check permissions in Health.

To change permissions later, open **Health**, tap your profile, then **Apps and Services → Hearth Fit**. To edit or delete an imported workout, open Apple Health or the app that recorded it.

## Duplicates and retries

- **Imports:** Repeated syncs produce zero duplicates. Hearth Fit deduplicates external workouts by HealthKit UUID and filters out its own saved workouts by source bundle identifier so they are never re-imported. Workouts with missing/zero/negative/future timestamps are also excluded.
- **Saves:** Each newly finished strength workout gets a stable sync identifier (`app.hearthfit.ios.workout.<UUID>`) stored alongside its local session. Before writing, Hearth Fit queries its own HealthKit samples for that identifier and attaches `HKMetadataKeySyncIdentifier` with version `1`, preventing duplicates even if a write is retried.
- **Retry after failure or relaunch:** When **Save new workouts** is on, finishing a workout commits the session and its pending HealthKit ID atomically to the local log. If saving fails (for example, while locked), Hearth Fit keeps the ID pending and retries on the next foreground refresh, Journal visit, or **Sync now** tap without duplicating prior entries. Turning **Save new workouts** off cancels pending writes.

## Recovery estimates and weekly sets

Imported workouts never add sets to **Week** goals or to **work sets** in **Journal**. When **Use for recovery** is enabled, each imported workout contributes up to 40 points per affected muscle and decays linearly to zero over 48 hours:

| Activity group | Points per hour |
| --- | ---: |
| Running | 30 |
| Cycling, swimming, rowing, stairs/hiking/elliptical/jump rope, upper-body cardio | 20 |
| Mixed cardio, HIIT, cross-training, court/field sports, climbing | 12 |
| Walking, social dance | 8 |
| Strength, core, yoga, pilates, mobility, other | 0 |

These figures are provisional planning heuristics, not measured readiness. Changing recovery settings never rewrites an active workout, a replay, a manually swapped plan, or confirmed weights.

## Privacy and JSON export

- **Inbound data stays in memory:** Imported Apple Health workouts are never written to disk, never saved inside `training.json`, and never included in JSON exports.
- **App-switcher privacy cover:** While Apple Health import is active, Hearth Fit covers the entire scene (including presented sheets) with an opaque Blue Steel privacy shield whenever the app leaves the active state so imported workout details are not captured in app-switcher snapshots.
- **Minimal app-supplied outbound payload:** Hearth Fit configures `HKWorkoutBuilder` with `device: nil` (it does not attach `HKDevice.local()`) and sends only `start`, `end`, activity type (`traditionalStrengthTraining`), and the stable `HKMetadataKeySyncIdentifier` (version `1`) of newly finished strength sessions. Apple Health automatically attaches OS-managed source provenance (`sourceRevision.source`) to identify the recording app. Gym names, lifts, weights, reps, effort, notes, inferred calories, and imported records stay on your iPhone.
- **Local log fields:** Only your Health toggles (`importWorkouts`, `saveWorkouts`, `useForRecovery`) and the UUIDs of local pending/sent sessions are stored in `training.json`.

## Developer testing

Debug UI tests use `HEARTH_TEST_HEALTH=fixture` with synthetic workouts and UUID-scoped test logs so automated checks never access personal Health data. Native HealthKit simulator checks in [`HearthFitUITests/NativeHealthProbe.swift`](../HearthFitUITests/NativeHealthProbe.swift) are gated to dedicated disposable QA simulators.
