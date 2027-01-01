# Hearth Fit Release-Candidate QA Gate

Repeatable, issue-agnostic QA harness for verifying Hearth Fit release candidates across iOS (`iPhone 18 Pro` and `iPhone Duo` folded/unfolded), Android (`Pixel` Google Play API 36 emulator), Mac Test Vault (isolated `--data-dir`), and Web (`staging-app.hearthfit.app` / `app.hearthfit.app`).

## Quick Start

```bash
./scripts/qa/run-rc.sh --candidate <sha-or-build>
```

Reports and synthetic-only screen recordings are written **outside the public repository** by default:

```text
~/knowledge/hearth-fit-qa/<candidate>/
├── REPORT.md
├── logs/
├── recordings/
└── screenshots/
```

## Duo window checks

With the iPhone Duo simulator booted, pass the path to its bound `agent-device` executable. The driver must support `fold closed` and `fold open`. The caller owns simulator shutdown.

```bash
./scripts/qa/run-duo-layouts.sh "$DUO_DRIVER"
```

This builds once and runs Account, Today launch and Week in both poses. The unfolded run also covers the default evening split after offline onboarding. Each run checks the window against the requested layout at the 720 pt breakpoint. The Week test checks that today's ring is selected and its date opens to the right before tapping another day. The result bundles include Today and Week PNGs.

The Account suite includes `testRevokeSameModelDevices` in both poses and appearances. It uses an isolated simulator-only account transport. It verifies a long address and vault name, checks the popover position, device ID suffix and last-seen time for each of two identical models, cancels the first and revokes the second. It checks the first peer and current phone remain active. If CoreDevice cannot enumerate the panels, set `HEARTH_DUO_DEVICE_SET` to the resolved absolute path of the booted simulator set before opening a fresh driver session. On runtimes where XCTest captures the inactive screen, set `TEST_RUNNER_HEARTH_DUO_CAPTURE=1` to hold each named capture for four seconds while taking active-panel screenshots with the bound driver.

For a manual run, position the simulator before each test run and prefix `xcodebuild test` with `TEST_RUNNER_HEARTH_EXPECT_LAYOUT=compact` or `TEST_RUNNER_HEARTH_EXPECT_LAYOUT=wide`. Without a requested layout the tests follow the current window. A compact run alone does not verify the unfolded split.

## Safety Invariants

1. **Production Vault Isolation:** `run-rc.sh` validates `--vault-data-dir` and refuses to run if it resolves to or inside `~/Library/Application Support/PulseBridgeVault`.
2. **Account Control Plane Isolation:** `cloud/migrations/0001_account_control_plane.sql` enforces strictly one active primary vault per account (`idx_vaults_primary_active`). Testing vault linking or revocation against `https://app.hearthfit.app` would replace or break a linked production vault, so QA defaults to staging (`https://staging-app.hearthfit.app`, Worker `hearth-fit-account-staging`, D1 `hearth-fit-account-staging-db`).
3. **iOS Simulator Allowlist:** Only `iPhone 18 Pro` and `iPhone Duo` are permitted. Any other simulator model (including `iPhone 17`) is rejected.
4. **Memory & State Preservation:** Simulators, the Android emulator, the test Vault daemon, and the Gradle daemon are shut down on exit (`--no-daemon` + `./gradlew --stop`) while preserving emulator/simulator data (never erased) so approved Google sign-in sessions persist across runs.
5. **Privacy & Public Repo Safety:** Reports are scanned for raw tokens (`hfs_`, `hfv_`, `pb_dev_`, OAuth secrets, API keys) before writing, and `run-rc.sh` refuses to write reports inside the git working tree.

## Staging Account Worker Setup

`cloud/wrangler.jsonc` includes a `staging` environment (`hearth-fit-account-staging` -> `https://staging-app.hearthfit.app`) backed by its own D1 database (`hearth-fit-account-staging-db`).

One-time setup steps for real Google sign-in on staging:

1. Add `https://staging-app.hearthfit.app/api/v1/auth/google/callback` to the Authorized Redirect URIs (and `https://staging-app.hearthfit.app` to Authorized JavaScript Origins) on the Web OAuth client in Google Cloud Console.
2. Set the three staging Worker secrets (never commit or print secrets):
   ```bash
   cd cloud
   wrangler secret put GOOGLE_OAUTH_CLIENT_ID --env staging
   wrangler secret put GOOGLE_OAUTH_CLIENT_SECRET --env staging
   wrangler secret put ALLOWED_ACCOUNT_EMAIL --env staging
   ```
3. Point debug builds at staging:
   - **Mac Test Vault:** `--control-plane-url https://staging-app.hearthfit.app` (or `HEARTHFIT_CONTROL_PLANE_URL`)
   - **iOS Debug:** `HEARTH_ACCOUNT_URL=https://staging-app.hearthfit.app`
   - **Android Debug:** `./gradlew :app:assembleDebug -Phearth.accountControlPlaneUrl=https://staging-app.hearthfit.app`

## Permanent RC Checklist

`scripts/qa/checklist.json` defines the permanent issue-agnostic regression matrix checked on every release candidate, including:

- Core regression flows: pairing, encrypted sync, Today, Week, workouts, settings, and both themes (Dark & Light).
- Real Google Sign-In lifecycle against isolated staging: sign in, auto-link, sync, revoke, sign out.
- **Upgrade recomputation (#87 / PR #94):** After updating over an older build, an earlier-imported Fitbit-origin 50 min, 2.01 mi run with a small active-calories slice and ~615 kcal total recomputes on the next sync with no manual re-import while preserving user edits; displays ~615 kcal labeled `Total` (within 5%), source `Fitbit` (not raw package/bundle ID), and HR zones 1–5.
- **Health read-set parity (#87 / PR #94):** `scripts/qa/verify-health-read-set.py` verifies that the Health permission read set shown/requested on iOS and Android matches `vault/contracts/health-read-set.json` (33 iOS read types / 26 Android read permissions, 0 write/share types, foreground-only routes).
- **Today timeline & three-ring header (#91, active once #91 lands):**
  - Past-feed items sum to the Strain ring.
  - Tapping a ring opens the latest completed reading.
  - The header collapses at 42 px of scroll.
  - The verdict stays above the fold on iPhone 18 Pro and iPhone Duo (folded and unfolded).
- **Pre-approval quick set to populated vault (#84 / #95, merged `076642af`):** `scripts/qa/verify-preapproval-populated-vault.py` seeds an isolated populated test Mac vault, snapshots its gyms and preferences byte-for-byte, and verifies after a fresh phone (app data cleared) logs a quick set BEFORE vault approval/pairing and links to the vault that: (1) vault gyms and settings are byte-for-byte unchanged, (2) the pre-approval set is uploaded to the vault, and (3) no phantom starter or default gyms appear. Run on both Android and iPhone 18 Pro.
- **Week activity classification & Duo split (#92, active once #92 lands):**
  - All 8 day types are distinguishable in grayscale (desaturate a screenshot and verify distinction by shape/icon/pattern or text label, never color alone).
  - On the iPhone Duo unfolded view, today is preselected in the right pane.
- **Light mode launch & Appearance override (#86):**
  - On every platform (`iPhone 18 Pro`, `iPhone Duo`, `Android`, `Mac Test Vault`, and `Web`), with the OS set to Light, the app opens in light mode with **no dark flash at launch**.
  - Verify the opening frames with `scripts/qa/verify-launch-no-dark-flash.py` using either a launch screenshot burst (`--frames-dir`) or the first 1.0 s of a launch recording extracted to PNG frames (`--video <mp4> --extract-dir <dir> --duration 1.0 --fps 15`). Inspect PNG frames only — never feed video files to a model.
  - Verify the in-app **Appearance** setting (`System` / `Light` / `Dark`) overrides the OS appearance and persists across relaunch.
- **Cardio backfill idempotence & Android upgrade Fitbit run (#103, merged `ccb8103c`):**
  - Run the `#103` cardio backfill twice on both the Android emulator and `iPhone 18 Pro` (relaunch or force the next sync). `scripts/qa/verify-cardio-backfill-idempotence.py` verifies the second run changes nothing (byte-for-byte identical workout records, calories, source, HR zones 1–5, vault state, and preserved user edits).
  - On the Android emulator after an update install over the previous build, verify the synthetic Fitbit-origin run (`50 min`, `2.01 mi`, `~615 kcal total`, small active slice) reads within `5%` of `615 kcal`, labeled `Total`, source `Fitbit`, with HR zones 1–5.
- **Android release hygiene:**
  - `scripts/qa/verify-android-release-hygiene.py --build` assembles `:app:assembleRelease` (even with `-Phearth.accountControlPlaneUrl=https://staging-app.hearthfit.app` and `-Phearth.debugGeminiEndpoint=ws://127.0.0.1:18999/ws`), inspects the release APK via `apkanalyzer dex` and full binary string scan, fails if any staging URL, debug override key, or loopback `ws://127.0.0.1` appears anywhere in the APK, and verifies release `BuildConfig` points strictly at `https://app.hearthfit.app` (`DEBUG=false`, `debuggable=false`).
- **AI provider keys in Mac Vault with 7-day phone cache (#96 / #90, merged `b95ffad7`):**
  - Phone A (Android emulator) saves a synthetic fake Gemini key (`AIza...TEST`, never a real key and never written to reports) and links to the isolated Mac Test Vault.
  - The test Mac Vault exposes only the key's last 4 characters (`last4 == "TEST"`).
  - Live Coach starts on Phone A (Android) and Phone B (`iPhone 18 Pro`) pointed at the debug-only local loopback mock Gemini Live server (`scripts/qa/mock-gemini-live-server.py`) without re-typing the key.
  - `scripts/qa/verify-ai-provider-keys.py` verifies Mac Vault metadata-only responses, zero raw key material in Vault export / relay / web dashboard, dual-phone mock Gemini Live sessions, and deterministic injected-clock 7-day device cache expiry tests.
- **Workout detail invariants (#115, merged `4be8e29d`):**
  - Verified on `iPhone 18 Pro`, folded `iPhone Duo`, and `Android (Pixel API 36)` using `scripts/qa/verify-workout-detail.py`:
    - **(a)** No 24/36/48-hour recovery estimate appears anywhere (no visible text, no label, no accessibility string).
    - **(b)** The Tomorrow line sits directly below the strain strip and is fully above the fold on `iPhone 18 Pro` and folded `iPhone Duo` at default text size.
    - **(c)** The Tomorrow line equals `#110`'s `WeekActivitySummary.suggestion` and matches Week for the same day.
- **Mac Vault first launch & staging read-only web entry (#116, merged `605270fa`):**
  - Isolated Mac Test Vault first-run welcome screen and staging web read-only entry verified against isolated `--data-dir` and `https://staging-app.hearthfit.app`.
- **Mac Vault upgrade over `vault-m5-2` (`0.2.0 (2)`) & schema migration idempotence:**
  - `scripts/qa/verify-mac-vault-upgrade.py` seeds an isolated `vault-m5-2` test vault (`--data-dir`, `PULSEBRIDGE_NO_KEYCHAIN=1`, never touching `~/Library/Application Support/PulseBridgeVault`) with synthetic training/health data, two paired devices, and a synthetic account link, upgrades in-place to the RC `pulsebridge-vault` binary, and restarts the RC binary a second time.
  - Verifies pairing identity (`vault_pubkey_x25519`), paired devices & bearer tokens, active account link, and all data are preserved with zero loss, schema migrates cleanly (`v8 -> v9+`), and the second RC restart is byte-for-byte idempotent.

- **Manual pairing retirement after Google handoff (#137, #131 §14.6)**
  - Run `npm ci --prefix cloud` and `python3 scripts/qa/verify-pairing-handoff.py`. The gate builds `vault-m5-3` and the candidate by default. Supply `--old-bin` and `--new-bin` to check prebuilt binaries.
  - The probe pairs one phone and reserves a second code on 0.2.1 in a temporary store with Keychain disabled. It upgrades the store and completes the web Connect form against the bundled Worker and a disposable Miniflare database. On both the linked launch and restart, both manual routes must return `410 manual_pairing_retired`, the device list must stay unchanged and the original credential must still sync.

## Self-Tests

```bash
python3 -m unittest discover -s scripts/qa -p 'test_*.py' -v
shellcheck scripts/qa/*.sh
```

### #131 phone auto-links to the account vault with no codes

Run the release gate with `HEARTH_QA_AUTOLINK=1` on dedicated synthetic devices.
The host needs staging D1 write access in Wrangler and a disposable staging
allowlist identity supplied in `HEARTH_QA_SYNTHETIC_EMAIL` (a reserved
`qa-*` address under example.invalid, absent from D1 before the run).
Never supply an existing user or change an owner's allowlist for the gate.
For a focused rerun with one approved device booted use
`scripts/qa/run-autolink.sh ios` or `scripts/qa/run-autolink.sh android`.
Set `HEARTH_QA_SIMULATOR="iPhone Duo"` for a focused Duo run. The full gate runs both Apple simulators and Android sequentially. The local broker uses a new identity per run and deletes it
on shutdown. Only Google is simulated. The real S256 challenge binds the
single-use callback, and the clients exchange it with the staging Worker.
A synthetic in-memory Mac registers via loopback and serves encrypted sync.

Run B first (offline history, Google, wait, then register), then A (fresh),
C and E (returning with data), and verify a second sync with the previous
credential format. D checks new web sessions before and after registration.
Missing synthetic allowlist access prevents a passing D result. Also verify
the Google account chooser separately with an authorized synthetic identity.
Use `HEARTH_QA_RELEASE_CAPTURES` for the directory of synthetic release
`account.png` and `today.png` captures from this candidate with defaults.

When staging already serves another allowlist, upload an isolated version
with the same code and a synthetic allowlist via Wrangler's secrets file.
Give it zero percent of normal staging traffic. Supply its version in
`HEARTH_QA_STAGING_WEB_VERSION` for the authenticated hub reads only.
Restore the original deployment, including its secrets, after the run. Do not deploy unrelated changes during this split. The update test requires the relay and Worker to be on the same revision. Never override
the active account's allowlist or use a production route for this gate.

For the updater gate, follow [Mac updates](../../vault/docs/MAC_UPDATES.md).
A test-key run cannot validate a distribution-signed, stapled installer.

### Sleep v2 data checks

Run `scripts/qa/verify-sleep-v2.sh` for all synthetic checks or pass `vault`, `ios`, `android` or `web` for one lane. The RC report records the vault fixtures explicitly. The existing Swift, Android unit and local Worker suites include the corresponding parity and privacy tests. The separate isolated Mac upgrade gate checks pairing and restart behavior. Sleep checks 1–10 and 12 cover data only. Interaction and layout checks belong to the screen release.

To check the Mac upgrade from 0.2.1 through the phone relay build, run
`python3 scripts/qa/verify-mac-vault-upgrade.py --old-ref vault-m5-3 --old-bin "$PRODUCTION_BIN" --same-schema-bin "$RELAY_BIN" --new-bin "$CANDIDATE_BIN"`
with binaries built from the release tag, `95aff752` and the candidate respectively.
The relay build must preserve the entire v9 snapshot. The candidate upgrades to
v11 and restarts once on the same isolated data directory.

## Android foreground and unlock gate

Use a dedicated, awake API 29+ emulator with no PIN, account, pairing or personal data.
Set its display timeout above 15 minutes. Use the debug build and a JDK supported by
the Android project. Put the SDK platform tools on PATH. Shut down that emulator
after the gate, including on failure.

```bash
export ANDROID_SERIAL=emulator-5554
scripts/qa/verify-android-unlock.sh
```

Pass `lock` or `soak` to run one phase. The default runs both. Each processes a
fresh million sequential synthetic records through the production history loop,
upload splitting, SQLite writes and encrypted checkpoints. A generated page source
and a local sink stand in for Health Connect and the remote vault. The instrumentation
checks record order and count. It enables fatal main-thread StrictMode disk and
network checks after the initial activity draw. No release build or real data is needed.

* Lock sends ten pairs of POWER events, dismisses the keyguard and verifies progress
  stops while locked. Each resume must draw within 500 ms of the pre-resume callback.
* Soak paces the import across 15 minutes with repeated touch scrolling. The mean
  of the last eight PSS readings must stay within 16 MiB above the first eight
  after two warm-up samples. At least 50 readings are required.
* Both check for target, system server and System UI ANRs or process kills, a
  maximum 700 ms interval between foreground Choreographer callbacks, and peak
  sampled app PSS at most 200 MiB. Paused time is excluded.

Reports go to `android/app/build/reports/unlock` or `QA_OUTPUT`. Memory files contain
Unix seconds, total PSS, Java PSS, native PSS and RSS in KiB every 15 seconds.
Five-second samples include used ART heap, cumulative GC counters and main-thread
stack frames. The GC file contains ART collection messages when emitted by the
system image. The ANR/kill count excludes normal instrumentation start and finish.
