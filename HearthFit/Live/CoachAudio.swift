import AVFoundation
import Foundation

/// One converter per input tap. Only the serial audio callback touches it.
/// The main actor receives copies of PCM bytes, never borrowed audio buffers.
private final class MicrophoneEncoder: @unchecked Sendable {
    typealias Stream = AsyncThrowingStream<Data, Error>
    private let converter: AVAudioConverter
    private let format: AVAudioFormat
    private let stream: Stream.Continuation

    init(input: AVAudioFormat, stream: Stream.Continuation) throws {
        guard input.channelCount > 0, input.sampleRate > 0,
              let output = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16_000,
                                         channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: input, to: output) else { throw LiveError.audio }
        self.converter = converter
        self.format = output
        self.stream = stream
    }

    // AVAudioConverter can synchronously request the same input twice while
    // resampling. Give it each buffer once and signal a temporary gap.
    private final class Input: @unchecked Sendable {
        var buffer: AVAudioPCMBuffer?
        init(_ buffer: AVAudioPCMBuffer) { self.buffer = buffer }
    }

    func encode(_ samples: AVAudioPCMBuffer) {
        guard samples.frameLength > 0 else { return }
        guard samples.format == converter.inputFormat else { stream.finish(throwing: LiveError.interrupted); return }
        let count = ceil(Double(samples.frameLength) * format.sampleRate / samples.format.sampleRate)
        guard count <= 16_000,
              let output = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(count) + 32)
        else { stream.finish(throwing: LiveError.audio); return }
        let input = Input(samples)
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, state in
            guard let value = input.buffer else { state.pointee = .noDataNow; return nil }
            input.buffer = nil
            state.pointee = .haveData
            return value
        }
        guard error == nil, status != .error, let bytes = output.int16ChannelData?[0]
        else { stream.finish(throwing: LiveError.audio); return }
        if output.frameLength > 0 {
            let data = Data(bytes: bytes, count: Int(output.frameLength) * 2)
            if case .dropped = stream.yield(data) { stream.finish(throwing: LiveError.backlog) }
        }
    }

    func tap() -> AVAudioNodeTapBlock { { [self] buffer, _ in encode(buffer) } }
}

@MainActor
final class CoachAudio: CoachAudioDevice {
    private let engine = AVAudioEngine()
    private let speaker = AVAudioPlayerNode()
    private var installed = false
    private var ownsSession = false
    private var previousSession: (AVAudioSession.Category, AVAudioSession.Mode, AVAudioSession.CategoryOptions)?
    private var input: AsyncThrowingStream<Data, Error>.Continuation?
    private var playbackFormat: AVAudioFormat?
    private var pendingFrames = 0
    private var generation = 0

    func start() throws -> AsyncThrowingStream<Data, Error> {
        let session = AVAudioSession.sharedInstance()
        do {
            previousSession = (session.category, session.mode, session.categoryOptions)
            #if compiler(>=6.2)
            let bluetooth = AVAudioSession.CategoryOptions.allowBluetoothHFP
            #else
            let bluetooth = AVAudioSession.CategoryOptions.allowBluetooth
            #endif
            try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.defaultToSpeaker, bluetooth])
            try session.setActive(true)
            ownsSession = true
            guard session.isInputAvailable,
                  let playback = AVAudioFormat(standardFormatWithSampleRate: 24_000, channels: 1)
            else { throw LiveError.audio }
            let mic = engine.inputNode
            // Some headset routes provide their own voice processing. The
            // session still uses voice chat when the engine cannot enable it.
            try? mic.setVoiceProcessingEnabled(true)
            let format = mic.outputFormat(forBus: 0)
            let (stream, continuation) = AsyncThrowingStream<Data, Error>.makeStream(bufferingPolicy: .bufferingOldest(8))
            input = continuation
            let encoder = try MicrophoneEncoder(input: format, stream: continuation)
            playbackFormat = playback
            engine.attach(speaker)
            engine.connect(speaker, to: engine.mainMixerNode, format: playback)
            mic.installTap(onBus: 0, bufferSize: 1_024, format: format, block: encoder.tap())
            installed = true
            engine.prepare()
            try engine.start()
            return stream
        } catch {
            stop()
            throw LiveError.audio
        }
    }

    func play(_ data: Data) throws {
        let frames = data.count / 2
        guard frames > 0, data.count.isMultiple(of: 2), frames <= 24_000 * 12,
              pendingFrames + frames <= 24_000 * 20, engine.isRunning,
              let playbackFormat,
              let buffer = AVAudioPCMBuffer(pcmFormat: playbackFormat, frameCapacity: AVAudioFrameCount(frames)),
              let samples = buffer.floatChannelData?[0] else { throw LiveError.audio }
        buffer.frameLength = AVAudioFrameCount(frames)
        data.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            for i in 0..<frames {
                let raw = bytes.loadUnaligned(fromByteOffset: i * 2, as: Int16.self)
                samples[i] = Float(Int16(littleEndian: raw)) / 32_768
            }
        }
        let token = generation
        pendingFrames += frames
        speaker.scheduleBuffer(buffer, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, generation == token else { return }
                pendingFrames -= frames
            }
        }
        if !speaker.isPlaying { speaker.play() }
    }

    func interruptPlayback() {
        generation += 1
        pendingFrames = 0
        if installed { speaker.stop() }
    }

    func stop() {
        input?.finish()
        input = nil
        interruptPlayback()
        if installed {
            engine.inputNode.removeTap(onBus: 0)
            installed = false
        }
        engine.stop()
        if ownsSession {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            ownsSession = false
        }
        if let (category, mode, options) = previousSession {
            try? AVAudioSession.sharedInstance().setCategory(category, mode: mode, options: options)
            previousSession = nil
        }
    }
}
