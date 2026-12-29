import Foundation
import Testing
@testable import HearthFitCore

private func liveCall(_ name: String, _ arguments: String, id: String = "request") throws -> GeminiLiveProtocol.Call {
    let input = """
    {"toolCall":{"functionCalls":[{"id":"\(id)","name":"\(name)","args":\(arguments)}]}}
    """
    let event = try GeminiLiveProtocol.decode(Data(input.utf8))
    return try #require(event.toolCall?.functionCalls.first)
}

@Test func liveSetupUsesOnlyPublicCatalogAndNoWorkoutOrCredential() throws {
    let setup = try GeminiLiveProtocol.setup()
    let root = try #require(JSONSerialization.jsonObject(with: Data(setup.utf8)) as? [String: Any])
    let settings = try #require(root["setup"] as? [String: Any])
    #expect(root.count == 1)
    #expect(Set(settings.keys) == ["model", "systemInstruction", "generationConfig", "tools",
                                   "inputAudioTranscription", "outputAudioTranscription"])
    #expect(settings["model"] as? String == "models/gemini-live-1")
    let tools = try #require((settings["tools"] as? [[String: Any]])?.first)
    let declarations = try #require(tools["functionDeclarations"] as? [[String: Any]])
    #expect(Set(declarations.compactMap { $0["name"] as? String }) ==
            ["reshape_today", "pair_here", "show_guide", "explain_weight", "machine_setup", "review_rack",
             "next_time", "draft_set", "adjust_rest", "discard_draft"])
    #expect(!setup.contains("apiKey") && !setup.contains("HealthKit") && !setup.contains("training.json"))
    #expect(!GeminiLiveProtocol.endpoint.contains("?"))
    #expect(GeminiLiveProtocol.endpoint.hasPrefix("wss://generativelanguage.googleapis.com/ws/"))
    #expect(try GeminiLiveProtocol.setup() == setup)
}

@Test func liveMapsEveryToolToTypedRequest() throws {
    #expect(try liveCall("reshape_today", #"{"minutes":20,"keep":["benchPress"],"focus":"Triceps","unavailable":["highCable","lowCable"]}"#).command
        == .reshape(.init(minutes: 20, keep: [.benchPress], focus: .triceps, unavailable: [.highCable, .lowCable])))
    #expect(try liveCall("pair_here", #"{"location":"cable"}"#).command == .pair(.cable))
    #expect(try liveCall("draft_set", #"{"weight":155,"reps":5,"reserve":2}"#).command == .draftSet(nil, 155, nil, 5, 2))
    #expect(try liveCall("show_guide", #"{"angle":"Overhead","phase":"Lower","halfSpeed":true}"#).command
        == .guide(nil, phase: "Lower", angle: "Overhead", halfSpeed: true))
    #expect(try liveCall("explain_weight", #"{"exercise":"shoulderPress"}"#).command == .explain(.shoulderPress))
    #expect(try liveCall("next_time", #"{"exercise":"lateralRaise","split":"Push"}"#).command == .prioritize(.lateralRaise, .push))
    #expect(try liveCall("review_rack", #"{"pairs":[10,15,20],"unit":"lb"}"#).command == .rack([10, 15, 20], .lb))
    #expect(try liveCall("machine_setup", #"{"exercise":"machineChestPress","station":"Window","seat":4,"grip":"middle"}"#).command
        == .setup(.machineChestPress, "Window", 4, .middle))
    #expect(try liveCall("adjust_rest", #"{"seconds":15}"#).command == .rest(15))
    #expect(try liveCall("discard_draft", "{}").command == .discard)
}

@Test func liveMalformedCallsBatchesAndStaleIDsFailClosed() throws {
    for args in [#"{"reps":false}"#, #"{"reps":1.2}"#, #"{"reps":1,"weight":"135"}"#,
                 #"{"reps":1,"weight":-1}"#, #"{"reps":1,"reserve":5}"#, #"{"reps":10,"unit":"stone"}"#,
                 #"{"reps":1000}"#, #"{"reps":0}"#, #"{"reps":8,"exercise":"unknown"}"#, "{}"] {
        #expect(try liveCall("draft_set", args).command == nil)
    }
    #expect(try liveCall("reshape_today", #"{"minutes":12}"#).command == nil)
    #expect(try liveCall("adjust_rest", #"{"seconds":300}"#).command == nil)
    #expect(try liveCall("review_rack", #"{"pairs":[-5,2]}"#).command == nil)
    #expect(try liveCall("write_health_data", "{}").command == nil)
    #expect(try liveCall("save_set", #"{"reps":5}"#).command == nil)
    #expect(throws: (any Error).self) { try liveCall("draft_set", #"{"reps":5}"#, id: "") }
    for json in [#"{"goAway":{"timeLeft":"2s"}}"#, #"{"error":{"message":"sensitive"}}"#, "broken"] {
        #expect(throws: (any Error).self) { try GeminiLiveProtocol.decode(Data(json.utf8)) }
    }
    let partial = #"{"toolCall":{"functionCalls":[{"id":"a","name":"draft_set","args":{"reps":5},"willContinue":true}]}}"#
    let partialEvent = try GeminiLiveProtocol.decode(Data(partial.utf8))
    #expect(partialEvent.toolCall?.functionCalls.first?.command == nil)
    var gate = GeminiLiveProtocol.CallGate()
    let request = try liveCall("draft_set", #"{"reps":4}"#)
    let first = gate.accept(request)
    #expect(first)
    let second = gate.accept(request)
    #expect(!second)
    gate.cancel(["later"])
    let cancelled = try liveCall("draft_set", #"{"reps":6}"#, id: "later")
    let stale = gate.accept(cancelled)
    #expect(!stale)
    let ack = try GeminiLiveProtocol.response([(request, .review), (cancelled, .duplicate)])
    #expect(ack.contains(#""id":"request""#) && ack.contains(#""status":"review""#))
    #expect(!ack.contains("reps") && !ack.contains("weight") && !ack.contains("args"))
}

@Test func livePCMFramesAndInterruptionsRoundTrip() throws {
    let data = Data([0x00, 0x80, 0xff, 0x7f])
    let packet = try GeminiLiveProtocol.audio(data)
    let outbound = try JSONDecoder().decode([String: [String: [String: String]]].self, from: Data(packet.utf8))
    #expect(outbound["realtimeInput"]?["audio"]?["data"] == data.base64EncodedString())
    #expect(outbound["realtimeInput"]?["audio"]?["mimeType"] == "audio/pcm;rate=16000")
    for size in [0, 1, 3, 32_002] {
        #expect(throws: (any Error).self) { try GeminiLiveProtocol.audio(Data(count: size)) }
    }
    let incoming = """
    {"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"\(data.base64EncodedString())","mimeType":"audio/pcm;rate=24000"}}]},
     "inputTranscription":{"text":"five"},"outputTranscription":{"text":"review"},"interrupted":true,"turnComplete":true}}
    """
    let reply = try #require(GeminiLiveProtocol.decode(Data(incoming.utf8)).serverContent)
    #expect(reply.modelTurn?.parts?.first?.inlineData?.data == data)
    #expect(reply.interrupted == true && reply.turnComplete == true)
    #expect(reply.inputTranscription?.text == "five" && reply.outputTranscription?.text == "review")
    let cancelled = try GeminiLiveProtocol.decode(Data(#"{"toolCallCancellation":{"ids":["a"]}}"#.utf8))
    #expect(cancelled.toolCallCancellation?.ids == ["a"])
    #expect(try GeminiLiveProtocol.decode(Data(#"{"setupComplete":{"sessionId":"demo"}}"#.utf8)).setupComplete != nil)
}
