import Foundation
#if canImport(SwiftUI)
import SwiftUI
#endif
#if canImport(UIKit)
import UIKit
#endif

/// User-selected app appearance preference.
/// Defaults to `.system`, following the OS light/dark appearance live.
public enum AppAppearance: String, CaseIterable, Codable, Identifiable, Sendable {
    case system
    case light
    case dark

    public var id: String { rawValue }

    public var label: String {
        switch self {
        case .system: "System"
        case .light: "Light"
        case .dark: "Dark"
        }
    }

    public static let storageKey = "hearthfit.appearance"

    public init(storageValue: String?) {
        guard let raw = storageValue?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              let parsed = AppAppearance(rawValue: raw) else {
            self = .system
            return
        }
        self = parsed
    }

    /// Resolves whether dark mode should be active given the OS's current dark-mode state.
    public func resolvesDark(systemIsDark: Bool) -> Bool {
        switch self {
        case .system: systemIsDark
        case .light: false
        case .dark: true
        }
    }

    #if canImport(SwiftUI)
    public var preferredColorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
    #endif

    #if canImport(UIKit)
    public var uiUserInterfaceStyle: UIUserInterfaceStyle {
        switch self {
        case .system: .unspecified
        case .light: .light
        case .dark: .dark
        }
    }
    #endif
}

/// Persists the local Appearance preference (`System` / `Light` / `Dark`) in `UserDefaults`
/// and publishes live changes to SwiftUI views without requiring a restart.
@MainActor
@Observable
public final class AppAppearanceStore {
    public private(set) var appearance: AppAppearance {
        didSet {
            guard appearance != oldValue else { return }
            defaults.set(appearance.rawValue, forKey: storageKey)
        }
    }

    private static let captureKey = "hearthfit.privacy.shieldCapture"
    var shieldScreenCapture: Bool {
        didSet { defaults.set(shieldScreenCapture, forKey: Self.captureKey) }
    }

    private let defaults: UserDefaults
    private let storageKey: String

    public init(
        defaults: UserDefaults = .standard,
        storageKey: String = AppAppearance.storageKey
    ) {
        self.defaults = defaults
        self.shieldScreenCapture = defaults.bool(forKey: Self.captureKey)
        self.storageKey = storageKey
        self.appearance = AppAppearance(storageValue: defaults.string(forKey: storageKey))
    }

    public func setAppearance(_ next: AppAppearance) {
        appearance = next
    }

    /// Reads the persisted preference directly without constructing an observable store
    /// (used at launch before the first SwiftUI frame renders).
    public static func persistedAppearance(
        defaults: UserDefaults = .standard,
        storageKey: String = AppAppearance.storageKey
    ) -> AppAppearance {
        AppAppearance(storageValue: defaults.string(forKey: storageKey))
    }
}
