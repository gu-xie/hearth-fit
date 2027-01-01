import Foundation
import Testing
@testable import HearthFitCore

@MainActor
private final class HealthFixture: WorkoutHealthClient {
    enum Failure: Error { case unavailable }
    var available = true
    var earliestReadDate: Date?
    var prompt: WorkoutReadPrompt = .unnecessary
    var probes = 0
    var whileProbing: (() async -> Void)?
    var requested: [Bool] = []
    var queryCount = 0
    var failRead = false
    var failAuth = false
    var samples: [HealthWorkout] = []
    var whileReading: (() async -> Void)?

    func workoutReadPrompt() async -> WorkoutReadPrompt {
        probes += 1
        if let action = whileProbing {
            whileProbing = nil
            await action()
        }
        return prompt
    }

    func authorize(includeMetrics: Bool) async throws {
        requested.append(includeMetrics)
        if failAuth { throw Failure.unavailable }
    }

    func workouts(includeMetrics: Bool) async throws -> [HealthWorkout] {
        queryCount += 1
        if let action = whileReading {
            whileReading = nil
            await action()
        }
        if failRead { throw Failure.unavailable }
        return samples
    }
}

private func historySample(
    id: UUID = UUID(), activity: HealthWorkout.Activity = .run, date: Date = .now, own: Bool = false
) -> HealthWorkout {
    HealthWorkout(id: id, title: "Running", activity: activity, source: "Synthetic Runner",
                  startedAt: date.addingTimeInterval(-3600), endedAt: date,
                  duration: 3600, distanceMeters: 9950, fromHearthFit: own)
}

@MainActor
private struct HealthContext {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    let client = HealthFixture()
    let store: WorkoutStore
    let file: LocalLog

    init(now: @escaping () -> Date = { .now }) {
        file = LocalLog(url: folder.appending(path: "training.json"))
        store = WorkoutStore(file: file, healthClient: client, now: now)
        #expect(store.choose(store.log.gyms[2]))
    }
    func cleanup() { try? FileManager.default.removeItem(at: folder) }

    func finish(at start: Date, empty: Bool = false) throws {
        store.start()
        let position = try #require(store.log.active?.next)
        #expect(store.save { log in
            if !empty { try log.record(position, load: 0, reps: 10, at: start.addingTimeInterval(10)) }
            try log.end(at: start.addingTimeInterval(20))
        })
    }
}

@MainActor @Test func setupChecksOnlyPromptStatusUntilOptInAndRechecksVisibleHistory() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store, client = ctx.client
    client.samples = [historySample()]
    for prompt in [WorkoutReadPrompt.needed, .unnecessary, .unknown] {
        client.prompt = prompt
        await store.health.checkSetupAccess(in: store)
        #expect(store.health.readPrompt == prompt)
        #expect(client.requested.isEmpty && client.queryCount == 0 && store.log.health == nil)
        #expect(store.health.lastRead == nil && store.health.workouts.isEmpty)
    }
    client.prompt = .unnecessary
    client.samples = []
    await store.health.set(.read, enabled: true, in: store)
    #expect(client.requested == [false] && store.health.lastRead != nil)
    #expect(store.health.workouts.isEmpty && store.health.readingIssue == nil)
    client.samples = [historySample()]
    client.earliestReadDate = Date.now.addingTimeInterval(-30 * 86400)
    await store.health.checkSetupAccess(in: store)
    #expect(store.health.workouts == client.samples && store.health.earliestReadDate == client.earliestReadDate)
    client.prompt = .needed
    await store.health.checkSetupAccess(in: store)
    #expect(store.health.workouts.isEmpty && store.health.lastRead == nil && store.health.earliestReadDate == nil)
    #expect(client.requested == [false] && client.queryCount == 2)
    client.prompt = .unknown
    client.failRead = true
    await store.health.checkSetupAccess(in: store)
    #expect(store.health.readingIssue != nil)
    client.failRead = false
    await store.health.checkSetupAccess(in: store)
    #expect(store.health.readingIssue == nil && store.health.workouts == client.samples)
    #expect(client.requested == [false])
}

@MainActor @Test func permissionCheckCannotRepublishAnOldLogOrOverrideImportOptOut() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store, client = ctx.client
    client.available = false
    await store.health.checkSetupAccess(in: store)
    #expect(client.probes == 0 && !store.health.busy)
    client.available = true
    client.whileProbing = { store.health.invalidateForLogReplacement() }
    await store.health.checkSetupAccess(in: store)
    #expect(store.health.readPrompt == nil && !store.health.busy)
    client.samples = [historySample()]
    await store.health.set(.read, enabled: true, in: store)
    client.whileProbing = { await store.health.set(.read, enabled: false, in: store) }
    await store.health.checkSetupAccess(in: store)
    #expect(store.health.readPrompt == nil && store.health.workouts.isEmpty && !store.health.busy)
    #expect(client.queryCount == 1 && store.log.health?.importWorkouts == false)
}

@MainActor @Test func healthIsOptInAndHistoryStaysOutOfTheLocalFile() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    let run = historySample()
    ctx.client.samples = [run, run, historySample(own: true), historySample(date: .distantFuture)]
    await store.health.refresh(in: store)
    #expect(ctx.client.requested.isEmpty && ctx.client.queryCount == 0)
    #expect(store.health.workouts.isEmpty && store.log.health == nil)
    try ctx.finish(at: .now)
    await store.health.set(.read, enabled: true, in: store)
    #expect(ctx.client.requested == [false])
    #expect(store.health.workouts == [run])
    #expect(store.log.history.count == 1)
    let json = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    #expect(!json.contains(run.source) && !json.contains(run.id.uuidString))
    await store.health.refresh(in: store)
    #expect(store.health.workouts.count == 1)
    ctx.client.failRead = true
    await store.health.refresh(in: store)
    #expect(store.health.readingIssue != nil && store.health.workouts == [run])
    ctx.client.failRead = false
    ctx.client.samples = []
    await store.health.refresh(in: store)
    #expect(store.health.readingIssue == nil && store.health.workouts.isEmpty)
    ctx.client.samples = [run]
    await store.health.refresh(in: store)
    await store.health.set(.read, enabled: false, in: store)
    #expect(store.health.workouts.isEmpty && store.health.lastRead == nil)
    #expect(store.log.history.count == 1)
    #expect(ctx.client.requested == [false])
}

@MainActor @Test func legacyWritePermissionAndPendingQueueAreRetiredWithoutChangingHistory() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    try ctx.finish(at: .now)
    let session = try #require(ctx.store.log.history.first)
    var raw = try #require(JSONSerialization.jsonObject(with: Data(contentsOf: ctx.file.url)) as? [String: Any])
    raw["health"] = ["importWorkouts": false, "useForRecovery": true, "saveWorkouts": true,
                     "pending": [session.id.uuidString], "saved": []] as [String: Any]
    try JSONSerialization.data(withJSONObject: raw).write(to: ctx.file.url)
    let store = WorkoutStore(file: ctx.file, healthClient: ctx.client)
    #expect(!store.loadFailed && store.log.history == [session])
    await store.health.refresh(in: store)
    #expect(ctx.client.requested.isEmpty && ctx.client.queryCount == 0)
    #expect(store.fitnessReminder)
    store.health.setReminder(false, in: store)
    #expect(!store.fitnessReminder)
    let encoded = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    #expect(!encoded.contains("saveWorkouts") && !encoded.contains("pending") && !encoded.contains("saved"))
    ctx.client.failAuth = true
    await store.health.set(.read, enabled: true, in: store)
    #expect(store.health.readingIssue != nil && store.log.health?.importWorkouts != true)
    #expect(try ctx.file.load().history == [session])
}

@MainActor @Test func importsAffectTheRecoveryEstimateOnlyWhenEnabledAndNeverRewriteALivePlan() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    let now = Date.now
    let run = historySample(date: now)
    ctx.client.samples = [run]
    await store.health.set(.read, enabled: true, in: store)
    let levels = store.log.recovery(at: now, including: store.recoveryActivities)
    #expect(levels[.quads] == 70 && levels[.calves] == 70 && levels[.chest] == nil)
    #expect(run.impact(at: now.addingTimeInterval(86400)) == 15)
    #expect(run.impact(at: now.addingTimeInterval(172800)) == 0)
    #expect(run.impact(at: now.addingTimeInterval(-1)) == 0)
    #expect(store.planner?.recovery[.quads] == 70)
    store.health.setRecovery(false, in: store)
    #expect(store.recoveryActivities.isEmpty && store.health.workouts == [run])
    #expect(store.planner?.recovery.isEmpty == true)
    store.start()
    let before = try #require(store.log.active)
    store.health.setRecovery(true, in: store)
    ctx.client.samples.append(historySample(activity: .swim))
    await store.health.refresh(in: store)
    #expect(store.log.active == before && store.recoveryActivities.count == 2)
}

@Test func journeyUsesActualActiveTimeAndCalendarDaysWithoutInventingWorkSets() throws {
    var clock = Calendar(identifier: .gregorian)
    clock.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
    let now = try #require(clock.date(from: DateComponents(year: 2026, month: 11, day: 5, hour: 17)))
    let old = try #require(clock.date(byAdding: .day, value: -32, to: now))
    let row = historySample(activity: .row, date: old)
    let today = historySample(date: now)
    let inputs = [row, today, historySample(date: now.addingTimeInterval(-3600))]
    let month = TrainingJourney(sessions: [], imports: inputs, period: .month, search: "", at: now, calendar: clock)
    #expect(month.entries.count == 2 && month.elapsed == 7200 && month.days == 1)
    #expect(month.workingSets == 0 && month.buckets.count == 30 && month.buckets.last?.imported == 2)
    let all = TrainingJourney(sessions: [], imports: inputs, period: .all, search: "synthetic", at: now, calendar: clock)
    #expect(all.entries.count == 3 && all.entries.first?.start == today.startedAt)
    #expect(all.buckets.reduce(0) { $0 + $1.imported } == 3)
    let none = TrainingJourney(sessions: [], imports: inputs, period: .year, search: "squat", at: now, calendar: clock)
    #expect(none.entries.isEmpty)
}

@MainActor @Test func metricsRequireExplicitAccessAndStaleQueriesCannotRestoreOptedOutData() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    var sample = historySample(activity: .strength)
    sample.kilocalories = 320
    sample.averageHeartRate = 132
    sample.maximumHeartRate = 165
    sample.effortScore = 7
    ctx.client.samples = [sample]
    await store.health.set(.metrics, enabled: true, in: store)
    #expect(ctx.client.requested.isEmpty)
    await store.health.set(.read, enabled: true, in: store)
    var basic = sample
    basic.removeMetrics()
    #expect(store.health.workouts == [basic])
    ctx.client.failAuth = true
    await store.health.set(.metrics, enabled: true, in: store)
    #expect(store.health.workouts == [basic] && store.log.health?.includeMetrics != true)
    #expect(store.health.metricsIssue != nil && store.health.readingIssue == nil)
    #expect(store.recoveryActivities == [basic])
    ctx.client.failAuth = false
    await store.health.set(.metrics, enabled: true, in: store)
    #expect(store.health.workouts == [sample] && store.log.health?.includeMetrics == true)
    #expect(store.health.metricsIssue == nil)
    #expect(ctx.client.requested == [false, true, true])
    ctx.client.whileReading = { await store.health.set(.metrics, enabled: false, in: store) }
    await store.health.refresh(in: store)
    #expect(store.health.workouts == [basic] && store.log.health?.includeMetrics == false)
    ctx.client.whileReading = { await store.health.set(.read, enabled: false, in: store) }
    await store.health.refresh(in: store)
    #expect(store.health.workouts.isEmpty && store.log.health?.importWorkouts == false)
    #expect(store.health.lastRead == nil && !store.health.busy)
}

@MainActor @Test func limitedHistoryDateClearsWhenUnrestrictedOrDisabledAndNeverLeaksIntoWeeklySets() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    let now = Date.now
    let cutoff = now.addingTimeInterval(-30 * 86400)
    let run = historySample(date: now.addingTimeInterval(-1800))
    ctx.client.earliestReadDate = cutoff
    ctx.client.samples = [run]

    await store.health.set(.read, enabled: true, in: store)
    #expect(store.health.earliestReadDate == cutoff)
    #expect(store.log.week(at: now).values.reduce(0, +) == 0)

    // Granting full history clears the read limit banner
    ctx.client.earliestReadDate = nil
    await store.health.refresh(in: store)
    #expect(store.health.earliestReadDate == nil)

    // Re-applying a limit and then disabling import clears the limit cleanly
    ctx.client.earliestReadDate = cutoff
    await store.health.refresh(in: store)
    #expect(store.health.earliestReadDate == cutoff)
    await store.health.set(.read, enabled: false, in: store)
    #expect(store.health.earliestReadDate == nil && store.health.workouts.isEmpty)

    // Recovery opt-out preserves local weekly set counts
    try ctx.finish(at: now.addingTimeInterval(-60))
    let localWeek = store.log.week(at: now)
    ctx.client.samples = [historySample(activity: .run, date: now), historySample(activity: .swim, date: now)]
    await store.health.set(.read, enabled: true, in: store)
    #expect(store.log.week(at: now) == localWeek)
    store.health.setRecovery(false, in: store)
    #expect(store.log.week(at: now) == localWeek)
    #expect(store.recoveryActivities.isEmpty && store.health.workouts.count == 2)
    let json = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    #expect(!json.contains("Synthetic Runner"))
    for workout in store.health.workouts {
        #expect(!json.contains(workout.id.uuidString))
    }

    // Saving a routine persists it in training.json while imported Health workouts stay absent.
    #expect(store.saveCurrentDraftAsRoutine(name: "Privacy Check Routine", defaultMode: .adapt))
    let jsonWithRoutine = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    #expect(jsonWithRoutine.contains("Privacy Check Routine"))
    #expect(!jsonWithRoutine.contains("Synthetic Runner"))
    for workout in store.health.workouts {
        #expect(!jsonWithRoutine.contains(workout.id.uuidString))
    }
}

@MainActor @Test func visibleFiltersMalformedSamplesAndUnclassifiedStrengthHasNoImpact() throws {
    let now = Date.now
    let validID = UUID()
    let valid = historySample(id: validID, date: now)
    let own = historySample(date: now, own: true)
    let future = historySample(date: now.addingTimeInterval(300))
    let inverted = HealthWorkout(id: UUID(), title: "Bad", activity: .run, source: "X",
                                 startedAt: now, endedAt: now.addingTimeInterval(-60), duration: 60)
    let zero = HealthWorkout(id: UUID(), title: "Zero", activity: .run, source: "X",
                             startedAt: now, endedAt: now, duration: 0)
    let nan = HealthWorkout(id: UUID(), title: "NaN", activity: .run, source: "X",
                            startedAt: now.addingTimeInterval(-60), endedAt: now, duration: .nan)
    let filtered = HealthWorkout.visible([valid, valid, own, future, inverted, zero, nan], at: now)
    #expect(filtered == [valid])

    // Activity impact cap (40 points) and .other contributes 0
    let longRun = HealthWorkout(id: UUID(), title: "Ultra", activity: .run, source: "X",
                                startedAt: now.addingTimeInterval(-7200), endedAt: now, duration: 7200)
    #expect(longRun.impact(at: now) == 40)
    let strength = HealthWorkout(id: UUID(), title: "Strength", activity: .strength, source: "X",
                                 startedAt: now.addingTimeInterval(-3600), endedAt: now, duration: 3600)
    #expect(strength.impact(at: now) == 0)

}

@Test func journeyHandlesWeekMonthYearBucketsDstAndAncientEntriesAccurately() throws {
    var clock = Calendar(identifier: .gregorian)
    clock.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
    // DST fall-back week in Chicago (Nov 1, 2026)
    let now = try #require(clock.date(from: DateComponents(year: 2026, month: 11, day: 5, hour: 17)))
    let twoMonthsAgo = try #require(clock.date(byAdding: .day, value: -60, to: now))
    let weekly = TrainingJourney(
        sessions: [],
        imports: [historySample(date: now), historySample(date: twoMonthsAgo)],
        period: .all, search: "", at: now, calendar: clock
    )
    #expect(weekly.unit == .weekOfYear)
    #expect(weekly.buckets.reduce(0) { $0 + $1.imported } == 2)
    #expect(weekly.importedCount == 2 && weekly.localCount == 0)

    let tenMonthsAgo = try #require(clock.date(byAdding: .month, value: -10, to: now))
    let monthly = TrainingJourney(
        sessions: [],
        imports: [historySample(date: now), historySample(date: tenMonthsAgo)],
        period: .all, search: "", at: now, calendar: clock
    )
    #expect(monthly.unit == .month)
    #expect(monthly.buckets.reduce(0) { $0 + $1.imported } == 2)

    let threeYearsAgo = try #require(clock.date(byAdding: .year, value: -3, to: now))
    let yearly = TrainingJourney(
        sessions: [],
        imports: [historySample(date: now), historySample(date: threeYearsAgo)],
        period: .all, search: "", at: now, calendar: clock
    )
    #expect(yearly.unit == .year)
    #expect(yearly.buckets.reduce(0) { $0 + $1.imported } == 2)

    // Entry older than the 100-year bucket cap is still counted accurately as imported, never local.
    let ancient = try #require(clock.date(byAdding: .year, value: -120, to: now))
    let capped = TrainingJourney(
        sessions: [],
        imports: [historySample(date: now), historySample(date: ancient)],
        period: .all, search: "", at: now, calendar: clock
    )
    #expect(capped.unit == .year && capped.buckets.count == 100)
    #expect(capped.importedCount == 2 && capped.localCount == 0)
}

@MainActor @Test func deferredReplanWaitsForOpenDraftSheetAndRefreshesWhenHealthFatigueDecays() async throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let client = HealthFixture()
    // Keep all synthetic dates in the past relative to real `.now` so HealthWorkout.visible accepts them.
    let base = Date.now.addingTimeInterval(-10 * 3600)
    var clock = base
    let store = WorkoutStore(file: file, healthClient: client, now: { clock })
    #expect(store.choose(store.log.gyms[0]))
    store.switchTo(.fresh)
    let baseline = store.exercises
    #expect(!baseline.isEmpty)

    // 46h-old swim (2h duration) fatigues shoulders/back/triceps/chest/quads relative to `base`,
    // which actually changes the `.fresh` draft lineup.
    let swim = HealthWorkout(
        id: UUID(), title: "Swimming", activity: .swim, source: "Synthetic Pool",
        startedAt: base.addingTimeInterval(-48 * 3600), endedAt: base.addingTimeInterval(-46 * 3600),
        duration: 7200
    )
    client.samples = [swim]

    // While an editing sheet is open, incoming Health changes defer replanning.
    store.beginDraftSheet()
    await store.health.set(.read, enabled: true, in: store)
    #expect(store.recoveryActivities == [swim])
    #expect(swim.impact(at: clock) > 0)
    #expect(store.planner?.recovery[.chest] != nil)
    #expect(store.exercises == baseline)

    // Closing the draft sheet applies the deferred fatigue-aware lineup.
    store.endDraftSheet()
    let fatiguedLineup = store.exercises
    #expect(fatiguedLineup != baseline)

    // Opting out of recovery while a sheet is open also defers restoring baseline until dismiss.
    store.beginDraftSheet()
    store.health.setRecovery(false, in: store)
    #expect(store.recoveryActivities.isEmpty)
    #expect(store.exercises == fatiguedLineup)
    store.endDraftSheet()
    #expect(store.exercises == baseline)
    #expect(store.planner?.recovery.isEmpty == true)

    // Turn recovery back on (lineup shifts to fatigued again), then advance clock past 48h
    // while the visible `workouts` array is unchanged — `refresh` must restore baseline.
    store.health.setRecovery(true, in: store)
    #expect(store.exercises == fatiguedLineup)

    clock = base.addingTimeInterval(3 * 3600) // swim is now 49h old relative to clock (still < real .now)
    await store.health.refresh(in: store)
    #expect(store.recoveryActivities == [swim])
    #expect(swim.impact(at: clock) == 0)
    #expect(store.planner?.recovery.isEmpty == true)
    #expect(store.exercises == baseline)
}

@MainActor @Test func importedReviewSurvivesRelaunchReclassifiesAndStaysOutOfBackups() async throws {
    let now = Date.now
    let ctx = HealthContext(now: { now })
    defer { ctx.cleanup() }
    let strength = HealthWorkout(id: UUID(), title: "Strength training", activity: .strength, source: "Fixture Watch",
                                 startedAt: now.addingTimeInterval(-3600), endedAt: now, duration: 3600,
                                 kilocalories: 417, averageHeartRate: 132, maximumHeartRate: 165, effortScore: 7)
    ctx.client.samples = [strength]
    let store = ctx.store
    await store.health.set(.read, enabled: true, in: store)
    await store.health.set(.metrics, enabled: true, in: store)
    #expect(store.recoverySnapshot().isEmpty)
    let entry = WorkoutReview(split: .push, effort: 8, feelings: [.chest: .sore, .triceps: .fine], notes: "Incline and dips")
    #expect(store.health.reviewWorkout(strength.id, review: entry, in: store))
    let levels = store.log.recovery(at: now, including: store.recoveryActivities)
    #expect(levels == [.chest: 60, .triceps: 100, .shoulders: 70])
    #expect(store.log.recentFeelings(at: now, including: store.recoveryActivities) == entry.feelings)
    #expect(store.log.recovery(at: now.addingTimeInterval(86400), including: store.recoveryActivities)[.chest] == 80)
    #expect(store.log.recovery(at: now.addingTimeInterval(172800), including: store.recoveryActivities).isEmpty)
    #expect(store.log.recentFeelings(at: now.addingTimeInterval(172800), including: store.recoveryActivities).isEmpty)
    #expect(store.log.history.isEmpty && store.log.week(at: now).values.allSatisfy { $0 == 0 })
    let namespace = try #require(store.log.health?.reviewStoreID)
    let reviews = ImportedReviews(logURL: ctx.file.url, namespace: namespace)
    let local = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    let privateFile = String(decoding: try Data(contentsOf: reviews.url), as: UTF8.self)
    #expect(privateFile.contains(entry.notes))
    #expect(!local.contains(entry.notes) && !store.csvExport.contains(entry.notes))
    for value in [strength.id.uuidString, strength.source, strength.title, "averageHeartRate", "effortScore", "kilocalories"] {
        #expect(!local.contains(value) && !privateFile.contains(value) && !store.csvExport.contains(value))
    }
    let second = WorkoutStore(file: ctx.file, healthClient: ctx.client, now: { now })
    #expect(second.health.workouts.isEmpty)
    await second.health.refresh(in: second)
    #expect(second.health.workouts.first?.review == entry)
    for term in ["PUSH", "Chest", "incline", "sore", "triceps fine"] {
        let found = TrainingJourney(sessions: [], imports: second.health.workouts, period: .all, search: term)
        #expect(found.entries.count == 1 && found.workingSets == 0)
    }
    second.health.setRecovery(false, in: second)
    #expect(second.recoverySnapshot().isEmpty && second.health.workouts.first?.review == entry)
    await second.health.set(.read, enabled: false, in: second)
    #expect(second.health.workouts.isEmpty && second.log.health?.includeMetrics == nil)
    #expect(!second.health.reviewWorkout(strength.id, review: nil, in: second))
    await second.health.set(.read, enabled: true, in: second)
    #expect(second.health.workouts.first?.review == entry && second.health.workouts.first?.averageHeartRate == nil)
    second.health.setRecovery(true, in: second)
    let changed = WorkoutReview(customMuscles: [.back, .biceps], effort: 5)
    #expect(second.health.reviewWorkout(strength.id, review: changed, in: second))
    #expect(second.recoverySnapshot() == [.back: 76, .biceps: 76])
    ctx.client.samples = []
    await second.health.refresh(in: second)
    #expect(second.health.workouts.isEmpty && second.recoverySnapshot().isEmpty)
    ctx.client.samples = [strength]
    await second.health.refresh(in: second)
    #expect(second.health.workouts.first?.review == changed)
    #expect(second.health.reviewWorkout(strength.id, review: nil, in: second))
    #expect(try reviews.load().isEmpty)
    #expect(second.health.workouts.first?.review == nil && second.recoverySnapshot().isEmpty)
    #expect(second.health.reviewWorkout(strength.id, review: entry, in: second))
    let backup = try LogImportPreview.inspect(Data(contentsOf: ctx.file.url))
    #expect(second.applyImport(backup))
    #expect(!FileManager.default.fileExists(atPath: reviews.url.path))
    #expect(second.log.health == nil && second.health.workouts.isEmpty)
    await second.health.set(.read, enabled: true, in: second)
    #expect(second.health.workouts.first?.review == nil)
    #expect(second.health.reviewWorkout(strength.id, review: changed, in: second))
    #expect(second.log.health?.reviewStoreID != namespace)
    #expect(second.resetAllLocalData())
    #expect(!FileManager.default.fileExists(atPath: reviews.url.deletingLastPathComponent().path))
}

@MainActor @Test func reviewFailureNeverOverwritesUnreadableDataOrAdvancesVisibleState() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let item = historySample(activity: .strength)
    let store = ctx.store
    ctx.client.samples = [item]
    await store.health.set(.read, enabled: true, in: store)
    let entry = WorkoutReview(split: .legs, effort: 6)
    #expect(store.health.reviewWorkout(item.id, review: entry, in: store))
    let namespace = try #require(store.log.health?.reviewStoreID)
    let file = ImportedReviews(logURL: ctx.file.url, namespace: namespace).url
    let damaged = Data("unreadable".utf8)
    try damaged.write(to: file)
    #expect(!store.health.reviewWorkout(item.id, review: nil, in: store))
    #expect(store.health.workouts.first?.review == entry && store.health.reviewIssue != nil)
    #expect(try Data(contentsOf: file) == damaged)
    await store.health.refresh(in: store)
    #expect(store.health.workouts.count == 1 && store.health.reviewIssue != nil)
    #expect(!store.health.reviewWorkout(item.id, review: entry, in: store))
    #expect(try Data(contentsOf: file) == damaged)
    #expect(store.resetAllLocalData())
    #expect(!FileManager.default.fileExists(atPath: file.path))
}

@Test func reviewValidationAndPerWorkoutRecoveryKeepOtherActivitiesAndManualOverrides() {
    #expect(!WorkoutReview(split: .fresh).isValid && !WorkoutReview(split: .light).isValid)
    #expect(!WorkoutReview(split: .push, customMuscles: [.quads]).isValid)
    #expect(!WorkoutReview(effort: 0).isValid && !WorkoutReview(effort: 11).isValid)
    #expect(!WorkoutReview(notes: String(repeating: "x", count: WorkoutReview.noteLimit + 1)).isValid)
    #expect(WorkoutReview(notes: "   \n").isEmpty)
    for split in Split.allCases where split.method != nil {
        let review = WorkoutReview(split: split, effort: 10)
        #expect(review.isValid && !review.isEmpty)
        #expect(review.muscles == Muscle.allCases.filter { split.groups.contains($0.group) })
    }
    var log = TrainingLog()
    let date = Date.now
    var strength = historySample(activity: .strength, date: date)
    strength.review = WorkoutReview(split: .lower, effort: 3, feelings: [.quads: .fine, .chest: .sore])
    var run = historySample(activity: .run, date: date.addingTimeInterval(-86400))
    run.review = WorkoutReview(feelings: [.quads: .sore])
    let samples = [strength, run]
    #expect(log.recovery(at: date, including: samples)[.quads] == 80)
    #expect(log.recovery(at: date, including: samples)[.chest] == 60)
    #expect(log.recentFeelings(at: date, including: samples)[.quads] == .fine)
    log.setRecoveryOverride(34, for: .chest, at: date)
    #expect(log.recovery(at: date, including: samples)[.chest] == 34)
    #expect(log.recentFeelings(at: date, including: samples)[.chest] == .sore)
}

@MainActor @Test func matchingStrengthAddsTelemetryOnceAndReviewingLocalNeverChangesLoggedSets() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    let end = Date.now
    let start = end.addingTimeInterval(-1800)
    store.start()
    let plan = try #require(store.log.active?.plan)
    #expect(store.save { try $0.end() })
    #expect(store.save { log in
        try log.begin(plan, at: start)
        let position = try #require(log.active?.next)
        try log.record(position, load: 0, reps: 12, effort: 2, at: end.addingTimeInterval(-60))
        try log.end(at: end)
    })
    let session = try #require(store.log.history.first)
    let muscle = try #require(session.workingSets.first?.exercise.muscle)
    let baseline = store.log.recovery(at: end)
    func external(_ activity: HealthWorkout.Activity = .strength, offset: Double = 0) -> HealthWorkout {
        HealthWorkout(id: UUID(), title: "Functional strength", activity: activity, source: "Fitness Tracker",
                      startedAt: start.addingTimeInterval(offset), endedAt: end.addingTimeInterval(offset),
                      duration: 1750, averageHeartRate: 130)
    }
    let watch = external(offset: -35)
    ctx.client.samples = [watch]
    await store.health.set(.read, enabled: true, in: store)
    await store.health.set(.metrics, enabled: true, in: store)
    let matches = store.healthMatches
    #expect(matches.linked[session.id] == watch && matches.standalone.isEmpty)
    #expect(store.log.recovery(at: end, including: store.recoveryActivities) == baseline)
    for query in ["", "Fitness Tracker", "Apple Health", "Functional strength"] {
        let journey = TrainingJourney(sessions: [session], imports: [watch], period: .month, search: query)
        #expect(journey.localCount == 1 && journey.importedCount == 0 && journey.entries.count == 1)
        #expect(journey.workingSets == 1 && journey.elapsed == 1800)
        #expect(journey.linked[session.id]?.averageHeartRate == 130)
    }
    let other = external(offset: -1200)
    let cardio = external(.run)
    let distinct = HealthMatches(sessions: [session], imports: [watch, other, cardio])
    #expect(distinct.linked[session.id] == watch && distinct.standalone == [other, cardio])
    let ambiguous = HealthMatches(sessions: [session], imports: [watch, external()])
    #expect(ambiguous.linked.isEmpty && ambiguous.standalone.count == 2)
    var another = try TrainingSession(plan: plan, startedAt: start)
    try another.record(try #require(another.next), load: 0, reps: 12, effort: 2, at: end)
    try another.finish(at: end)
    #expect(HealthMatches(sessions: [session, another], imports: [watch]).linked.isEmpty)
    let week = store.log.week(at: end)
    let day = store.log.nextDay
    let review = WorkoutReview(split: .push, effort: 9, feelings: [muscle: .sore], notes: "Last set was hard")
    #expect(store.reviewSession(session.id, review: review))
    #expect(store.log.history.first?.completed == session.completed && store.log.history.first?.plan == session.plan)
    #expect(store.log.week(at: end) == week && store.log.nextDay == day)
    #expect(store.recoverySnapshot()[muscle] == 60)
    #expect(!store.reviewSession(session.id, review: WorkoutReview(effort: 11)))
    #expect(try ctx.file.load().history.first?.review == review)
    let json = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    #expect(json.contains(review.notes) && !json.contains(watch.id.uuidString) && !json.contains(watch.source))
    #expect(store.reviewSession(session.id, review: nil))
    #expect(store.log.history.first == session)
    #expect(store.recoverySnapshot() == baseline)
}

@Test func reviewedFocusMapsOnlyIdentifiableTrainingDaysAcrossSchedules() {
    let method = TrainingMethod.pushPullLegs
    for (focus, next) in [(Split.push, Split.pull), (.pull, .legs), (.legs, .push),
                          (.lower, .push), (.upper, .legs)] {
        #expect(method.followingReview(focus) == next)
        #expect(TrainingMethod.fullBody.followingReview(focus) == nil)
    }
    for (focus, next) in [(Split.push, Split.lower), (.pull, .lower), (.upper, .lower),
                          (.lower, .upper), (.legs, .upper)] {
        #expect(TrainingMethod.upperLower.followingReview(focus) == next)
    }
    #expect(method.followingReview(.full) == nil)
    #expect(TrainingMethod.upperLower.followingReview(.full) == nil)
    #expect(WorkoutReview(customMuscles: [.chest, .triceps]).trainingFocus == .push)
    #expect(WorkoutReview(customMuscles: [.back, .biceps]).trainingFocus == .pull)
    #expect(WorkoutReview(customMuscles: [.glutes, .calves]).trainingFocus == .legs)
    #expect(WorkoutReview(customMuscles: [.chest, .biceps]).trainingFocus == .upper)
    #expect(WorkoutReview(customMuscles: [.chest, .glutes]).trainingFocus == nil)
    #expect(WorkoutReview(effort: 10, feelings: [.chest: .sore], notes: "Pull").trainingFocus == nil)
}

@MainActor @Test func importedFocusGuidesSetupTodayAndRelaunchWithoutMovingTheSavedRotation() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store, client = ctx.client
    #expect(store.setTrainingDays(4))
    let older = historySample(activity: .strength, date: Date.now.addingTimeInterval(-5 * 86400))
    let latest = historySample(activity: .strength, date: Date.now.addingTimeInterval(-3 * 86400))
    let run = historySample()
    client.samples = [older, run, latest, latest]
    await store.health.set(.read, enabled: true, in: store)
    #expect(store.split == .push && store.nextDay == .push)
    #expect(store.setupStrengthWorkout?.id == latest.id)
    #expect(store.health.reviewWorkout(latest.id, review: WorkoutReview(split: .push), in: store))
    #expect(store.split == .pull && store.upcomingDays == [.pull, .legs, .push])
    #expect(store.exercises.contains { $0.muscle.group == .pull })
    #expect(store.exercises.allSatisfy { $0.muscle.group == .pull || $0.isCore })
    #expect(store.log.nextDay == .push && store.log.history.isEmpty)
    #expect(store.health.reviewWorkout(older.id, review: WorkoutReview(split: .pull), in: store))
    #expect(store.health.reviewWorkout(run.id, review: WorkoutReview(feelings: [.chest: .sore]), in: store))
    #expect(store.split == .pull && store.nextDay(for: .upperLower) == .lower)
    #expect(store.rotation(for: .pushPullLegs)?.source == .imported(latest.id))
    #expect(store.replayOnboarding())
    let draft = TrainingSetup(log: store.log)
    let preview = try #require(store.setupPlan(for: draft))
    #expect(preview.day == .pull && store.finishSetup(draft))
    #expect(store.split == .pull && store.exercises == preview.rows.map(\.id))
    let saved = try ctx.file.load()
    #expect(saved.nextDay == .push && saved.history.isEmpty && saved.trainingDaysPerWeek == 4)
    let json = String(decoding: try Data(contentsOf: ctx.file.url), as: UTF8.self)
    #expect(!json.contains(latest.id.uuidString) && !json.contains(latest.source))
    let second = WorkoutStore(file: ctx.file, healthClient: client)
    #expect(second.split == .push)
    await second.health.refresh(in: second)
    #expect(second.split == .pull)
    #expect(second.health.reviewWorkout(latest.id, review: WorkoutReview(customMuscles: [.back]), in: second))
    #expect(second.split == .legs)
    #expect(second.health.reviewWorkout(latest.id, review: WorkoutReview(split: .legs), in: second))
    #expect(second.split == .push)
    #expect(second.health.reviewWorkout(latest.id, review: nil, in: second))
    #expect(second.split == .legs)
    second.health.setRecovery(false, in: second)
    #expect(second.split == .push && second.rotation(for: .pushPullLegs) == nil)
    #expect(second.setupStrengthWorkout == nil)
    second.health.setRecovery(true, in: second)
    #expect(second.split == .legs)
    client.failRead = true
    await second.health.refresh(in: second)
    #expect(second.split == .push)
    client.failRead = false
    await second.health.refresh(in: second)
    #expect(second.split == .legs)
    client.samples = [run]
    await second.health.refresh(in: second)
    #expect(second.split == .push && second.upcomingDays == [.push, .pull, .legs])
    client.samples = [older]
    await second.health.refresh(in: second)
    #expect(second.split == .legs)
    await second.health.set(.read, enabled: false, in: second)
    #expect(second.split == .push)
}

@MainActor @Test func manualDayHeldLiftEditedPlanAndActiveWorkoutSurviveImportedFocusChanges() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    #expect(store.setTrainingDays(3))
    let workout = historySample(activity: .strength, date: .now.addingTimeInterval(-7200))
    ctx.client.samples = [workout]
    await store.health.set(.read, enabled: true, in: store)
    func label(_ focus: Split) {
        #expect(store.health.reviewWorkout(workout.id, review: WorkoutReview(split: focus), in: store))
    }
    store.beginDraftSheet()
    label(.push)
    #expect(store.split == .push && store.nextDay == .pull)
    store.endDraftSheet()
    #expect(store.split == .pull)
    store.switchTo(.legs)
    label(.legs)
    #expect(store.split == .legs && store.nextDay == .push)
    store.resumeRotation()
    let first = try #require(store.exercises.first)
    store.toggleHold(first)
    label(.push)
    #expect(store.split == .push && store.held.contains(first))
    store.resumeRotation()
    #expect(store.split == .pull)
    store.shuffle()
    let edited = store.exercises
    label(.pull)
    #expect(store.split == .pull && store.exercises == edited)
    store.resumeRotation()
    #expect(store.split == .legs)
    store.start()
    let active = try #require(store.log.active)
    label(.push)
    #expect(store.log.active == active && store.split == .legs)
    store.end()
    #expect(store.log.history.isEmpty && store.split == .pull)
}

@MainActor @Test func newerLocalLiftingWinsAndLinkedHealthReviewCountsOnlyOnce() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    #expect(store.setTrainingDays(3))
    let earlier = historySample(activity: .strength, date: Date.now.addingTimeInterval(-86400))
    let paired = historySample(activity: .strength, date: Date.now.addingTimeInterval(-3600))
    ctx.client.samples = [earlier, paired]
    await store.health.set(.read, enabled: true, in: store)
    #expect(store.health.reviewWorkout(earlier.id, review: WorkoutReview(split: .push), in: store))
    #expect(store.split == .pull)
    let plan = try #require(store.planner).makePlan(exercises: store.exercises, loads: [:])
    #expect(store.save { log in
        try log.begin(plan, at: paired.startedAt)
        try log.record(try #require(log.active?.next), load: 0, reps: 10, at: paired.endedAt.addingTimeInterval(-150))
        try log.end(at: paired.endedAt.addingTimeInterval(-30))
    })
    store.reload()
    let local = try #require(store.log.history.first)
    #expect(store.split == .legs && store.healthMatches.linked[local.id]?.id == paired.id)
    #expect(store.setupStrengthWorkout?.id == earlier.id)
    #expect(store.health.reviewWorkout(earlier.id, review: WorkoutReview(split: .legs), in: store))
    #expect(store.split == .legs && store.rotation(for: .pushPullLegs) == nil)
    #expect(store.health.reviewWorkout(paired.id, review: WorkoutReview(split: .pull), in: store))
    #expect(store.split == .legs && store.log.nextDay == .legs)
    #expect(store.reviewSession(local.id, review: WorkoutReview(split: .push)))
    #expect(store.split == .pull && store.rotation(for: .pushPullLegs)?.source == .local(local.id))
    #expect(store.log.history.first?.completed == local.completed && store.log.history.count == 1)
    #expect(store.reviewSession(local.id, review: nil))
    #expect(store.split == .legs)
    #expect(store.replay(local))
    #expect(store.health.reviewWorkout(paired.id, review: WorkoutReview(split: .legs), in: store))
    #expect(store.split == .pull && store.isReplay && store.upcomingDays == [.pull, .push, .pull, .legs])
    store.resumeRotation()
    #expect(store.split == .push)
    await store.health.set(.read, enabled: false, in: store)
    #expect(store.split == .legs && store.log.nextDay == .legs)
}

@MainActor @Test func workoutHistoryImportBlocksReportsUntilBothReadersFinish() async {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let reports = VaultReportRefresh()
    let request = VaultReportRefresh.Request(scope: "fixture", date: .now, calendar: .current)
    var reads = 0
    ctx.store.health.onWorkoutImportChange = { reports.importingWorkouts = $0 }
    ctx.client.whileReading = {
        #expect(reports.busy)
        for _ in 0..<100 {
            _ = await reports.refresh(.sleep, request: request) { reads += 1 }.value
        }
        reports.importing = { true }
    }
    await ctx.store.health.set(.read, enabled: true, in: ctx.store)
    #expect(!reports.importingWorkouts)
    _ = await reports.refresh(.sleep, request: request) { reads += 1 }.value
    #expect(reads == 0)
    reports.importing = { false }
    _ = await reports.refresh(.sleep, request: request) { reads += 1 }.value
    #expect(reads == 1)
}
