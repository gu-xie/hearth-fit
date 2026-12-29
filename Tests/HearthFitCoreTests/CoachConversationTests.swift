import Foundation
import Testing
@testable import HearthFitCore

@MainActor
private final class FixtureSocket: CoachSocket {
    var opening: CheckedContinuation<Void, Never>?
    var incoming: CheckedContinuation<GeminiLiveProtocol.Event, Error>?
    var sent: [String] = []
    var closed = false

    func open() async throws {
        await withCheckedContinuation { opening = $0 }
    }

    func acknowledge() {
        opening?.resume()
        opening = nil
    }

    func send(_ text: String) async throws { sent.append(text) }

    func receive() async throws -> GeminiLiveProtocol.Event {
        try await withCheckedThrowingContinuation { incoming = $0 }
    }

    func sendFixture(_ json: String) async throws {
        let event = try GeminiLiveProtocol.decode(Data(json.utf8))
        try await eventually { self.incoming != nil }
        incoming?.resume(returning: event)
        incoming = nil
    }

    func close() {
        closed = true
        incoming?.resume(throwing: CancellationError())
        incoming = nil
    }
}

@MainActor
private final class FixtureAudio: CoachAudioDevice {
    var starts = 0
    var stops = 0
    var interruptions = 0
    var playback: [Data] = []
    let (samples, input) = AsyncThrowingStream<Data, Error>.makeStream()

    func start() throws -> AsyncThrowingStream<Data, Error> { starts += 1; return samples }
    func play(_ data: Data) throws { playback.append(data) }
    func interruptPlayback() { interruptions += 1 }
    func stop() { stops += 1; input.finish() }
}

@MainActor
private func eventually(_ condition: @MainActor () -> Bool) async throws {
    let deadline = ContinuousClock.now.advanced(by: .seconds(4))
    while !condition(), ContinuousClock.now < deadline {
        try await Task.sleep(for: .milliseconds(5))
    }
    try #require(condition())
}

@MainActor
private final class ConversationFixture {
    let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    let audio = FixtureAudio()
    let socket = FixtureSocket()
    let live: LiveConversation
    let store: WorkoutStore
    var granted = true
    var foreground = true
    var manualPermission = false
    var permission: CheckedContinuation<Bool, Never>?
    var requests = 0
    var connections = 0

    init() {
        store = WorkoutStore(file: LocalLog(url: directory.appending(path: "live.json")))
        live = LiveConversation(review: CoachReview(store: store, guide: { _ in nil }))
    }

    func begin() {
        live.start(using: CoachServices(
            available: { self.foreground },
            permission: {
                self.requests += 1
                if self.manualPermission { return await withCheckedContinuation { self.permission = $0 } }
                return self.granted
            },
            connect: { self.connections += 1; return self.socket },
            microphone: { self.audio }
        ))
    }

    func connected() async throws {
        begin()
        try await eventually { self.socket.opening != nil }
        #expect(audio.starts == 0 && live.state == .connecting)
        socket.acknowledge()
        try await eventually { self.live.state == .listening }
    }

    func clean() {
        live.stop()
        permission?.resume(returning: false)
        permission = nil
        socket.acknowledge()
        try? FileManager.default.removeItem(at: directory)
    }
}

@MainActor @Test func liveCannotOpenMicOnDenialUnderageOrLatePermission() async throws {
    let f = ConversationFixture()
    defer { f.clean() }
    f.granted = false
    f.begin()
    try await eventually { !f.live.running }
    #expect(f.live.failure == .permission && f.connections == 0 && f.audio.starts == 0)
    f.manualPermission = true
    f.begin()
    try await eventually { f.permission != nil }
    f.live.stop()
    f.permission?.resume(returning: true)
    f.permission = nil
    await Task.yield()
    #expect(f.connections == 0 && f.audio.starts == 0)
    #expect(f.store.save { $0.strengthProfile = StrengthProfile(age: .under18) })
    f.begin()
    #expect(f.live.state == .off && f.requests == 2)
}

@MainActor @Test func liveStopDuringHandshakeAndRepeatedStartNeverOpenAudio() async throws {
    let f = ConversationFixture()
    defer { f.clean() }
    f.begin()
    f.begin()
    try await eventually { f.socket.opening != nil }
    #expect(f.connections == 1 && f.audio.starts == 0)
    f.live.stop()
    f.socket.acknowledge()
    await Task.yield()
    #expect(f.live.state == .off && f.socket.closed && f.audio.starts == 0)
}

@MainActor @Test func liveNoBufferedFramesLeaveAfterLosingForeground() async throws {
    let f = ConversationFixture()
    defer { f.clean() }
    try await f.connected()
    f.foreground = false
    f.audio.input.yield(Data([1, 2, 3, 4]))
    try await eventually { !f.live.running }
    #expect(f.socket.closed && f.socket.sent.isEmpty && f.audio.stops == 1)
    f.begin()
    #expect(!f.live.running && f.requests == 1)
}

@MainActor @Test func liveStreamsOnlyAfterSetupStopsPlaybackAndClearsTemporarySpeech() async throws {
    let f = ConversationFixture()
    defer { f.clean() }
    try await f.connected()
    f.audio.input.yield(Data([1, 2, 3, 4]))
    try await eventually { !f.socket.sent.isEmpty }
    #expect(f.socket.sent.first?.contains("realtimeInput") == true)
    try await f.socket.sendFixture(#"{"serverContent":{"inputTranscription":{"text":"local example"},"outputTranscription":{"text":"reply"},"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQIDBA=="}}]}}}"#)
    try await eventually { f.audio.playback.count == 1 }
    #expect(f.audio.playback.first == Data([1, 2, 3, 4]))
    #expect(f.live.heard == "local example" && f.live.reply == "reply")
    try await f.socket.sendFixture(#"{"serverContent":{"interrupted":true}}"#)
    try await eventually { f.audio.interruptions == 1 }
    #expect(f.live.reply.isEmpty)
    f.audio.input.finish(throwing: LiveError.backlog)
    try await eventually { !f.live.running }
    #expect(f.socket.closed && f.audio.stops == 1 && f.live.failure == .backlog)
    #expect(f.live.heard.isEmpty && f.live.reply.isEmpty)
    #expect(f.socket.sent.count == 1)
}

@MainActor @Test func liveToolCallsAcknowledgeWithoutExportingPrivateLogOrApplyingEdits() async throws {
    let f = ConversationFixture()
    defer { f.clean() }
    #expect(f.store.choose(Gym(name: "Private fixture gym", equipment: [.dumbbells])))
    let before = f.store.log
    try await f.connected()
    let request = #"{"toolCall":{"functionCalls":[{"id":"first","name":"next_time","args":{"exercise":"lateralRaise","split":"Push"}}]}}"#
    try await f.socket.sendFixture(request)
    try await eventually { f.socket.sent.count == 1 }
    let id = try #require(f.live.review.proposal?.id)
    try await f.socket.sendFixture(request)
    try await eventually { f.socket.sent.count == 2 }
    #expect(f.live.review.proposal?.id == id && f.socket.sent[1].contains("duplicate"))
    try await f.socket.sendFixture(#"{"toolCallCancellation":{"ids":["first"]}}"#)
    try await eventually { f.live.review.proposal == nil }
    #expect(!f.live.review.confirm(id))
    try await f.socket.sendFixture(#"{"toolCall":{"functionCalls":[{"id":"x","name":"discard_draft"},{"id":"y","name":"explain_weight"}]}}"#)
    try await eventually { f.socket.sent.count == 3 }
    #expect(f.live.review.proposal == nil && f.socket.sent[2].contains("unavailable"))
    #expect(f.socket.sent.allSatisfy { !$0.contains("Private fixture gym") && !$0.contains("lateralRaise") })
    #expect(f.store.log == before)
    f.live.stop()
    #expect(f.socket.closed && f.audio.stops == 1)
}
