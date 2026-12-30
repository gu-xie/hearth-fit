import Foundation
import Testing
@testable import HearthFitCore

@MainActor
private final class MockRestAlertClient: RestAlertClient {
    enum Event: Equatable {
        case authorizationStatus
        case requestAuthorization
        case schedule(RestAlertSnapshot)
        case cancelAll
    }

    var auth: RestAlertAuthorization
    var grantOnRequest: Bool
    var events: [Event] = []
    var scheduled: RestAlertSnapshot?
    var scheduledNow: Date?
    var scheduleError: (any Error)?
    var requestCount = 0
    var onStatusCheck: (() -> Void)?
    var onRequestAuthorization: (() async -> Void)?
    var onSchedule: ((RestAlertSnapshot) async -> Void)?
    var onCancel: (() async -> Void)?
    private var activeOverlap = 0
    private(set) var maxOverlap = 0

    init(auth: RestAlertAuthorization = .authorized, grantOnRequest: Bool = true) {
        self.auth = auth
        self.grantOnRequest = grantOnRequest
    }

    func authorizationStatus() async -> RestAlertAuthorization {
        events.append(.authorizationStatus)
        let check = onStatusCheck
        onStatusCheck = nil
        check?()
        return auth
    }

    func requestAuthorization() async -> Bool {
        requestCount += 1
        events.append(.requestAuthorization)
        if let onRequestAuthorization { await onRequestAuthorization() }
        auth = grantOnRequest ? .authorized : .denied
        return grantOnRequest
    }

    func schedule(_ snapshot: RestAlertSnapshot, now: Date) async throws {
        activeOverlap += 1
        maxOverlap = max(maxOverlap, activeOverlap)
        defer { activeOverlap -= 1 }
        events.append(.schedule(snapshot))
        if let onSchedule { await onSchedule(snapshot) }
        if let scheduleError { throw scheduleError }
        scheduled = snapshot
        scheduledNow = now
    }

    func cancelAll() async {
        activeOverlap += 1
        maxOverlap = max(maxOverlap, activeOverlap)
        defer { activeOverlap -= 1 }
        events.append(.cancelAll)
        if let onCancel { await onCancel() }
        scheduled = nil
    }
}

@MainActor
private func tempAlertLog() -> (URL, LocalLog) {
    let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    return (dir, LocalLog(url: dir.appending(path: "training.json")))
}

@MainActor @Test func restAlertSnapshotIsPrivacySafeAndNilWhenInactive() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    var now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestAlertClient(auth: .authorized)
    let store = WorkoutStore(file: file, restAlertClient: client) { now }

    #expect(RestAlertSnapshot.make(from: nil, at: now) == nil)

    let customGym = Gym(name: "PrivateBasementGym99", equipment: [], unit: .lb)
    #expect(store.choose(customGym))
    #expect(store.setStrengthProfile(StrengthProfile(experience: .new, preferredName: "TaylorSecretName")))
    #expect(store.setPreference(.preferred, for: .pushUp, note: "WristSensitivityNote"))
    store.switchTo(.push)
    store.start()

    // Before logging a set, no rest is active.
    #expect(RestAlertSnapshot.make(from: store.log.active, at: now) == nil)

    let session = try #require(store.log.active)
    let first = try #require(session.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restAlerts.flush()

    let snapshot = try #require(RestAlertSnapshot.make(from: store.log.active, at: now))
    #expect(snapshot.sessionID == session.id)
    #expect(snapshot.title == "Rest complete")
    #expect(snapshot.body.hasPrefix(session.plan.lifts[first.lift].exercise.title + " · Work set 2 of "))
    #expect(snapshot.fireAt == store.log.active?.restUntil)

    let rendered = String(describing: snapshot)
    #expect(!rendered.contains("PrivateBasementGym99"))
    #expect(!rendered.contains("TaylorSecretName"))
    #expect(!rendered.contains("WristSensitivityNote"))
    let fields = Set(Mirror(reflecting: snapshot).children.compactMap(\.label))
    #expect(fields == ["sessionID", "fireAt", "title", "body"])

    // Expired rest yields nil.
    now = snapshot.fireAt
    #expect(RestAlertSnapshot.make(from: store.log.active, at: now) == nil)
    now = snapshot.fireAt.addingTimeInterval(5)
    #expect(RestAlertSnapshot.make(from: store.log.active, at: now) == nil)

    // Skipped rest yields nil.
    now = snapshot.fireAt.addingTimeInterval(-30)
    #expect(store.skipRest())
    #expect(RestAlertSnapshot.make(from: store.log.active, at: now) == nil)

    // Finished session yields nil.
    let second = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(second, load: 0, reps: 10, at: now) })
    store.end()
    await store.restAlerts.flush()
    #expect(RestAlertSnapshot.make(from: store.log.history.first, at: now) == nil)
}

@MainActor @Test func restAlertSchedulesReschedulesAndCancelsOnWorkoutEvents() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestAlertClient(auth: .authorized)
    let store = WorkoutStore(file: file, restAlertClient: client) { now }

    store.choose(store.log.gyms[2])
    store.setDuration(20)
    store.switchTo(.push)
    store.start()

    // Logging set schedules rest alert.
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restAlerts.flush()
    let initial = try #require(client.scheduled)
    #expect(store.restAlerts.scheduledSnapshot == initial)

    // +15s reschedules alert later.
    #expect(store.adjustRest(by: 15))
    await store.restAlerts.flush()
    let extended = try #require(client.scheduled)
    #expect(extended.fireAt == initial.fireAt.addingTimeInterval(15))
    #expect(store.restAlerts.scheduledSnapshot == extended)

    // -15s reschedules alert earlier.
    #expect(store.adjustRest(by: -15))
    await store.restAlerts.flush()
    let shortened = try #require(client.scheduled)
    #expect(shortened.fireAt == initial.fireAt)

    // Skip cancels.
    #expect(store.skipRest())
    await store.restAlerts.flush()
    #expect(client.scheduled == nil)
    #expect(store.restAlerts.scheduledSnapshot == nil)

    // Log then undo cancels.
    let second = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(second, load: 0, reps: 10, at: now) })
    await store.restAlerts.flush()
    #expect(client.scheduled != nil)
    #expect(store.save { try $0.undo() })
    await store.restAlerts.flush()
    #expect(client.scheduled == nil)

    // Log then finish cancels.
    let third = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(third, load: 0, reps: 10, at: now) })
    await store.restAlerts.flush()
    #expect(client.scheduled != nil)
    store.end()
    await store.restAlerts.flush()
    #expect(client.scheduled == nil)
    #expect(store.restAlerts.scheduledSnapshot == nil)
}

@MainActor @Test func restAlertPromptsOnceAndRespectsDeniedStatus() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)

    // Not determined + passive sync must NOT prompt.
    let passiveClient = MockRestAlertClient(auth: .notDetermined, grantOnRequest: false)
    let passiveStore = WorkoutStore(file: file, restAlertClient: passiveClient) { now }
    passiveStore.choose(passiveStore.log.gyms[2])
    passiveStore.switchTo(.push)
    passiveStore.start()
    let first = try #require(passiveStore.log.active?.next)
    #expect(passiveStore.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await passiveStore.restAlerts.flush()
    #expect(passiveClient.requestCount == 0)
    #expect(passiveClient.scheduled == nil)

    // Extending a timer, including via the Lock Screen, is not consent.
    #expect(passiveStore.adjustRest(by: 15))
    await passiveStore.restAlerts.flush()
    #expect(passiveClient.requestCount == 0)
    #expect(passiveStore.canRequestRestNotifications)

    passiveStore.requestRestNotifications()
    await passiveStore.restAlerts.flush()
    #expect(passiveClient.requestCount == 1)
    #expect(passiveStore.restAlerts.status == .denied)
    #expect(!passiveStore.canRequestRestNotifications)
    #expect(passiveClient.scheduled == nil)

    // Subsequent active requests must NOT prompt again while denied.
    passiveStore.requestRestNotifications()
    #expect(passiveStore.adjustRest(by: 15))
    await passiveStore.restAlerts.flush()
    #expect(passiveClient.requestCount == 1)
    #expect(passiveClient.scheduled == nil)

    // Fresh coordinator starting with .notDetermined + granted schedules immediately after single prompt.
    let grantedClient = MockRestAlertClient(auth: .notDetermined, grantOnRequest: true)
    let grantedCoordinator = RestAlertCoordinator(client: grantedClient, now: { now })
    grantedCoordinator.reconcile(session: passiveStore.log.active, enabled: true, at: now, requestPermissionIfNeeded: true)
    await grantedCoordinator.flush()
    #expect(grantedClient.requestCount == 1)
    #expect(grantedCoordinator.status == .authorized)
    #expect(grantedClient.scheduled != nil)

    // Calling reconcile again stays at 1 prompt.
    grantedCoordinator.reconcile(session: passiveStore.log.active, enabled: true, at: now, requestPermissionIfNeeded: true)
    await grantedCoordinator.flush()
    #expect(grantedClient.requestCount == 1)

    // Fresh coordinator starting with .denied never prompts.
    let deniedClient = MockRestAlertClient(auth: .denied, grantOnRequest: true)
    let deniedCoordinator = RestAlertCoordinator(client: deniedClient, now: { now })
    deniedCoordinator.reconcile(session: passiveStore.log.active, enabled: true, at: now, requestPermissionIfNeeded: true)
    await deniedCoordinator.flush()
    #expect(deniedClient.requestCount == 0)
    #expect(deniedCoordinator.status == .denied)
    #expect(deniedClient.scheduled == nil)
}

@MainActor @Test func restNotificationsCanBeRequestedFromSettingsBeforeTraining() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestAlertClient(auth: .notDetermined)
    let store = WorkoutStore(file: file, restAlertClient: client) { now }
    #expect(store.setRestAlertsEnabled(false))
    store.requestRestNotifications()
    await store.restAlerts.flush()
    #expect(client.requestCount == 0)
    #expect(!store.canRequestRestNotifications)
    #expect(store.setRestAlertsEnabled(true))
    await store.restAlerts.flush()
    #expect(client.requestCount == 0)
    store.requestRestNotifications()
    await store.restAlerts.flush()
    #expect(client.requestCount == 1)
    #expect(client.scheduled == nil)
    #expect(!store.canRequestRestNotifications)
    store.choose(store.log.gyms[2])
    store.start()
    let set = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(set, load: 0, reps: 9, at: now) })
    await store.restAlerts.flush()
    #expect(client.requestCount == 1)
    #expect(client.scheduled?.fireAt == store.log.active?.restUntil)
    #expect(client.scheduled != nil)
}

@MainActor @Test func notificationOptInUsesTheLatestRestAndCanBeCancelledDuringTheStatusCheck() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestAlertClient(auth: .notDetermined)
    let store = WorkoutStore(file: file, restAlertClient: client) { now }
    store.choose(store.log.gyms[2])
    store.start()
    let set = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(set, load: 0, reps: 10, at: now) })
    await store.restAlerts.flush()
    let original = try #require(store.log.active?.restUntil)

    client.onStatusCheck = {
        #expect(store.setRestAlertsEnabled(false))
        #expect(store.setRestAlertsEnabled(true))
    }
    store.requestRestNotifications()
    await store.restAlerts.flush()
    #expect(client.requestCount == 0)
    #expect(client.scheduled == nil)

    client.onStatusCheck = { #expect(store.adjustRest(by: 15)) }
    store.requestRestNotifications()
    await store.restAlerts.flush()
    #expect(client.requestCount == 1)
    #expect(client.scheduled?.fireAt == original.addingTimeInterval(15))
}

@MainActor @Test func restAlertSerializesRapidUpdatesWithoutOverlap() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestAlertClient(auth: .authorized)
    var gate: CheckedContinuation<Void, Never>?
    var startedOnce: CheckedContinuation<Void, Never>?
    var paused = false
    client.onSchedule = { _ in
        if !paused {
            paused = true
            startedOnce?.resume()
            startedOnce = nil
            await withCheckedContinuation { gate = $0 }
        }
    }
    let store = WorkoutStore(file: file, restAlertClient: client) { now }
    store.choose(store.log.gyms[2])
    store.switchTo(.push)
    store.start()
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })

    await withCheckedContinuation { continuation in
        if paused {
            continuation.resume()
        } else {
            startedOnce = continuation
        }
    }

    #expect(store.adjustRest(by: 15))
    #expect(store.adjustRest(by: 15))
    #expect(store.skipRest())
    await Task.yield()
    #expect(client.maxOverlap == 1)

    gate?.resume()
    gate = nil
    await store.restAlerts.flush()

    #expect(client.maxOverlap == 1)
    #expect(client.scheduled == nil)
    #expect(store.restAlerts.scheduledSnapshot == nil)
}

@MainActor @Test func legacyLogDefaultsRestAlertsEnabledAndTogglePersists() async throws {
    // Strip restAlertsEnabled to simulate a legacy v1 snapshot.
    var json = try #require(try JSONSerialization.jsonObject(with: JSONEncoder().encode(TrainingLog())) as? [String: Any])
    json.removeValue(forKey: "restAlertsEnabled")
    let legacyData = try JSONSerialization.data(withJSONObject: json)
    let decoded = try LocalLog.decode(legacyData)
    #expect(decoded.restAlertsEnabled == nil)
    #expect(decoded.effectiveRestAlertsEnabled == true)

    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let client = MockRestAlertClient(auth: .authorized)
    let store = WorkoutStore(file: file, restAlertClient: client) { now }
    store.choose(store.log.gyms[2])
    store.switchTo(.push)
    store.start()
    let first = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(first, load: 0, reps: 10, at: now) })
    await store.restAlerts.flush()
    #expect(client.scheduled != nil)

    // Disable -> persists false and cancels scheduled notification immediately.
    #expect(store.setRestAlertsEnabled(false))
    await store.restAlerts.flush()
    #expect(store.log.restAlertsEnabled == false)
    #expect(store.log.effectiveRestAlertsEnabled == false)
    #expect(client.scheduled == nil)

    // Reload from disk preserves disabled setting.
    let reloaded = WorkoutStore(file: file, restAlertClient: client) { now }
    await reloaded.restAlerts.flush()
    #expect(reloaded.log.restAlertsEnabled == false)
    #expect(reloaded.log.effectiveRestAlertsEnabled == false)
    #expect(client.scheduled == nil)

    // Re-enable -> persists nil (default on) and reschedules active rest alert immediately.
    #expect(reloaded.setRestAlertsEnabled(true))
    await reloaded.restAlerts.flush()
    #expect(reloaded.log.restAlertsEnabled == nil)
    #expect(reloaded.log.effectiveRestAlertsEnabled == true)
    #expect(client.scheduled != nil)
}

@MainActor
private final class IntentMockRestActivityClient: RestActivityClient {
    var isSupported: Bool { true }
    var areActivitiesEnabled: Bool { true }
    var activities: [RestActivityRecord] = []
    var onStart: ((RestActivitySnapshot) async -> Void)?
    var onUpdate: ((String, RestActivitySnapshot) async -> Void)?
    var onEnd: ((String) async -> Void)?
    private var nextID = 1

    func existingActivities() -> [RestActivityRecord] { activities }

    func start(_ snapshot: RestActivitySnapshot) async throws -> String {
        if let onStart { await onStart(snapshot) }
        let id = "intent-activity-\(nextID)"
        nextID += 1
        activities.append(RestActivityRecord(id: id, sessionID: snapshot.sessionID, snapshot: snapshot))
        return id
    }

    func update(id: String, snapshot: RestActivitySnapshot) async throws {
        if let onUpdate { await onUpdate(id, snapshot) }
        if let idx = activities.firstIndex(where: { $0.id == id }) {
            activities[idx] = RestActivityRecord(id: id, sessionID: snapshot.sessionID, snapshot: snapshot)
        }
    }

    func end(id: String) async {
        if let onEnd { await onEnd(id) }
        activities.removeAll { $0.id == id }
    }
}

private struct ScheduleFailureError: Error {}

@MainActor @Test func restTimerIntentsAwaitBothFlushesSerializeAndRejectStaleTokens() async throws {
    let (dir, file) = tempAlertLog()
    defer { try? FileManager.default.removeItem(at: dir) }
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    let activityClient = IntentMockRestActivityClient()
    let alertClient = MockRestAlertClient(auth: .authorized)
    let store = WorkoutStore(
        file: file,
        restActivityClient: activityClient,
        restAlertClient: alertClient,
        now: { now }
    )

    store.choose(store.log.gyms[2])
    store.setDuration(20)
    store.switchTo(.push)
    store.start()

    let firstSession = try #require(store.log.active)
    let firstSet = try #require(firstSession.next)
    #expect(store.save { try $0.record(firstSet, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    await store.restAlerts.flush()

    let sessionID = firstSession.id.uuidString
    let token1 = try #require(store.log.active?.currentRestToken)
    let initialUntil = try #require(store.log.active?.restUntil)

    // Gate both clients deterministically to verify intent awaits full completion of both flushes.
    var activityUpdateFinished = false
    var alertScheduleFinished = false
    var activityGate: CheckedContinuation<Void, Never>?
    var alertGate: CheckedContinuation<Void, Never>?
    var activityEntered = false
    var alertEntered = false
    var onActivityEntered: CheckedContinuation<Void, Never>?
    var onAlertEntered: CheckedContinuation<Void, Never>?
    activityClient.onUpdate = { _, _ in
        activityEntered = true
        onActivityEntered?.resume()
        onActivityEntered = nil
        await withCheckedContinuation { activityGate = $0 }
        activityUpdateFinished = true
    }
    alertClient.onSchedule = { _ in
        alertEntered = true
        onAlertEntered?.resume()
        onAlertEntered = nil
        await withCheckedContinuation { alertGate = $0 }
        alertScheduleFinished = true
    }

    var intentDone = false
    let initialAdjustTask = Task {
        await store.adjustRestFromIntent(by: 15, sessionID: sessionID, restToken: token1)
        intentDone = true
    }
    await withCheckedContinuation { continuation in
        if activityEntered { continuation.resume() } else { onActivityEntered = continuation }
    }
    await withCheckedContinuation { continuation in
        if alertEntered { continuation.resume() } else { onAlertEntered = continuation }
    }
    #expect(!intentDone)
    activityGate?.resume()
    activityGate = nil
    await Task.yield()
    #expect(!intentDone)
    alertGate?.resume()
    alertGate = nil
    await initialAdjustTask.value
    #expect(intentDone)
    #expect(activityUpdateFinished)
    #expect(alertScheduleFinished)
    #expect(store.log.active?.restUntil == initialUntil.addingTimeInterval(15))
    #expect(activityClient.activities.first?.snapshot?.restEndsAt == initialUntil.addingTimeInterval(15))
    #expect(alertClient.scheduled?.fireAt == initialUntil.addingTimeInterval(15))

    // Rapid +15s followed by Skip leaves zero active activities and zero pending notifications.
    var updateGate: CheckedContinuation<Void, Never>?
    var updateEntered: CheckedContinuation<Void, Never>?
    var blockedOnce = false
    activityClient.onUpdate = { _, _ in
        if !blockedOnce {
            blockedOnce = true
            updateEntered?.resume()
            updateEntered = nil
            await withCheckedContinuation { updateGate = $0 }
        }
    }
    alertClient.onSchedule = { _ in await Task.yield() }

    let adjustTask = Task {
        await store.adjustRestFromIntent(by: 15, sessionID: sessionID, restToken: token1)
    }
    await withCheckedContinuation { continuation in
        if blockedOnce {
            continuation.resume()
        } else {
            updateEntered = continuation
        }
    }
    let skipTask = Task {
        await store.skipRestFromIntent(sessionID: sessionID, restToken: token1)
    }
    await Task.yield()
    updateGate?.resume()
    updateGate = nil
    await adjustTask.value
    await skipTask.value

    #expect(store.log.active?.restUntil == nil)
    #expect(activityClient.activities.isEmpty)
    #expect(alertClient.scheduled == nil)

    // Log next set -> new token; stale sessionID and stale token1 must be ignored.
    activityClient.onUpdate = nil
    alertClient.onSchedule = nil
    let secondSet = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(secondSet, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    await store.restAlerts.flush()
    let token2 = try #require(store.log.active?.currentRestToken)
    let secondUntil = try #require(store.log.active?.restUntil)
    #expect(token2 != token1)

    // Stale token from previous rest
    await store.adjustRestFromIntent(by: 15, sessionID: sessionID, restToken: token1)
    await store.skipRestFromIntent(sessionID: sessionID, restToken: token1)
    #expect(store.log.active?.restUntil == secondUntil)

    // Stale sessionID
    await store.adjustRestFromIntent(by: 15, sessionID: UUID().uuidString, restToken: token2)
    await store.skipRestFromIntent(sessionID: UUID().uuidString, restToken: token2)
    #expect(store.log.active?.restUntil == secondUntil)

    // Undo and re-log yields a fresh UUID token; token2 must now be rejected.
    #expect(store.save { try $0.undo() })
    let relogged = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(relogged, load: 0, reps: 10, at: now) })
    await store.restActivity.flush()
    await store.restAlerts.flush()
    let token3 = try #require(store.log.active?.currentRestToken)
    let thirdUntil = try #require(store.log.active?.restUntil)
    #expect(token3 != token2)

    await store.skipRestFromIntent(sessionID: sessionID, restToken: token2)
    #expect(store.log.active?.restUntil == thirdUntil)
}

@MainActor @Test func delayedAuthorizationPromptUsesPostPromptClockAndRespectsSkip() async throws {
    let gym = Gym(name: "park", equipment: [], unit: .lb)
    let planner = Planner(gym: gym, split: .push, minutes: 20, preferences: [:], recovery: [:])
    let plan = try planner.makePlan(exercises: planner.exercises(), loads: [:])
    let start = Date(timeIntervalSinceReferenceDate: 800_000_000)

    // Case 1: Prompt takes 20s; remaining time is still > 0, so schedule receives post-prompt clock.
    var clock1 = start
    var session1 = try TrainingSession(plan: plan, startedAt: start)
    let set1 = try #require(session1.next)
    try session1.record(set1, load: 0, reps: 10, effort: nil, at: start)
    let fireAt1 = try #require(session1.restUntil)
    #expect(fireAt1.timeIntervalSince(start) > 20)

    let client1 = MockRestAlertClient(auth: .notDetermined, grantOnRequest: true)
    client1.onRequestAuthorization = {
        clock1 = clock1.addingTimeInterval(20)
    }
    let coord1 = RestAlertCoordinator(client: client1, now: { clock1 })
    coord1.reconcile(session: session1, enabled: true, at: clock1, requestPermissionIfNeeded: true)
    await coord1.flush()
    #expect(client1.scheduled?.fireAt == fireAt1)
    #expect(client1.scheduledNow == start.addingTimeInterval(20))

    // Case 2: Prompt takes longer than the entire rest -> expired alert is discarded.
    var clock2 = start
    let client2 = MockRestAlertClient(auth: .notDetermined, grantOnRequest: true)
    client2.onRequestAuthorization = {
        clock2 = fireAt1.addingTimeInterval(5)
    }
    let coord2 = RestAlertCoordinator(client: client2, now: { clock2 })
    coord2.reconcile(session: session1, enabled: true, at: clock2, requestPermissionIfNeeded: true)
    await coord2.flush()
    #expect(client2.scheduled == nil)
    #expect(coord2.scheduledSnapshot == nil)

    // Case 3: Skip arrives while authorization prompt is open -> bails out without scheduling.
    var promptGate: CheckedContinuation<Void, Never>?
    var promptEntered: CheckedContinuation<Void, Never>?
    var entered = false
    let client3 = MockRestAlertClient(auth: .notDetermined, grantOnRequest: true)
    client3.onRequestAuthorization = {
        entered = true
        promptEntered?.resume()
        promptEntered = nil
        await withCheckedContinuation { promptGate = $0 }
    }
    let coord3 = RestAlertCoordinator(client: client3, now: { start })
    coord3.reconcile(session: session1, enabled: true, at: start, requestPermissionIfNeeded: true)
    await withCheckedContinuation { continuation in
        if entered {
            continuation.resume()
        } else {
            promptEntered = continuation
        }
    }
    coord3.reconcile(session: nil, enabled: true, at: start, requestPermissionIfNeeded: false)
    promptGate?.resume()
    promptGate = nil
    await coord3.flush()

    #expect(client3.scheduled == nil)
    #expect(coord3.scheduledSnapshot == nil)
    #expect(!client3.events.contains {
        if case .schedule = $0 { return true }
        return false
    })
}

@MainActor @Test func throwingScheduleRetriesDeniedCancelsAndSettingsRefreshClearsDenied() async throws {
    let gym = Gym(name: "park", equipment: [], unit: .lb)
    let planner = Planner(gym: gym, split: .push, minutes: 20, preferences: [:], recovery: [:])
    let plan = try planner.makePlan(exercises: planner.exercises(), loads: [:])
    let now = Date(timeIntervalSinceReferenceDate: 800_000_000)
    var session = try TrainingSession(plan: plan, startedAt: now)
    let first = try #require(session.next)
    try session.record(first, load: 0, reps: 10, effort: nil, at: now)

    // Throwing schedule must NOT cache scheduledSnapshot and must retry cleanly.
    let client = MockRestAlertClient(auth: .authorized)
    client.scheduleError = ScheduleFailureError()
    let coordinator = RestAlertCoordinator(client: client, now: { now })
    coordinator.reconcile(session: session, enabled: true, at: now, requestPermissionIfNeeded: false)
    await coordinator.flush()
    #expect(coordinator.scheduledSnapshot == nil)
    #expect(client.scheduled == nil)

    client.scheduleError = nil
    coordinator.reconcile(session: session, enabled: true, at: now, requestPermissionIfNeeded: false)
    await coordinator.flush()
    let scheduled = try #require(client.scheduled)
    #expect(coordinator.scheduledSnapshot == scheduled)

    // Switching to .denied cancels pending alerts and updates status.
    client.auth = .denied
    coordinator.reconcile(session: session, enabled: true, at: now, requestPermissionIfNeeded: false)
    await coordinator.flush()
    #expect(coordinator.status == .denied)
    #expect(client.scheduled == nil)
    #expect(coordinator.scheduledSnapshot == nil)

    // Returning from iOS Settings (.denied -> .authorized) refreshes status even with no active rest.
    client.auth = .authorized
    coordinator.reconcile(session: nil, enabled: true, at: now, requestPermissionIfNeeded: false)
    await coordinator.flush()
    #expect(coordinator.status == .authorized)
    #expect(client.scheduled == nil)
}
