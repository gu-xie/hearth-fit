#if canImport(AppIntents)
import AppIntents
import Foundation

/// Connects Live Activity intents to the in-memory WorkoutStore while the app is alive.
@MainActor
enum RestTimerIntentBridge {
    static var adjustRest: (@MainActor (_ seconds: Int, _ sessionID: String, _ restToken: String) async -> Void)?
    static var skipRest: (@MainActor (_ sessionID: String, _ restToken: String) async -> Void)?
}

/// Extends, shortens, or restarts the active rest timer directly from the Lock Screen
/// or Dynamic Island without opening the app.
struct AdjustRestTimerIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Adjust Rest Timer"
    static let description = IntentDescription("Adjusts the active rest timer by the specified number of seconds.")
    static let openAppWhenRun = false

    @Parameter(title: "Seconds")
    var seconds: Int

    @Parameter(title: "Session ID")
    var sessionID: String

    @Parameter(title: "Rest Token")
    var restToken: String

    init() {
        self.seconds = 0
        self.sessionID = ""
        self.restToken = ""
    }

    init(seconds: Int, sessionID: String, restToken: String) {
        self.seconds = seconds
        self.sessionID = sessionID
        self.restToken = restToken
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        if let handler = RestTimerIntentBridge.adjustRest {
            await handler(seconds, sessionID, restToken)
            return .result()
        }
        #if !HEARTHFIT_WIDGET_EXTENSION
        await RestTimerFallbackExecutor.shared.adjustRest(
            by: seconds,
            sessionID: sessionID,
            restToken: restToken
        )
        #endif
        return .result()
    }
}

/// Skips or dismisses the active rest countdown directly from the Lock Screen
/// or Dynamic Island without opening the app.
struct SkipRestTimerIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Skip Rest Timer"
    static let description = IntentDescription("Skips or dismisses the active rest timer.")
    static let openAppWhenRun = false

    @Parameter(title: "Session ID")
    var sessionID: String

    @Parameter(title: "Rest Token")
    var restToken: String

    init() {
        self.sessionID = ""
        self.restToken = ""
    }

    init(sessionID: String, restToken: String) {
        self.sessionID = sessionID
        self.restToken = restToken
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        if let handler = RestTimerIntentBridge.skipRest {
            await handler(sessionID, restToken)
            return .result()
        }
        #if !HEARTHFIT_WIDGET_EXTENSION
        await RestTimerFallbackExecutor.shared.skipRest(
            sessionID: sessionID,
            restToken: restToken
        )
        #endif
        return .result()
    }
}

#if !HEARTHFIT_WIDGET_EXTENSION
/// Singleton cold-launch executor so rapid Lock Screen taps serialize through
/// one shared Live Activity coordinator and one shared alert coordinator.
@MainActor
private final class RestTimerFallbackExecutor {
    static let shared = RestTimerFallbackExecutor()

    #if canImport(ActivityKit)
    private let activityCoordinator = RestActivityCoordinator(client: ActivityKitRestClient())
    #endif
    private let alertCoordinator = RestAlertCoordinator(client: UserNotificationRestAlertClient())

    private init() {}

    func adjustRest(by seconds: Int, sessionID: String, restToken: String) async {
        let now = Date.now
        let file = LocalLog.application
        guard var log = try? file.load(),
              let active = log.active,
              active.id.uuidString == sessionID,
              active.currentRestToken == restToken
        else { return }
        do {
            try file.commit(&log) { $0.adjustRest(by: seconds, at: now) }
        } catch {
            return
        }
        await reconcile(log: log, at: now)
    }

    func skipRest(sessionID: String, restToken: String) async {
        let now = Date.now
        let file = LocalLog.application
        guard var log = try? file.load(),
              let active = log.active,
              active.id.uuidString == sessionID,
              active.currentRestToken == restToken
        else { return }
        do {
            try file.commit(&log) { $0.skipRest() }
        } catch {
            return
        }
        await reconcile(log: log, at: now)
    }

    private func reconcile(log: TrainingLog, at now: Date) async {
        #if canImport(ActivityKit)
        activityCoordinator.reconcile(session: log.active, at: now)
        #endif
        alertCoordinator.reconcile(
            session: log.active,
            enabled: log.effectiveRestAlertsEnabled,
            at: now,
            requestPermissionIfNeeded: false
        )
        #if canImport(ActivityKit)
        await activityCoordinator.flush()
        #endif
        await alertCoordinator.flush()
    }
}
#endif
#endif
