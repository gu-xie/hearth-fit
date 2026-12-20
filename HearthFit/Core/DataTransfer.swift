import Foundation

enum CSVExporter {
    static let header = "date,exercise,set_type,weight,unit,reps,effort"

    private static let weightFormat = FloatingPointFormatStyle<Double>.number
        .locale(Locale(identifier: "en_US_POSIX"))
        .grouping(.never)
        .precision(.fractionLength(0...2))

    static func export(_ log: TrainingLog) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]

        struct Row {
            let loggedAt: Date
            let startedAt: Date
            let completedIndex: Int
            let line: String
        }

        var rows: [Row] = []
        let sessions = log.history + [log.active].compactMap { $0 }
        for session in sessions {
            let unit = session.plan.gym.unit.rawValue
            for (completedIndex, entry) in session.completed.enumerated() {
                let fields = [
                    formatter.string(from: entry.loggedAt),
                    entry.exercise.title,
                    entry.actual.isWarmup ? "warmup" : "working",
                    entry.actual.load.formatted(weightFormat),
                    unit,
                    String(entry.actual.reps),
                    entry.repsInReserve.map(String.init) ?? ""
                ]
                rows.append(
                    Row(
                        loggedAt: entry.loggedAt,
                        startedAt: session.startedAt,
                        completedIndex: completedIndex,
                        line: fields.map(escape).joined(separator: ",")
                    )
                )
            }
        }

        rows.sort { lhs, rhs in
            if lhs.loggedAt != rhs.loggedAt { return lhs.loggedAt < rhs.loggedAt }
            if lhs.startedAt != rhs.startedAt { return lhs.startedAt < rhs.startedAt }
            return lhs.completedIndex < rhs.completedIndex
        }

        return ([header] + rows.map(\.line)).joined(separator: "\r\n") + "\r\n"
    }

    static func escape(_ field: String) -> String {
        let needsQuoting = field.unicodeScalars.contains { scalar in
            scalar == "," || scalar == "\"" || scalar == "\n" || scalar == "\r"
        }
        guard needsQuoting else { return field }
        return "\"" + field.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }
}

struct LogImportPreview: Equatable {
    static let maxImportBytes = 25 * 1024 * 1024

    let log: TrainingLog
    let gymCount: Int
    let workoutCount: Int
    let setCount: Int
    let routineCount: Int
    let preferenceCount: Int
    let hasStrengthProfile: Bool
    let hasActiveWorkout: Bool

    static func inspect(_ data: Data, now: Date = .now) throws -> LogImportPreview {
        guard data.count <= maxImportBytes else {
            throw TrainingError.incompatibleFile
        }
        let log: TrainingLog
        do {
            log = try LocalLog.decode(data)
        } catch {
            throw TrainingError.incompatibleFile
        }
        let maxAllowed = now.addingTimeInterval(300)
        if let active = log.active {
            guard active.startedAt <= maxAllowed,
                  active.completed.allSatisfy({ $0.loggedAt <= maxAllowed }) else {
                throw TrainingError.incompatibleFile
            }
        }
        if let overrides = log.recoveryOverrides {
            guard overrides.values.allSatisfy({ $0.setAt <= maxAllowed }) else {
                throw TrainingError.incompatibleFile
            }
        }
        let notedExercises = log.preferenceNotes?.keys.map { $0 } ?? []
        let ratedExercises = log.preferences.filter { $0.value != .neutral }.map(\.key)
        let preferenceCount = Set(ratedExercises).union(notedExercises).count
        let historySets = log.history.reduce(0) { $0 + $1.completed.count }
        let activeSets = log.active?.completed.count ?? 0
        return LogImportPreview(
            log: log,
            gymCount: log.gyms.count,
            workoutCount: log.history.count,
            setCount: historySets + activeSets,
            routineCount: log.savedRoutines.count,
            preferenceCount: preferenceCount,
            hasStrengthProfile: log.strengthProfile != nil,
            hasActiveWorkout: log.active != nil
        )
    }
}
