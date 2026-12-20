import Foundation
import Testing
@testable import HearthFitCore

@MainActor
private final class HealthFixture: WorkoutHealthClient {
    enum Failure: Error { case unavailable }
    var available = true
    var canWrite = true
    struct AuthCall: Equatable { let read: Bool; let write: Bool }
    var earliestReadDate: Date?
    var requested: [HealthDirection] = []
    var calls: [AuthCall] = []
    var queryCount = 0
    var failRead = false
    var failWrite = false
    var failAuth = false
    var samples: [HealthWorkout] = []
    var writes: [StrengthWorkout] = []
    var whileSaving: (() async -> Void)?

    func authorize(read: Bool, write: Bool) async throws {
        calls.append(AuthCall(read: read, write: write))
        if read { requested.append(.read) }
        if write { requested.append(.write) }
        if failAuth { throw Failure.unavailable }
    }

    func workouts() async throws -> [HealthWorkout] {
        queryCount += 1
        if failRead { throw Failure.unavailable }
        return samples
    }

    func save(_ workout: StrengthWorkout) async throws {
        writes.append(workout)
        if let action = whileSaving {
            whileSaving = nil
            await action()
        }
        if failWrite { throw Failure.unavailable }
    }
}

private func historySample(
    id: UUID = UUID(), activity: HealthWorkout.Activity = .run, date: Date = .now, own: Bool = false
) -> HealthWorkout {
    HealthWorkout(id: id, title: "Running", activity: activity, source: "Synthetic Runner",
                  startedAt: date.addingTimeInterval(-3600), endedAt: date,
                  duration: 3600, distanceMeters: 9950, kilocalories: 431, fromHearthFit: own)
}

@MainActor
private struct HealthContext {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    let client = HealthFixture()
    let store: WorkoutStore
    let file: LocalLog

    init() {
        file = LocalLog(url: folder.appending(path: "training.json"))
        store = WorkoutStore(file: file, healthClient: client)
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
    #expect(ctx.client.requested == [.read])
    #expect(store.health.workouts == [run])
    #expect(store.log.history.count == 1 && ctx.client.writes.isEmpty)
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
    #expect(ctx.client.requested == [.read])
}

@MainActor @Test func writesOnlyNewSavedWorkoutsAndRetriesUsingTheSameIDAfterRestart() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    try ctx.finish(at: .now)
    await store.health.set(.write, enabled: true, in: store)
    #expect(ctx.client.requested == [.write] && ctx.client.queryCount == 0)
    #expect(ctx.client.writes.isEmpty)
    try ctx.finish(at: .now, empty: true)
    #expect(store.log.health?.pending.isEmpty == true)
    try ctx.finish(at: .now)
    let session = try #require(store.log.history.first)
    #expect(try ctx.file.load().health?.pending == [session.id])
    ctx.client.failWrite = true
    await store.health.refresh(in: store)
    #expect(store.health.writingIssue != nil)
    #expect(store.log.history.count == 2 && store.log.health?.pending == [session.id])
    let relaunched = WorkoutStore(file: ctx.file, healthClient: ctx.client)
    ctx.client.failWrite = false
    ctx.client.whileSaving = { await relaunched.health.refresh(in: relaunched) }
    await relaunched.health.refresh(in: relaunched)
    await relaunched.health.refresh(in: relaunched)
    let write = try #require(ctx.client.writes.first)
    #expect(write.start == session.startedAt && write.end == session.finishedAt)
    #expect(write.syncID.contains(session.id.uuidString))
    #expect(ctx.client.writes == [write, write])
    #expect(relaunched.log.health?.pending.isEmpty == true)
    #expect(try ctx.file.load().health?.saved == [session.id])
    #expect(relaunched.health.writingIssue == nil && ctx.client.queryCount == 0)
}

@MainActor @Test func revokedWritingNeverBlocksLoggingAndTurningOffCancelsTheQueue() async throws {
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    let store = ctx.store
    ctx.client.canWrite = false
    await store.health.set(.write, enabled: true, in: store)
    #expect(store.log.health?.saveWorkouts != true && store.health.writingIssue != nil)
    ctx.client.canWrite = true
    await store.health.set(.write, enabled: true, in: store)
    ctx.client.canWrite = false
    try ctx.finish(at: .now)
    await store.health.refresh(in: store)
    #expect(store.log.history.count == 1 && store.log.health?.pending.count == 1)
    #expect(ctx.client.writes.isEmpty && store.health.writingIssue != nil)
    await store.health.set(.write, enabled: false, in: store)
    ctx.client.canWrite = true
    try ctx.finish(at: .now)
    await store.health.refresh(in: store)
    #expect(store.log.history.count == 2 && ctx.client.writes.isEmpty)
    #expect(store.log.health?.pending.isEmpty == true && store.health.writingIssue == nil)
    ctx.client.failAuth = true
    await store.health.set(.read, enabled: true, in: store)
    #expect(store.health.readingIssue != nil && store.log.health?.importWorkouts != true)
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

@MainActor @Test func bothPermissionOrdersPreserveScopesAndSupportReadOnlyWhenWriteDenied() async throws {
    // Order A: write-first, then import
    let writeFirst = HealthContext()
    defer { writeFirst.cleanup() }
    let storeA = writeFirst.store
    await storeA.health.set(.write, enabled: true, in: storeA)
    #expect(writeFirst.client.calls == [.init(read: false, write: true)])
    #expect(storeA.log.health?.saveWorkouts == true && storeA.log.health?.importWorkouts == false)
    await storeA.health.set(.read, enabled: true, in: storeA)
    #expect(writeFirst.client.calls == [.init(read: false, write: true), .init(read: true, write: true)])
    #expect(storeA.log.health?.saveWorkouts == true && storeA.log.health?.importWorkouts == true)

    // Order B: import-first, then write
    let readFirst = HealthContext()
    defer { readFirst.cleanup() }
    let storeB = readFirst.store
    await storeB.health.set(.read, enabled: true, in: storeB)
    #expect(readFirst.client.calls == [.init(read: true, write: false)])
    await storeB.health.set(.write, enabled: true, in: storeB)
    #expect(readFirst.client.calls == [.init(read: true, write: false), .init(read: true, write: true)])
    #expect(storeB.log.health?.saveWorkouts == true && storeB.log.health?.importWorkouts == true)

    // Connect both ways when write is denied: import still activates, write stays off with issue
    let partial = HealthContext()
    defer { partial.cleanup() }
    let storeC = partial.store
    partial.client.canWrite = false
    partial.client.samples = [historySample()]
    await storeC.health.set(.both, enabled: true, in: storeC)
    #expect(partial.client.calls == [.init(read: true, write: true)])
    #expect(storeC.log.health?.importWorkouts == true && storeC.log.health?.saveWorkouts == false)
    #expect(storeC.health.writingIssue != nil && storeC.health.readingIssue == nil)
    #expect(storeC.health.workouts.count == 1)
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
    try ctx.finish(at: now)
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

@MainActor @Test func visibleFiltersMalformedSamplesAndSettingsValidationGuardsPendingQueue() throws {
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
    let strength = HealthWorkout(id: UUID(), title: "Strength", activity: .other, source: "X",
                                 startedAt: now.addingTimeInterval(-3600), endedAt: now, duration: 3600)
    #expect(strength.impact(at: now) == 0)

    // HealthSettings validation rejects inconsistent queues
    let ctx = HealthContext()
    defer { ctx.cleanup() }
    try ctx.finish(at: now)
    let localID = try #require(ctx.store.log.history.first?.id)
    let unknownID = UUID()
    #expect(HealthSettings(saveWorkouts: true, pending: [localID]).isValid(for: ctx.store.log.history))
    #expect(!HealthSettings(saveWorkouts: false, pending: [localID]).isValid(for: ctx.store.log.history))
    #expect(!HealthSettings(saveWorkouts: true, pending: [localID, localID]).isValid(for: ctx.store.log.history))
    #expect(!HealthSettings(saveWorkouts: true, pending: [localID], saved: [localID]).isValid(for: ctx.store.log.history))
    #expect(!HealthSettings(saveWorkouts: true, pending: [unknownID]).isValid(for: ctx.store.log.history))
    #expect(!HealthSettings(saveWorkouts: true, saved: [unknownID]).isValid(for: ctx.store.log.history))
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
