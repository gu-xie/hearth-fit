import Foundation

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

@MainActor
final class GeminiSocket: CoachSocket {
    private let session: URLSession
    private let socket: URLSessionWebSocketTask

    init(access: LiveAccess) throws {
        let rawEndpoint = Self.resolvedEndpoint()
        guard let url = URL(string: rawEndpoint), Self.isAllowedEndpoint(url) else {
            throw LiveError.connection
        }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.waitsForConnectivity = false
        configuration.timeoutIntervalForRequest = 100
        configuration.timeoutIntervalForResource = 13 * 60
        var request = URLRequest(url: url)
        request.setValue(try access.credential(), forHTTPHeaderField: "x-goog-api-key")
        let session = URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
        self.session = session
        socket = session.webSocketTask(with: request)
        socket.maximumMessageSize = 1_048_576
    }

    private static func resolvedEndpoint() -> String {
        #if DEBUG
        if let env = ProcessInfo.processInfo.environment["HEARTH_DEBUG_GEMINI_ENDPOINT"]?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !env.isEmpty {
            return env
        }
        if let pref = UserDefaults.standard.string(forKey: "HEARTH_DEBUG_GEMINI_ENDPOINT")?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !pref.isEmpty {
            return pref
        }
        #endif
        return GeminiLiveProtocol.endpoint
    }

    private static func isAllowedEndpoint(_ url: URL) -> Bool {
        guard url.query == nil, url.fragment == nil, url.user == nil, url.password == nil else {
            return false
        }
        if url.scheme == "wss" && url.host == "generativelanguage.googleapis.com" {
            return true
        }
        #if DEBUG
        if url.scheme == "ws", let host = url.host, host == "127.0.0.1" || host == "localhost" {
            return true
        }
        #endif
        return false
    }

    func open() async throws {
        socket.resume()
        try await send(GeminiLiveProtocol.setup())
        let first = try await receive()
        guard first.setupComplete != nil else { throw LiveError.connection }
    }

    func send(_ text: String) async throws {
        try Task.checkCancellation()
        try await socket.send(.string(text))
    }

    func receive() async throws -> GeminiLiveProtocol.Event {
        let message = try await socket.receive()
        try Task.checkCancellation()
        switch message {
        case let .string(string): return try GeminiLiveProtocol.decode(Data(string.utf8))
        case let .data(data): return try GeminiLiveProtocol.decode(data)
        @unknown default: throw LiveError.connection
        }
    }

    func close() {
        socket.cancel(with: .normalClosure, reason: nil)
        session.invalidateAndCancel()
    }
}
