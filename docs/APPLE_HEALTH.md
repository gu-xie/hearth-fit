# Apple Health in Hearth Fit

Record strength training in **Fitness** on iPhone or **Workout** on Apple Watch. Use Hearth Fit for the exercise guide, weights and sets. Hearth Fit only reads from Apple Health. It never starts, stops or saves an Apple workout, even if an earlier build had a pending save.

## Choose what to share

During plan review in setup, Hearth Fit checks [whether a workout read request would show a permission sheet](https://developer.apple.com/documentation/healthkit/hkhealthstore/getrequeststatusforauthorization(toshare:read:completion:)). This check requests no access. With import off, it reads no history. Tap **Connect** to enable import, or finish setup without it. When import is on, setup checks the visible history again. Tap **Check again** after changing access in Health.

When **Use for recovery** is on, the setup card can show your latest imported strength workout that has no matching local session. Tap **What did you train?** to label it and see the plan update before you finish setup. You can edit or clear that review later in Journal. Matched workouts have one review in Journal.

Open **Options** on the setup card or **Apple Health** in **Journal** or **Training settings → Your data** for individual controls.

- **Remind me to track** shows a prompt before the first logged set and a reminder to end tracking when you finish. It defaults on when Health is available. This is an in-app reminder, with no notification or permission request.
- **Import workout history** starts off. Turn it on and allow Workouts to see the recording source, times, active duration and distance where available. Return to Hearth Fit, open Journal, pull to refresh or tap the refresh icon in Apple Health settings to update the snapshot.
- **Workout metrics** is a separate opt-in after import. Shared workouts can include active and basal energy (for total-calorie fallback), workout distance samples (walking/running, cycling, swimming), cycling cadence, average and peak heart rate, heart-rate zones, and, on iOS 18 or later, an Apple effort score—all within the shared 33-type read-only contract. Missing values stay blank. Turning metrics off removes these values from view and keeps the workouts.
- **Use for recovery** defaults on with import. Turn it off to keep Health workouts and their reviews in Journal while excluding them from Muscles and workout planning.

On iOS 27 or later, a recent-history grant shows the earliest shared workout date. Hearth Fit respects each type’s own window. An empty list may mean no matching workouts or no read permission. [HealthKit keeps those cases private](https://developer.apple.com/documentation/healthkit/authorizing-access-to-health-data). Check **Health → your profile → Apps and Services → Hearth Fit** to change access. Local training works with access off or unavailable.

## Imported cardio detail

Open a cardio entry in Today, Week or Journal. Workout metrics use the existing read permissions. With metrics enabled, opening an outdoor detail reads any previously shared HealthKit route linked to that workout. Tap the route access line to request permission if needed. HealthKit does not distinguish an absent route from denied access. This foreground view processes coordinates in memory and does not upload them or request map tiles.

**Delete from Hearth Fit** hides the local import on future refreshes. **Undo** restores it. For overlapping recordings, choose which to count or keep both. Linking counts one recording and retains both originals. These choices use opaque keys in the same protected, backup-excluded storage as imported edits. The report only changes local effort when you explicitly save a rating. A custom maximum heart rate is a workout import setting.

## Optional Mac vault sync on iPhone and Duo

Journal import and vault sync are independent. Pair the Mac vault, open **Apple Health** and choose **Connect Apple Health to vault**. Existing Journal users must opt in separately. Dismiss the settings to skip. Sharing is read-only. Each type is optional.

The [shared type table](../vault/contracts/health-read-set.json) lists the 33 supported Apple Health types. The general sheet covers up to 32, including both blood pressure readings. Workout effort requires iOS 18 and RMSSD requires iOS 27 and a build with that SDK. Choose **Read and send GPS routes once** separately to send routes linked to workouts. Leaving the foreground cancels the route import. Routes never participate in background updates.

The first read covers up to 91 days, subject to Health access. Hearth Fit asks for hourly background delivery and catches up when opened. Delivery timing depends on iOS. **Refresh vault data** retries interrupted uploads. The paired Mac receives end-to-end encrypted records and deletions. Sleep, heartbeat spacing and resting pulse use the vault’s dated trends. SDNN and RMSSD stay separate by method and device.

**Data by type** lists the stream count, first and last dates and source apps. These are HealthKit records, so multiple sleep intervals may describe a single night. Switch off individual streams here or change access in Health. **Permission off** means a switch is off or an explicit denial was returned. HealthKit can also return an empty result without revealing denial. **No data** does not establish that access was granted. **Sync pending** means a stream needs a retry.

Hearth Fit stores query anchors, counts, source identifiers, date bounds, a sleep interval index and route-to-workout identifiers in protected, backup-excluded storage scoped to the paired vault and device. Route coordinates are processed in memory. **Stop Apple Health sync** stops future imports without removing records already stored on the Mac. Vault exports are separate from the app’s local training exports.

## Review a session

In **Journal**, open a workout and tap **Classify & rate**. Choose **Push**, **Pull**, **Legs**, **Upper body**, **Lower body**, **Full body** or **Choose specific muscles**. Optionally rate effort from 1 to 10, select **Auto**, **Fine** or **Sore** for individual muscles and add up to 500 characters of notes. **Show all muscles** lets you mark soreness outside the workout’s focus. Tap **Save**. To revise it, use **Edit workout review**. **Clear review → Save** removes just the review.

For example, mark a recent imported workout **Push**, chest **Sore** and shoulders **Fine**. With recovery enabled, Muscles shows the latest explicit response for each muscle from the past 48 hours. The chest estimate reflects soreness. The shoulders keep any fatigue from other workouts. Search Journal for the split, muscle or a note to find older reviews.

### Which training day comes next

With **Use for recovery** on, Today follows your newest compatible training day by workout time. A Push review leads to Pull, Pull leads to Legs, and Legs leads back to Push. On Upper / Lower, either Push or Pull counts as upper body and Legs counts as lower body. With a three-day split, Upper body leads to Legs and Lower body leads to Push. One day a week stays Full body.

Choosing muscles from a single group works too. Chest and triceps together mean Push. A mix of push and pull muscles means Upper body. Mixed upper and lower work, a full-body label, soreness or effort alone leave the rotation alone. A newer local work session in that split takes priority. Revising a label recalculates the recommendation without changing the logged sets. A day chosen manually, customized draft, replay or active workout stays in place.

The recommendation is derived on this device. The saved rotation and its JSON backup never store an imported event or its label. Turning off import or **Use for recovery** removes this influence. Reviews that are still visible can guide the rotation beyond the 48-hour recovery window.

### When both apps recorded the same workout

Hearth Fit filters its own older Health records, repeated Health IDs, future workouts and invalid durations. A traditional or functional strength workout can link to a finished local session with logged sets when their overlap covers at least 60% of the longer interval. Core Training follows the same rule and also requires a local Core work set. Each must have exactly one match. When timing is ambiguous, the records stay separate.

A linked entry shows Apple’s metrics alongside the logged sets. The calendar, duration and recovery count the local session once. A review entered on the local session belongs to the local log. If the import already had a review and the local session has none, Journal keeps editing that private imported review. A local review takes precedence. Health records never create sets, PRs, strength scores, progression history or weekly credits.

## How recovery uses feedback

These are planning estimates. Contributions decline linearly to zero over 48 hours from the logged set or imported workout’s end. The app subtracts the combined points from 100, with a floor of zero. A manual muscle override takes priority while active.

- Each local work set contributes **10 minus reps in reserve** to its primary muscle, using 2 if the field is blank. On a linked workout, the logged sets supply the training volume.
- Standalone imports use duration and the activity defaults below. Selecting a split or specific muscles uses the strength rate for those muscles. A strength workout with no focus adds no assumed training volume.
- A personal effort rating of 5 or a blank rating leaves points unchanged. Each step above or below 5 changes the multiplier by 8 percentage points. Imported contributions are capped at 40 points per muscle before time decay. Apple effort and heart rate are displayed separately and never fill in a personal rating.
- **Auto** keeps the estimate. **Fine** removes that workout’s contribution to the muscle. **Sore** raises it to at least 40 points at the workout’s end, decaying over 48 hours. Editing an old review does not restart that clock.

| Activity | Points per hour |
| --- | ---: |
| Running | 30 |
| Core Training or strength with a selected focus | 24 |
| Cycling, swimming, rowing, stairs, hiking and upper-body cardio | 20 |
| Mixed cardio, intervals and cross-training | 12 |
| Walking and social dance | 8 |
| Unclassified strength, yoga, mobility and other unmapped activity | 0 |

See [activity defaults](../HearthFit/Core/HealthSync.swift) and [review rules](../HearthFit/Core/WorkoutReview.swift). Recovery changes can update a fresh draft. They leave an active workout, manual changes, replays and confirmed weights intact.

A review saved on a local session can also [hold a suggested load increase](TRAINING.md#how-adjustments-work). Private reviews of imported sessions and Apple metrics never change suggested loads.

## Privacy and testing

Journal-only workout readings stay in memory. The app shields sensitive content in the app switcher and allows screenshots in the foreground. Private reviews of imported workouts live in a protected directory excluded from device backups. It contains user input and opaque lookup keys. Neither Health records nor these reviews enter local training JSON or CSV exports. Reviews on local sessions are part of the local JSON log.

Turning import off hides the workouts and their reviews. Turning it back on can restore reviews for workouts still shared by Health. **Replay setup** keeps them. **Reset app & clear local data** and replacing the log with a JSON backup remove private imported reviews and switch import off. Edit the source workout in Health or the recording app.

Debug UI tests use a UUID-scoped log and synthetic workouts with `HEARTH_TEST_HEALTH=fixture`. [Native permission checks](../HearthFitUITests/NativeHealthProbe.swift) run only on named, disposable simulators with empty Health stores. See [What to Test](../TestFlight/WhatToTest.en-US.txt) for iPhone checks.
