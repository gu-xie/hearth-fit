import Foundation
import Testing
@testable import HearthFitCore

@MainActor
private final class MockRestActivityClient: RestActivityClient {
    enum Event: Equatable {
        case start(RestActivitySnapshot)
        case update(id: String, snapshot: RestActivitySnapshot)
        case end(id: String)
    }

    var isSupported: Bool
    var areActivitiesEnabled: Bool
    var activities: [RestActivityRecord]
    var events: [Event] = []
    var startError: (any Error)?
    var updateError: (any Error)?
    var onStart: ((RestActivitySnapshot) async -> Void)?
    var onUpdate: ((String, RestActivitySnapshot) async -> Void)?
    var onEnd: ((String) async -> Void)?
    private var nextID = 1
    private var activeOverlap = 0
    private(set) var maxOverlap = 0

    init(
        isSupported: Bool = true,
        areActivitiesEnabled: Bool = true,
        activities: [RestActivityRecord] = []
    ) {
        self.isSupported = isSupported
        self.areActivitiesEnabled = areActivitiesEnabled
        self.activities = activities
    }

    func existingActivities() -> [RestActivityRecord] {
        activities
    }

    func start(_ snapshot: RestActivitySnapshot) async throws -> String {
        activeOverlap += 1
        maxOverlap = max(maxOverlap, activeOverlap)
        defer { activeOverlap -= 1 }
        events.append(.start(snapshot))
        if let onStart { await onStart(snapshot) }
        if let startError { throw startError }
        let id = "activity-\(nextID)"
        nextID += 1
        activities.append(RestActivityRecord(id: id, sessionID: snapshot.sessionID, snapshot: snapshot))
        return id
    }

    func update(id: String, snapshot: RestActivitySnapshot) async throws {
        activeOverlap += 1
        maxOverlap = max(maxOverlap, activeOverlap)
        defer { activeOverlap -= 1 }
        events.append(.update(id: id, snapshot: snapshot))
        if let onUpdate { await onUpdate(id, snapshot) }
        if let updateError { throw updateError }
        guard let index = activities.firstIndex(where: { $0.id == id }) else {
            throw NSError(domain: "MockRest", code: 404)
        }
        activities[index] = RestActivityRecord(id: id, sessionID: snapshot.sessionID, snapshot: snapshot)
    }

    func end(id: String) async {
        activeOverlap += 1
        maxOverlap = max(maxOverlap, activeOverlap)
        defer { activeOverlap -= 1 }
        events.append(.end(id: id))
        if let onEnd { await onEnd(id) }
        activities.removeAll { $0.id == id }
    }
}

private struct FakeError: Error {}

@MainActor
private func makeStore(
    file: LocalLog,
    client: (any RestActivityClient)? = nil,
    clock: @escaping () -> Date
) -> WorkoutStore {
    WorkoutStore(file: file, restActivityClient: client, now: clock)
}

@MainActor
private func tempLog() -> (URL, LocalLog) {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    return (dir, LocalLog(url: dir.appending(path: "training.json")))
}

@MainActor @Test func loggingSetStartsLiveActivityWithPrivacySafeFields() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }

    let customGym = Gym(name: "SecretHomeGym42", equipment: [], unit: .lb)
    #expect(store.choose(customGym))
    #expect(store.setStrengthProfile(StrengthProfile(experience: .new, preferredName: "AlexPrivateName")))
    #expect(store.setPreference(.preferred, for: .pushUp, note: "ShoulderSensitiveNote"))
    store.switchTo(.push)
    store.start()
    await store.restActivity.flush()
    #expect(store.restActivity.status == .idle)
    #expect(store.restActivity.activeSnapshot == nil)
    #expect(client.activities.isEmpty)

    let session = try #require(store.log.active)
    let first = try #require(session.next)
    let expectedRest = session.plan.timing.rest(after: first.set, in: session.plan.lifts[first.lift])
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()

    let snap = try #require(store.restActivity.activeSnapshot)
    #expect(store.restActivity.status == .active)
    #expect(snap.sessionID == session.id)
    #expect(snap.restStartedAt == now)
    #expect(snap.restEndsAt == now.addingTimeInterval(TimeInterval(expectedRest)))
    #expect(snap.completedSets == 1)
    #expect(snap.totalSets == session.plan.totalSets)
    #expect(snap.nextSetLabel.hasPrefix("Work set 2 of "))
    #expect(snap.group == .push)
    #expect(store.log.active?.restStartedAt == now)

    let rendered = String(describing: snap)
    #expect(!rendered.contains("AlexPrivateName"))
    #expect(!rendered.contains("SecretHomeGym42"))
    #expect(!rendered.contains("ShoulderSensitiveNote"))
    let propertyNames = Set(Mirror(reflecting: snap).children.compactMap(\.label))
    #expect(propertyNames == [
        "sessionID", "restToken", "restStartedAt", "restEndsAt", "nextExerciseTitle",
        "nextSetLabel", "supersetRoundLabel", "completedSets", "totalSets", "group"
    ])
}

@MainActor @Test func warmupLabelMatchesActiveWorkoutView() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }

    store.choose(store.log.gyms[0])
    store.setDuration(20)
    store.switchTo(.push)
    store.useWeights([.benchPress: 185, .shoulderPress: 25])
    store.start()
    let session = try #require(store.log.active)
    let first = try #require(session.next)
    #expect(first.target.isWarmup)
    #expect(store.save { try $0.record(first, load: first.target.load, reps: first.target.reps, at: now) })
    await store.restActivity.flush()

    let snap = try #require(store.restActivity.activeSnapshot)
    #expect(snap.nextSetLabel == "Warm-up 2 of \(session.plan.lifts[first.lift].warmups)")
    #expect(snap.restEndsAt == now.addingTimeInterval(30))
    #expect(WorkoutTiming.warmupRest < WorkoutTiming.coreRest)
    #expect(WorkoutTiming.warmupRest < WorkoutTiming.minimumRest)
}

@MainActor @Test func onlyTheCurrentRestExpiresAndTheNextSetStaysReady() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    var now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }
    store.choose(store.log.gyms[2])
    store.switchTo(.push)
    store.start()
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    let second = try #require(store.log.active?.next)
    let deadline = try #require(store.log.active?.restUntil)
    #expect(store.adjustRest(by: 15))
    now = deadline
    #expect(!store.expireRestIfNeeded())
    now = deadline.addingTimeInterval(15)
    #expect(store.expireRestIfNeeded())
    #expect(!store.expireRestIfNeeded())
    await store.restActivity.flush()
    #expect(store.restActivity.activeSnapshot == nil)
    let restored = try #require(file.load().active)
    #expect(restored.restStartedAt == nil && restored.restUntil == nil)
    #expect(restored.next == second && restored.completed.count == 1)
}

@MainActor @Test func delayedLiveActivityAdjustmentCannotRestartAnExpiredRest() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    var now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }
    store.choose(store.log.gyms[2])
    store.switchTo(.push)
    store.start()
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    let snapshot = try #require(store.restActivity.activeSnapshot)
    let next = try #require(store.log.active?.next)

    // A queued tap can arrive after zero, before the suspended app resumes.
    now = snapshot.restEndsAt
    await store.adjustRestFromIntent(by: 15, sessionID: snapshot.sessionID.uuidString, restToken: snapshot.restToken)

    #expect(client.activities.isEmpty)
    #expect(store.log.active?.restUntil == nil)
    let restored = try #require(file.load().active)
    #expect(restored.restStartedAt == nil && restored.restUntil == nil)
    #expect(restored.next == next)
}

@MainActor @Test func restAdjustmentsClampSubtractToSkipAndRespectExpiry() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    var now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }

    store.choose(store.log.gyms[2])
    store.switchTo(.push)
    store.start()
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    let initialUntil = try #require(store.log.active?.restUntil)
    let initialStart = try #require(store.log.active?.restStartedAt)

    // delta 0 is a no-op
    #expect(store.adjustRest(by: 0))
    #expect(store.log.active?.restUntil == initialUntil)
    #expect(store.log.active?.restStartedAt == initialStart)

    // +15s extends restUntil and keeps original restStartedAt
    #expect(store.adjustRest(by: TrainingSession.restAdjustmentStep))
    await store.restActivity.flush()
    #expect(store.log.active?.restUntil == initialUntil.addingTimeInterval(15))
    #expect(store.log.active?.restStartedAt == initialStart)
    #expect(store.restActivity.activeSnapshot?.restEndsAt == initialUntil.addingTimeInterval(15))

    // Clamp to maximumRestDuration (15 minutes from now)
    #expect(store.adjustRest(by: 3_600))
    await store.restActivity.flush()
    #expect(store.log.active?.restUntil == now.addingTimeInterval(TrainingSession.maximumRestDuration))

    // Subtract beyond remaining clears both restUntil and restStartedAt
    #expect(store.adjustRest(by: -3_600))
    await store.restActivity.flush()
    #expect(store.log.active?.restUntil == nil)
    #expect(store.log.active?.restStartedAt == nil)
    #expect(store.restActivity.activeSnapshot == nil)
    #expect(store.restActivity.status == .idle)
    #expect(client.activities.isEmpty)

    // Both controls can race the expiry task. Neither should start a new timer.
    for adjustment in [15, -15] {
        let position = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(position, load: 0, reps: 10, at: now) })
        await store.restActivity.flush()
        let expiredUntil = try #require(store.log.active?.restUntil)
        now = expiredUntil.addingTimeInterval(5)
        #expect(store.adjustRest(by: adjustment))
        await store.restActivity.flush()
        #expect(store.log.active?.restUntil == nil)
        #expect(store.log.active?.restStartedAt == nil)
        #expect(store.restActivity.activeSnapshot == nil)
        #expect(client.activities.isEmpty)
    }

    // Leave 10 seconds between this set's scheduled rest and the 30-day limit.
    let session = try #require(store.log.active)
    let next = try #require(session.next)
    let rest = session.plan.timing.rest(after: next.set, in: session.plan.lifts[next.lift])
    let limit = session.startedAt.addingTimeInterval(86_400 * 30)
    now = limit.addingTimeInterval(-TimeInterval(rest + 10))
    #expect(store.save { try $0.record(next, load: 0, reps: 10, at: now) })
    #expect(store.adjustRest(by: 15))
    #expect(store.log.active?.restUntil == limit.addingTimeInterval(-1))
    #expect(store.log.active?.isValid == true)
}

@MainActor @Test func skipUndoCompleteAndEndClearRestActivity() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }

    store.choose(store.log.gyms[2])
    store.setDuration(20)
    store.switchTo(.push)
    store.start()

    // Skip
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    #expect(client.activities.count == 1)
    #expect(store.skipRest())
    await store.restActivity.flush()
    #expect(store.log.active?.restUntil == nil)
    #expect(store.log.active?.restStartedAt == nil)
    #expect(client.activities.isEmpty)

    // Undo
    let second = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(second, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    #expect(client.activities.count == 1)
    #expect(store.save { try $0.undo() })
    await store.restActivity.flush()
    #expect(store.log.active?.restUntil == nil)
    #expect(store.log.active?.restStartedAt == nil)
    #expect(client.activities.isEmpty)

    // Complete all remaining sets -> final set clears rest and ends activity
    while let position = store.log.active?.next {
        let saved = store.save { try $0.record(position, load: 0, reps: 10, at: now) }
        #expect(saved)
        if !saved { break }
    }
    await store.restActivity.flush()
    #expect(store.log.active?.restUntil == nil)
    #expect(store.log.active?.restStartedAt == nil)
    #expect(client.activities.isEmpty)

    // Early end while resting ends activity and clears state
    store.end()
    store.start()
    let nextSet = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(nextSet, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    #expect(client.activities.count == 1)
    store.end()
    await store.restActivity.flush()
    #expect(store.log.active == nil)
    #expect(client.activities.isEmpty)
}

@MainActor @Test func activePlanChangesUpdateAndClearRestActivity() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    let store = makeStore(file: file, client: client) { now }

    store.choose(store.log.gyms[2])
    store.switchTo(.full)
    store.start()
    let active = try #require(store.log.active)
    #expect(active.plan.lifts.count >= 3)

    // Log all sets of lift 0 except pause on rest before lift 1
    let lift0Count = active.plan.lifts[0].sets.count
    for _ in 0..<lift0Count {
        let pos = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(pos, load: 0, reps: 10, at: now) })
    }
    await store.restActivity.flush()
    let originalNextTitle = try #require(store.restActivity.activeSnapshot?.nextExerciseTitle)

    // Pair lifts 1 and 2 into a superset -> supersetRoundLabel appears
    #expect(store.toggleActiveSuperset(at: 1))
    await store.restActivity.flush()
    #expect(store.restActivity.activeSnapshot?.supersetRoundLabel == "Superset · Round 1 of \(store.log.active!.plan.lifts[1].workingSets)")

    // Unpair and reorder lifts 1 and 2 -> nextExerciseTitle updates
    #expect(store.toggleActiveSuperset(at: 1))
    #expect(store.moveActiveLift(from: 2, to: 1))
    await store.restActivity.flush()
    let reorderedTitle = try #require(store.restActivity.activeSnapshot?.nextExerciseTitle)
    #expect(reorderedTitle != originalNextTitle)

    // Remove all upcoming lifts -> next becomes nil, rest & activity clear
    while let current = store.log.active, current.plan.lifts.count > 1 {
        #expect(store.removeActiveLift(at: current.plan.lifts.count - 1))
    }
    await store.restActivity.flush()
    #expect(store.log.active?.next == nil)
    #expect(store.log.active?.restUntil == nil)
    #expect(store.log.active?.restStartedAt == nil)
    #expect(client.activities.isEmpty)
}

@MainActor @Test func relaunchReattachesCleansOrphansAndDeduplicates() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)

    let firstStore = makeStore(file: file) { now }
    firstStore.choose(firstStore.log.gyms[2])
    firstStore.switchTo(.push)
    firstStore.start()
    let pos = try #require(firstStore.log.active?.next)
    #expect(firstStore.save { try $0.record(pos, load: 0, reps: 10, at: now) })
    let session = try #require(firstStore.log.active)
    let exactSnapshot = try #require(RestActivitySnapshot.make(from: session, at: now))

    // Matching record + duplicate + orphan -> keeps matching without start/update, ends duplicate & orphan
    let reattachClient = MockRestActivityClient(activities: [
        RestActivityRecord(id: "orphan-1", sessionID: UUID(), snapshot: nil),
        RestActivityRecord(id: "keep-1", sessionID: session.id, snapshot: exactSnapshot),
        RestActivityRecord(id: "dup-1", sessionID: session.id, snapshot: exactSnapshot)
    ])
    let resumed = makeStore(file: file, client: reattachClient) { now }
    await resumed.restActivity.flush()
    #expect(resumed.restActivity.status == .active)
    #expect(resumed.restActivity.activeSnapshot == exactSnapshot)
    #expect(reattachClient.activities.map(\.id) == ["keep-1"])
    #expect(reattachClient.events == [.end(id: "orphan-1"), .end(id: "dup-1")])

    // Outdated record triggers update
    let staleSnapshot = RestActivitySnapshot(
        sessionID: session.id,
        restToken: exactSnapshot.restToken,
        restStartedAt: exactSnapshot.restStartedAt,
        restEndsAt: exactSnapshot.restEndsAt.addingTimeInterval(-30),
        nextExerciseTitle: exactSnapshot.nextExerciseTitle,
        nextSetLabel: exactSnapshot.nextSetLabel,
        supersetRoundLabel: nil,
        completedSets: 0,
        totalSets: exactSnapshot.totalSets,
        group: exactSnapshot.group
    )
    let updateClient = MockRestActivityClient(activities: [
        RestActivityRecord(id: "stale-1", sessionID: session.id, snapshot: staleSnapshot)
    ])
    let resumedUpdate = makeStore(file: file, client: updateClient) { now }
    await resumedUpdate.restActivity.flush()
    #expect(updateClient.events == [.update(id: "stale-1", snapshot: exactSnapshot)])

    // Import/reset clears lingering activities when no active workout
    let idleOrphanClient = MockRestActivityClient(activities: [
        RestActivityRecord(id: "orphan-after-end", sessionID: UUID(), snapshot: nil)
    ])
    #expect(resumed.skipRest())
    resumed.end()
    let idleStore = makeStore(file: file, client: idleOrphanClient) { now }
    await idleStore.restActivity.flush()
    #expect(idleOrphanClient.activities.isEmpty)
    #expect(idleStore.restActivity.status == .idle)

    // Inject orphan then resetAllLocalData / applyImport reconciles it away
    idleOrphanClient.activities = [RestActivityRecord(id: "orphan-reset", sessionID: UUID(), snapshot: nil)]
    #expect(idleStore.resetAllLocalData())
    await idleStore.restActivity.flush()
    #expect(idleOrphanClient.activities.isEmpty)

    idleOrphanClient.activities = [RestActivityRecord(id: "orphan-import", sessionID: UUID(), snapshot: nil)]
    let previewData = try JSONEncoder().encode(TrainingLog())
    let preview = try LogImportPreview.inspect(previewData)
    #expect(idleStore.applyImport(preview))
    await idleStore.restActivity.flush()
    #expect(idleOrphanClient.activities.isEmpty)
}

@MainActor @Test func rapidOperationsSerializeWithoutOverlapOrOrphans() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestActivityClient()
    var startGate: CheckedContinuation<Void, Never>?
    var startedOnce: CheckedContinuation<Void, Never>?
    var hasStarted = false
    client.onStart = { _ in
        if !hasStarted {
            hasStarted = true
            startedOnce?.resume()
            startedOnce = nil
            await withCheckedContinuation { continuation in
                startGate = continuation
            }
        }
    }
    client.onUpdate = { _, _ in await Task.yield() }
    client.onEnd = { _ in await Task.yield() }
    let store = makeStore(file: file, client: client) { now }

    store.choose(store.log.gyms[2])
    store.switchTo(.push)
    store.start()
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })

    // Wait until the first start() is actually in flight.
    await withCheckedContinuation { continuation in
        if hasStarted {
            continuation.resume()
        } else {
            startedOnce = continuation
        }
    }

    // Fire rapid adjustments while start() is still suspended.
    #expect(store.adjustRest(by: 15))
    #expect(store.adjustRest(by: 15))
    #expect(store.skipRest())
    #expect(store.save { try $0.undo() })
    await Task.yield()
    #expect(client.maxOverlap == 1)

    startGate?.resume()
    startGate = nil
    await store.restActivity.flush()

    #expect(client.maxOverlap == 1)
    #expect(client.activities.isEmpty)
    #expect(store.restActivity.activeSnapshot == nil)
    #expect(store.restActivity.status == .idle)
}

@MainActor @Test func fallbacksForUnsupportedDisabledAndThrowingClients() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)

    // nil client -> unsupported
    let nilStore = makeStore(file: file, client: nil) { now }
    nilStore.choose(nilStore.log.gyms[2])
    nilStore.switchTo(.push)
    nilStore.start()
    let first = try #require(nilStore.log.active?.next)
    #expect(nilStore.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await nilStore.restActivity.flush()
    #expect(nilStore.restActivity.status == .unsupported)
    #expect(nilStore.message == nil)

    // isSupported = false -> unsupported
    let unsupportedClient = MockRestActivityClient(isSupported: false, areActivitiesEnabled: false)
    let unsupportedStore = makeStore(file: file, client: unsupportedClient) { now }
    await unsupportedStore.restActivity.flush()
    #expect(unsupportedStore.restActivity.status == .unsupported)
    #expect(unsupportedStore.message == nil)

    // areActivitiesEnabled = false -> disabledByUser
    let disabledClient = MockRestActivityClient(isSupported: true, areActivitiesEnabled: false)
    let disabledStore = makeStore(file: file, client: disabledClient) { now }
    await disabledStore.restActivity.flush()
    #expect(disabledStore.restActivity.status == .disabledByUser)
    #expect(disabledStore.message == nil)
    #expect(disabledClient.events.isEmpty)

    // start throws -> unavailable, no user-facing error alert
    let failingStart = MockRestActivityClient()
    failingStart.startError = FakeError()
    let failingStore = makeStore(file: file, client: failingStart) { now }
    await failingStore.restActivity.flush()
    #expect(failingStore.restActivity.status == .unavailable)
    #expect(failingStore.message == nil)

    // update throws (e.g. dismissed on Lock Screen) -> ends old and restarts fresh
    let session = try #require(failingStore.log.active)
    let snap = try #require(RestActivitySnapshot.make(from: session, at: now))
    let dismissedClient = MockRestActivityClient(activities: [
        RestActivityRecord(
            id: "dismissed-1",
            sessionID: session.id,
            snapshot: RestActivitySnapshot(
                sessionID: session.id,
                restToken: snap.restToken,
                restStartedAt: snap.restStartedAt,
                restEndsAt: snap.restEndsAt.addingTimeInterval(-10),
                nextExerciseTitle: snap.nextExerciseTitle,
                nextSetLabel: snap.nextSetLabel,
                supersetRoundLabel: nil,
                completedSets: 0,
                totalSets: snap.totalSets,
                group: snap.group
            )
        )
    ])
    dismissedClient.updateError = FakeError()
    let retryStore = makeStore(file: file, client: dismissedClient) { now }
    await retryStore.restActivity.flush()
    #expect(retryStore.restActivity.status == .active)
    #expect(dismissedClient.activities.count == 1)
    #expect(dismissedClient.activities[0].id != "dismissed-1")
    #expect(dismissedClient.events == [
        .update(id: "dismissed-1", snapshot: snap),
        .end(id: "dismissed-1"),
        .start(snap)
    ])

    // Failed save must NOT reconcile Live Activity
    let noSyncClient = MockRestActivityClient()
    let noSyncStore = makeStore(file: file, client: noSyncClient) { now }
    await noSyncStore.restActivity.flush()
    noSyncClient.events.removeAll()
    #expect(!noSyncStore.save { try $0.undo(); throw TrainingError.staleSet })
    await noSyncStore.restActivity.flush()
    #expect(noSyncClient.events.isEmpty)
}

@MainActor @Test func loadFailureDoesNotSyncOrEndExistingLiveActivity() async throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    try Data("{corrupt-json".utf8).write(to: file.url)

    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let existingID = "existing-active"
    let existingSessionID = UUID()
    let snapshot = RestActivitySnapshot(
        sessionID: existingSessionID,
        restToken: UUID().uuidString,
        restStartedAt: now.addingTimeInterval(-30),
        restEndsAt: now.addingTimeInterval(60),
        nextExerciseTitle: "Push-up",
        nextSetLabel: "Work set 2 of 3",
        supersetRoundLabel: nil,
        completedSets: 1,
        totalSets: 18,
        group: .push
    )
    let client = MockRestActivityClient(activities: [
        RestActivityRecord(id: existingID, sessionID: existingSessionID, snapshot: snapshot)
    ])

    let store = makeStore(file: file, client: client) { now }
    #expect(store.loadFailed)
    await store.restActivity.flush()
    #expect(client.events.isEmpty)
    #expect(client.activities.map(\.id) == [existingID])

    store.syncRestActivity()
    await store.restActivity.flush()
    #expect(client.events.isEmpty)
    #expect(client.activities.map(\.id) == [existingID])
}

@Test func legacySessionWithoutRestStartedAtDecodesAndValidates() throws {
    let gym = Gym(name: "Bodyweight", equipment: [], unit: .lb)
    let planner = Planner(gym: gym, split: .push, minutes: 30, preferences: [:], recovery: [:])
    let plan = try planner.makePlan(exercises: planner.exercises(), loads: [:])
    let startedAt = Date(timeIntervalSinceReferenceDate: 800_000_000)
    var session = try TrainingSession(plan: plan, startedAt: startedAt)
    let first = try #require(session.next)
    try session.record(first, load: 0, reps: 10, effort: nil, at: startedAt.addingTimeInterval(30))
    #expect(session.restStartedAt != nil)

    // Strip restStartedAt to simulate a legacy v1 snapshot
    var json = try #require(try JSONSerialization.jsonObject(with: JSONEncoder().encode(session)) as? [String: Any])
    json.removeValue(forKey: "restStartedAt")
    let legacyData = try JSONSerialization.data(withJSONObject: json)
    var decoded = try JSONDecoder().decode(TrainingSession.self, from: legacyData)
    #expect(decoded.restStartedAt == nil)
    #expect(decoded.restUntil != nil)
    #expect(decoded.isValid)

    let snap = try #require(RestActivitySnapshot.make(from: decoded, at: startedAt.addingTimeInterval(40)))
    #expect(snap.restStartedAt == startedAt.addingTimeInterval(30))

    // Adjusting rest backfills restStartedAt cleanly
    decoded.adjustRest(by: 15, at: startedAt.addingTimeInterval(40))
    #expect(decoded.restStartedAt == startedAt.addingTimeInterval(30))
    #expect(decoded.isValid)

    // Invalid: restStartedAt > restUntil rejected
    var invalidOrder = json
    invalidOrder["restStartedAt"] = (decoded.restUntil!.addingTimeInterval(10)).timeIntervalSinceReferenceDate
    let badOrder = try JSONDecoder().decode(TrainingSession.self, from: JSONSerialization.data(withJSONObject: invalidOrder))
    #expect(!badOrder.isValid)

    // Invalid: restStartedAt without restUntil rejected
    var orphanStart = json
    orphanStart.removeValue(forKey: "restUntil")
    orphanStart["restStartedAt"] = startedAt.timeIntervalSinceReferenceDate
    let badOrphan = try JSONDecoder().decode(TrainingSession.self, from: JSONSerialization.data(withJSONObject: orphanStart))
    #expect(!badOrphan.isValid)
}

@MainActor @Test func expiredRestWriteFailureAtLaunchStaysInline() throws {
    let (dir, file) = tempLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let setup = makeStore(file: file) { now }
    setup.choose(setup.log.gyms[2])
    setup.switchTo(.push)
    setup.start()
    let first = try #require(setup.log.active?.next)
    #expect(setup.save { try $0.record(first, load: 0, reps: 10, at: now) })
    let deadline = try #require(setup.log.active?.restUntil)
    let restored = makeStore(file: file) { deadline }
    // Block atomic replacement of this test log, then let the retry succeed.
    try FileManager.default.removeItem(at: file.url)
    try FileManager.default.createDirectory(at: file.url, withIntermediateDirectories: false)
    #expect(!restored.expireRestIfNeeded())
    #expect(restored.message == nil)
    #expect(restored.restExpiryIssue != nil)
    #expect(restored.log.active?.restUntil == deadline)
    try FileManager.default.removeItem(at: file.url)
    #expect(restored.expireRestIfNeeded())
    #expect(restored.restExpiryIssue == nil)
}
