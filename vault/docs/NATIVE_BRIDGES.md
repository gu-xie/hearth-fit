# PulseBridge v2 — Native Mobile Sync Agents (iOS Swift & Android Kotlin)

Background synchronization is owned 100% natively in **Swift** (iOS) and **Kotlin** (Android)—with zero headless JavaScript runtime dependency. Both apps share the same durable local queue protocol, E2EE envelope (`X25519` + `XChaCha20-Poly1305`), and revision-checked ACK state machine.

---

## 1. iOS Sync Agent (`bridges/ios/`) — SwiftUI + `PulseBridgeKit`

### 1.1 Architecture
- **`PulseBridgeKit` (Swift Package):** Platform-independent sync state machine, durable local SQLite queue, `CryptoKit` (`Curve25519` + `ChaChaPoly` + `HKDF<SHA256>`) E2EE envelope client, Hearth Fit compatibility helpers, and protocol conformance tests (`swift test`).
- **iOS App Target (SwiftUI):** Thin native UI for Sync Home, Hearth Fit Compatibility detail, HealthKit access screen, QR Vault Pairing, Phase 0 Probe runner, and 1-tap `Open dashboard ↗` handoff.

### 1.2 HealthKit Background Delivery & Locked-Device Safety
- Register `HKObserverQuery` + `enableBackgroundDelivery(for:frequency:)` during app launch for workouts, steps, active energy, distance modalities, and heart rate; always invoke observer completion handlers after processing or durable deferral.
- Register `BGAppRefreshTask` (`com.pulsebridge.ios.sync`) in `BGTaskSchedulerPermittedIdentifiers` with clean expiration handling.
- Catch `HKError.errorDatabaseInaccessible` while locked, persist deferred sync state, and flush on unlock (`protectedDataDidBecomeAvailableNotification`) or next foreground launch.
- Persist `HKQueryAnchor` per sample type atomically alongside fetched pages in the local SQLite inbox—never advance an anchor before the page is durably stored locally.

### 1.3 Hearth Fit-Safe & Ring-Safe Writes
- Construct workouts with `HKWorkoutBuilder`, calling `addMetadata(...)` **before** `finishWorkout()` with `HKMetadataKeySyncIdentifier` and `HKMetadataKeySyncVersion`.
- Preserve `.traditionalStrengthTraining`, `.functionalStrengthTraining`, and `.coreTraining` subtypes and attach accurate associated active energy (only when truthfully available) and HR samples so **Hearth Fit**'s `HKWorkout.statistics(for:)` and 60% overlap matching work cleanly.
- **Stage-2 GPS Routes:** Keep the parent `HKWorkout` intact (preserving its `UUID` for Hearth Fit private reviews!) and attach/update the route independently via `HKWorkoutRouteBuilder` with its own sync identifier and version.
- Never infer deletions from empty HealthKit reads.

---

## 2. Android Sync Agent (`bridges/android/`) — Kotlin + Jetpack Compose M3

### 2.1 Architecture
- **Kotlin Sync Core + Room Database:** Durable local inbox/outbox (`SyncQueueDao`), per-record-type Health Connect change-token store, origin/mirror identity table, `X25519` + `XChaCha20-Poly1305` E2EE client, and `WorkManager` periodic/expedited `SyncWorker`.
- **Jetpack Compose Material 3 UI:** Compact Sync Home, prominent amber Stage-2 GPS Approval card, privacy-locked pre-consent Modal Bottom Sheet, Health Connect status (`Sync while the app is closed`), Apple → Google Health capability detail, QR Vault Pairing, Phase 0 Probe runner, and `Open dashboard ↗` handoff.

### 2.2 Health Connect Permissions & Change-Token Lifecycle
- Manifest declares exact required permissions including `READ_ELEVATION_GAINED`, `READ_EXERCISE_ROUTES`, `WRITE_EXERCISE_ROUTE`, and `READ_HEALTH_DATA_IN_BACKGROUND` (checked via `FEATURE_READ_HEALTH_DATA_IN_BACKGROUND` before background scheduling).
- **Bootstrap sequence:** Acquire per-record-type `ChangesToken` *before* paginated historical reads (7-day lookback), then drain `getChanges(token)` until `hasMore == false`.
- Maintain a durable local `record_id -> (record_type, is_mirror)` index because `DeletionChange` supplies only `recordId`. Handle 30-day token expiry with bounded resynchronization and explicit UI gap indicators.

### 2.3 Two-Stage Foreground GPS Route Consent
1. **Stage 1 (Background `WorkManager`):** Uploads workout summary, HR, distance, and elevation immediately with `route_status = "pending_foreground_consent"` when `session.exerciseRouteResult` is `ConsentRequired`; posts a local notification and queues the session in the in-app pending list.
2. **Stage 2 (Foreground Consent):** Re-reads the session in foreground, presents the privacy-locked explanation sheet (never displaying route coordinates before approval!), launches AndroidX **`ExerciseRouteRequestContract()`** (or `ACTION_REQUEST_EXERCISE_ROUTE`), handles `Data` / `ConsentRequired` / `NoData` / `Cancel`, uploads the route via E2EE `POST /api/v1/workouts/{id}/route`, and preserves existing routes on any unrelated session update.

### 2.4 Echo-Safe Writes & Honest Capability Attribution
- Set `clientRecordId` and `clientRecordVersion` per physical component and use accurate Health Connect `Metadata` recording methods (not `manualEntry` for watch-recorded sensor data).
- Track `Written to Health Connect` separately from `Verified in Google Health` (disclosing that Google Health route read-back is not guaranteed).
