import Foundation
import Observation

enum LiveError: LocalizedError {
    case locked, vaultCacheExpired, permission, audio, connection, timeout, idle, expired, interrupted, backlog

    var errorDescription: String? {
        switch self {
        case .locked: "Unlock this iPhone and check the key in Live Coach settings."
        case .vaultCacheExpired: "Reconnect to your Mac vault to use Live Coach."
        case .permission: "Allow microphone access for Hearth Fit in iPhone Settings to talk."
        case .audio: "Audio is unavailable. Check the microphone and headphones, then try again."
        case .connection: "Couldn’t reach Gemini Live. Check your connection, API key, project billing and quota."
        case .timeout: "Gemini didn’t finish connecting. Your microphone is off."
        case .idle: "Live ended after 90 seconds without speech."
        case .expired: "Live reached its time limit. Start a new conversation to continue."
        case .interrupted: "Live stopped when the audio route changed or another app needed the microphone."
        case .backlog: "The connection fell behind. Check the numbers and try again."
        }
    }
}

@MainActor
protocol CoachSocket: AnyObject {
    func open() async throws
    func send(_ text: String) async throws
    func receive() async throws -> GeminiLiveProtocol.Event
    func close()
}

@MainActor
protocol CoachAudioDevice: AnyObject {
    func start() throws -> AsyncThrowingStream<Data, Error>
    func play(_ data: Data) throws
    func interruptPlayback()
    func stop()
}

/// Platform boundaries for testing permission, connect and stop races with
/// synthetic audio. Only the iPhone target has access to the personal key.
@MainActor
struct CoachServices {
    let available: () -> Bool
    let permission: () async -> Bool
    let connect: () throws -> any CoachSocket
    let microphone: () -> any CoachAudioDevice
}

@MainActor @Observable
final class LiveConversation {
    enum State { case off, permission, connecting, listening }

    private(set) var state = State.off
    private(set) var heard = ""
    private(set) var reply = ""
    private(set) var failure: LiveError?
    var running: Bool { state != .off }
    let review: CoachReview

    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private var connection: Task<Void, Never>?
    @ObservationIgnored private var sending: Task<Void, Never>?
    @ObservationIgnored private var deadline: Task<Void, Never>?
    @ObservationIgnored private var socket: (any CoachSocket)?
    @ObservationIgnored private var audio: (any CoachAudioDevice)?
    @ObservationIgnored private var calls = GeminiLiveProtocol.CallGate()
    @ObservationIgnored private var lastSpeech = ContinuousClock.now
    @ObservationIgnored private var nextTurn = false

    init(review: CoachReview) { self.review = review }

    func start(using services: CoachServices) {
        guard !running, services.available(), review.store.log.strengthProfile?.age != .under18 else { return }
        failure = nil
        calls = .init()
        state = .permission
        let token = generation
        connection = Task { [weak self] in
            guard self?.generation == token, !Task.isCancelled else { return }
            let allowed = await services.permission()
            guard let self, token == generation else { return }
            guard allowed else { stop(.permission); return }
            // The system permission alert may briefly leave the app inactive.
            for _ in 0..<15 where !services.available() {
                try? await Task.sleep(for: .milliseconds(100))
                guard token == generation else { return }
            }
            guard services.available() else { stop(); return }
            state = .connecting
            deadline = Task { [weak self] in
                do { try await Task.sleep(for: .seconds(15)) } catch { return }
                guard let self, token == generation, state == .connecting else { return }
                stop(.timeout)
            }
            do {
                let client = try services.connect()
                socket = client
                try await client.open()
                guard token == generation, !Task.isCancelled else { return }
                guard services.available(), review.store.log.strengthProfile?.age != .under18 else { stop(); return }
                let device = services.microphone()
                audio = device
                let frames = try device.start()
                state = .listening
                limitDuration(token)
                sending = Task { [weak self] in
                    do {
                        for try await frame in frames {
                            guard self?.generation == token, !Task.isCancelled else { return }
                            guard services.available() else { self?.stop(); return }
                            try await client.send(GeminiLiveProtocol.audio(frame))
                        }
                        if self?.generation == token { self?.stop(.audio) }
                    } catch {
                        if self?.generation == token { self?.stop(error as? LiveError ?? .connection) }
                    }
                }
                while !Task.isCancelled {
                    let event = try await client.receive()
                    guard token == generation, !Task.isCancelled else { return }
                    if let response = try handle(event) { try await client.send(response) }
                }
            } catch {
                guard token == generation else { return }
                // A provider or networking error may include request details.
                // Never surface or log its underlying description.
                stop(error as? LiveError ?? .connection)
            }
        }
    }

    private func limitDuration(_ token: UUID) {
        deadline?.cancel()
        let start = ContinuousClock.now
        lastSpeech = start
        deadline = Task { [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(1)) } catch { return }
                guard let self, generation == token else { return }
                if start.duration(to: .now) >= .seconds(720) { stop(.expired); return }
                if lastSpeech.duration(to: .now) >= .seconds(90) { stop(.idle); return }
            }
        }
    }

    private func handle(_ event: GeminiLiveProtocol.Event) throws -> String? {
        if let ids = event.toolCallCancellation?.ids {
            calls.cancel(ids)
            review.cancel(ids)
        }
        if let content = event.serverContent {
            if content.interrupted == true {
                audio?.interruptPlayback()
                reply = ""
                nextTurn = true
            }
            if let text = content.inputTranscription?.text, !text.isEmpty {
                if nextTurn { heard = ""; reply = ""; nextTurn = false }
                heard = String((heard + text).suffix(340))
                lastSpeech = .now
            }
            if content.interrupted != true {
                if let text = content.outputTranscription?.text { reply = String((reply + text).suffix(340)) }
                for part in content.modelTurn?.parts ?? [] {
                    guard let blob = part.inlineData else { continue }
                    let mime = blob.mimeType.lowercased().replacingOccurrences(of: " ", with: "")
                    guard mime == "audio/pcm;rate=24000" || mime == "audio/pcm" else { continue }
                    try audio?.play(blob.data)
                }
            }
            if content.turnComplete == true { nextTurn = true }
        }
        guard let requests = event.toolCall?.functionCalls, !requests.isEmpty else { return nil }
        var results: [(GeminiLiveProtocol.Call, GeminiLiveProtocol.Result)] = []
        for call in requests {
            let result: GeminiLiveProtocol.Result
            if !calls.accept(call) {
                result = .duplicate
            } else if requests.count == 1, let command = call.command {
                lastSpeech = .now
                result = review.propose(command, callID: call.id)
            } else {
                review.discard()
                review.notice = "Try one request at a time and say the numbers again."
                result = .unavailable
            }
            results.append((call, result))
        }
        return try GeminiLiveProtocol.response(results)
    }

    func stop(_ reason: LiveError? = nil) {
        generation = UUID()
        deadline?.cancel()
        sending?.cancel()
        connection?.cancel()
        audio?.stop()
        socket?.close()
        audio = nil
        socket = nil
        deadline = nil
        connection = nil
        sending = nil
        state = .off
        heard = ""
        reply = ""
        nextTurn = false
        failure = reason
    }
}
