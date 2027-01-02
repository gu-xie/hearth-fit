# Hearth Fit for Android

The Kotlin app supports Android 8.0 and later. The `:core` module handles training plans, workout logs, and backup compatibility with iOS. The `:app` module provides the 5-tab Material 3 Compose interface (`Today`, `Week`, `Muscles`, `Journal`, `Health`), offline exercise guides, rest notifications, optional read-only Health Connect access, and Live Coach.

## Screenshots and Recents

Foreground screens and regular dialogs allow screenshots, including when Health Connect import is enabled. The app covers paused content and disables Recents thumbnails on Android 13 and later (`setRecentsScreenshotEnabled(false)`), while reserving `FLAG_SECURE` exclusively for pairing and recovery-key screens. Screenshots you take can include private workout and health details.

## Today Day Rail and Health v5

- **Navigation, visual language, and accessibility:** An opaque 5-tab Material 3 bottom bar (`Today`, `Week`, `Muscles`, `Journal`, `Health`) displays review count and `!` conflict badges on `Health`. Styled in Blue Steel with zero circular gauges across Dark and Light themes, a `>= 12sp` readable type floor, full TalkBack semantics, and responsive reflow at up to 200% Android font scaling.
- **Today tab (chronological Day Rail):** Opens on a top-to-bottom Day Rail anchored by a live `NOW` line:
  - **Wake verdict** shows split-collision-free plain-language guidance (`Good day to train hard`, `Good day for steady training`, `Lighter day suggested`, `Follow your usual plan`, or `Time to recover` on scheduled rest days) with a labeled, color-blind-safe readiness gauge.
  - **Workout anchor** keeps your scheduled session front and center with a one-tap **Customize** disclosure expanding all planning controls (splits including persisted Cardio and Rest day plans, modes, mix, pin, swap with Undo, like/avoid with reasons, and warm-up ramps), plus an optional non-binding lighter-day swap with one-tap Undo. Selecting Cardio persists across sessions and shows watch/Peloton merge guidance on Start.
  - **Post-workout, alerts, bedtime, and tomorrow** adapt through the day: a quiet First-Morning reminder prompt after Workout, Post-Workout Summary, a collapsed PM alerts row when 3+ items need attention, a **Bedtime** stop (`Based on your wake time`) linked to a single global sleep goal sheet (`6.0h–10.0h`, default `8.0h`), and a zero-tap **Tomorrow** preview.
  - **Calm launch chrome:** Zero modals, dialogs, bottom sheets, or OS permission prompts open automatically at launch (including on first run). Status, permission, reminder, travel, offline, and conflict prompts render inline as a Day Rail stop or strictly below the Wake verdict, and permission prompts fire only on explicit tap.
- **Health tab (Body & Recovery Drill-Down):** Dedicated inspection views without duplicating Today's workout controls:
  - **Latest completed reading:** Readiness, Sleep, HRV, and RHR detail screens open on the latest completed reading labeled with its date (`"Today"` for today's Readiness, `"Last night"` for today's Sleep/HRV/RHR, `"Yesterday"`, or a formatted date)—never on an empty `"today"`—while still showing `"—"` plus a reason when zero completed readings exist.
  - **Readiness & First Week onboarding:** Displays `—` with honest 7-night progress (`N of 7 nights`) and an immediate night-7 ready transition; local `Why?` / `Why no score yet?` sheets explain real inputs and stay hidden when data is absent.
  - **Sleep:** Today and Health open the latest completed night. Week opens the selected past night. Tap or drag the stage chart to inspect the same instant on the heart-rate chart. Sleep goal measures duration only. The comparison uses up to 30 prior days and requires seven recorded nights per measure. The encrypted vault history supplies paired reports. Local Health Connect records support unpaired use.
  - **Heart and Daily Activity Load:** Heartbeat spacing (HRV) keeps SDNN and RMSSD on strictly separate baselines alongside Resting HR; Daily Activity Load uses an unrescaled additive formula with 1–10 effort review (`Effort 5/10 (default) · Add review`) and Undo.
  - **7D / 30D / 90D Trends:** Vault-backed multi-window charts with explicit empty states in release builds until the live vault feed connects (all synthetic preview scenarios stay strictly in `src/debug/`).
  - **Review queue & Recorded sources:** Synced with Today's alerts; unified workouts show plain-language primary reasons with a collapsed **Why this source?** disclosure, and the latest edit to each field wins. The vault keeps the earlier value in history. Only ambiguous workout matches need review.
- **Edge Days and local morning reminder:** Dedicated handling for Rest days, Two-workout days, Missed workouts, Travel timezone shifts, and 3+ alerts. The optional morning notification uses a real local AlarmManager schedule (rescheduling automatically on app launch and device reboot) and displays only `"Your day is ready"`—never health numbers on the lock screen.
- **Read-only Health Connect and v1 scope:** Health Connect access is optional and strictly read-only (zero write permissions; zero nutrition, hydration, caffeine, or glucose types), requesting the 26 read-only permissions matching `vault/contracts/health-read-set.json`: exercise, active and total calories, heart rate, distance, steps, elevation gained, floors climbed, speed, power, activity intensity, sleep, HRV (RMSSD), resting heart rate, respiratory rate, oxygen saturation, skin and body temperature, VO2 max, weight, body fat, lean body mass, blood pressure, exercise routes (behind per-session foreground consent), history older than 30 days, and background sync. Granted permissions are re-read after grant (once resumed) and on Activity resume, surfacing exact inline failure reasons (not installed, update needed, missing permissions by name, 30-day history limit, or exact read error) instead of generic error text. Phase A uploads incremental Health Connect batches over the E2EE Vault path (with a debug-only Health Connect Data View), while Phase B drives Sleep, HRV (RMSSD), and Resting HR detail views directly from real-device Health Connect signals alongside Vault baselines and a local offline cache when disconnected. Android OS widgets and Live Activity equivalents are out of v1 scope.

## Build and test

Install JDK 21 and Android SDK Platform 35 with Build Tools 35.0.0. Set `ANDROID_HOME` or copy `android/local.properties.example` to `android/local.properties` and enter the SDK location. Debug builds need no signing configuration, service credentials, or API keys.

Run these commands from the repository root.

```sh
cd android
./gradlew :app:lintRelease :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
# With a device or emulator connected
./gradlew :app:connectedDebugAndroidTest
```

The debug APK is in `android/app/build/outputs/apk/debug/`. Live Coach users can supply their own key in app settings.

### Sleep report QA

Run `scripts/qa/verify-sleep-v2.sh android` from the repository root for the read-set and synthetic unit checks. The release gate also runs `scripts/qa/verify-android-sleep.sh <output-directory>` after installing the debug app on a synthetic emulator. The script installs the test APK, exercises navigation, chart inspection and missing-data states, then saves six PNGs outside the app. Keep captures outside the checkout.

## Signed releases

Copy `android/keystore.properties.example` to `android/keystore.properties`. Enter the absolute path to a private keystore outside the checkout, the alias, and both passwords. Keep the local file private.

```sh
cd android
./gradlew :app:lintRelease :app:assembleRelease :app:bundleRelease
```

Without the local signing file Gradle produces unsigned release artifacts. Signed outputs are under `android/app/build/outputs/apk/release/` and `android/app/build/outputs/bundle/release/`.

## Offline media

The app bundles 200 exercise videos, covers, movement guides, and recovery images. To regenerate them from the shared assets under `HearthFit/`, install Python 3.10 or newer, ImageMagick 7, and FFmpeg with ffprobe and H.264 encoding support. From the repository root run `python3 android/scripts/prepare_assets.py`.
