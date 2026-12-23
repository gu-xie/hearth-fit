# Internal TestFlight builds

The [App Store Connect record](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios) is **Hearth Fit: Strength Training**. The iPhone label is **Hearth Fit**. Use the existing record for `app.hearthfit.ios` and choose **TestFlight Internal Only**.

## Build while the Mac is locked

[Xcode Cloud](https://developer.apple.com/documentation/xcode/getting-started-with-xcode-cloud) builds from Git on Apple’s servers. Once the source is pushed and the workflow starts, the Mac can be locked, asleep or off. Local changes stay on the Mac until pushed.

The configured **Internal TestFlight** workflow runs manually on the `main` branch of `gu-xie/hearth-fit`. It archives the shared **HearthFit** scheme for iOS using **TestFlight Internal Testing Only**. Its only distribution group is **Hearth Fit Pilot Group**. A push alone does not start a cloud build.

1. Run the tests, push the verified changes and check the new commit on `origin/main`. Keep the [shared workflow identity](../HearthFit.xcodeproj/xcshareddata/xcodecloud/manifest.json) in Git. Signing credentials and `Config.local.xcconfig` stay local.
2. In Xcode, open **Reports (⌘9) → Cloud** and start a new build for **Internal TestFlight**. Select **main** and verify its latest commit. You can also start it from the app’s Xcode Cloud tab in App Store Connect. Rebuilding an older run uses the older source.
3. Check the archive, upload and [internal distribution](https://developer.apple.com/documentation/xcode/distributing-your-xcode-cloud-builds-through-testflight) results. Verify that the processed build appears under the pilot group in [TestFlight](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios). A successful compile alone doesn’t establish distribution.
4. Install the build from TestFlight on an iPhone. Use [What to Test](../TestFlight/WhatToTest.en-US.txt) for the device checks. Xcode Cloud [reads this file](https://developer.apple.com/documentation/xcode/including-notes-for-testers-with-a-beta-release-of-your-app) from the TestFlight directory next to the project. A manual upload may require entering those notes in App Store Connect.

When alternating cloud and local uploads, [check the next build number](https://developer.apple.com/documentation/xcode/setting-the-next-build-number-for-xcode-cloud-builds). The app target requires the [HealthKit capability](https://developer.apple.com/documentation/xcode/configuring-healthkit-access) and [entitlement](HearthFit.entitlements).

Keep both [HealthKit purpose strings](https://developer.apple.com/documentation/healthkit/authorizing-access-to-health-data) in the built app. App Store Connect rejected the read-only archive when `NSHealthUpdateUsageDescription` was missing. `NSHealthShareUsageDescription` explains the read features. The update message states that Hearth Fit makes no changes to Health. Check that [AppleHealthClient](../HearthFit/AppleHealthClient.swift) requests only reads with `toShare: []` and that the native prompt offers no writes. No background delivery or clinical-records access is used.

## Archive on this Mac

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

## Upload and verify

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

## Internal device checks for 0.1.0 (12)

Use the [tester checklist](../TestFlight/WhatToTest.en-US.txt) on an iPhone and unfolded iPhone Duo. Verify the expanded **100-exercise catalog** across generated plans, Today `+ Add`, and `Training settings -> Exercise preferences` (including 14 Core finishers, 9 heavy barbell compounds, 7 single-dumbbell lifts under "One dumbbell only", and new kettlebell/band/cable/machine stations). Verify the **40 new Blue Steel dual-angle offline 3D demos** (200 angles total, with Core abdominal/oblique highlights, synchronized paths, and 2-part cues) work cleanly offline and mid-workout. Verify **Core polish**: accurate equipment labels (`Pull-up bar · Core`, `Resistance band · Core`) during active workouts, clean `Core` badges in Exercise preferences, hidden recovery buckets on Core rows in `+ Add`, and isolated Core substitutions when running `Adapt to gym` across gyms. Run quick regression checks on active set logging, the Half-Page Resting Focus Console and Dynamic Island countdown, and Workout Summary.

On a device where you choose to share workouts, check basic read access before enabling optional metrics. Compare one session recorded in Fitness and logged in Hearth Fit. A clear match shows the shared details alongside your sets and counts once. Also try import off, recovery off and declined access. [Apple Health](../docs/APPLE_HEALTH.md) describes the matching and privacy rules.
