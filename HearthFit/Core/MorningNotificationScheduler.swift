import Foundation
#if canImport(UserNotifications)
import UserNotifications
#endif

enum HealthV5ReminderTime: String, CaseIterable, Identifiable, Sendable {
    case t630 = "6:30 AM"
    case t700 = "7:00 AM"
    case t730 = "7:30 AM"
    case t800 = "8:00 AM"

    var id: String { rawValue }
    var displayLabel: String { rawValue }

    var hour: Int {
        switch self {
        case .t630: 6
        case .t700, .t730: 7
        case .t800: 8
        }
    }

    var minute: Int {
        switch self {
        case .t630, .t730: 30
        case .t700, .t800: 0
        }
    }
}

/// Privacy-safe local morning reminder payload.
/// Lock-screen text is strictly "Your day is ready" with zero health numbers,
/// readiness scores, or sleep hours.
struct MorningNotificationPayload: Equatable, Sendable {
    static let identifier = "hearthfit.morning.dayReady"
    static let title = "Hearth Fit"
    static let body = "Your day is ready"
    static let deepLinkURLString = "hearthfit://today?mode=morning"
    static let deepLinkUserInfoKey = "deepLink"

    static var deepLinkURL: URL {
        URL(string: deepLinkURLString)!
    }

    let backupTime: HealthV5ReminderTime

    var identifier: String { Self.identifier }
    var title: String { Self.title }
    var body: String { Self.body }
    var deepLinkURLString: String { Self.deepLinkURLString }
    var backupHour: Int { backupTime.hour }
    var backupMinute: Int { backupTime.minute }

    var dateComponents: DateComponents {
        var components = DateComponents()
        components.hour = backupHour
        components.minute = backupMinute
        return components
    }

    init(backupTime: HealthV5ReminderTime = .t700) {
        self.backupTime = backupTime
    }

    static func isMorningDeepLink(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "hearthfit",
              url.host?.lowercased() == "today",
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let mode = components.queryItems?.first(where: { $0.name == "mode" })?.value
        else { return false }
        return mode.lowercased() == "morning"
    }
}

enum MorningNotificationAuthorization: Equatable, Sendable {
    case notDetermined
    case authorized
    case denied
    case unsupported
}

@MainActor
protocol MorningNotificationClient: AnyObject {
    func authorizationStatus() async -> MorningNotificationAuthorization
    func requestAuthorization() async -> Bool
    func schedule(_ payload: MorningNotificationPayload) async throws
    func cancel() async
}

/// Coordinates local-only morning reminder scheduling without server push.
@MainActor
final class MorningNotificationScheduler {
    private let client: (any MorningNotificationClient)?
    private(set) var scheduledPayload: MorningNotificationPayload?
    private(set) var authorization: MorningNotificationAuthorization

    init(client: (any MorningNotificationClient)? = nil) {
        self.client = client
        self.authorization = client == nil ? .unsupported : .notDetermined
    }

    func refreshAuthorization() async -> MorningNotificationAuthorization {
        guard let client else {
            authorization = .unsupported
            return .unsupported
        }
        let status = await client.authorizationStatus()
        authorization = status
        return status
    }

    /// Invoked strictly on explicit user tap of "Enable reminder".
    @discardableResult
    func enableReminder(backupTime: HealthV5ReminderTime) async -> Bool {
        guard let client else {
            authorization = .unsupported
            return false
        }

        var status = await client.authorizationStatus()
        if status == .notDetermined {
            _ = await client.requestAuthorization()
            status = await client.authorizationStatus()
        }
        authorization = status

        guard status == .authorized else {
            await client.cancel()
            scheduledPayload = nil
            return false
        }

        let payload = MorningNotificationPayload(backupTime: backupTime)
        do {
            try await client.schedule(payload)
            scheduledPayload = payload
            return true
        } catch {
            scheduledPayload = nil
            return false
        }
    }

    func cancelReminder() async {
        await client?.cancel()
        scheduledPayload = nil
    }

    #if canImport(UserNotifications)
    nonisolated static func makeRequest(for payload: MorningNotificationPayload) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = MorningNotificationPayload.title
        content.body = MorningNotificationPayload.body
        content.sound = .default
        content.userInfo = [
            MorningNotificationPayload.deepLinkUserInfoKey: MorningNotificationPayload.deepLinkURLString
        ]
        let trigger = UNCalendarNotificationTrigger(
            dateMatching: payload.dateComponents,
            repeats: true
        )
        return UNNotificationRequest(
            identifier: MorningNotificationPayload.identifier,
            content: content,
            trigger: trigger
        )
    }
    #endif
}

#if canImport(UserNotifications)
@MainActor
final class UserNotificationMorningClient: MorningNotificationClient {
    private let center: UNUserNotificationCenter

    init(center: UNUserNotificationCenter = .current()) {
        self.center = center
    }

    func authorizationStatus() async -> MorningNotificationAuthorization {
        let settings = await center.notificationSettings()
        switch settings.authorizationStatus {
        case .notDetermined:
            return .notDetermined
        case .authorized, .provisional, .ephemeral:
            return .authorized
        case .denied:
            return .denied
        @unknown default:
            return .unsupported
        }
    }

    func requestAuthorization() async -> Bool {
        do {
            return try await center.requestAuthorization(options: [.alert, .sound])
        } catch {
            return false
        }
    }

    func schedule(_ payload: MorningNotificationPayload) async throws {
        await cancel()
        let request = MorningNotificationScheduler.makeRequest(for: payload)
        try await center.add(request)
    }

    func cancel() async {
        center.removePendingNotificationRequests(withIdentifiers: [MorningNotificationPayload.identifier])
        center.removeDeliveredNotifications(withIdentifiers: [MorningNotificationPayload.identifier])
    }
}
#endif
