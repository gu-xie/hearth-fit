# Android canonical replica checks

Use a synthetic API 35 emulator with no health permissions. Select that single
device with ANDROID_SERIAL. The instrumentation test requires the isolated
`.replicatest` package and an explicit phase. Its pairing points to an unavailable
loopback port. No account, real vault or personal health data is needed.

From the repository root, check the shared vectors and build the isolated apps.

```sh
python3 docs/sync/check_canonical.py
cd android
./gradlew -Phearth.replicaGate :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/outputs/apk/debug/app-debug.apk "$TMPDIR/replica-debug.apk"
adb install -r "$TMPDIR/replica-debug.apk"
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Run each phase in a new process. The first two invocations deliberately kill
the app after a successful commit. Check for each corresponding kill marker
in the ReplicaGate log. An arbitrary crash is a failure.

```sh
replica_phase() {
  adb shell am instrument -w \
    -e class app.hearthfit.android.ui.health.CanonicalReplicaDeviceTest \
    -e phase "$@" \
    app.hearthfit.android.replicatest.test/androidx.test.runner.AndroidJUnitRunner
}
replica_phase first -e killAfterCommit yes
replica_phase resume -e killAfterCommit yes
replica_phase finish
replica_phase populate
replica_phase history
adb logcat -d -s ReplicaGate:I
```

The resume and finish phases assert one requested cursor each, the previous
complete generation during staging, pending workout reconciliation, all eight
hashes per revision, the non-exportable wrapping key and encrypted files.
Populate sends 39 synthetic pages through the v2 response codec and compares
response bytes with an empty change. History checks 1,825 dates and workouts
after another process restart. The unit suite also exercises the HTTP request
path through an interceptor, transaction rollback, replay and cursor expiry.

For cold starts, stop and relaunch the isolated package three times. Check
ActivityTaskManager's Displayed and Fully drawn events against the populated
Today screen (50.2 strain, one completed workout). Repeat with the optimizer
enabled using the same database and signing key.

```sh
./gradlew -Phearth.replicaGate -Phearth.replicaBenchmark :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The benchmark uses the release optimizer rules, disables the debugger and
keeps the isolated debug loopback configuration. Check Week, Muscles, Health
and Journal. The three periods should contain 30, 365 or 366, and 1,825 workouts
respectively. Check one combined workout with three sources and Health Connect
heart rate of 120 bpm average and 130 bpm peak. Restore the debug APK for
instrumentation. Verify the populated replica is removed, then check token
rotation and account replacement with the small fixture.

```sh
adb install -r "$TMPDIR/replica-debug.apk"
replica_phase unlink
replica_phase first
replica_phase resume
replica_phase finish
replica_phase rotate
replica_phase unlink
```

Each unlink checks the replica directory and the matching Android Keystore
alias. Shut down the emulator after the checks.
