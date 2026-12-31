import CryptoKit
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

@MainActor
struct LocalHealthStoreTests {
    private static let utcCalendar: Calendar = {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(secondsFromGMT: 0)!
        return cal
    }()

    private static func makeDay(_ year: Int, _ month: Int, _ day: Int, hour: Int = 7) -> Date {
        utcCalendar.date(from: DateComponents(year: year, month: month, day: day, hour: hour))!
    }

    private func makeQuantity(
        kind: AppleReadType,
        id: String,
        device: String = "watch-dev-1",
        product: String? = "watch",
        at date: Date,
        value: Double
    ) -> AppleObservation {
        AppleObservation(
            kind: kind,
            id: id,
            device: device,
            product: product,
            source: "com.apple.health",
            start: date,
            end: date.addingTimeInterval(60),
            zone: TimeZone(secondsFromGMT: 0)!,
            manual: false,
            payload: .quantity(value)
        )
    }

    private func makeSleepNight(
        id: String,
        wakeDate: Date,
        asleepHours: Double,
        device: String = "watch-dev-1"
    ) -> AppleObservation {
        AppleObservation(
            kind: .sleepAnalysis,
            id: id,
            device: device,
            product: "watch",
            source: "com.apple.health",
            start: wakeDate.addingTimeInterval(-asleepHours * 3600),
            end: wakeDate,
            zone: TimeZone(secondsFromGMT: 0)!,
            manual: false,
            payload: .sleep("core")
        )
    }

    @Test("Offline local health store requires >= 7 baseline nights and computes exact §11 readiness without a vault")
    func offlineLocalReadinessAndTrendsWithoutVault() throws {
        let targetDate = Self.makeDay(2026, 6, 15, hour: 7)
        var store = LocalHealthStoreData()
        store.consent.localReadEnabled = true
        store.consent.vaultUpload = .none

        // 1. Only 5 prior nights + today -> must NOT fabricate a readiness score.
        for offset in -5...0 {
            let day = Self.utcCalendar.date(byAdding: .day, value: offset, to: targetDate)!
            store.ingest(
                kind: .sleepAnalysis,
                observations: [makeSleepNight(id: "sleep-\(offset)", wakeDate: day, asleepHours: 7.5)],
                now: targetDate
            )
            store.ingest(
                kind: .heartRateVariabilitySDNN,
                observations: [makeQuantity(kind: .heartRateVariabilitySDNN, id: "hrv-\(offset)", at: day, value: 60.0)],
                now: targetDate
            )
            store.ingest(
                kind: .restingHeartRate,
                observations: [makeQuantity(kind: .restingHeartRate, id: "rhr-\(offset)", at: day, value: 52.0)],
                now: targetDate
            )
        }

        let building = store.computeReadiness(for: targetDate, sleepGoalMinutes: 480, calendar: Self.utcCalendar)
        #expect(building.score == nil)
        #expect(building.recordedBaselineNights == 5)
        #expect(!building.missingReasons.isEmpty)

        // 2. Add 2 more prior nights (total 7 baseline nights in preceding 28 days) + today's higher HRV & lower RHR.
        for offset in [-7, -6] {
            let day = Self.utcCalendar.date(byAdding: .day, value: offset, to: targetDate)!
            store.ingest(
                kind: .sleepAnalysis,
                observations: [makeSleepNight(id: "sleep-\(offset)", wakeDate: day, asleepHours: 7.5)],
                now: targetDate
            )
            store.ingest(
                kind: .heartRateVariabilitySDNN,
                observations: [makeQuantity(kind: .heartRateVariabilitySDNN, id: "hrv-\(offset)", at: day, value: 60.0)],
                now: targetDate
            )
            store.ingest(
                kind: .restingHeartRate,
                observations: [makeQuantity(kind: .restingHeartRate, id: "rhr-\(offset)", at: day, value: 52.0)],
                now: targetDate
            )
        }
        // Update today: 8.0h sleep (goal 8.0h -> 100), HRV 66ms vs 60ms baseline (+10% -> 85), RHR 50bpm vs 52bpm (~82.69)
        // Final: 0.40 * 85 + 0.30 * 82.6923 + 0.30 * 100 = 34 + 24.8077 + 30 = 88.8077 -> 89
        store.ingest(
            kind: .sleepAnalysis,
            observations: [makeSleepNight(id: "sleep-0", wakeDate: targetDate, asleepHours: 8.0)],
            now: targetDate
        )
        store.ingest(
            kind: .heartRateVariabilitySDNN,
            observations: [makeQuantity(kind: .heartRateVariabilitySDNN, id: "hrv-0", at: targetDate, value: 66.0)],
            now: targetDate
        )
        store.ingest(
            kind: .restingHeartRate,
            observations: [makeQuantity(kind: .restingHeartRate, id: "rhr-0", at: targetDate, value: 50.0)],
            now: targetDate
        )
        // Also ingest additional full-read-set types (steps, body mass, respiratory rate) & verify GPS routes are rejected.
        store.ingest(
            kind: .stepCount,
            observations: [makeQuantity(kind: .stepCount, id: "steps-0", at: targetDate, value: 8400)],
            now: targetDate
        )
        store.ingest(
            kind: .bodyMass,
            observations: [makeQuantity(kind: .bodyMass, id: "mass-0", at: targetDate, value: 78.5)],
            now: targetDate
        )
        store.ingest(
            kind: .respiratoryRate,
            observations: [makeQuantity(kind: .respiratoryRate, id: "resp-0", at: targetDate, value: 14.5)],
            now: targetDate
        )
        store.ingest(
            kind: .route,
            observations: [makeQuantity(kind: .route, id: "route-never", at: targetDate, value: 1.0)],
            now: targetDate
        )
        #expect(store.observations(for: .route).isEmpty)

        let ready = store.computeReadiness(for: targetDate, sleepGoalMinutes: 480, calendar: Self.utcCalendar)
        #expect(ready.score == 89)
        #expect(ready.sleepScore == 100)
        #expect(ready.hrvScore == 85)
        #expect(ready.rhrScore == 83)
        #expect(ready.recordedBaselineNights == 7)
        #expect(ready.missingReasons.isEmpty)

        // Apply to HealthV5Store while unpaired and verify readiness + 7D trends work offline.
        let healthV5 = HealthV5Store(clock: { targetDate }, calendar: Self.utcCalendar)
        healthV5.applyLocalHealthStore(store, at: targetDate)
        #expect(healthV5.snapshot.readiness.effectiveScore == 89)
        #expect(healthV5.snapshot.readinessBand == .high)
        let window7 = healthV5.trendsWindow(for: .d7)
        #expect(window7.readiness.hasData)
        #expect(window7.sleepHours.hasData)
        #expect(window7.hrvSDNN.hasData)
        #expect(!window7.hrvRMSSD.hasData)
    }

    @Test("Local health store enforces consent boundaries and syncs pending records via E2EE v2 on pairing")
    func consentBoundariesAndE2EEVaultSyncOnPairing() async throws {
        let targetDate = Self.makeDay(2026, 6, 15, hour: 7)
        let vaultPrivate = Curve25519.KeyAgreement.PrivateKey()
        let vaultPubHex = vaultPrivate.publicKey.rawRepresentation.map { String(format: "%02x", $0) }.joined()
        let devicePrivate = Curve25519.KeyAgreement.PrivateKey()
        let credentials = SyncCredentials(
            baseURL: URL(string: "https://vault.example.test")!,
            deviceId: "ios-offline-1",
            deviceToken: "tok-123456",
            vaultPubkeyHex: vaultPubHex,
            devicePrivateKey: devicePrivate
        )

        var store = LocalHealthStoreData()
        store.consent.localReadEnabled = true
        store.consent.vaultUpload = .none
        store.ingest(
            kind: .restingHeartRate,
            observations: [makeQuantity(kind: .restingHeartRate, id: "rhr-1", at: targetDate, value: 51.0)],
            now: targetDate
        )
        store.ingest(
            kind: .heartRateVariabilitySDNN,
            observations: [makeQuantity(kind: .heartRateVariabilitySDNN, id: "hrv-1", at: targetDate, value: 64.0)],
            now: targetDate
        )

        final class RequestCounter: @unchecked Sendable {
            var count = 0
            var paths: [String] = []
        }
        let counter = RequestCounter()
        let transport = AppleVaultTransport(credentials: credentials) { request in
            counter.count += 1
            let path = request.url?.path ?? ""
            counter.paths.append(path)
            let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: request.httpBody ?? Data())
            let plaintext = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: vaultPrivate,
                expectedSenderPubkeyHex: devicePrivate.publicKey.rawRepresentation.map { String(format: "%02x", $0) }.joined(),
                method: "POST",
                path: path,
                envelope: envelope
            )
            let json = try #require(try JSONSerialization.jsonObject(with: plaintext) as? [String: Any])
            let rhrCount = (json["rhr_samples"] as? [[String: Any]])?.count ?? 0
            let hrvCount = (json["hrv_samples"] as? [[String: Any]])?.count ?? 0
            let ack = try JSONSerialization.data(withJSONObject: [
                "read_only_health": true,
                "accepted_rhr": rhrCount,
                "accepted_hrv": hrvCount
            ])
            let sealedAck = try E2EECrypto.sealAuthenticated(
                senderPrivateKey: vaultPrivate,
                recipientPubkeyHex: devicePrivate.publicKey.rawRepresentation.map { String(format: "%02x", $0) }.joined(),
                deviceId: "vault",
                method: "POST",
                path: path,
                plaintext: ack
            )
            let data = try JSONEncoder().encode(sealedAck)
            let http = HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!
            return (data, http)
        }

        // 1. Offline consent (.none): pairing MUST upload 0 records.
        let skipped = try await LocalHealthVaultSyncer.syncPending(
            store: &store,
            credentials: credentials,
            transport: transport
        )
        #expect(skipped.skippedDueToConsent)
        #expect(skipped.uploadedRecordCount == 0)
        #expect(counter.count == 0)

        // 2. Pending account vault consent with a DIFFERENT expected vault pubkey: MUST revoke consent and upload 0.
        store.consent.vaultUpload = .pendingAccountVault(expectedVaultPubkeyHex: String(repeating: "aa", count: 32))
        let mismatched = try await LocalHealthVaultSyncer.syncPending(
            store: &store,
            credentials: credentials,
            transport: transport
        )
        #expect(mismatched.skippedDueToConsent)
        #expect(counter.count == 0)
        #expect(store.consent.vaultUpload == .none)

        // 3. Pending account vault consent matching the paired vault: MUST resolve & sync via existing E2EE v2 protocol!
        store.consent.vaultUpload = .pendingAccountVault(expectedVaultPubkeyHex: vaultPubHex)
        let synced = try await LocalHealthVaultSyncer.syncPending(
            store: &store,
            credentials: credentials,
            transport: transport
        )
        #expect(!synced.skippedDueToConsent)
        #expect(synced.uploadedRecordCount == 2)
        #expect(counter.count == 2)
        #expect(counter.paths.allSatisfy { $0 == "/api/v1/sync/canonical/health" })
        #expect(store.consent.vaultUpload == .consentedVault(vaultPubkeyHex: vaultPubHex))

        // 4. Re-running sync is idempotent: 0 duplicate uploads!
        let secondSync = try await LocalHealthVaultSyncer.syncPending(
            store: &store,
            credentials: credentials,
            transport: transport
        )
        #expect(secondSync.uploadedRecordCount == 0)
        #expect(counter.count == 2)
    }
}
