# Internal TestFlight builds

The [App Store Connect record](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios) is **Hearth Fit: Strength Training**. The iPhone label is **Hearth Fit**. Use the existing record for `app.hearthfit.ios` and choose **TestFlight Internal Only**.

## Default release route: Xcode Cloud via `asc-ci`

**Always ship Hearth Fit TestFlight releases via [Xcode Cloud](https://developer.apple.com/documentation/xcode/getting-started-with-xcode-cloud) using `asc-ci` going forward.** Local Mac archiving and uploading are fallback-only (for when Xcode Cloud is unavailable).

Xcode Cloud builds from Git on Apple’s servers. Once verified changes are pushed to `origin/main` and the workflow starts, the Mac can be locked, asleep, or off. Local uncommitted changes stay on the Mac until pushed.

The configured **Internal TestFlight** workflow targets `main` on `gu-xie/hearth-fit`, archives the shared **HearthFit** scheme for iOS using **TestFlight Internal Testing Only**, and distributes only to **Hearth Fit Pilot Group**. Its start conditions are manual branch runs (`manual-branch`) and `testflight-*` tags (`tag-changes(testflight-*)`), so a normal push to `main` does not trigger a Cloud build.

Run from the repository root (with `~/.local/bin` on `PATH`):

```sh
# 1. Start an Xcode Cloud build from the latest pushed main commit
asc-ci cloud start --workflow "Internal TestFlight" --branch main

# 2. Check recent runs, inspect a specific build, or extract failure logs
asc-ci cloud status --limit 5
asc-ci cloud inspect <BUILD_NUMBER>
asc-ci cloud logs <BUILD_NUMBER> --extract-errors

# 3. Verify TestFlight processing and Hearth Fit Pilot Group availability
asc-ci testflight status <BUILD_NUMBER> --version <X.Y.Z>

# 4. Publish tester notes from TestFlight/WhatToTest.en-US.txt if not already populated
asc-ci testflight notes <BUILD_NUMBER> --version <X.Y.Z> --file TestFlight/WhatToTest.en-US.txt --publish
```

### Standard release steps

1. Run tests, bump the build number, update [What to Test](../TestFlight/WhatToTest.en-US.txt), push the verified commit to `origin/main`, and confirm `origin/main` is at the intended SHA. Keep the [shared workflow identity](../HearthFit.xcodeproj/xcshareddata/xcodecloud/manifest.json) in Git. Signing credentials and `Config.local.xcconfig` stay local.
2. Trigger the **Internal TestFlight** workflow on `main` with `asc-ci cloud start --workflow "Internal TestFlight" --branch main` (or via Xcode **Reports (⌘9) → Cloud** / App Store Connect as a UI alternative). Rebuilding an older run uses the older source.
3. Monitor the build with `asc-ci cloud status` / `asc-ci cloud inspect <BUILD_NUMBER>` until complete, then confirm the processed build is `VALID` and `IN_BETA_TESTING` under **Hearth Fit Pilot Group** using `asc-ci testflight status <BUILD_NUMBER> --version <X.Y.Z>` (and in [TestFlight](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios)). A successful compile alone doesn’t establish [internal distribution](https://developer.apple.com/documentation/xcode/distributing-your-xcode-cloud-builds-through-testflight).
4. Confirm tester notes match [What to Test](../TestFlight/WhatToTest.en-US.txt). Xcode Cloud [reads this file](https://developer.apple.com/documentation/xcode/including-notes-for-testers-with-a-beta-release-of-your-app) from the `TestFlight` directory next to the project; if `en-US` notes are still empty after processing, publish them with `asc-ci testflight notes <BUILD_NUMBER> --version <X.Y.Z> --file TestFlight/WhatToTest.en-US.txt --publish`. Install the build from TestFlight on an iPhone and run the device checks.

If you ever need to alternate between cloud and fallback local uploads, [check the next build number](https://developer.apple.com/documentation/xcode/setting-the-next-build-number-for-xcode-cloud-builds). The app target requires the [HealthKit capability](https://developer.apple.com/documentation/xcode/configuring-healthkit-access) and [entitlement](HearthFit.entitlements).

Keep both [HealthKit purpose strings](https://developer.apple.com/documentation/healthkit/authorizing-access-to-health-data) in the built app. App Store Connect rejected the read-only archive when `NSHealthUpdateUsageDescription` was missing. `NSHealthShareUsageDescription` explains the read features. The update message states that Hearth Fit makes no changes to Health. Check that [AppleHealthClient](../HearthFit/AppleHealthClient.swift) requests only reads with `toShare: []` and that the native prompt offers no writes. Verify that the signing profile includes HealthKit background delivery for optional Mac vault sync. [Vault import](../HearthFit/AppleHealthImport.swift) requests no share types. GPS routes require a separate foreground request. Clinical records are excluded.

## Fallback only: Archive on this Mac

> Use local archiving and upload only as a fallback when Xcode Cloud is unavailable. Routine releases should always use `asc-ci cloud start` above.

For device builds, sign in to Xcode with a developer team and set `DEVELOPMENT_TEAM = YOUR_TEAM_ID` in the repository root’s ignored `Config.local.xcconfig`. Simulator builds can omit that file.

Local uploads still need access to Xcode’s credentials even when Apple [signs remotely](https://developer.apple.com/help/account/certificates/cloud-managed-certificates/). If macOS prompts for a specific key, [Always Allow](https://support.apple.com/guide/keychain-access/kyca1243/mac) remembers access for that app and item. Check the requester and key first. A locked keychain still needs unlocking. Keep screen lock enabled.

Run from the repository root.

```sh
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
swift test -c release
xcodebuild -project HearthFit.xcodeproj -scheme HearthFit \
  -configuration Release -destination 'generic/platform=iOS' \
  -archivePath "$PWD/build/TestFlight/HearthFit.xcarchive" \
  -allowProvisioningUpdates archive
```

If the team has no registered development devices, the development signing step can fail. A TestFlight distribution profile doesn't require device registration. You can archive separately with `CODE_SIGNING_ALLOWED=NO`, embed [HearthFit.entitlements](HearthFit.entitlements) into the archived app before export (`codesign --force --sign - --entitlements Distribution/HearthFit.entitlements "$PWD/build/TestFlight/HearthFit.xcarchive/Products/Applications/HearthFit.app"`), and supply the owning team’s `teamID` in a **local copy** of the export options. Embedding the entitlements before `-exportArchive` is required so Xcode provisions HealthKit (`com.apple.developer.healthkit`) into the Store profile and final signed IPA. Never install or distribute the unsigned archive as a beta.

### Fallback upload and verify

Open the signed archive in Xcode Organizer and choose **Distribute App → TestFlight Internal Only**. If Xcode asks to create a record, check the team and bundle ID against the existing record before proceeding.

Alternatively, this command uploads the signed archive with the same internal-only restriction. Use one upload method per build.

```sh
xcodebuild -exportArchive -allowProvisioningUpdates \
  -archivePath "$PWD/build/TestFlight/HearthFit.xcarchive" \
  -exportPath "$PWD/build/TestFlight/Upload" \
  -exportOptionsPlist Distribution/TestFlight-Internal.plist
```

Wait for processing in App Store Connect. Verify the build number assigned by Xcode, use [What to Test](../TestFlight/WhatToTest.en-US.txt) for the beta notes, and check the owner’s [internal tester access](https://developer.apple.com/help/app-store-connect/test-a-beta-version/add-internal-testers/). Confirm the build is available to install in TestFlight.

Before adding an SDK, analytics, networking or new storage APIs, review the [privacy manifest](../HearthFit/PrivacyInfo.xcprivacy) and [encryption declaration](https://developer.apple.com/documentation/bundleresources/information-property-list/itsappusesnonexemptencryption). The app uses iOS file protection. Private reviews of imported workouts stay out of exports and device backups.

## Internal device checks for 0.1.0 (18)

Open Muscles and tap both sides of the body. Check that each highlight opens the matching history. Enlarge the map and switch between Front and Back. Adjust a shoulder estimate and confirm the figure on each side and the row update together. Switch between Female, Male and Skip in the strength profile. The figures and portraits should change while the saved estimates stay the same. Check light and dark mode, large text, landscape and both iPhone Duo displays.

Log a Crunch work set, then tap the abs and each oblique to open Core. Confirm the set appears in history after relaunch. Mark Core sore in Journal and confirm the estimate responds. Check that Week counts the set separately and a Core-only workout leaves the next split day unchanged. With optional workout imports enabled, check that Core Training affects Core once and turning off recovery keeps the workout in Journal.

### Exercise demos and workout regression checks

Check a standing, floor and equipment exercise in both appearances. Compare the filmstrip, inline player, expanded guide and swap preview. The studio should stay soft gray from the thumbnail through playback, including when switching cameras. Look for a clear silhouette and path, visible muscle highlights and a full 6:5 image. Open and close an iPhone Duo during a paused guide and check that the filmstrip keeps its proportions.

Use the [tester checklist](../TestFlight/WhatToTest.en-US.txt) on an iPhone and on an iPhone Duo, both closed and open. Pause on the second side of an alternating exercise and switch cameras. Check the grip and elbow path on the overhead triceps extension. Save a gym with a limited number of plate pairs, log a warm-up and compare the next load with the plates you can put on each side. Let rest expire while watching a demo. Check the countdown on the Dynamic Island and confirm that both weight and reps are visible above Log set on the closed Duo.

On a device where you choose to share workouts, check basic read access before enabling optional metrics. Compare one session recorded in Fitness and logged in Hearth Fit. A clear match shows the shared details alongside your sets and counts once. Also try import off, recovery off and declined access. [Apple Health](../docs/APPLE_HEALTH.md) describes the matching and privacy rules.
