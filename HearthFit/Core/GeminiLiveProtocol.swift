import Foundation

enum CoachCommand: Equatable {
    case reshape(CoachPlanRequest)
    case pair(CoachPair.Station)
    case draftSet(Exercise?, Double?, WeightUnit?, Int, Int?)
    case guide(Exercise?, phase: String?, angle: String?, halfSpeed: Bool)
    case explain(Exercise?)
    case prioritize(Exercise, Split?)
    case rack([Double], WeightUnit?)
    case setup(Exercise, String, Int, StationNote.Grip)
    case rest(Int)
    case discard
}

/// A small, closed set of requests. Model text and transcripts are display
/// only. Neither evaluates code, opens URLs nor directly modifies the log.
enum GeminiLiveProtocol {
    static let endpoint = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    static let model = "gemini-live-1"

    enum Failure: Error { case malformed, ended }

    struct Call: Decodable {
        let id: String
        let name: String
        let command: CoachCommand?

        private enum CodingKeys: CodingKey { case id, name, args, willContinue }

        private struct Arguments: Decodable {
            var minutes: Int?
            var keep: [Exercise]?
            var focus: Muscle?
            var unavailable: [Equipment]?
            var location: CoachPair.Station?
            var exercise: Exercise?
            var weight: Double?
            var unit: WeightUnit?
            var reps: Int?
            var reserve: Int?
            var phase: String?
            var angle: String?
            var halfSpeed: Bool?
            var split: Split?
            var pairs: [Double]?
            var station: String?
            var seat: Int?
            var grip: StationNote.Grip?
            var seconds: Int?

            func command(named name: String) -> CoachCommand? {
                switch name {
                case "reshape_today":
                    guard let minutes, [20, 30, 45, 60].contains(minutes), (keep?.count ?? 0) <= 11 else { return nil }
                    return .reshape(.init(minutes: minutes, keep: keep ?? [], focus: focus,
                                          unavailable: Set(unavailable ?? [])))
                case "pair_here":
                    guard let location else { return nil }
                    return .pair(location)
                case "draft_set":
                    guard let reps, (1...999).contains(reps), (0...4).contains(reserve ?? 0),
                          (0...2_000).contains(weight ?? 0) else { return nil }
                    return .draftSet(exercise, weight, unit, reps, reserve)
                case "show_guide":
                    guard (phase?.count ?? 0) <= 24, (angle?.count ?? 0) <= 16 else { return nil }
                    return .guide(exercise, phase: phase, angle: angle, halfSpeed: halfSpeed ?? false)
                case "explain_weight": return .explain(exercise)
                case "next_time":
                    guard let exercise else { return nil }
                    return .prioritize(exercise, split)
                case "review_rack":
                    let labels = pairs ?? []
                    guard labels.count <= 60, labels.isEmpty || LoadRange.exact(labels) != nil else { return nil }
                    return .rack(labels, unit)
                case "machine_setup":
                    guard let exercise, let station, let seat, let grip, (1...99).contains(seat),
                          (1...40).contains(station.count) else { return nil }
                    return .setup(exercise, station, seat, grip)
                case "adjust_rest":
                    guard let seconds, [-15, 0, 15].contains(seconds) else { return nil }
                    return .rest(seconds)
                case "discard_draft": return .discard
                default: return nil
                }
            }
        }

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            id = try values.decode(String.self, forKey: .id)
            name = try values.decode(String.self, forKey: .name)
            guard (1...256).contains(id.utf8.count), (1...64).contains(name.utf8.count) else { throw Failure.malformed }
            if try values.decodeIfPresent(Bool.self, forKey: .willContinue) == true {
                command = nil
            } else if !values.contains(.args) {
                command = Arguments().command(named: name)
            } else {
                let arguments = try? values.decode(Arguments.self, forKey: .args)
                command = arguments?.command(named: name)
            }
        }
    }

    struct Event: Decodable {
        struct Empty: Decodable {}
        struct Tools: Decodable { let functionCalls: [Call] }
        struct Cancellation: Decodable { let ids: [String] }
        struct Content: Decodable {
            struct Transcription: Decodable { let text: String? }
            struct Turn: Decodable {
                struct Part: Decodable {
                    struct Blob: Decodable { let mimeType: String; let data: Data }
                    let inlineData: Blob?
                }
                let parts: [Part]?
            }
            let inputTranscription: Transcription?
            let outputTranscription: Transcription?
            let modelTurn: Turn?
            let interrupted: Bool?
            let turnComplete: Bool?
        }

        let setupComplete: Empty?
        let serverContent: Content?
        let toolCall: Tools?
        let toolCallCancellation: Cancellation?
        let goAway: Empty?
        let error: Empty?
    }

    /// Each connection has its own ID set. Even duplicate deliveries and
    /// cancellations racing the tool call can never re-open the same draft.
    struct CallGate {
        private var handled = Set<String>()

        mutating func cancel(_ ids: [String]) { handled.formUnion(ids) }

        mutating func accept(_ call: Call) -> Bool {
            handled.count < 512 && handled.insert(call.id).inserted
        }
    }

    static func decode(_ data: Data) throws -> Event {
        guard data.count <= 1_048_576 else { throw Failure.malformed }
        let event = try JSONDecoder().decode(Event.self, from: data)
        guard event.error == nil, event.goAway == nil else { throw Failure.ended }
        guard (event.toolCall?.functionCalls.count ?? 0) <= 16,
              (event.toolCallCancellation?.ids.count ?? 0) <= 64 else { throw Failure.malformed }
        return event
    }

    private static func json(_ object: [String: Any]) throws -> String {
        let data = try JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])
        return String(decoding: data, as: UTF8.self)
    }

    // Fixed public vocabulary, independent of the current user and workout.
    static func setup() throws -> String {
        typealias Schema = [String: Any]
        func field(_ type: String, _ description: String = "") -> Schema {
            ["type": type, "description": description]
        }
        func choice(_ names: [String]) -> Schema { ["type": "STRING", "enum": names] }
        func list(_ item: Schema) -> Schema { ["type": "ARRAY", "items": item] }
        func tool(_ name: String, _ purpose: String, _ fields: Schema = [:], _ required: [String] = []) -> Schema {
            var declaration: Schema = ["name": name, "description": purpose]
            if !fields.isEmpty {
                var parameters: Schema = ["type": "OBJECT", "properties": fields]
                if !required.isEmpty { parameters["required"] = required }
                declaration["parameters"] = parameters
            }
            return declaration
        }
        let lift = field("STRING", "Exact exercise ID from the system vocabulary. Omit for current lift.")
        let unit = choice(["kg", "lb"])
        let tools = [
            tool("reshape_today", "Replan Today for 20, 30, 45 or 60 minutes. For no cables exclude both lowCable and highCable.", [
                "minutes": field("INTEGER"), "keep": list(lift), "focus": choice(Muscle.allCases.map(\.rawValue)),
                "unavailable": list(choice(Equipment.allCases.map(\.rawValue)))
            ], ["minutes"]),
            tool("pair_here", "Pair unstarted lifts at an available station while waiting for another.", [
                "location": choice(CoachPair.Station.allCases.map(\.rawValue))
            ], ["location"]),
            tool("draft_set", "Draft a complete set, including any corrections. Weight is per dumbbell or total bar. Omit unspoken weight and unit.", [
                "exercise": lift, "weight": field("NUMBER"), "unit": unit, "reps": field("INTEGER"),
                "reserve": field("INTEGER", "Explicit reps left, 0 to 4. Use 4 for four or more.")
            ], ["reps"]),
            tool("show_guide", "Open an offline demo. Omit phase for full rep.", [
                "exercise": lift, "phase": field("STRING", "Named phase e.g. Lower, Press, Return"),
                "angle": choice(["Overhead", "Side", "Front", "Rear", "Angled"]), "halfSpeed": field("BOOLEAN")
            ]),
            tool("explain_weight", "Open local progression reasons and compare gyms.", ["exercise": lift]),
            tool("next_time", "Prioritize a lift once on a future day.", [
                "exercise": lift, "split": choice(Split.allCases.map(\.rawValue))
            ], ["exercise"]),
            tool("review_rack", "Review a travel dumbbell rack or open the local photo reader. Only include explicitly spoken pair weights.", [
                "pairs": list(field("NUMBER")), "unit": unit
            ]),
            tool("machine_setup", "Draft seat and grip for a particular machine at the current gym.", [
                "exercise": lift, "station": field("STRING", "Short location such as By the window"),
                "seat": field("INTEGER"), "grip": choice(StationNote.Grip.allCases.map(\.rawValue))
            ], ["exercise", "station", "seat", "grip"]),
            tool("adjust_rest", "Change current rest by -15 or +15 seconds. Use 0 only to skip.", [
                "seconds": field("INTEGER")
            ], ["seconds"]),
            tool("discard_draft", "Dismiss the unsaved proposal. Cannot undo logged work.")
        ]
        let instruction = """
        You route short spoken workout requests to Hearth Fit. You have no access to logs, equipment, photos or Health.
        Use one matching tool per request. Wait for the full utterance. For a correction repeat the complete corrected
        draft, retaining only numbers the speaker supplied. If ambiguous ask a short clarifying question.
        Do not invent facts, choose weights, give medical or injury advice, or claim something is saved.
        Answer in one short sentence. Say to review on screen. Changes require a tap. Never request secrets or personal details.
        Exercise IDs: \(Exercise.allCases.map(\.rawValue).joined(separator: ", ")).
        """
        return try json(["setup": [
            "model": "models/" + model, "generationConfig": ["responseModalities": ["AUDIO"]],
            "systemInstruction": ["parts": [["text": instruction]]],
            "inputAudioTranscription": [:] as Schema, "outputAudioTranscription": [:] as Schema,
            "tools": [["functionDeclarations": tools]]
        ]])
    }

    static func audio(_ pcm: Data) throws -> String {
        guard !pcm.isEmpty, pcm.count.isMultiple(of: 2), pcm.count <= 32_000 else { throw Failure.malformed }
        return try json(["realtimeInput": ["audio": ["mimeType": "audio/pcm;rate=16000",
                                                      "data": pcm.base64EncodedString()]]])
    }

    enum Result: String { case review, unavailable, discarded, duplicate }

    static func response(_ results: [(Call, Result)]) throws -> String {
        try json(["toolResponse": ["functionResponses": results.map { call, result -> [String: Any] in
            ["id": call.id, "name": call.name, "response": ["status": result.rawValue]]
        }]])
    }
}
