# Canonical release QA for Vault 0.2.7

Only use synthetic inputs and disposable virtual devices. Run from the repository root.
The candidate must include Vault replication and the Android replica. The QA branch
can run the hosted checks by itself. For local integration, use a clean archive of
the combined tree so no signing material, device stores or user data are copied.

```sh
git fetch origin main p0/242-android-replica
git merge-base --is-ancestor origin/main HEAD
git merge-base --is-ancestor origin/main origin/p0/242-android-replica
tree=$(git merge-tree --write-tree HEAD origin/p0/242-android-replica) || exit 1
work=$(mktemp -d "$HOME/canonical-qa.XXXXXXXX")
git archive "$tree" | tar xf - -C "$work"
cd "$work"
npm ci --prefix cloud --no-audit --no-fund
export PULSEBRIDGE_NO_KEYCHAIN=1
python3 -m unittest discover -s scripts/qa/canonical -v
python3 scripts/qa/canonical/release.py fast
```

The fast check exports actual SQLCipher rows and test-only dashboard inputs from
the Rust tests. Chrome receives only the redacted report. It selects workout
keys and Journal totals from the rendered dashboard. The independent verifier
checks the Dec 29 to Jan 1 history, midnight and the later clock, plus both
published contract vectors. The separate provider test sends an SDK sleep record
through Android pending storage and the authenticated upload, checks the raw
row, then reads the night via the paired and web boundaries. The Swift process
decodes the paired read after a cache round trip.

## Device run

Use the Android SDK, JDK 17 or 21, Chrome, Swift and a matching simulator SDK.
Put platform-tools on PATH. Open only one synthetic Android emulator and the
iPhone 18 Pro and Duo simulators. Supply their serial and UDIDs below. Run the
two iOS probes sequentially. Close devices owned by this run when finished.

```sh
qa=scripts/qa/canonical/release.py
evidence=$(mktemp -d "$HOME/canonical-evidence.XXXXXXXX")
python3 "$qa" capture --android "$ANDROID_SERIAL" --pro "$PRO_UDID" --duo "$DUO_UDID" --evidence "$evidence"
python3 "$qa" volume --evidence "$evidence"
python3 "$qa" volume --android "$ANDROID_SERIAL"
python3 "$qa" volume --pro "$PRO_UDID"
python3 "$qa" volume --duo "$DUO_UDID"
```

The capture command builds the test package outside the Xcode app project.
Each run opens a fresh keyed database. It reopens after each page, then
independently collects SQL rows and the screen models. Journal membership
and totals come from TrainingJourney. Android instrumentation also kills
the isolated process before and after each commit. The SwiftPM macOS exit
tests inject these boundaries into the same SQLCipher code used on iOS.
They measure no simulator launch time.

The second command generates 24,000 days with 199 short workouts per day and
two singleton rows, totaling 4,800,002 live keys. The bulk test starts at the
published v1 table. Raw events, historical versions and repeated deliveries
do not count toward this size. Its reference is the production Rust hash after
a cold database reopen. The synthetic walk distribution stresses volume.
The separate New Year run exercises real materialization, overlap and dedupe.

The Android volume command needs the test APK installed by capture. The two
simulator commands build an isolated Swift package. A fresh Rust process
sends twenty different 90-day windows over loopback with an ephemeral reverse port on Android. Each
window includes 18,000 dated records plus two singleton rows. A concurrent
body-sample import must commit before the last encrypted response. The phone
times request through SQLCipher publication, then independently reopens and
checks 90 dates and the count. This measures the synthetic loopback transport,
excluding the production relay. Only the phone clock qualifies for the device
gate. The Vault-only command times query, v2 seal/open and decode on the host.

## Blocking evidence

Signing 0.2.7 invokes the verifier with the extracted executable. Set
HEARTH_CANONICAL_EVIDENCE to a private evidence directory for that candidate.
Keep all captures and movies outside version control. Missing evidence blocks
signing. The separate 0.2.6 release has no dependency on this gate.

* captures.json contains the five small six-way comparisons on both simulators.
  The verifier rehashes the rows and checks rendered membership and totals.
* manifest.json must contain version and vault_sha256 for the tested executable.
* The volume command writes vault.jsonl.gz. The remaining streams are
  ios_store, android_store, ios_model, android_model and web with the same
  extension. Each starts with one JSON line containing role, version, revision,
  reporting_date and reporting_time_zone. Rendered streams also include totals
  keyed by journal_30d, journal_12m and journal_all. Subsequent lines are
  ordered by kind and id, with record containing the semantic row. Rendered
  lines also contain screens mapping every selected screen to its actual row,
  including workout_details. Use a full outer join and reject unmatched keys.
  The verifier streams the contract encoding and never accepts a client digest.
* android.json, pro.json and duo.json must contain raw counters in the format
  checked by measurements.py, with matching device-named MP4 recordings.
  Use process start through the first populated Journal draw and record the
  request count while offline. Full pull must include terminal publication and
  independent verification after reopen. Collect unchanged bytes only after
  ingestion quiesces. The Android draw hook is applied only to the isolated
  source copy. Use the simulator probe described in ../ios-replica/README.md
  for the iOS launch marker.

After generating vault.jsonl.gz, run the web exporter with Node 24 or newer.

```sh
python3 scripts/qa/canonical/release.py web --evidence "$evidence"
```

The Rust test projects every reporting date through the dashboard and
checks each workout detail against its redacted index entry. Node runs the
dashboard JavaScript models over this stream. The native exporters query
their reopened stores and compare each screen selection to persisted rows.
Complete reporting dates partition this synthetic history, so each workout
and active day contributes to exactly one partition. The verifier independently
checks the ordered union and global totals. The Chrome fixture tests remain
necessary for DOM behavior, overlap, sleep, strength and mixed-source inputs.

### Offline iOS launch series

Follow the Release build, signing and linkage instructions in
[the replica guide](../ios-replica/README.md). Build once before the timing
runs. On one simulator at a time install the same isolated binary, seed both
the snapshot and changes from the loopback server, then stop that server.
Use its synthetic fixture UUID and the bound device driver for that simulator.
Keep the other simulator and Android shut down and finish every build first.

```sh
phone=pro # repeat with duo after shutting down the Pro
python3 scripts/qa/canonical/cold.py "$driver" "$bundle" "$uuid" "$evidence/cold/$phone"
```

The collector starts a continuous video before forcing ten separate process
starts. Each console must show only Journal constructed before revision 12
appears with one workout. The timer includes dyld, app initialization,
Keychain and SQLCipher restore. Nearest-rank p95 of ten is the maximum.
Keep the load triples (one, five and fifteen minutes), raw console files and
video together. A small launch fixture cannot replace a volume pull.

### Durable full pull

With the integrated Android instrumentation APK installed, or an isolated
simulator test package, run one client per invocation.

```sh
python3 scripts/qa/canonical/release.py pull --android "$ANDROID_SERIAL" --evidence "$evidence"
python3 scripts/qa/canonical/release.py pull --pro "$PRO_UDID" --evidence "$evidence"
python3 scripts/qa/canonical/release.py pull --duo "$DUO_UDID"
# After all six streams exist, recompute the Rust reference and all six hashes.
python3 scripts/qa/canonical/release.py compare --evidence "$evidence"
```

Passing --evidence also captures the store and model before consuming
changes. Use one simulator for the iOS streams and measure both phones.
Files are created exclusively in a fresh evidence directory.

The full transfer reads version intervals at revision 242 while a body import
commits. The phone measures through terminal SQLCipher publication, checks
the size and 24,000 distinct days after reopen, drains concurrent changes and
reopens before requesting an unchanged checkpoint. The checker requires zero
database changes on that request. Byte counts use framed encrypted responses
and include the probe request for the unchanged measurement. For window runs
the phase arrays contain receive (including server wait), envelope open, and
apply through commit. Swift breaks out page decoding before apply. Android
also reports ART bytes allocated after the three timing columns.

### Full Android Journal draw

On an unpaired, disposable emulator, use the two instrumented test APKs
from capture. Keep HEARTH_CANONICAL_EVIDENCE unset for this step.

```sh
python3 scripts/qa/canonical/release.py pull --android "$ANDROID_SERIAL" --seed-journal
```

This run retains the reopened SQLCipher replica in the synthetic app's
normal pairing directory. It requires the isolated package suffix and no
existing pairing. Only the unavailable loopback service is configured.
Install the optimized build from [the Android guide](../android-replica.md)
over the same package with the same signing key and draw hook. Record
a fresh process launch with the string extra extra_tab set to journal.
Use CanonicalJournal drawn_ms from the new process, emitted after drawing
the first canonical row. An Activity start or empty shell is insufficient.
Keep the video and remove the synthetic pairing with the guide's unlink
phase after reinstalling the debug test package.

### Storage at initial population

Each volume run on main with schema 15 performs a TRUNCATE WAL checkpoint
after the last committed row. It requires zero busy, log and checkpoint
counters, and measures database, WAL and SHM lengths before closing the
writer. The #252 starting population at a029e2c is 3,392,880,640 decimal
bytes. A total over 3,732,168,704 blocks release. Never count the year of
projected growth or an uncheckpointed WAL as extra space in this comparison.

### Paired Android tab proof

Use a fresh archive of the main commit being certified. Apply draw probes
only in that archive, before building the two replicaGate variants in the
[Android guide](../android-replica.md). Run first, resume, finish, populate
and history. Install the optimized APK over the same pairing. Use the
device panel's bound driver on this emulator and a new output directory.

```sh
python3 scripts/qa/canonical/mark_tabs.py "$archive/android"
# Build and seed in the archive, then run the following from the QA tree.
python3 scripts/qa/canonical/android_tabs.py "$driver" "$ANDROID_SERIAL" "$evidence/tabs"
```

Each round visits Week, Muscles, Journal, Health and Today. The clock starts
in the tab selection callback. It stops after drawing the populated model,
including all 1,825 dates for Health and the first visible workout for Journal.
Retain all 100 samples, the video and its SHA-256. A missing or out-of-order
draw invalidates the series. This test measures navigation within the app.
It does not substitute for the process-start or encrypted transfer tests.
