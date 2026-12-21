import Foundation
import UserNotifications

@MainActor
final class UserNotificationRestAlertClient: RestAlertClient {
    static let notificationIdentifier = "hearthfit.rest-complete"

    private let center: UNUserNotificationCenter

    init(center: UNUserNotificationCenter = .current()) {
        self.center = center
    }

    func authorizationStatus() async -> RestAlertAuthorization {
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

    func schedule(_ snapshot: RestAlertSnapshot, now: Date) async throws {
        let interval = snapshot.fireAt.timeIntervalSince(now)
        guard interval.isFinite, interval > 0 else {
            await cancelAll()
            return
        }
        await cancelAll()
        let content = UNMutableNotificationContent()
        content.title = snapshot.title
        content.body = snapshot.body
        content.sound = .default
        content.interruptionLevel = .active

        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: interval, repeats: false)
        let request = UNNotificationRequest(
            identifier: Self.notificationIdentifier,
            content: content,
            trigger: trigger
        )
        try await center.add(request)
    }

    func cancelAll() async {
        center.removePendingNotificationRequests(withIdentifiers: [Self.notificationIdentifier])
        center.removeDeliveredNotifications(withIdentifiers: [Self.notificationIdentifier])
    }
}

/// Suppresses duplicate foreground banners over RestingCard and focuses the Today
/// tab when the user taps a rest-complete notification.
final class RestNotificationDelegate: NSObject, UNUserNotificationCenterDelegate, Sendable {
    static let openActiveWorkoutNotification = Notification.Name("hearthfit.openActiveWorkout")
    static let shared = RestNotificationDelegate()

    static func install() {
        UNUserNotificationCenter.current().delegate = shared
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        []
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        await MainActor.run {
            NotificationCenter.default.post(name: Self.openActiveWorkoutNotification, object: nil)
        }
    }
}
