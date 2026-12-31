import Foundation
import Testing
@testable import HearthFitCore

@Suite("Cardio Workout Backfill & User-Edit Preservation (#87 follow-up)")
struct CardioWorkoutBackfillTests {
    // Synthetic Dec 31 50-min 2.01 mi Fitbit run fixture (3:39 PM - 4:29 PM CT = 21:39Z - 22:29Z).
    private static let runStart = Date(timeIntervalSince1970: 1_798_753_140)
    private static let runEnd = Date(timeIntervalSince1970: 1_798_756_140)
    private static let runDistanceMeters = 2.01 * 1609.344

    private static func makeLegacyFitbitRunFixture(
        id: UUID = UUID(uuidString: "87000000-0000-4000-8000-000000000031")!,
        title: String = "Running",
        activity: HealthWorkout.Activity = .run,
        kilocalories: Double? = 40.0,
        review: WorkoutReview? = nil
    ) -> HealthWorkout {
        HealthWorkout(
            id: id,
            title: title,
            activity: activity,
            source: "com.fitbit.FitbitMobile",
            rawSource: "com.fitbit.FitbitMobile",
            startedAt: runStart,
            endedAt: runEnd,
            duration: 3000,
            distanceMeters: runDistanceMeters,
            kilocalories: kilocalories,
            caloriesKind: nil,
            caloriesLabel: nil,
            averageHeartRate: 152,
            maximumHeartRate: 174,
            heartRateZones: nil,
            review: review
        )
    }

    private static func makeSyntheticFitbitSamples() -> CardioWorkoutSamples {
        // 50 minutes of synthetic HR samples across Z2-Z4 (every 60s).
        let bpms: [Double] = [
            122, 128, 134, 138, 142, 145, 148, 150, 152, 154,
            155, 156, 157, 158, 160, 161, 162, 163, 164, 165,
            166, 167, 168, 169, 170, 171, 172, 173, 174, 172,
            170, 168, 166, 164, 162, 160, 158, 156, 155, 154,
            152, 150, 148, 146, 144, 142, 140, 138, 135, 132,
        ]
        let hrSamples = bpms.enumerated().map { idx, bpm in
            HeartRateSample(timestamp: runStart.addingTimeInterval(Double(idx) * 60.0), bpm: bpm)
        }
        return CardioWorkoutSamples(
            heartRateSamples: hrSamples,
            activeEnergySamples: [
                EnergyIntervalSample(
                    start: runStart.addingTimeInterval(600),
                    end: runStart.addingTimeInterval(900),
                    kilocalories: 40.0,
                    sourceIdentifier: "com.fitbit.FitbitMobile"
                ),
            ],
            totalEnergySamples: [
                EnergyIntervalSample(
                    start: runStart,
                    end: runEnd,
                    kilocalories: 615.0,
                    sourceIdentifier: "com.fitbit.FitbitMobile"
                ),
            ]
        )
    }

    @Test("Stored Dec 31 50-min 2.01 mi Fitbit run imported with 40 kcal backfills to ~615 kcal Total, Fitbit source, and HR zones while user-edited fields survive")
    func storedFitbitRunBackfillPreservesUserEdits() throws {
        // Encode and decode as a stored JSON fixture to prove full persistence round-trip.
        var review = WorkoutReview()
        review.effort = 8
        review.notes = "Felt strong on the back half"
        let storedFixture = Self.makeLegacyFitbitRunFixture(
            title: "New Year's Eve Tempo Run",
            review: review
        )
        let encoded = try JSONEncoder().encode(storedFixture)
        let decodedStored = try JSONDecoder().decode(HealthWorkout.self, from: encoded)
        #expect(decodedStored.kilocalories == 40.0)
        #expect(decodedStored.source == "com.fitbit.FitbitMobile")
        #expect(decodedStored.caloriesKind == nil)
        #expect(decodedStored.heartRateZones == nil)

        let userEdits = ImportedWorkoutUserEdits(
            editedFields: [.title, .rating, .notes],
            title: "New Year's Eve Tempo Run",
            review: review
        )
        let maxHR = ResolvedMaxHeartRate.resolve(ageYears: 30) // 190 bpm

        let backfilled = CardioWorkoutBackfill.backfillWorkout(
            stored: decodedStored,
            samples: Self.makeSyntheticFitbitSamples(),
            userEdits: userEdits,
            maxHeartRate: maxHR,
            includeMetrics: true
        )

        // Calories recomputed from 40 -> ~615 labeled Total.
        #expect(backfilled.caloriesKind == .total)
        #expect(backfilled.caloriesLabel == "Total calories")
        #expect(abs((backfilled.kilocalories ?? 0) - 615.0) <= 615.0 * 0.05)

        // Source resolved from package ID -> human name, preserving rawSource.
        #expect(backfilled.source == "Fitbit")
        #expect(backfilled.rawSource == "com.fitbit.FitbitMobile")

        // HR zones 1-5 recomputed.
        let zones = try #require(backfilled.heartRateZones)
        #expect(zones.count == 5)
        let totalZoneSeconds = zones.reduce(0.0) { $0 + $1.durationSeconds }
        #expect(totalZoneSeconds > 2000.0)

        // User-edited title, rating, and notes survived untouched.
        #expect(backfilled.title == "New Year's Eve Tempo Run")
        #expect(backfilled.review?.effort == 8)
        #expect(backfilled.review?.notes == "Felt strong on the back half")

        // Direct idempotency: running backfill again produces identical output.
        let secondPass = CardioWorkoutBackfill.backfillWorkout(
            stored: backfilled,
            samples: Self.makeSyntheticFitbitSamples(),
            userEdits: userEdits,
            maxHeartRate: maxHR,
            includeMetrics: true
        )
        #expect(secondPass == backfilled)
    }

    @Test("Manually edited calories and activity type are never overwritten by backfill, while source and HR zones still recompute")
    func manualCaloriesAndTypeSurviveBackfill() throws {
        let storedFixture = Self.makeLegacyFitbitRunFixture(
            title: "Custom Trail Session",
            activity: .walk,
            kilocalories: 540.0
        )
        let userEdits = ImportedWorkoutUserEdits(
            editedFields: [.title, .activity, .calories],
            title: "Custom Trail Session",
            activity: .walk,
            kilocalories: 540.0,
            caloriesKind: .active,
            caloriesLabel: "Manual calories"
        )

        let backfilled = CardioWorkoutBackfill.backfillWorkout(
            stored: storedFixture,
            refreshed: Self.makeLegacyFitbitRunFixture(title: "Running", activity: .run, kilocalories: 615.0),
            samples: Self.makeSyntheticFitbitSamples(),
            userEdits: userEdits,
            includeMetrics: true
        )

        #expect(backfilled.title == "Custom Trail Session")
        #expect(backfilled.activity == .walk)
        #expect(backfilled.kilocalories == 540.0)
        #expect(backfilled.caloriesKind == .active)
        #expect(backfilled.caloriesLabel == "Manual calories")
        // Non-edited derived fields still recompute.
        #expect(backfilled.source == "Fitbit")
        #expect((backfilled.heartRateZones?.count ?? 0) == 5)
    }

    @MainActor
    @Test("HealthSync automatically runs one-time backfill on next sync, persists version marker, preserves edits, and is idempotent")
    func healthSyncOneTimeAutomaticBackfillAndIdempotency() async throws {
        let dir = FileManager.default.temporaryDirectory
            .appending(path: "hearth-backfill-test-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let logFile = LocalLog(url: dir.appending(path: "log.json"))

        let workoutID = UUID(uuidString: "87000000-0000-4000-8000-000000000099")!
        let legacyRun = Self.makeLegacyFitbitRunFixture(id: workoutID, kilocalories: 40.0)
        let samples = Self.makeSyntheticFitbitSamples()

        @MainActor
        final class SyntheticBackfillClient: WorkoutHealthClient {
            let available = true
            var snapshot: [HealthWorkout]
            let detailSamples: CardioWorkoutSamples
            var detailCallCount = 0

            init(snapshot: [HealthWorkout], detailSamples: CardioWorkoutSamples) {
                self.snapshot = snapshot
                self.detailSamples = detailSamples
            }

            func workoutReadPrompt() async -> WorkoutReadPrompt { .unnecessary }
            func authorize(includeMetrics: Bool) async throws {}
            func workouts(includeMetrics: Bool) async throws -> [HealthWorkout] { snapshot }
            func cardioDetailSamples(for workout: HealthWorkout, includeMetrics: Bool) async throws -> CardioWorkoutSamples {
                detailCallCount += 1
                return detailSamples
            }
        }

        let client = SyntheticBackfillClient(snapshot: [legacyRun], detailSamples: samples)
        let store = WorkoutStore(file: logFile, healthClient: client)

        // Enable Health import + metrics with NO backfill version marker yet (simulating pre-#87 state).
        #expect(store.save { log in
            log.health = HealthSettings(
                importWorkouts: true,
                useForRecovery: true,
                includeMetrics: true,
                cardioBackfillVersion: nil
            )
        })
        store.health.seedStoredWorkouts([legacyRun])

        // Save a user review (rating + notes) AND a user-edited title before the backfill sync runs.
        var review = WorkoutReview()
        review.effort = 9
        review.notes = "Threshold intervals on river trail"
        #expect(store.health.reviewWorkout(workoutID, review: review, in: store))
        #expect(store.health.editWorkout(
            workoutID,
            edits: ImportedWorkoutUserEdits(
                editedFields: [.title],
                title: "River Trail 50m Run"
            ),
            in: store
        ))

        // First sync runs one-time backfill automatically without manual re-import.
        await store.health.refresh(in: store)

        #expect(store.log.health?.cardioBackfillVersion == CardioWorkoutBackfill.currentVersion)
        #expect(client.detailCallCount == 1)

        let updated = try #require(store.health.workouts.first(where: { $0.id == workoutID }))
        #expect(updated.source == "Fitbit")
        #expect(updated.caloriesKind == .total)
        #expect(updated.caloriesLabel == "Total calories")
        #expect(abs((updated.kilocalories ?? 0) - 615.0) <= 615.0 * 0.05)
        #expect((updated.heartRateZones?.count ?? 0) == 5)
        // User edits survived!
        #expect(updated.title == "River Trail 50m Run")
        #expect(updated.review?.effort == 9)
        #expect(updated.review?.notes == "Threshold intervals on river trail")

        // Second sync is idempotent: version marker prevents re-running migration sample reads.
        client.snapshot = [updated]
        await store.health.refresh(in: store)
        #expect(client.detailCallCount == 1)
        let afterSecondSync = try #require(store.health.workouts.first(where: { $0.id == workoutID }))
        #expect(afterSecondSync == updated)
    }

    @Test("AppleCursor prepares one-time cardio backfill anchor reset and is idempotent once stamped")
    func appleCursorOneTimeBackfillIdempotency() throws {
        let now = Date(timeIntervalSince1970: 1_798_756_140)
        var cursor = AppleCursor.start(now: now, bound: nil, previous: nil)
        cursor.anchor = Data([0x01, 0x02, 0x03])

        // Non-cardio types do not reset.
        let resetSleep = cursor.prepareOneTimeCardioBackfill(for: .sleepAnalysis)
        #expect(!resetSleep)
        #expect(cursor.anchor == Data([0x01, 0x02, 0x03]))

        // First run for workout resets anchor once.
        let resetWorkout = cursor.prepareOneTimeCardioBackfill(for: .workout)
        #expect(resetWorkout)
        #expect(cursor.anchor == nil)
        #expect(cursor.recount == true)

        // Marking complete stamps version marker; subsequent syncs keep anchor intact.
        cursor.anchor = Data([0x04, 0x05])
        cursor.markCardioBackfillComplete(for: .workout)
        #expect(cursor.cardioBackfillVersion == AppleCursor.currentCardioBackfillVersion)

        // Round-trip through JSON to verify persistence.
        let encoded = try JSONEncoder().encode(cursor)
        var restored = try JSONDecoder().decode(AppleCursor.self, from: encoded)
        let resetAgain = restored.prepareOneTimeCardioBackfill(for: .workout)
        #expect(!resetAgain)
        #expect(restored.anchor == Data([0x04, 0x05]))
    }
}
