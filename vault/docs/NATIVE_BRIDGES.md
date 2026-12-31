# PulseBridge v2 — Native Mobile Sync Agents (iOS Swift & Android Kotlin)

Background synchronization is owned 100% natively in **Swift** (iOS) and **Kotlin** (Android)—with zero headless JavaScript runtime dependency. Both apps operate in **strictly read-only health ingest mode** (zero writes, updates, or deletions to Apple Health or Health Connect), sharing the same durable local queue protocol, E2EE envelope (`X25519` + `XChaCha20-Poly1305`), and read-only cutover safeguards.

---

## 1. iOS Sync Agent (`bridges/ios/`) — SwiftUI + `PulseBridgeKit`

### 1.1 Architecture
- **`PulseBridgeKit` (Swift Package):** Platform-independent read-only sync state machine, durable local SQLite queue, `CryptoKit` (`Curve25519` + `ChaChaPoly` + `HKDF<SHA256>`) E2EE envelope client, read-only cutover guard (`OutboxSyncExecutor` blocking queued legacy writes and retractions), Hearth Fit compatibility helpers, and protocol/audit tests (`swift test`).
- **iOS App Target (SwiftUI):** Thin native UI for read-only Sync Home, Hearth Fit Compatibility detail, HealthKit access screen, QR Vault Pairing, and dashboard handoff.

### 1.2 HealthKit Background Delivery & Locked-Device Safety
- Request strictly read-only HealthKit authorization (`toShare: []`) via `HealthKitBridge.requestReadOnlyAuthorization(readTypes:)` — never requesting HealthKit write permissions. (App Store metadata retains `NSHealthUpdateUsageDescription` where required by Apple review, stating explicitly that no changes are written to Apple Health.)
- Register `HKObserverQuery` + `enableBackgroundDelivery(for:frequency:)` during app launch for workouts, steps, active energy, distance modalities, and heart rate; always invoke observer completion handlers after processing or durable deferral.
- Register `BGAppRefreshTask` (`com.pulsebridge.ios.sync`) in `BGTaskSchedulerPermittedIdentifiers` with clean expiration handling.
- Catch `HKError.errorDatabaseInaccessible` while locked, persist deferred sync state, and flush on unlock (`protectedDataDidBecomeAvailableNotification`) or next foreground launch.
- Persist `HKQueryAnchor` per sample type atomically alongside fetched pages in the local SQLite inbox—never advance an anchor before the page is durably stored locally.

### 1.3 Read-Only Cutover, Blocked Legacy Writes & Hearth Fit Preservation
- **Zero Apple Health writes, updates, or deletions:** `HealthKitBridge` performs read-only queries only. Any mutating call against `LiveHealthKitSyncStore` fails closed with `ReadOnlyCutoverError.outboundHealthWritesDisabled`.
- **Queued legacy writes blocked:** `OutboxSyncExecutor` (`outboundHealthWritesDisabled = true`) permanently blocks every queued legacy `upsert` and `retract` operation without invoking any write, update, or delete method on `HealthKitSyncStore`.
- **Existing mirror identity maps & Hearth Fit links preserved:** Local `DurableSyncQueue` mirror tables (`mirror_components`, `mirror_uuid_journal`, `kv_state`) and any previously mirrored `HKWorkout` / `HKWorkoutRoute` records stay untouched on device so **Hearth Fit** private workout review links (`HKWorkout.uuid`) remain intact, strength subtypes (`.traditionalStrengthTraining`, `.functionalStrengthTraining`, `.coreTraining`) stay consistently classified, and re-ingested mirrors collapse without creating duplicates.
- Never infer deletions from empty HealthKit reads.

---

## 2. Android Sync Agent (`bridges/android/`) — Kotlin + Jetpack Compose M3

### 2.1 Architecture
- **Kotlin Sync Core + Local Persistence:** Durable local queue (`PendingRouteQueue`), per-record-type Health Connect change-token store, preserved origin/mirror identity mapping, `X25519` + `XChaCha20-Poly1305` E2EE client, and `WorkManager` periodic/expedited `SyncWorker`.
- **Jetpack Compose Material 3 UI:** Compact read-only Sync Home, Stage-2 GPS Approval card, privacy-locked pre-consent flow, Health Connect status (`Read-Only Health Connect Mode`), and Vault pairing status.

### 2.2 Read-Only Health Connect Permissions & Change-Token Lifecycle
- Manifest declares **strictly read-only** Health Connect permissions (`READ_STEPS`, `READ_DISTANCE`, `READ_ACTIVE_CALORIES_BURNED`, `READ_TOTAL_CALORIES_BURNED`, `READ_HEART_RATE`, `READ_EXERCISE`, `READ_ELEVATION_GAINED`, `READ_EXERCISE_ROUTES`, and `READ_HEALTH_DATA_IN_BACKGROUND`) with **zero `WRITE_*` permissions** (`HealthConnectBridge.OUTBOUND_HEALTH_WRITES_ENABLED = false`; `READ_ONLY_PERMISSIONS` excludes all write permissions). Background scheduling checks `FEATURE_READ_HEALTH_DATA_IN_BACKGROUND`.
- **Bootstrap sequence:** Acquire per-record-type `ChangesToken` *before* paginated historical reads (7-day lookback), then drain `getChanges(token)` until `hasMore == false`.
- Maintain a durable local `record_id -> (record_type, is_mirror)` index because `DeletionChange` supplies only `recordId`, allowing deletions of preserved legacy mirrors to be classified without deleting origin records in the Vault. Handle 30-day token expiry with bounded resynchronization and explicit UI gap indicators.

### 2.3 Two-Stage Foreground GPS Route Consent (Read-Only Upload to Vault)
1. **Stage 1 (Background `WorkManager`):** Uploads workout summary, HR, distance, and elevation to the Mac mini Vault immediately with `route_status = "pending_foreground_consent"` when `session.exerciseRouteResult` is `ConsentRequired`; posts a local notification and queues the session in the in-app pending list.
2. **Stage 2 (Foreground Consent):** Re-reads the session in foreground, presents the privacy-locked explanation (never displaying route coordinates before approval!), launches AndroidX **`ExerciseRouteRequestContract()`** (or `ACTION_REQUEST_EXERCISE_ROUTE`), handles `Data` / `ConsentRequired` / `NoData` / `Cancel`, and uploads the consented route via E2EE `POST /api/v1/workouts/{id}/route` to the Vault only (never writing routes back to Health Connect or Apple Health).

### 2.4 Read-Only Enforcement, Legacy Mirror Preservation & Honest Capability Attribution
- **Zero Health Connect writes, updates, or deletions:** No Health Connect insert, update, or delete calls are executed; any legacy queued outbound operations are blocked at the Vault and client layers.
- **Preserved mirror identity maps:** Existing on-device mirrored records and Vault `mirror_components` mappings remain intact so re-reads collapse cleanly into their original canonical records and deleting a legacy mirror never deletes the originating Apple Watch workout.
- **Honest capability attribution:** Preserve source fidelity on ingest—never fabricating active calories from Google Health total calories or claiming downstream Health Connect writes.
