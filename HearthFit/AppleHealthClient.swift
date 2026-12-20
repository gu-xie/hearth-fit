import Foundation
import HealthKit

@MainActor
final class AppleHealthClient: WorkoutHealthClient {
    private let store = HKHealthStore()
    private let type = HKObjectType.workoutType()
    private(set) var earliestReadDate: Date?

    var available: Bool { HKHealthStore.isHealthDataAvailable() }
    var canWrite: Bool { store.authorizationStatus(for: type) == .sharingAuthorized }

    func authorize(read: Bool, write: Bool) async throws {
        try await store.requestAuthorization(toShare: write ? [type] : [], read: read ? [type] : [])
    }

    func workouts() async throws -> [HealthWorkout] {
        // Replacing the complete snapshot also reflects deletions, corrections
        // and permission changes without retaining an on-disk HealthKit cache.
        if #available(iOS 27.0, *) {
            let bounds = try? await store.earliestAuthorizedSampleDate(for: [type])
            earliestReadDate = bounds?[type]
        }
        let dates = earliestReadDate.map {
            HKQuery.predicateForSamples(withStart: $0, end: nil, options: .strictStartDate)
        }
        let query = HKSampleQueryDescriptor(predicates: [.workout(dates)], sortDescriptors: [SortDescriptor(\.startDate, order: .reverse)])
        let samples = try await query.result(for: store)
        let bundle = HKSource.default().bundleIdentifier
        return samples.map { sample in
            let source = sample.sourceRevision.source
            let (title, activity) = sample.workoutActivityType.hearthActivity
            let calories = sample.statistics(for: HKQuantityType(.activeEnergyBurned))?.sumQuantity()
            return HealthWorkout(
                id: sample.uuid, title: title, activity: activity, source: source.name,
                startedAt: sample.startDate, endedAt: sample.endDate, duration: sample.duration,
                distanceMeters: sample.totalDistance?.doubleValue(for: .meter()),
                kilocalories: calories?.doubleValue(for: .kilocalorie()),
                fromHearthFit: source.bundleIdentifier == bundle
            )
        }
    }

    func save(_ workout: StrengthWorkout) async throws {
        // Recovery from an app exit after finishWorkout but before our local
        // acknowledgment. Restrict the lookup to this app's own samples.
        let match = NSCompoundPredicate(andPredicateWithSubpredicates: [
            HKQuery.predicateForObjects(from: .default()),
            HKQuery.predicateForObjects(withMetadataKey: HKMetadataKeySyncIdentifier, allowedValues: [workout.syncID])
        ])
        let existing = HKSampleQueryDescriptor(predicates: [.workout(match)], sortDescriptors: [], limit: 1)
        let alreadySaved = !(try await existing.result(for: store).isEmpty)
        #if DEBUG && targetEnvironment(simulator)
        let failAfterSave = ProcessInfo.processInfo.environment["HEARTH_TEST_FAIL_AFTER_HEALTH_SAVE"] == "1"
        #endif
        if alreadySaved {
            #if DEBUG && targetEnvironment(simulator)
            if failAfterSave { throw CocoaError(.fileWriteUnknown) }
            #endif
            return
        }

        let configuration = HKWorkoutConfiguration()
        configuration.activityType = .traditionalStrengthTraining
        configuration.locationType = .unknown
        let builder = HKWorkoutBuilder(healthStore: store, configuration: configuration, device: nil)
        do {
            try await builder.beginCollection(at: workout.start)
            try await builder.addMetadata([HKMetadataKeySyncIdentifier: workout.syncID, HKMetadataKeySyncVersion: 1])
            try await builder.endCollection(at: workout.end)
            guard try await builder.finishWorkout() != nil else {
                throw CocoaError(.fileWriteUnknown)
            }
        } catch {
            builder.discardWorkout()
            throw error
        }
        #if DEBUG && targetEnvironment(simulator)
        if failAfterSave { throw CocoaError(.fileWriteUnknown) }
        #endif
    }

    #if DEBUG && targetEnvironment(simulator)
    func nativeMatchSummary(for sessionIDs: [UUID]) async -> String? {
        guard !sessionIDs.isEmpty else { return "0" }
        var counts: [Int] = []
        for id in sessionIDs {
            let syncID = "app.hearthfit.ios.workout.\(id.uuidString)"
            let match = NSCompoundPredicate(andPredicateWithSubpredicates: [
                HKQuery.predicateForObjects(from: .default()),
                HKQuery.predicateForObjects(withMetadataKey: HKMetadataKeySyncIdentifier, allowedValues: [syncID])
            ])
            let descriptor = HKSampleQueryDescriptor(predicates: [.workout(match)], sortDescriptors: [])
            let matched = (try? await descriptor.result(for: store)) ?? []
            counts.append(matched.count)
        }
        return counts.map(String.init).joined(separator: ",")
    }
    #endif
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
        case .traditionalStrengthTraining: ("Strength training", .other)
        case .functionalStrengthTraining: ("Functional strength", .other)
        case .highIntensityIntervalTraining: ("High intensity intervals", .mixed)
        case .crossTraining: ("Cross training", .mixed)
        case .mixedCardio: ("Mixed cardio", .mixed)
        case .coreTraining: ("Core training", .other)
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
/// Used only with a UUID-scoped UI test store. No HealthKit calls or personal data.
@MainActor
final class FixtureHealthClient: WorkoutHealthClient {
    let available = true
    private(set) var canWrite = false
    private let run = UUID()
    private let ride = UUID()
    private let own = UUID()
    func authorize(read: Bool, write: Bool) async throws {
        canWrite = write
    }
    func workouts() async throws -> [HealthWorkout] {
        let date = Date.now.addingTimeInterval(-3600)
        let lastWeek = date.addingTimeInterval(-7 * 86400)
        let running = HealthWorkout(id: run, title: "Running", activity: .run, source: "Test Watch",
                                    startedAt: date.addingTimeInterval(-1800), endedAt: date,
                                    duration: 1800, distanceMeters: 5000, kilocalories: 320)
        return [
            running, running,
            HealthWorkout(id: ride, title: "Cycling", activity: .ride, source: "Test Bike",
                          startedAt: lastWeek.addingTimeInterval(-3600), endedAt: lastWeek,
                          duration: 3600, distanceMeters: 22000),
            HealthWorkout(id: own, title: "Strength training", activity: .other, source: "Hearth Fit",
                          startedAt: date.addingTimeInterval(-180), endedAt: date, duration: 180, fromHearthFit: true)
        ]
    }
    func save(_ workout: StrengthWorkout) async throws {}
}
#endif
