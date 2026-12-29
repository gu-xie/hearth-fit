import CryptoKit
import Foundation

/// What the lifter remembers, kept separate from measured sets or Health metrics.
struct WorkoutReview: Codable, Equatable, Sendable {
    enum Feeling: String, Codable, Sendable { case fine = "Fine", sore = "Sore" }

    var split: Split?
    var customMuscles: Set<Muscle> = []
    var effort: Int?
    var feelings: [Muscle: Feeling] = [:]
    var notes = ""

    static let noteLimit = 500
    static let window: TimeInterval = 48 * 3600

    var isValid: Bool {
        (split == nil || (split?.method != nil && customMuscles.isEmpty))
            && (effort.map { (1...10).contains($0) } ?? true)
            && notes.count <= Self.noteLimit
    }

    var isEmpty: Bool {
        split == nil && customMuscles.isEmpty && effort == nil && feelings.isEmpty
            && notes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var muscles: [Muscle] {
        Muscle.allCases.filter { muscle in
            split?.groups.contains(muscle.group) ?? customMuscles.contains(muscle)
        }
    }

    var focusTitle: String? {
        if let split { return split.rawValue }
        return customMuscles.isEmpty ? nil : muscles.map(\.rawValue).joined(separator: ", ")
    }

    func matches(_ term: String) -> Bool {
        if notes.localizedCaseInsensitiveContains(term) || focusTitle?.localizedCaseInsensitiveContains(term) == true {
            return true
        }
        return muscles.contains { $0.rawValue.localizedCaseInsensitiveContains(term) }
            || feelings.contains { "\($0.key.rawValue) \($0.value.rawValue)".localizedCaseInsensitiveContains(term) }
    }

    /// A neutral rating of five leaves the estimate alone. Do not infer a
    /// personal effort rating from a watch score or heart rate.
    var effortFactor: Double {
        1 + Double((effort ?? 5) - 5) * 0.08
    }

    static func remaining(since end: Date, at date: Date) -> Double {
        let age = date.timeIntervalSince(end)
        return age >= 0 ? max(0, 1 - age / window) : 0
    }

    /// Apply feedback to this workout only. Other sessions keep contributing.
    func applyFeelings(to points: inout [Muscle: Double], remaining: Double) {
        guard remaining > 0 else { return }
        for (muscle, feeling) in feelings {
            switch feeling {
            case .fine: points[muscle] = 0
            case .sore: points[muscle] = max(points[muscle] ?? 0, 40 * remaining)
            }
        }
    }

    static func prefill(for session: TrainingSession) -> WorkoutReview {
        var review = WorkoutReview()
        let logged = session.workingSets.isEmpty ? session.completed : session.workingSets
        let nonCoreGroups = Set(logged.map(\.exercise).filter { !$0.isCore }.map(\.muscle.group))
        let loggedMuscles = Set(logged.map(\.exercise.muscle))
        let reviewSplits: Set<Split> = [.push, .pull, .legs, .upper, .lower, .full]

        if loggedMuscles == [.core] {
            review.customMuscles = [.core]
        } else if reviewSplits.contains(session.plan.split)
            && nonCoreGroups.isSubset(of: Set(session.plan.split.groups)) {
            review.split = session.plan.split
        } else {
            switch nonCoreGroups {
            case [.push]: review.split = .push
            case [.pull]: review.split = .pull
            case [.legs]: review.split = .legs
            case [.push, .pull]: review.split = .upper
            case [.push, .pull, .legs]: review.split = .full
            default: review.customMuscles = loggedMuscles
            }
        }

        let rirs = session.workingSets.compactMap(\.repsInReserve)
        if !rirs.isEmpty {
            let avgRPE = Double(rirs.reduce(0) { $0 + (10 - $1) }) / Double(rirs.count)
            review.effort = min(10, max(1, Int(avgRPE.rounded())))
        }
        return review
    }
}

/// Imported workout reviews live in a protected device-only directory alongside
/// the log. A new log or restore uses a fresh namespace. The file contains only
/// user input and opaque lookup keys, never workout IDs, dates or telemetry.
struct ImportedReviews {
    private let directory: URL
    private let namespace: UUID

    init(logURL: URL, namespace: UUID) {
        directory = logURL.appendingPathExtension("reviews")
        self.namespace = namespace
    }

    var url: URL { directory.appending(path: namespace.uuidString + ".json") }

    func key(for id: UUID) -> String {
        Data(SHA256.hash(data: Data((namespace.uuidString + id.uuidString).utf8))).base64EncodedString()
    }

    func load() throws -> [String: WorkoutReview] {
        do {
            let entries = try JSONDecoder().decode([String: WorkoutReview].self, from: Data(contentsOf: url))
            guard entries.values.allSatisfy(\.isValid) else { throw TrainingError.incompatibleFile }
            return entries
        } catch CocoaError.fileReadNoSuchFile {
            return [:]
        }
    }

    func save(_ review: WorkoutReview?, for id: UUID) throws {
        // Refuse to replace an unreadable collection, including while locked.
        var entries = try load()
        entries[key(for: id)] = review
        var destination = directory
        try FileManager.default.createDirectory(at: destination, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try destination.setResourceValues(values)
#if os(iOS)
        let writeOptions: Data.WritingOptions = [.atomic, .completeFileProtection]
#else
        // HearthFit ships on iOS only; macOS compiles HearthFitCore for `swift test`,
        // where APFS rejects NSFileProtectionComplete with EPERM on locked/headless hosts.
        let writeOptions: Data.WritingOptions = [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
#endif
        try JSONEncoder().encode(entries).write(to: url, options: writeOptions)
    }

    static func erase(for logURL: URL) throws {
        let directory = logURL.appendingPathExtension("reviews")
        do {
            try FileManager.default.removeItem(at: directory)
        } catch CocoaError.fileNoSuchFile { }
    }
}
