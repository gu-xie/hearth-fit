import Foundation
import HealthKit

@MainActor
final class AppleHealthClient: WorkoutHealthClient {
    private let store = HKHealthStore()
    private let type = HKObjectType.workoutType()
    private let heartRate = HKQuantityType(.heartRate)
    private let activeEnergy = HKQuantityType(.activeEnergyBurned)
    private(set) var earliestReadDate: Date?

    var available: Bool { HKHealthStore.isHealthDataAvailable() }

    private func readTypes(includeMetrics: Bool) -> Set<HKObjectType> {
        guard includeMetrics else { return [type] }
        var types: Set<HKObjectType> = [type, heartRate, activeEnergy]
        if #available(iOS 18, *) {
            types.insert(HKQuantityType(.workoutEffortScore))
            types.insert(HKQuantityType(.estimatedWorkoutEffortScore))
        }
        return types
    }

    func workoutReadPrompt() async -> WorkoutReadPrompt {
        // Optional metrics have independent permissions. Only check Workouts.
        switch try? await store.statusForAuthorizationRequest(toShare: [], read: [type]) {
        case .shouldRequest: .needed
        case .unnecessary: .unnecessary
        default: .unknown
        }
    }

    func authorize(includeMetrics: Bool) async throws {
        try await store.requestAuthorization(toShare: [], read: readTypes(includeMetrics: includeMetrics))
    }

    private func authorizedSampleBounds(
        includeMetrics: Bool
    ) async throws -> (bounds: [HKObjectType: Date], readMetrics: Bool) {
        #if compiler(>=6.4)
        if #available(iOS 27, *) {
            do {
                let bounds = try await store.earliestAuthorizedSampleDate(
                    for: readTypes(includeMetrics: includeMetrics)
                )
                return (bounds, includeMetrics)
            } catch {
                // Optional metrics must never block a permitted workout read.
                // Keep the workout window even when a metric lookup fails.
                guard includeMetrics else { throw error }
                let bounds = try await store.earliestAuthorizedSampleDate(for: [type])
                return (bounds, false)
            }
        }
        #endif
        return ([:], includeMetrics)
    }

    func workouts(includeMetrics: Bool) async throws -> [HealthWorkout] {
        // Fetch a fresh snapshot so deleted workouts and changes to read access
        // are reflected without keeping a second copy of Health data on disk.
        let (bounds, readMetrics) = try await authorizedSampleBounds(includeMetrics: includeMetrics)
        earliestReadDate = bounds[type]
        let dates = earliestReadDate.map {
            HKQuery.predicateForSamples(withStart: $0, end: nil, options: .strictStartDate)
        }
        let query = HKSampleQueryDescriptor(
            predicates: [.workout(dates)], sortDescriptors: [SortDescriptor(\.startDate, order: .reverse)]
        )
        let samples = try await query.result(for: store)
        let bundle = HKSource.default().bundleIdentifier
        var efforts: [UUID: Double] = [:]
        if #available(iOS 18, *), readMetrics, !samples.isEmpty {
            efforts = await Self.effortScores(in: store, bounds: bounds)
        }
        let bpm = HKUnit.count().unitDivided(by: .minute())
        return samples.map { sample in
            let source = sample.sourceRevision.source
            let (title, activity) = sample.workoutActivityType.hearthActivity
            // Each metric can have its own Health history window. Never fill a
            // missing statistic with unrelated samples from the same time.
            func statistics(_ type: HKQuantityType) -> HKStatistics? {
                guard readMetrics, sample.startDate >= (bounds[type] ?? .distantPast) else { return nil }
                return sample.statistics(for: type)
            }
            let pulse = statistics(heartRate)
            let calories = statistics(activeEnergy)?.sumQuantity()
            return HealthWorkout(
                id: sample.uuid, title: title, activity: activity, source: source.name,
                startedAt: sample.startDate, endedAt: sample.endDate, duration: sample.duration,
                distanceMeters: sample.totalDistance?.doubleValue(for: .meter()),
                kilocalories: calories?.doubleValue(for: .kilocalorie()),
                fromHearthFit: source.bundleIdentifier == bundle,
                averageHeartRate: pulse?.averageQuantity()?.doubleValue(for: bpm),
                maximumHeartRate: pulse?.maximumQuantity()?.doubleValue(for: bpm),
                effortScore: efforts[sample.uuid]
            )
        }
    }

    @available(iOS 18, *)
    private nonisolated static func effortScores(
        in store: HKHealthStore, bounds: [HKObjectType: Date]
    ) async -> [UUID: Double] {
        // Construct and run this non-Sendable query off the main actor.
        let dates = bounds[HKObjectType.workoutType()].map {
            HKQuery.predicateForSamples(withStart: $0, end: nil, options: .strictStartDate)
        }
        // A single query covers the whole history. Skip individual segments of
        // multisport workouts and let HealthKit choose the most relevant score.
        let query = HKWorkoutEffortRelationshipQueryDescriptor(predicate: dates, anchor: nil, option: .mostRelevant)
        guard let result = try? await query.result(for: store) else { return [:] }
        var scores: [UUID: Double] = [:]
        for link in result.relationships where link.activity == nil {
            guard let sample = link.samples?.first as? HKQuantitySample,
                  sample.startDate >= (bounds[sample.quantityType] ?? .distantPast),
                  sample.quantity.is(compatibleWith: .appleEffortScore()) else { continue }
            let score = sample.quantity.doubleValue(for: .appleEffortScore())
            if (1...10).contains(score) { scores[link.workout.uuid] = score }
        }
        return scores
    }
}

private extension HKWorkoutActivityType {
    var hearthActivity: (String, HealthWorkout.Activity) {
        switch self {
        case .running: ("Running", .run)
        case .walking: ("Walking", .walk)
        case .hiking: ("Hiking", .legs)
        case .cycling: ("Cycling", .ride)
        case .swimming: ("Swimming", .swim)
        case .rowing: ("Rowing", .row)
        case .stairClimbing, .stairs: ("Stair climbing", .legs)
        case .stepTraining: ("Step training", .legs)
        case .elliptical: ("Elliptical", .legs)
        case .jumpRope: ("Jump rope", .legs)
        case .handCycling: ("Hand cycling", .upper)
        case .wheelchairWalkPace: ("Wheelchair walk pace", .upper)
        case .wheelchairRunPace: ("Wheelchair run pace", .upper)
        case .traditionalStrengthTraining: ("Strength training", .strength)
        case .functionalStrengthTraining: ("Functional strength", .strength)
        case .highIntensityIntervalTraining: ("High intensity intervals", .mixed)
        case .crossTraining: ("Cross training", .mixed)
        case .mixedCardio: ("Mixed cardio", .mixed)
        case .coreTraining: ("Core training", .core)
        case .yoga: ("Yoga", .other)
        case .pilates: ("Pilates", .other)
        case .flexibility: ("Flexibility", .other)
        case .barre: ("Barre", .other)
        case .cardioDance: ("Cardio dance", .mixed)
        case .socialDance: ("Social dance", .walk)
        case .cooldown: ("Cooldown", .other)
        case .preparationAndRecovery: ("Preparation and recovery", .other)
        case .mindAndBody: ("Mind and body", .other)
        case .boxing: ("Boxing", .mixed)
        case .kickboxing: ("Kickboxing", .mixed)
        case .martialArts: ("Martial arts", .mixed)
        case .climbing: ("Climbing", .mixed)
        case .crossCountrySkiing: ("Cross-country skiing", .mixed)
        case .downhillSkiing: ("Downhill skiing", .legs)
        case .snowboarding: ("Snowboarding", .legs)
        case .snowSports: ("Snow sports", .legs)
        case .skatingSports: ("Skating", .legs)
        case .paddleSports: ("Paddling", .upper)
        case .swimBikeRun: ("Multisport", .mixed)
        case .tennis: ("Tennis", .mixed)
        case .pickleball: ("Pickleball", .mixed)
        case .tableTennis: ("Table tennis", .other)
        case .badminton: ("Badminton", .mixed)
        case .basketball: ("Basketball", .mixed)
        case .soccer: ("Soccer", .mixed)
        case .golf: ("Golf", .other)
        case .baseball: ("Baseball", .other)
        case .softball: ("Softball", .other)
        case .volleyball: ("Volleyball", .mixed)
        case .hockey: ("Hockey", .mixed)
        case .americanFootball: ("American football", .mixed)
        case .australianFootball: ("Australian football", .mixed)
        case .archery: ("Archery", .other)
        case .bowling: ("Bowling", .other)
        case .cricket: ("Cricket", .other)
        case .curling: ("Curling", .other)
        case .discSports: ("Disc sports", .other)
        case .equestrianSports: ("Equestrian sports", .other)
        case .fencing: ("Fencing", .mixed)
        case .fishing: ("Fishing", .other)
        case .fitnessGaming: ("Fitness gaming", .other)
        case .gymnastics: ("Gymnastics", .mixed)
        case .handball: ("Handball", .mixed)
        case .hunting: ("Hunting", .other)
        case .lacrosse: ("Lacrosse", .mixed)
        case .play: ("Play", .other)
        case .racquetball: ("Racquetball", .mixed)
        case .rugby: ("Rugby", .mixed)
        case .sailing: ("Sailing", .other)
        case .squash: ("Squash", .mixed)
        case .surfingSports: ("Surfing", .mixed)
        case .taiChi: ("Tai chi", .other)
        case .trackAndField: ("Track and field", .mixed)
        case .transition: ("Transition", .other)
        case .underwaterDiving: ("Diving", .other)
        case .waterFitness: ("Water fitness", .mixed)
        case .waterPolo: ("Water polo", .mixed)
        case .waterSports: ("Water sports", .other)
        case .wrestling: ("Wrestling", .mixed)
        default: ("Workout", .other)
        }
    }
}

#if DEBUG
/// Used only with a UUID-scoped UI test store. Keep sample IDs stable across
/// relaunches so a local review can be matched to the same synthetic workout.
@MainActor
final class FixtureHealthClient: WorkoutHealthClient {
    let available = true
    private let strength = UUID(uuidString: "00000000-0000-4000-8000-000000000001")!
    private let run = UUID(uuidString: "00000000-0000-4000-8000-000000000002")!
    private let ride = UUID(uuidString: "00000000-0000-4000-8000-000000000003")!
    private let own = UUID(uuidString: "00000000-0000-4000-8000-000000000004")!
    private let now = Date.now
    private let strengthType: HKWorkoutActivityType

    init(strengthType: HKWorkoutActivityType = .traditionalStrengthTraining) {
        self.strengthType = strengthType
    }

    func workoutReadPrompt() async -> WorkoutReadPrompt { .unnecessary }
    func authorize(includeMetrics: Bool) async throws {}

    func workouts(includeMetrics: Bool) async throws -> [HealthWorkout] {
        let recent = now.addingTimeInterval(-1200)
        let date = now.addingTimeInterval(-7200)
        let lastWeek = date.addingTimeInterval(-7 * 86400)
        let (title, activity) = strengthType.hearthActivity
        let running = HealthWorkout(id: run, title: "Running", activity: .run, source: "Test Watch",
                                    startedAt: date.addingTimeInterval(-1800), endedAt: date,
                                    duration: 1800, distanceMeters: 5000, kilocalories: includeMetrics ? 320 : nil)
        return [
            HealthWorkout(id: strength, title: title, activity: activity, source: "Test Watch",
                          startedAt: recent.addingTimeInterval(-2700), endedAt: recent, duration: 2700,
                          kilocalories: includeMetrics ? 285 : nil, averageHeartRate: includeMetrics ? 132 : nil,
                          maximumHeartRate: includeMetrics ? 165 : nil, effortScore: includeMetrics ? 7 : nil),
            running, running,
            HealthWorkout(id: ride, title: "Cycling", activity: .ride, source: "Test Bike",
                          startedAt: lastWeek.addingTimeInterval(-3600), endedAt: lastWeek,
                          duration: 3600, distanceMeters: 22000),
            HealthWorkout(id: own, title: "Strength training", activity: .strength, source: "Hearth Fit",
                          startedAt: date.addingTimeInterval(-180), endedAt: date, duration: 180, fromHearthFit: true)
        ]
    }
}
#endif
