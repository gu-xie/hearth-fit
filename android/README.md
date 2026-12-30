# Hearth Fit for Android

The Kotlin app supports Android 8.0 and later. The `:core` module handles training plans, workout logs, and backup compatibility with iOS. The `:app` module provides the Compose interface, offline exercise guides, rest notifications, optional read-only Health Connect access, and Live Coach.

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
