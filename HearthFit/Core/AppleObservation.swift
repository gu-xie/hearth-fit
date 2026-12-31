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

    enum Payload: Sendable {
        case quantity(Double)
        case sleep(String)
        case workout(activity: UInt, indoor: Bool, seconds: Double, distance: Double?, energy: Double?)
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
        zone = (sample.metadata?[HKMetadataKeyTimeZone] as? String).flatMap(TimeZone.init(identifier:)) ?? .current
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
            default: throw AppleImportError.invalidSample
            }
        case let workout as HKWorkout:
            let kcal = workout.statistics(for: HKQuantityType(.activeEnergyBurned))?.sumQuantity()?.doubleValue(for: .kilocalorie())
            return .workout(activity: workout.workoutActivityType.rawValue,
                            indoor: workout.metadata?[HKMetadataKeyIndoorWorkout] as? Bool ?? false, seconds: workout.duration,
                               distance: workout.totalDistance?.doubleValue(for: .meter()), energy: kcal)
        default: throw AppleImportError.invalidSample
        }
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
