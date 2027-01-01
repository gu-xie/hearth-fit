import Foundation
import PulseBridgeKit
import HealthKit
import Testing
@testable import HearthFitCore

struct AppleReadSetTests {
    struct Contract: Decodable {
        struct Row: Decodable { let ios_types: [String]; let id: String; let canonical_unit: String }
        let ios_read_types: [String]
        let ios_share_types: [String]
        let ios_foreground_consent_only_types: [String]
        let types: [Row]
    }

    private func contract() throws -> Contract {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "vault/contracts/health-read-set.json")
        return try JSONDecoder().decode(Contract.self, from: Data(contentsOf: url))
    }

    @MainActor @Test(arguments: [false, true])
    func authorizeMatchesVaultContract(includeMetrics: Bool) async throws {
        actor Recorder: HealthAuthorizationRequesting {
            var requests: [(share: Set<HKSampleType>, read: Set<HKObjectType>)] = []
            func requestAuthorization(toShare share: Set<HKSampleType>, read: Set<HKObjectType>) async throws {
                requests.append((share, read))
            }
        }
        let recorder = Recorder()
        try await AppleHealthClient(authorization: recorder).authorize(includeMetrics: includeMetrics)
        let requests = await recorder.requests
        #expect(requests.count == 1)
        let request = try #require(requests.first)
        let table = try contract()
        var supported = Set(table.ios_read_types)
        if #unavailable(iOS 18, macOS 15) {
            supported.subtract(["workoutEffortScore", "estimatedWorkoutEffortScore"])
        }
        #if compiler(>=6.4)
        if #unavailable(iOS 27, macOS 27) { supported.remove("heartRateVariabilityRMSSD") }
        #else
        supported.remove("heartRateVariabilityRMSSD")
        #endif

        func resolve(_ names: Set<String>) throws -> Set<HKObjectType> {
            try Set(names.map { name in try #require(AppleReadType(rawValue: name)?.sampleType, "Missing \(name)") })
        }
        let foreground = Set(table.ios_foreground_consent_only_types)
        let all = try resolve(supported)
        #expect(all.count == supported.count)
        #expect(request.share.isEmpty && table.ios_share_types.isEmpty)
        #expect(request.read == (try resolve(supported.subtracting(foreground))))
        #expect(AppleReadType.foregroundRouteRequest == (try resolve(foreground)))
        #expect(request.read.union(AppleReadType.foregroundRouteRequest) == all)
    }

    @Test func requestMatchesVaultContract() throws {
        let table = try contract()
        let identifiers = Set(AppleReadType.allCases.map(\.rawValue))
        #expect(identifiers.count == 33)
        #expect(identifiers == Set(table.ios_read_types))
        #expect(identifiers == Set(table.types.flatMap(\.ios_types)))
        for row in table.types {
            for name in row.ios_types {
                let type = try #require(AppleReadType(rawValue: name))
                #expect(type.metric.id == row.id)
                #expect(type.metric.unit == row.canonical_unit)
            }
        }
        #expect(table.ios_share_types.isEmpty)
        #expect(table.ios_foreground_consent_only_types == [AppleReadType.route.rawValue])
        #expect(!AppleReadType.request.contains(HKSeriesType.workoutRoute()))
        #expect(AppleReadType.request.count == AppleReadType.standard.count)
        for kind in AppleReadType.allCases where ![.heartRateVariabilityRMSSD, .workoutEffortScore, .estimatedWorkoutEffortScore, .route].contains(kind) {
            let type = try #require(kind.sampleType, "Expected \(kind.rawValue)")
            #expect(AppleReadType.request.contains(type))
        }

        // Journal cardio workout reads (`AppleReadType.workoutMetricTypes`) must remain a
        // strict subset of the shared 33-type contract and include basal energy, distance, and cycling cadence.
        let workoutIdentifiers = Set(AppleReadType.workoutMetricTypes.map(\.rawValue))
        #expect(workoutIdentifiers.count == 10)
        #expect(workoutIdentifiers.isSubset(of: Set(table.ios_read_types)))
        for required in ["HKWorkoutType", "heartRate", "activeEnergyBurned", "basalEnergyBurned",
                         "distanceWalkingRunning", "distanceCycling", "distanceSwimming", "cyclingCadence"] {
            #expect(workoutIdentifiers.contains(required), "Missing cardio workout read type \(required)")
        }
        #expect(!workoutIdentifiers.contains(AppleReadType.route.rawValue))
        let queryWithMetrics = AppleReadType.workoutQueryTypes(includeMetrics: true)
        #expect(!queryWithMetrics.contains(HKSeriesType.workoutRoute()))
        #expect(queryWithMetrics.isSubset(of: AppleReadType.request))
        #expect(AppleReadType.workoutQueryTypes(includeMetrics: false) == [HKObjectType.workoutType()])
    }

    @Test func canonicalUnits() throws {
        for kind in AppleReadType.standard where kind.sampleType is HKQuantityType {
            let unit = try #require(kind.unit)
            #expect((kind.sampleType as? HKQuantityType)?.is(compatibleWith: unit) == true, "\(kind.rawValue)")
            let quantity = HKQuantity(unit: unit, doubleValue: 0.5)
            #expect(kind.canonicalValue(quantity) == ([.oxygenSaturation, .bodyFatPercentage].contains(kind) ? 50 : 0.5))
        }
        #expect(AppleReadType.heartRateVariabilitySDNN.canonicalValue(.init(unit: .second(), doubleValue: 0.045)) == 45)
        #expect(AppleReadType.bloodPressureDiastolic.canonicalValue(.init(unit: .count(), doubleValue: 1)) == nil)
    }

    @Test func predicateStaysStableUntilPermissionChanges() {
        let now = Date()
        let bound = now.addingTimeInterval(-86400)
        var cursor = AppleCursor.start(now: now, bound: bound, previous: nil)
        #expect(cursor.since == bound)
        cursor.anchor = Data([1])
        #expect(AppleCursor.start(bound: bound, previous: cursor).anchor == cursor.anchor)
        let expanded = AppleCursor.start(now: now, bound: nil, previous: cursor)
        #expect(expanded.anchor == nil)
        #expect(expanded.since < bound)
    }
}


extension AppleReadSetTests {
    @Test func readEveryAvailableQuantityAndSleepStage() throws {
        let now = Date()
        for kind in AppleReadType.standard {
            guard let type = kind.sampleType as? HKQuantityType else { continue }
            let quantity = HKQuantity(unit: try #require(kind.unit), doubleValue: 0.75)
            let sample = HKQuantitySample(type: type, quantity: quantity, start: now, end: now)
            guard case .quantity(let value) = try AppleObservation.readPayload(kind, sample) else {
                Issue.record("Expected a quantity for \(kind)")
                continue
            }
            #expect(value == kind.canonicalValue(quantity))
        }
        for (stage, expected) in [(HKCategoryValueSleepAnalysis.asleepREM, "rem"), (.asleepDeep, "deep"),
                                  (.asleepCore, "core"), (.asleepUnspecified, "asleep"), (.inBed, "in_bed"), (.awake, "awake")] {
            let sample = HKCategorySample(type: HKCategoryType(.sleepAnalysis), value: stage.rawValue,
                                          start: now, end: now.addingTimeInterval(60))
            guard case .sleep(let name) = try AppleObservation.readPayload(.sleepAnalysis, sample) else {
                Issue.record("Expected sleep")
                continue
            }
            #expect(name == expected)
        }
    }

    @Test func uploadRequiresEncryptedAcknowledgement() async throws {
        let vault = E2EECrypto.generateKeypair()
        let device = E2EECrypto.generateKeypair()
        let credentials = SyncCredentials(baseURL: URL(string: "https://vault.example.test")!,
                                          deviceId: "synthetic-device", deviceToken: "synthetic",
                                          vaultPubkeyHex: E2EECrypto.hexEncode(vault.publicKey.rawRepresentation),
                                          devicePrivateKey: device)
        let payload = Data("synthetic batch".utf8)
        let transport = AppleVaultTransport(credentials: credentials) { request in
            let url = try #require(request.url)
            let body = try #require(request.httpBody)
            #expect(body != payload)
            #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
            let plain = try E2EECrypto.openAuthenticated(
                recipientPrivateKey: vault, expectedSenderPubkeyHex: E2EECrypto.hexEncode(device.publicKey.rawRepresentation),
                method: "POST", path: url.path, envelope: JSONDecoder().decode(E2EEEnvelope.self, from: body))
            #expect(plain == payload)
            return (Data("{}".utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
        await #expect(throws: (any Error).self) {
            try await transport.perform(path: "/synthetic", body: payload)
        }
    }
}

extension AppleReadSetTests {
    @Test func sleepDoesNotDoubleCountStagesOrMergeDevicesAndNaps() {
        func segment(_ stage: String, _ start: Double, _ end: Double, device: String = "a") -> AppleSleepInterval {
            .init(id: UUID().uuidString, device: device, product: nil, source: "test",
                  start: Date(timeIntervalSince1970: start * 60), end: Date(timeIntervalSince1970: end * 60),
                  zone: .gmt, stage: stage)
        }
        let nights = AppleNight.group([segment("in_bed", 0, 480), segment("core", 10, 200),
                                       segment("asleep", 10, 200), segment("awake", 200, 220),
                                       segment("deep", 220, 480), segment("asleep", 780, 808),
                                       segment("asleep", 0, 435, device: "b")])
        #expect(nights.count == 3)
        #expect(nights.first?.duration(inBed: false) == Int64(27_000_000))
        #expect(nights.first?.duration(inBed: true) == Int64(28_800_000))
        #expect(nights.last?.duration(inBed: true) == nil)
    }
}

extension AppleReadSetTests {
    @Test func everyNonRouteFamilyHasARecordAndDeletion() throws {
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        for kind in AppleReadType.allCases where kind != .route {
            var cursor = AppleCursor.start(bound: nil, previous: nil)
            let id = UUID()
            let payload: AppleObservation.Payload
            switch kind {
            case .workout: payload = .workout(activity: HKWorkoutActivityType.running.rawValue, indoor: false,
                                              seconds: 600, distance: nil, energy: nil)
            case .sleepAnalysis: payload = .sleep("deep")
            default: payload = .quantity(42)
            }
            let sample = AppleObservation(kind: kind, id: id.uuidString, device: "device", product: "watch",
                                          source: "synthetic", start: date, end: date.addingTimeInterval(600),
                                          zone: .gmt, manual: false, payload: payload)
            let batch = try AppleHealthBatch(kind: kind, observations: [sample], removed: [], cursor: &cursor)
            let request = try #require(JSONSerialization.jsonObject(with: batch.body) as? [String: Any])
            let row = try #require((request[kind.family] as? [[String: Any]])?.first)
            #expect(row["origin_record_id"] as? String == id.uuidString)
            #expect(row["device_id"] as? String == "device")
            #expect(row["originating_app"] as? String == "synthetic")
            if kind.family == "activity_samples" {
                #expect(row["real_value"] as? Double == 42)
                #expect(row["start_time"] != nil && row["end_time"] != nil)
            }
            if kind.family == "hrv_samples" { #expect(row["method"] as? String == kind.valueKind) }
            let deletion = try AppleHealthBatch(kind: kind, observations: [], removed: [id], cursor: &cursor)
            let deleteBody = try #require(JSONSerialization.jsonObject(with: deletion.body) as? [String: Any])
            let key = kind == .workout ? "deletions" : kind.family
            let removed = try #require((deleteBody[key] as? [[String: Any]])?.first)
            #expect(removed["origin_record_id"] as? String == id.uuidString)
            if kind != .workout { #expect(removed["is_deleted"] as? Bool == true) }
        }
    }

    @Test func oxygenOptOutAndForegroundRoutesAreIndependent() {
        var access = AppleAccess(disabled: [.oxygenSaturation])
        #expect(!access.allows(.route, active: true))
        #expect(!access.allows(.oxygenSaturation, active: true))
        for type in AppleReadType.standard where type != .oxygenSaturation {
            #expect(access.allows(type, active: false))
        }
        access.foregroundConsent = true
        #expect(access.allows(.route, active: true))
        #expect(!access.allows(.route, active: false))
    }

    @Test func inventoryReportsOnlyDatesCountsAndSources() {
        var inventory = AppleInventory()
        #expect(inventory.summary == "No data")
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        inventory.include(start: date, end: date, source: "watch")
        inventory.include(start: date.addingTimeInterval(-60), end: date, source: "phone")
        #expect(inventory.count == 2)
        #expect(inventory.first == date.addingTimeInterval(-60))
        #expect(inventory.last == date)
        #expect(inventory.summary.contains("phone, watch"))
    }
}

extension AppleReadSetTests {
    @Test func foregroundHealthScreensNeverBlankForCaptureOrLogSamples() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "HearthFit")
        let files = try #require(FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil))
        for case let file as URL in files where file.pathExtension == "swift" {
            let source = try String(contentsOf: file, encoding: .utf8)
            if file.lastPathComponent == "HearthFitApp.swift" {
                #expect(source.contains("scene != .active && (healthImport.enabled"))
                #expect(source.contains("privacyShield.setVisible(shouldConcealDetails)"))
            }
            if file.path.contains("/HealthV5/") || file.lastPathComponent == "HearthFitApp.swift" {
                for token in ["isCaptured", "sceneCaptureState", "isSecureTextEntry", "userDidTakeScreenshotNotification"] {
                    #expect(!source.contains(token))
                }
            }
            if file.lastPathComponent.hasPrefix("Apple") {
                for token in ["print(", "debugPrint(", "NSLog(", "os_log(", "Logger("] {
                    #expect(!source.contains(token))
                }
            }
        }
    }
}

extension AppleReadSetTests {
    @Test func earlierSleepCorrectionNeverResurrectsRetiredOrigin() throws {
        let original = UUID()
        let earlier = UUID()
        func interval(id: UUID, minute: Double) -> AppleSleepInterval {
            AppleSleepInterval(id: id.uuidString, device: "watch", product: "watch", source: "sample",
                               start: Date(timeIntervalSince1970: minute * 60),
                               end: Date(timeIntervalSince1970: (minute + 30) * 60), zone: .gmt, stage: "deep")
        }
        var index = AppleSleepIndex()
        _ = index.update([interval(id: original, minute: 30)], removing: [])
        let amended = index.update([interval(id: earlier, minute: 0)], removing: [])
        #expect(amended.contains { $0["is_deleted"] as? Bool == true && $0["origin_record_id"] as? String == original.uuidString })
        let stored = try JSONEncoder().encode(index)
        var resumed = try JSONDecoder().decode(AppleSleepIndex.self, from: stored)
        let corrected = resumed.update([], removing: [earlier])
        let live = try #require(corrected.first { $0["is_deleted"] == nil })
        #expect(live["origin_record_id"] as? String != original.uuidString)
        #expect(live["asleep_duration_ms"] as? Int64 == Int64(1_800_000))
    }
}
