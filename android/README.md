# Hearth Fit for Android

The Kotlin app supports Android 8.0 and later. The `:core` module handles training plans, workout logs, and backup compatibility with iOS. The `:app` module provides the 5-tab Material 3 Compose interface (`Today`, `Week`, `Muscles`, `Journal`, `Health`), offline exercise guides, rest notifications, optional read-only Health Connect access, and Live Coach.

## Health tab

- **Navigation and visual language:** An opaque Material 3 bottom bar spans `Today`, `Week`, `Muscles`, `Journal`, and `Health`, showing a review count badge when possible duplicate workouts are waiting and a `!` badge when an offline conflict needs attention. The Health tab uses the Blue Steel Health v2 visual language with Chamfered Horizon Band and Telemetry Vernier bars (zero circular gauges) in Dark and Light themes, plus a split overview and inspector layout on wide and foldable displays.
- **Today's call (non-binding):** Health and Today show a non-binding training call alongside your scheduled split. When readiness sits below baseline, Today offers an expandable preview and an explicit opt-in **Use lighter plan** action with one-tap **Undo**. It applies only to an unstarted auto-generated plan and never mutates active workouts, confirmed or customized drafts, or manual day selections.
- **Morning Brief and `Why?` transparency:** An optional, dismissible 3-line Morning Brief (`01 Overnight`, `02 Training`, `03 Vault`) summarizes overnight signals locally on-device. One-tap `Why?` controls open instant local breakdowns whenever real signal inputs are available, showing exact inputs, baselines, weights, and sources (and stay hidden when data is absent).
- **Readiness, Sleep, Strain, and Vitals:**
  - **Readiness** calibrates over 7 nights and requires all three inputs (overnight HRV, overnight resting heart rate, and main sleep duration — no partial scores). Readiness detail includes a single global editable sleep goal (`6.0h–10.0h` in 15-minute steps, default `8.0h`).
  - **Sleep** displays stage breakdowns and collapses overlapping overnight recordings while keeping naps separate.
  - **Strength-Aware Strain** tracks an unrescaled linear load across strength, cardio, and steps, with a 1–10 effort review (`Effort 5/10 (default) · Add review`) that updates workout and daily load immediately with Undo.
  - **Vitals and 7d / 30d / 90d Clarity Trends** keep HRV SDNN and RMSSD on strictly separate baselines. Health screens bind canonical readiness, 90-day trends, and summaries from the `#32` canonical vault feed through `#26`'s repository interfaces, keeping release metrics and trends empty with explicit missing-data reasons until connected while synthetic fixtures live strictly under `src/debug/` and tests.
- **Workout Detail and Duplicate Triage Inbox:** Unified workouts lead with plain-language source explanations derived from recorded data, field-level attribution, and a collapsed **Why this source?** disclosure. Possible duplicates collect in the Duplicate Triage Inbox with Merge, Keep separate, Pick primary, Split merge, and Undo. Offline conflicts across devices—covering both `#24` sync conflicts and `#32` canonical triage conflicts surfaced through `UnifiedConflictInbox`—preserve every device's decision until you choose one; newest never wins silently.
- **Read-only Health Connect and offline cache:** Health Connect access is optional and strictly read-only; Hearth Fit never writes back. When the vault is unreachable, a local Pixel cache keeps recent signals readable and queues triage actions locally.
- **v1 scope:** Android OS widgets and Live Activity equivalents are out of v1 scope.

## Build and test

Install JDK 21 and Android SDK Platform 35 with Build Tools 35.0.0. Set `ANDROID_HOME` or copy `android/local.properties.example` to `android/local.properties` and enter the SDK location. Debug builds need no signing configuration, service credentials, or API keys.

Run these commands from the repository root.

```sh
cd android
./gradlew :core:test :app:assembleDebug :app:assembleDebugAndroidTest
# With a device or emulator connected
./gradlew :app:connectedDebugAndroidTest
```

The debug APK is in `android/app/build/outputs/apk/debug/`. Live Coach users can supply their own key in app settings.

## Signed releases

Copy `android/keystore.properties.example` to `android/keystore.properties`. Enter the absolute path to a private keystore outside the checkout, the alias, and both passwords. Keep the local file private.

```sh
cd android
./gradlew :app:lintVitalRelease :app:assembleRelease :app:bundleRelease
```

Without the local signing file Gradle produces unsigned release artifacts. Signed outputs are under `android/app/build/outputs/apk/release/` and `android/app/build/outputs/bundle/release/`.

## Offline media

The app bundles 200 exercise videos, covers, movement guides, and recovery images. To regenerate them from the shared assets under `HearthFit/`, install Python 3.10 or newer, ImageMagick 7, and FFmpeg with ffprobe and H.264 encoding support. From the repository root run `python3 android/scripts/prepare_assets.py`.
