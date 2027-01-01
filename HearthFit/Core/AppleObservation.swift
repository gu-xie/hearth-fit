import CryptoKit
import Foundation
import HealthKit

struct AppleObservation: Sendable {
    let kind: AppleReadType
    let id: String
    let device: String
    let product: String?
    let source: String
    let start: Date
    let end: Date
    let zone: TimeZone
    let manual: Bool?
    let payload: Payload
    var zoneSupplied: Bool? = nil

    enum Payload: Sendable {
        case quantity(Double)
        case sleep(String)
        case workout(
            activity: UInt,
            indoor: Bool,
            seconds: Double,
            distance: Double?,
            energy: Double?,
            totalEnergy: Double? = nil,
            averageHeartRate: Double? = nil,
            maximumHeartRate: Double? = nil
        )
    }

}

extension AppleObservation {
    init(kind: AppleReadType, sample: HKSample) throws {
        guard kind.sampleType == sample.sampleType else { throw AppleImportError.invalidSample }
        self.kind = kind
        id = sample.uuid.uuidString
        source = sample.sourceRevision.source.bundleIdentifier
        let hardware = sample.sourceRevision.productType ?? sample.device?.model
        switch hardware?.lowercased() {
        case let name? where name.contains("watch"): product = "watch"
        case let name? where name.contains("iphone"): product = "phone"
        default: product = "unknown"
        }
        // Device names can identify their owner. Keep the device key opaque.
        let identity = [source, hardware, sample.device?.localIdentifier].compactMap { $0 }.joined(separator: "|")
        device = SHA256.hash(data: Data(identity.utf8)).map { String(format: "%02x", $0) }.joined()
        start = sample.startDate
        end = sample.endDate
        let recordedZone = (sample.metadata?[HKMetadataKeyTimeZone] as? String).flatMap(TimeZone.init(identifier:))
        zone = recordedZone ?? .current
        zoneSupplied = recordedZone != nil
        manual = sample.metadata?[HKMetadataKeyWasUserEntered] as? Bool
        payload = try Self.readPayload(kind, sample)
    }

    static func readPayload(_ kind: AppleReadType, _ sample: HKSample) throws -> Payload {
        switch sample {
        case let quantity as HKQuantitySample:
            guard let value = kind.canonicalValue(quantity.quantity) else { throw AppleImportError.invalidSample }
            return .quantity(value)
        case let sleep as HKCategorySample:
            switch HKCategoryValueSleepAnalysis(rawValue: sleep.value) {
            case .inBed: return .sleep("in_bed")
            case .awake: return .sleep("awake")
            case .asleepCore: return .sleep("core")
            case .asleepDeep: return .sleep("deep")
            case .asleepREM: return .sleep("rem")
            case .asleepUnspecified: return .sleep("asleep")
            default: return .sleep("unknown")
            }
        case let workout as HKWorkout:
            let activeKcal = workout.statistics(for: HKQuantityType(.activeEnergyBurned))?
                .sumQuantity()?.doubleValue(for: .kilocalorie())
            let basalKcal = workout.statistics(for: HKQuantityType(.basalEnergyBurned))?
                .sumQuantity()?.doubleValue(for: .kilocalorie())
            let totalKcal: Double? = {
                if let activeKcal, let basalKcal, activeKcal.isFinite, basalKcal.isFinite {
                    return activeKcal + basalKcal
                }
                return Self.legacyTotalEnergyKcal(from: workout)
            }()
            let bpm = HKUnit.count().unitDivided(by: .minute())
            let hrStats = workout.statistics(for: HKQuantityType(.heartRate))
            let avgHR = hrStats?.averageQuantity()?.doubleValue(for: bpm)
            let maxHR = hrStats?.maximumQuantity()?.doubleValue(for: bpm)
            return .workout(
                activity: workout.workoutActivityType.rawValue,
                indoor: workout.metadata?[HKMetadataKeyIndoorWorkout] as? Bool ?? false,
                seconds: workout.duration,
                distance: workout.totalDistance?.doubleValue(for: .meter()),
                energy: activeKcal,
                totalEnergy: totalKcal,
                averageHeartRate: avgHR,
                maximumHeartRate: maxHR
            )
        default: throw AppleImportError.invalidSample
        }
    }

    @available(iOS, deprecated: 18.0)
    @available(macOS, deprecated: 15.0)
    private static func legacyTotalEnergyKcal(from workout: HKWorkout) -> Double? {
        workout.totalEnergyBurned?.doubleValue(for: .kilocalorie())
    }
}

extension AppleReadType {
    var valueKind: String? {
        switch self {
        case .heartRateVariabilitySDNN: "sdnn"
        case .heartRateVariabilityRMSSD: "rmssd"
        case .appleSleepingWristTemperature: "nightly_value"
        case .bloodPressureSystolic: "systolic"
        case .bloodPressureDiastolic: "diastolic"
        case .distanceWalkingRunning: "walking_running"
        case .distanceCycling, .cyclingPower, .cyclingSpeed: "cycling"
        case .distanceSwimming: "swimming"
        case .runningSpeed, .runningPower: "running"
        default: nil
        }
    }
}
