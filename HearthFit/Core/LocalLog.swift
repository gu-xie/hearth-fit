import Foundation

/// A single local snapshot for the initial on-device build. Failed reads do
/// not create a replacement log. Failed writes never advance the visible set.
struct LocalLog {
    let url: URL

    static var application: LocalLog {
        LocalLog(url: URL.applicationSupportDirectory.appending(path: "HearthFit/training.json"))
    }

    static func decode(_ data: Data) throws -> TrainingLog {
        let log = try JSONDecoder().decode(TrainingLog.self, from: data)
        guard log.isValid else { throw TrainingError.incompatibleFile }
        return log
    }

    func load() throws -> TrainingLog {
        do {
            return try Self.decode(Data(contentsOf: url))
        } catch CocoaError.fileReadNoSuchFile {
            return TrainingLog()
        }
    }

    func save(_ log: TrainingLog) throws {
        guard log.isValid else { throw TrainingError.incompatibleFile }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(log)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func commit(_ log: inout TrainingLog, _ update: (inout TrainingLog) throws -> Void) throws {
        var next = log
        try update(&next)
        try save(next)
        log = next
    }
}
