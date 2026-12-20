# Internal TestFlight builds

The [App Store Connect record](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios) is **Hearth Fit: Strength Training**. The iPhone label is **Hearth Fit**. Use the existing record for `app.hearthfit.ios` and choose **TestFlight Internal Only**.

## Build while the Mac is locked

[Xcode Cloud](https://developer.apple.com/documentation/xcode/getting-started-with-xcode-cloud) builds from Git on Apple’s servers. Once the source is pushed and the workflow starts, the Mac can be locked, asleep or off. Local changes stay on the Mac until pushed.

1. Push the app to the branch you plan to build in `gu-xie/hearth-fit`. Include `HearthFit.xcodeproj` with its shared scheme, `HearthFit/` with all of `Motion/`, `HearthFitUITests/`, `Distribution/`, `Package.swift` and `Tests/`. Keep `Config.local.xcconfig`, signing keys, profiles and build products out of Git.
2. Open `HearthFit.xcodeproj`. Under **Signing & Capabilities**, check **Automatically manage signing** and select the team that owns `app.hearthfit.ios`. Choose **Integrate → Create Workflow**, select **HearthFit** and that team, and authorize GitHub access for this repository. Start the first build on the pushed branch. Check it under **Report navigator (⌘9) → Cloud**.
3. In [TestFlight](https://appstoreconnect.apple.com/apps/6849721158/testflight/ios), create an [internal testing group](https://developer.apple.com/help/app-store-connect/test-a-beta-version/add-internal-testers/) for your own App Store Connect account if you don’t have one yet.
4. In Xcode’s **Cloud** pane, Control-click **HearthFit → Set Up Distribution**. Confirm the existing record. For the iOS **Archive** action, use the shared **HearthFit** scheme, **Release** and **TestFlight Internal Testing Only**. Add a **TestFlight Internal Testing** post-action for your own group. [Apple’s distribution guide](https://developer.apple.com/documentation/xcode/distributing-your-xcode-cloud-builds-through-testflight) covers the setup screens.
5. Start a build from the chosen branch. Check **App Store Connect → Xcode Cloud** for the result, then **TestFlight** for the processed build. If the group doesn’t show the build, select the group and use **Add Builds**. Accept the first invitation on your iPhone and install in TestFlight.

For later builds, start the workflow manually from App Store Connect or choose a branch under **Start Conditions**. Check the build number against the latest upload if switching between local and cloud builds.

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

If the team has no registered development devices, the development signing step can fail. A TestFlight distribution profile doesn't require device registration. You can archive separately with `CODE_SIGNING_ALLOWED=NO` and supply the owning team’s `teamID` in a **local copy** of the export options. The product is unsigned until Xcode successfully signs it at export. Never install or distribute the unsigned archive as a beta.

## Upload and verify

Open the signed archive in Xcode Organizer and choose **Distribute App → TestFlight Internal Only**. If Xcode asks to create a record, check the team and bundle ID against the existing record before proceeding.

Alternatively, this command uploads the signed archive with the same internal-only restriction. Use one upload method per build.

```sh
xcodebuild -exportArchive -allowProvisioningUpdates \
  -archivePath "$PWD/build/TestFlight/HearthFit.xcarchive" \
  -exportPath "$PWD/build/TestFlight/Upload" \
  -exportOptionsPlist Distribution/TestFlight-Internal.plist
```

Wait for processing in App Store Connect. Verify the build number assigned by Xcode, use [What to Test](WhatToTest.txt) for the beta notes, and check the owner’s [internal tester access](https://developer.apple.com/help/app-store-connect/test-a-beta-version/add-internal-testers/). Confirm the build is available to install in TestFlight.

Before adding an SDK, analytics, networking or new storage APIs, review the [privacy manifest](../HearthFit/PrivacyInfo.xcprivacy) and [encryption declaration](https://developer.apple.com/documentation/bundleresources/information-property-list/itsappusesnonexemptencryption). This build uses iOS file protection and keeps training data on the device unless the user exports it.
