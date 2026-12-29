import Foundation
import Observation
import Security

/// A personal key never enters app configuration, preferences, workout files
/// or an exported backup. Look up only metadata until the user taps Start.
@MainActor @Observable
final class LiveAccess {
    private(set) var configured = false
    private let account: String

    init() {
        #if DEBUG
        if let key = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil {
            account = "uitest-" + key
        } else {
            account = "personal"
        }
        #else
        account = "personal"
        #endif
        refresh()
    }

    private var selector: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "app.hearthfit.ios.gemini-live",
            kSecAttrAccount as String: account,
            kSecAttrSynchronizable as String: false
        ]
    }

    func refresh() {
        configured = SecItemCopyMatching(selector as CFDictionary, nil) == errSecSuccess
    }

    func save(_ raw: String) -> Bool {
        let key = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (20...512).contains(key.utf8.count), key.utf8.allSatisfy({ (33...126).contains($0) })
        else { return false }
        let data: [String: Any] = [
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            kSecValueData as String: Data(key.utf8)
        ]
        var status = SecItemAdd(selector.merging(data) { _, new in new } as CFDictionary, nil)
        if status == errSecDuplicateItem {
            status = SecItemUpdate(selector as CFDictionary, data as CFDictionary)
        }
        guard status == errSecSuccess else { return false }
        configured = true
        return true
    }

    /// The only caller is the authenticated, fixed-host socket.
    func credential() throws -> String {
        var query = selector
        query[kSecReturnData as String] = true
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data, let value = String(data: data, encoding: .utf8)
        else { throw LiveError.locked }
        return value
    }

    func forget() -> Bool {
        let status = SecItemDelete(selector as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { return false }
        configured = false
        return true
    }
}
