import Foundation

/// Decode only after authenticated opening of a canonical feed response.
private struct CanonicalFeed: Decodable {
    let healthSummary: Summary

    struct Summary: Decodable {
        let date: String
        let readiness: Readiness
    }
    struct Readiness: Decodable {
        let score: Double?
        let status: String
        let missingReasons: [String]
        let components: Scores
        let inputs: Inputs
    }
    struct Scores: Decodable {
        let sleepScore, hrvScore, rhrScore: Double?
    }
    struct Inputs: Decodable {
        let sleepGoalHours: Double
        let hrvDeviceId, hrvMethod: String?
    }
}

extension HealthMeasurements {
    /// Apply to the matching vault day's readings and history. Round only for whole-point display.
    mutating func applyCanonicalReadiness(_ data: Data, forDate date: String) throws {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        let summary = try decoder.decode(CanonicalFeed.self, from: data).healthSummary
        guard summary.date == date else { throw CocoaError(.coderInvalidValue) }
        let value = summary.readiness
        let inputs = value.inputs
        func points(_ raw: Double?) -> Int? {
            guard let raw, (0...100).contains(raw) else { return nil }
            return Int(raw.rounded())
        }
        let method: HRVKey.Method? = switch inputs.hrvMethod {
        case "sdnn": .sdnn
        case "rmssd": .rmssd
        default: nil
        }
        selectedHRV = inputs.hrvDeviceId.flatMap { id in method.map { HRVKey(deviceID: id, method: $0) } }
        var scores: [HRVKey: Int] = [:]
        if let selectedHRV { scores[selectedHRV] = points(value.components.hrvScore) }
        components = VaultReadinessComponents(
            hrvScores: scores, restingScore: points(value.components.rhrScore),
            sleepScore: points(value.components.sleepScore),
            finalScore: value.status == "ready" ? points(value.score) : nil,
            sleepGoalMinutes: Int(exactly: inputs.sleepGoalHours * 60),
            missingReasons: value.missingReasons.map { .init(rawValue: $0) ?? .unavailable }
        )
    }
}
