import Foundation
import Testing
@testable import HearthFitCore

@MainActor
struct CapturePrivacyTests {
    @Test("Screen capture privacy is opt-in and stays local across launches")
    func persistsOptIn() throws {
        let name = "capture-test-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let store = AppAppearanceStore(defaults: defaults)
        #expect(!store.shieldScreenCapture)
        store.shieldScreenCapture = true
        let next = AppAppearanceStore(defaults: defaults)
        #expect(next.shieldScreenCapture)
        next.shieldScreenCapture = false
        #expect(!AppAppearanceStore(defaults: defaults).shieldScreenCapture)
    }
}
