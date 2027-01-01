import Foundation
import HealthKit

protocol HealthAuthorizationRequesting: Sendable {
    func requestAuthorization(toShare typesToShare: Set<HKSampleType>, read typesToRead: Set<HKObjectType>) async throws
}

extension HKHealthStore: HealthAuthorizationRequesting {}

@MainActor
final class AppleHealthClient: WorkoutHealthClient {
    private let store = HKHealthStore()
    private let authorization: any HealthAuthorizationRequesting

    init(authorization: (any HealthAuthorizationRequesting)? = nil) {
        self.authorization = authorization ?? store
    }

    private let type = HKObjectType.workoutType()
    private let heartRate = HKQuantityType(.heartRate)
    private let activeEnergy = HKQuantityType(.activeEnergyBurned)
    private let basalEnergy = HKQuantityType(.basalEnergyBurned)
    private let distanceWalkingRunning = HKQuantityType(.distanceWalkingRunning)
    private let distanceCycling = HKQuantityType(.distanceCycling)
    private let distanceSwimming = HKQuantityType(.distanceSwimming)
    private let cyclingCadence = HKQuantityType(.cyclingCadence)
    private(set) var earliestReadDate: Date?

    var available: Bool { HKHealthStore.isHealthDataAvailable() }

    func workoutReadPrompt() async -> WorkoutReadPrompt {
        // Optional metrics have independent permissions. Only check Workouts.
        switch try? await store.statusForAuthorizationRequest(toShare: [], read: [type]) {
        case .shouldRequest: .needed
        case .unnecessary: .unnecessary
        default: .unknown
        }
    }

    func authorize(includeMetrics: Bool) async throws {
        // The metric preference limits workout queries. Routes require a separate foreground action.
        try await authorization.requestAuthorization(toShare: [], read: AppleReadType.request)
    }

    private func authorizedSampleBounds(
        includeMetrics: Bool
    ) async throws -> (bounds: [HKObjectType: Date], readMetrics: Bool) {
        #if compiler(>=6.4)
        if #available(iOS 27, macOS 27, *) {
            do {
                let bounds = try await store.earliestAuthorizedSampleDate(
                    for: AppleReadType.workoutQueryTypes(includeMetrics: includeMetrics)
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
        if #available(iOS 18, macOS 15, *), readMetrics, !samples.isEmpty {
            efforts = await Self.effortScores(in: store, bounds: bounds)
        }
        let bpm = HKUnit.count().unitDivided(by: .minute())
        var results: [HealthWorkout] = []
        results.reserveCapacity(samples.count)
        for sample in samples {
            let source = sample.sourceRevision.source
            let (title, activity) = sample.workoutActivityType.hearthActivity
            // Each metric can have its own Health history window. Never fill a
            // missing statistic with unrelated samples from the same time.
            func statistics(_ type: HKQuantityType) -> HKStatistics? {
                guard readMetrics, sample.startDate >= (bounds[type] ?? .distantPast) else { return nil }
                return sample.statistics(for: type)
            }
            let pulse = statistics(heartRate)
            let activeStatKcal = statistics(activeEnergy)?.sumQuantity()?.doubleValue(for: .kilocalorie())
            let basalStatKcal = statistics(basalEnergy)?.sumQuantity()?.doubleValue(for: .kilocalorie())
            let legacyTotalKcal = readMetrics ? Self.legacyTotalEnergyKcal(from: sample) : nil

            var resolvedCalories: ResolvedCalories?
            if readMetrics {
                resolvedCalories = CardioCaloriesResolver.resolveAppleHealth(
                    activity: activity,
                    workoutStart: sample.startDate,
                    workoutEnd: sample.endDate,
                    durationSeconds: sample.duration,
                    sourceBundleIdentifier: source.bundleIdentifier,
                    statisticsActiveKcal: activeStatKcal,
                    statisticsBasalKcal: basalStatKcal,
                    workoutTotalEnergyKcal: legacyTotalKcal
                )

                // If statistics produced no calories or an implausible active burn, check overlapping
                // active and basal energy samples in the workout window proportionally.
                if resolvedCalories == nil || resolvedCalories?.kind == .activePartial {
                    let activeIntervals = await Self.readEnergyIntervals(
                        in: store,
                        type: activeEnergy,
                        start: sample.startDate,
                        end: sample.endDate,
                        earliestBound: bounds[activeEnergy]
                    )
                    let basalIntervals = await Self.readEnergyIntervals(
                        in: store,
                        type: basalEnergy,
                        start: sample.startDate,
                        end: sample.endDate,
                        earliestBound: bounds[basalEnergy]
                    )
                    resolvedCalories = CardioCaloriesResolver.resolveAppleHealth(
                        activity: activity,
                        workoutStart: sample.startDate,
                        workoutEnd: sample.endDate,
                        durationSeconds: sample.duration,
                        sourceBundleIdentifier: source.bundleIdentifier,
                        statisticsActiveKcal: activeStatKcal,
                        statisticsBasalKcal: basalStatKcal,
                        workoutTotalEnergyKcal: legacyTotalKcal,
                        activeIntervalSamples: activeIntervals,
                        basalIntervalSamples: basalIntervals
                    )
                }
            }

            let resolvedSource = WorkoutSourceName.resolve(
                identifier: source.bundleIdentifier,
                hkSourceName: source.name,
                deviceName: sample.device?.name,
                deviceModel: sample.device?.model,
                productType: sample.sourceRevision.productType
            )
            let elevationMeters = (sample.metadata?[HKMetadataKeyElevationAscended] as? HKQuantity)?
                .doubleValue(for: .meter())

            var imported = HealthWorkout(
                id: sample.uuid,
                title: title,
                activity: activity,
                source: resolvedSource,
                rawSource: source.bundleIdentifier,
                startedAt: sample.startDate,
                endedAt: sample.endDate,
                duration: sample.duration,
                distanceMeters: sample.totalDistance?.doubleValue(for: .meter()),
                kilocalories: resolvedCalories?.kilocalories,
                caloriesKind: resolvedCalories?.kind,
                caloriesLabel: resolvedCalories?.label,
                indoor: sample.metadata?[HKMetadataKeyIndoorWorkout] as? Bool,
                fromHearthFit: source.bundleIdentifier == bundle,
                averageHeartRate: pulse?.averageQuantity()?.doubleValue(for: bpm),
                maximumHeartRate: pulse?.maximumQuantity()?.doubleValue(for: bpm),
                effortScore: efforts[sample.uuid],
                elevationGainMeters: elevationMeters
            )
            if readMetrics {
                imported.autoRating = WorkoutAutoRater.rate(workout: imported)
            }
            results.append(imported)
        }
        return results
    }

    // Only read previously authorized routes, and only when opening an import.
    func reportRoute(for workout: HealthWorkout) async -> RouteAvailability {
        guard let sample = await Self.fetchWorkout(uuid: workout.id, in: store) else { return .unavailable }
        let linked = HKQuery.predicateForObjects(from: sample)
        let query = HKSampleQueryDescriptor(predicates: [.workoutRoute(linked)], sortDescriptors: [])
        do {
            var points = [RouteCoordinatePoint]()
            for route in try await query.result(for: store) {
                for try await location in HKWorkoutRouteQueryDescriptor(route).results(for: store) {
                    try Task.checkCancellation()
                    points.append(.init(offsetSeconds: location.timestamp.timeIntervalSince(sample.startDate),
                                        latitude: location.coordinate.latitude, longitude: location.coordinate.longitude,
                                        altitudeMeters: nil))
                }
            }
            // HealthKit does not distinguish unreadable routes from absent routes.
            return points.count > 1 ? .available(points.sorted { $0.offsetSeconds < $1.offsetSeconds }) : .requiresForegroundConsent
        } catch { return .requiresForegroundConsent }
    }

    func cardioDetailSamples(for workout: HealthWorkout, includeMetrics: Bool) async throws -> CardioWorkoutSamples {
        let (bounds, readMetrics) = try await authorizedSampleBounds(includeMetrics: includeMetrics)
        let workoutStart = workout.startedAt
        let workoutEnd = workout.endedAt
        guard workoutStart < workoutEnd else { return CardioWorkoutSamples() }

        let distanceType: HKQuantityType = switch workout.activity {
        case .ride: distanceCycling
        case .swim: distanceSwimming
        default: distanceWalkingRunning
        }

        let distanceSamples = await Self.readDistanceIntervals(
            in: store,
            type: distanceType,
            start: workoutStart,
            end: workoutEnd,
            earliestBound: bounds[distanceType]
        )

        var hrSamples: [HeartRateSample] = []
        var activeSamples: [EnergyIntervalSample] = []
        var basalSamples: [EnergyIntervalSample] = []
        var cadenceSamples: [CadenceSample] = []

        if readMetrics {
            hrSamples = await Self.readHeartRateSamples(
                in: store,
                type: heartRate,
                start: workoutStart,
                end: workoutEnd,
                earliestBound: bounds[heartRate]
            )
            activeSamples = await Self.readEnergyIntervals(
                in: store,
                type: activeEnergy,
                start: workoutStart,
                end: workoutEnd,
                earliestBound: bounds[activeEnergy]
            )
            basalSamples = await Self.readEnergyIntervals(
                in: store,
                type: basalEnergy,
                start: workoutStart,
                end: workoutEnd,
                earliestBound: bounds[basalEnergy]
            )
            if workout.activity == .ride {
                cadenceSamples = await Self.readCadenceSamples(
                    in: store,
                    type: cyclingCadence,
                    unit: .revolutionsPerMinute,
                    start: workoutStart,
                    end: workoutEnd,
                    earliestBound: bounds[cyclingCadence]
                )
            }
        }

        // Look up the workout's HKSource/device metadata and statistics without ever touching routes.
        var activeTotalKcal: Double?
        var totalKcal: Double?
        var deviceName: String?
        var deviceModel: String?
        var productType: String?
        var hkSourceName: String?

        if let hkWorkout = await Self.fetchWorkout(uuid: workout.id, in: store) {
            deviceName = hkWorkout.device?.name
            deviceModel = hkWorkout.device?.model
            productType = hkWorkout.sourceRevision.productType
            hkSourceName = hkWorkout.sourceRevision.source.name
            if readMetrics {
                let statActive = hkWorkout.startDate >= (bounds[activeEnergy] ?? .distantPast)
                    ? hkWorkout.statistics(for: activeEnergy)?.sumQuantity()?.doubleValue(for: .kilocalorie())
                    : nil
                let statBasal = hkWorkout.startDate >= (bounds[basalEnergy] ?? .distantPast)
                    ? hkWorkout.statistics(for: basalEnergy)?.sumQuantity()?.doubleValue(for: .kilocalorie())
                    : nil
                let legacyTotal = Self.legacyTotalEnergyKcal(from: hkWorkout)
                activeTotalKcal = statActive
                let resolved = CardioCaloriesResolver.resolveAppleHealth(
                    activity: workout.activity,
                    workoutStart: workoutStart,
                    workoutEnd: workoutEnd,
                    durationSeconds: workout.duration,
                    sourceBundleIdentifier: hkWorkout.sourceRevision.source.bundleIdentifier,
                    statisticsActiveKcal: statActive,
                    statisticsBasalKcal: statBasal,
                    workoutTotalEnergyKcal: legacyTotal,
                    activeIntervalSamples: activeSamples,
                    basalIntervalSamples: basalSamples
                )
                if resolved?.kind == .total {
                    totalKcal = resolved?.kilocalories
                }
            }
        }

        return CardioWorkoutSamples(
            heartRateSamples: hrSamples,
            distanceSamples: distanceSamples,
            activeEnergySamples: activeSamples,
            totalEnergySamples: [],
            basalEnergySamples: basalSamples,
            activeCaloriesTotalKcal: activeTotalKcal,
            totalCaloriesTotalKcal: totalKcal,
            elevationSamples: [],
            cadenceSamples: cadenceSamples,
            routeAvailability: .unavailable,
            sourceDeviceName: deviceName,
            sourceDeviceModel: deviceModel,
            sourceProductType: productType,
            hkSourceName: hkSourceName
        )
    }

    @available(iOS, deprecated: 18.0)
    private nonisolated static func legacyTotalEnergyKcal(from workout: HKWorkout) -> Double? {
        workout.totalEnergyBurned?.doubleValue(for: .kilocalorie())
    }

    private nonisolated static func fetchWorkout(uuid: UUID, in store: HKHealthStore) async -> HKWorkout? {
        let predicate = HKQuery.predicateForObject(with: uuid)
        let query = HKSampleQueryDescriptor(predicates: [.workout(predicate)], sortDescriptors: [])
        return try? await query.result(for: store).first
    }

    private nonisolated static func readHeartRateSamples(
        in store: HKHealthStore,
        type: HKQuantityType,
        start: Date,
        end: Date,
        earliestBound: Date?
    ) async -> [HeartRateSample] {
        guard start >= (earliestBound ?? .distantPast) else { return [] }
        let predicate = HKQuery.predicateForSamples(withStart: start, end: end, options: [])
        let query = HKSampleQueryDescriptor(
            predicates: [.quantitySample(type: type, predicate: predicate)],
            sortDescriptors: [SortDescriptor(\.startDate, order: .forward)]
        )
        guard let samples = try? await query.result(for: store) else { return [] }
        let bpm = HKUnit.count().unitDivided(by: .minute())
        return samples.map { HeartRateSample(timestamp: $0.startDate, bpm: $0.quantity.doubleValue(for: bpm)) }
    }

    private nonisolated static func readDistanceIntervals(
        in store: HKHealthStore,
        type: HKQuantityType,
        start: Date,
        end: Date,
        earliestBound: Date?
    ) async -> [DistanceIntervalSample] {
        guard start >= (earliestBound ?? .distantPast) else { return [] }
        let predicate = HKQuery.predicateForSamples(withStart: start, end: end, options: [])
        let query = HKSampleQueryDescriptor(
            predicates: [.quantitySample(type: type, predicate: predicate)],
            sortDescriptors: [SortDescriptor(\.startDate, order: .forward)]
        )
        guard let samples = try? await query.result(for: store) else { return [] }
        return samples.map {
            DistanceIntervalSample(
                start: $0.startDate,
                end: $0.endDate,
                meters: $0.quantity.doubleValue(for: .meter()),
                sourceIdentifier: $0.sourceRevision.source.bundleIdentifier
            )
        }
    }

    private nonisolated static func readEnergyIntervals(
        in store: HKHealthStore,
        type: HKQuantityType,
        start: Date,
        end: Date,
        earliestBound: Date?
    ) async -> [EnergyIntervalSample] {
        guard start >= (earliestBound ?? .distantPast) else { return [] }
        let predicate = HKQuery.predicateForSamples(withStart: start, end: end, options: [])
        let query = HKSampleQueryDescriptor(
            predicates: [.quantitySample(type: type, predicate: predicate)],
            sortDescriptors: [SortDescriptor(\.startDate, order: .forward)]
        )
        guard let samples = try? await query.result(for: store) else { return [] }
        return samples.map {
            EnergyIntervalSample(
                start: $0.startDate,
                end: $0.endDate,
                kilocalories: $0.quantity.doubleValue(for: .kilocalorie()),
                sourceIdentifier: $0.sourceRevision.source.bundleIdentifier
            )
        }
    }

    private nonisolated static func readCadenceSamples(
        in store: HKHealthStore,
        type: HKQuantityType,
        unit: CadenceUnit,
        start: Date,
        end: Date,
        earliestBound: Date?
    ) async -> [CadenceSample] {
        guard start >= (earliestBound ?? .distantPast) else { return [] }
        let predicate = HKQuery.predicateForSamples(withStart: start, end: end, options: [])
        let query = HKSampleQueryDescriptor(
            predicates: [.quantitySample(type: type, predicate: predicate)],
            sortDescriptors: [SortDescriptor(\.startDate, order: .forward)]
        )
        guard let samples = try? await query.result(for: store) else { return [] }
        let hkUnit = HKUnit.count().unitDivided(by: .minute())
        return samples.map {
            CadenceSample(
                timestamp: $0.startDate,
                value: $0.quantity.doubleValue(for: hkUnit),
                unit: unit,
                sourceIdentifier: $0.sourceRevision.source.bundleIdentifier
            )
        }
    }

    @available(iOS 18, macOS 15, *)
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
