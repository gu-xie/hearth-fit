import AuthenticationServices
import Foundation
import Security
import UIKit

/// Production Google sign-in launcher using `ASWebAuthenticationSession` (never an embedded WebView).
/// Works seamlessly on both compact iPhone and wide iPhone Duo scenes.
@MainActor
final class ASWebAuthenticationSessionLauncher: NSObject, WebAuthenticationLaunching, ASWebAuthenticationPresentationContextProviding {
    private var activeSession: ASWebAuthenticationSession?

    func authenticate(url: URL, callbackScheme: String) async throws -> URL {
        #if DEBUG && targetEnvironment(simulator)
        if StagingLinkGate.enabled {
            return try await StagingLinkGate.callback(for: url)
        }
        #endif
        return try await withCheckedThrowingContinuation { continuation in
            let session = ASWebAuthenticationSession(
                url: url,
                callbackURLScheme: callbackScheme
            ) { [weak self] callbackURL, error in
                Task { @MainActor in
                    self?.activeSession = nil
                    if let error {
                        let nsError = error as NSError
                        if nsError.domain == ASWebAuthenticationSessionErrorDomain,
                           nsError.code == ASWebAuthenticationSessionError.canceledLogin.rawValue {
                            continuation.resume(throwing: AccountAuthError.cancelled)
                        } else {
                            continuation.resume(throwing: AccountAuthError.oauthFailed(error.localizedDescription))
                        }
                        return
                    }
                    guard let callbackURL else {
                        continuation.resume(throwing: AccountAuthError.missingCallbackCode)
                        return
                    }
                    continuation.resume(returning: callbackURL)
                }
            }
            session.presentationContextProvider = self
            session.prefersEphemeralWebBrowserSession = false
            self.activeSession = session
            if !session.start() {
                self.activeSession = nil
                continuation.resume(throwing: AccountAuthError.oauthFailed("Could not start sign-in session."))
            }
        }
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let activeScene = scenes.first(where: { $0.activationState == .foregroundActive })
            ?? scenes.first(where: { $0.activationState == .foregroundInactive })
            ?? scenes.first
        if let window = activeScene?.windows.first(where: \.isKeyWindow) ?? activeScene?.windows.first {
            return window
        }
        return ASPresentationAnchor()
    }
}

#if DEBUG && targetEnvironment(simulator)
/// The isolated QA helper substitutes only the external provider redirect. Real
/// PKCE, exchange, session storage, enrollment and encrypted sync run unchanged.
enum StagingLinkGate {
    static var enabled: Bool {
        let env = ProcessInfo.processInfo.environment
        return env["HEARTH_STAGING_AUTOLINK"] == "1"
            && env["HEARTH_ACCOUNT_URL"] == "https://staging-app.hearthfit.app"
            && env["HEARTH_UI_TEST_STORE"].flatMap(UUID.init(uuidString:)) != nil
    }

    /// On the second launch, simulate the pre-upgrade Keychain format using only
    /// the isolated test device's credentials. The old address must be ignored.
    @MainActor private(set) static var migrationVerified = true

    @MainActor static func prepareUpgradeIfRequested(store: VaultCredentialsStore) {
        let env = ProcessInfo.processInfo.environment
        guard enabled, env["HEARTH_STAGING_UPGRADE"] == "1" else { return }
        migrationVerified = false
        guard let key = env["HEARTH_UI_TEST_STORE"].flatMap(UUID.init(uuidString:)),
              store.service == "app.hearthfit.uitest.\(key.uuidString).vault" else { return }
        let match: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: store.service,
                                    kSecAttrAccount as String: store.account]
        func readPayload() -> [String: String]? {
            var item: CFTypeRef?
            var query = match
            query[kSecReturnData as String] = true
            guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
                  let data = item as? Data else { return nil }
            return try? JSONDecoder().decode([String: String].self, from: data)
        }
        guard let original = readPayload(), original["baseURL"] == nil else { return }
        var legacy = original
        legacy["baseURL"] = "https://retired.invalid"
        guard let raw = try? JSONEncoder().encode(legacy),
              SecItemUpdate(match as CFDictionary, [kSecValueData as String: raw] as CFDictionary) == errSecSuccess,
              readPayload() == legacy, store.load()?.baseURL == AccountControlPlaneConfig.syncRoute,
              readPayload() == original else { return }
        migrationVerified = true
    }

    static func callback(for url: URL) async throws -> URL {
        guard enabled, url.scheme == "https", url.host == "staging-app.hearthfit.app",
              url.path == "/api/v1/auth/mobile/start" else { throw AccountAuthError.invalidBaseURL }
        var request = URLRequest(url: URL(string: "http://127.0.0.1:8766/callback")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(["start_url": url.absoluteString])
        let (body, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              let value = try JSONDecoder().decode([String: String].self, from: body)["callback_url"],
              let callback = URL(string: value) else { throw AccountAuthError.invalidResponse }
        return callback
    }
}
#endif
