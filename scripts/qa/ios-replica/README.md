# iOS replica verification

Run from the repository root on macOS. All input is synthetic. The unit and
fault tests drive the production SQLCipher implementation, feed authenticated
envelopes to the paired client and compare the full dataset, seven screen
inputs and Journal totals with the canonical v1 vectors.

```sh
nice -n 15 swift test -j 2 -Xswiftc -warnings-as-errors --filter canonicalReplica
python3 docs/sync/check_canonical.py
```

On macOS with Swift 6.2 or later, the suite also terminates four separate
workers with SIGKILL while their database handles are open. A fifth process
opens the encrypted database offline and constructs the Journal model. Its
timing excludes the iOS Keychain and SwiftUI.

## Process termination and offline launch

Build with an isolated bundle identifier and let Xcode sign the simulator
app, widget and framework together. The app needs its Keychain entitlement.
PulseBridgeKit links system SQLite, which exports the same entry points as
SQLCipher. Verify the actual bindings in the app binary before installing it.

```sh
mkdir -p build
cat >build/ReplicaSim.xcconfig <<'EOF'
QA_ID_HearthFit = app.hearthfit.ios.replicaexperiment
QA_ID_HearthFitWidgets = app.hearthfit.ios.replicaexperiment.widgets
QA_ID_HearthFitUITests = app.hearthfit.ios.replicaexperiment.uitests
PRODUCT_BUNDLE_IDENTIFIER = $(QA_ID_$(TARGET_NAME))
EOF
nice -n 15 xcodebuild -project HearthFit.xcodeproj -scheme HearthFit -configuration Debug \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath "$PWD/build/DerivedData" \
  -jobs 2 ARCHS=arm64 -xcconfig "$PWD/build/ReplicaSim.xcconfig" \
  CODE_SIGNING_ALLOWED=YES CODE_SIGNING_REQUIRED=YES CODE_SIGN_IDENTITY=- build
app=build/DerivedData/Build/Products/Debug-iphonesimulator/HearthFit.app
codesign --verify --deep --strict "$app"
bash scripts/qa/ios-replica/check-linkage.sh "$app"
```

The simulator launch flag selects a fresh test log, a synthetic pairing and
loopback HTTP. The server signs and encrypts the published JSON vectors with the
bridge library. It binds only to 127.0.0.1 on port 18427 and only implements
the fixture reads. Keep the same generated UUID for every launch in one run.

```sh
mkdir -p build/replica-gates
uuidgen >build/replica-id
rm -f build/replica-gates/{0,1,2,3}
touch build/replica-gates/0
bash scripts/qa/ios-replica/serve.sh "$(cat build/replica-id)"
```

Launch with these arguments, substituting the UUID from the file.

```text
-replica-probe UUID -healthv5-skip-setup -healthv5-tab journal -healthv5-clock 2026-11-02T12:00
```

1. Wait for the server to serve page 0 and pause before page 1. The pause
   means the client requested the next page after the transaction committed.
2. Terminate the app, create `build/replica-gates/1` and `build/replica-gates/2`,
   then launch again. Page 1 completes revision 10. Refresh Journal if needed
   to start changes. When paused before page 3, Journal must still show both
   workouts from revision 10.
3. Terminate the app, create `build/replica-gates/3` and launch again. Check
   that the merged workout now appears once. Each page from 0 through 3
   must have exactly one serving line across all launches.
4. Stop the server and terminate the app. Launch again with console capture.
   Check the line beginning with `Replica Journal appeared` for revision 12,
   one workout and `process_ms` strictly below 1000. This measures process start to
   Journal's first SwiftUI appearance with data, including Keychain access,
   database open, decoding and view construction. It excludes simulator boot.
   The `app-init` marker includes startup before the SwiftUI app initializer.
   Subtract `before-open` from `restored` for Keychain, SQLCipher, pending rows
   and model construction. Use the full `Journal appeared` time for the target.
   Record the fixture size, build configuration and device with the result.

## Cold Journal release gate

Run the offline launch on both iPhone 18 Pro and iPhone Duo. Use the same
fixture UUID and isolated bundle ID across configurations on each simulator.
Keep the server stopped. Finish builds before measuring, record host load,
and start video before launching a fresh process. Keep one console per
launch. Collect stack samples separately because sampling affects startup.

Use the Debug command above unchanged for development numbers. For the
Release-like run use the archive configuration with its normal optimization,
whole-module compilation and executable layout. Enable the existing simulator
fixture code only for this build invocation. Production archives omit it.

```sh
xcodebuild -project HearthFit.xcodeproj -scheme HearthFit -configuration Release \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath "$PWD/build/DerivedData" \
  -jobs 2 ARCHS=arm64 -xcconfig "$PWD/build/ReplicaSim.xcconfig" \
  'SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) DEBUG' \
  CODE_SIGNING_ALLOWED=YES CODE_SIGNING_REQUIRED=YES CODE_SIGN_IDENTITY=- build
app=build/DerivedData/Build/Products/Release-iphonesimulator/HearthFit.app
codesign --verify --deep --strict "$app"
bash scripts/qa/ios-replica/check-linkage.sh "$app"
```

Install the signed product unchanged. Run the same offline launch as step 4.
Check every log from the measured runs together, for example

```sh
python3 scripts/qa/ios-replica/check-launch.py build/pro.log build/duo.log
```

The app seeds the tab selection from the pending route. SwiftUI can still
evaluate offscreen tabs while collecting preferences, so the shell constructs
each page on first selection. The check rejects any other page built before
the first populated Journal, even if the other page never appeared onscreen.
The deadline includes dynamic loading, app initialization and rendering.
