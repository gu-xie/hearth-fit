import AuthenticationServices
import Foundation
import UIKit

/// Production Google sign-in launcher using `ASWebAuthenticationSession` (never an embedded WebView).
/// Works seamlessly on both compact iPhone and wide iPhone Duo scenes.
@MainActor
final class ASWebAuthenticationSessionLauncher: NSObject, WebAuthenticationLaunching, ASWebAuthenticationPresentationContextProviding {
    private var activeSession: ASWebAuthenticationSession?

    func authenticate(url: URL, callbackScheme: String) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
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
