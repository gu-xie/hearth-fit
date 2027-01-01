import Foundation
import HealthKit

enum AppleReadType: String, Codable, CaseIterable, Sendable {
    case workout = "HKWorkoutType"
    case heartRate, activeEnergyBurned, workoutEffortScore, estimatedWorkoutEffortScore
    case sleepAnalysis, heartRateVariabilitySDNN, heartRateVariabilityRMSSD, restingHeartRate
    case respiratoryRate, oxygenSaturation, appleSleepingWristTemperature, bodyTemperature
    case vo2Max, stepCount, basalEnergyBurned, distanceWalkingRunning, distanceCycling
    case distanceSwimming, flightsClimbed, appleExerciseTime, heartRateRecoveryOneMinute
    case runningSpeed, cyclingSpeed, runningPower, cyclingPower, cyclingCadence
    case bodyMass, bodyFatPercentage, leanBodyMass, bloodPressureSystolic, bloodPressureDiastolic
    case route = "HKSeriesType.workoutRoute()"

    static var standard: [Self] {
        allCases.filter { $0 != .route && $0.sampleType != nil }
    }

    static var request: Set<HKObjectType> { Set(standard.compactMap(\.sampleType)) }

    static var foregroundRouteRequest: Set<HKObjectType> { [HKSeriesType.workoutRoute()] }

    /// Only look up history bounds for metrics used by Journal workout queries.
    static let workoutMetricTypes: [Self] = [
        .workout,
        .heartRate,
        .activeEnergyBurned,
        .basalEnergyBurned,
        .distanceWalkingRunning,
        .distanceCycling,
        .distanceSwimming,
        .cyclingCadence,
        .workoutEffortScore,
        .estimatedWorkoutEffortScore,
    ]

    static func workoutQueryTypes(includeMetrics: Bool) -> Set<HKObjectType> {
        guard includeMetrics else { return [HKObjectType.workoutType()] }
        return Set(workoutMetricTypes.compactMap(\.sampleType))
    }

    var sampleType: HKSampleType? {
        switch self {
        case .workout: return HKObjectType.workoutType()
        case .sleepAnalysis: return HKCategoryType(.sleepAnalysis)
        case .route: return HKSeriesType.workoutRoute()
        case .heartRateVariabilityRMSSD:
            #if compiler(>=6.4)
            if #available(iOS 27, macOS 27, *) { return HKQuantityType(.heartRateVariabilityRMSSD) }
            #endif
            return nil
        case .workoutEffortScore, .estimatedWorkoutEffortScore:
            if #available(iOS 18, macOS 15, *) {
                return HKQuantityType(self == .workoutEffortScore ? .workoutEffortScore : .estimatedWorkoutEffortScore)
            }
            return nil
        case .vo2Max: return HKQuantityType(.vo2Max)
        default:
            let suffix = rawValue.prefix(1).uppercased() + rawValue.dropFirst()
            return HKObjectType.quantityType(forIdentifier: .init(rawValue: "HKQuantityTypeIdentifier" + suffix))
        }
    }

    var unit: HKUnit? {
        switch self {
        case .workout, .sleepAnalysis, .route: return nil
        case .heartRate, .restingHeartRate, .heartRateRecoveryOneMinute, .respiratoryRate, .cyclingCadence:
            return .count().unitDivided(by: .minute())
        case .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD: return .secondUnit(with: .milli)
        case .activeEnergyBurned, .basalEnergyBurned: return .kilocalorie()
        case .workoutEffortScore, .estimatedWorkoutEffortScore:
            if #available(iOS 18, macOS 15, *) { return .appleEffortScore() }
            return nil
        case .oxygenSaturation, .bodyFatPercentage: return .percent()
        case .appleSleepingWristTemperature, .bodyTemperature: return .degreeCelsius()
        case .vo2Max: return HKUnit.literUnit(with: .milli).unitDivided(by: HKUnit.gramUnit(with: .kilo).unitMultiplied(by: .minute()))
        case .stepCount, .flightsClimbed: return .count()
        case .distanceWalkingRunning, .distanceCycling, .distanceSwimming: return .meter()
        case .appleExerciseTime: return .minute()
        case .runningSpeed, .cyclingSpeed: return .meter().unitDivided(by: .second())
        case .runningPower, .cyclingPower: return .watt()
        case .bodyMass, .leanBodyMass: return .gramUnit(with: .kilo)
        case .bloodPressureSystolic, .bloodPressureDiastolic: return .millimeterOfMercury()
        }
    }

    func canonicalValue(_ quantity: HKQuantity) -> Double? {
        guard let unit, quantity.is(compatibleWith: unit) else { return nil }
        let raw = quantity.doubleValue(for: unit)
        let value = self == .oxygenSaturation || self == .bodyFatPercentage ? raw * 100 : raw
        return value.isFinite ? value : nil
    }
}
