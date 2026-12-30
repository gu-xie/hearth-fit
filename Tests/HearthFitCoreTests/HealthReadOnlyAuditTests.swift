import Foundation
import Testing

@Suite("Apple Health Read-Only Audit")
struct HealthReadOnlyAuditTests {
    private static var repoRoot: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
    }

    @Test("AppleHealthClient requests toShare: [] and executes zero HealthKit write/save/delete calls")
    func appleHealthClientIsStrictlyReadOnly() throws {
        let clientURL = Self.repoRoot.appendingPathComponent("HearthFit/AppleHealthClient.swift")
        #expect(FileManager.default.fileExists(atPath: clientURL.path))

        let source = try String(contentsOf: clientURL, encoding: .utf8)
        #expect(source.contains("statusForAuthorizationRequest(toShare: [], read:"))
        #expect(source.contains("requestAuthorization(toShare: [], read:"))

        // Every single `toShare:` argument in AppleHealthClient.swift must be the empty set `[]`.
        let toShareRegex = try NSRegularExpression(pattern: #"toShare:\s*([^,)\n]+)"#)
        let fullRange = NSRange(source.startIndex..<source.endIndex, in: source)
        let matches = toShareRegex.matches(in: source, range: fullRange)
        #expect(!matches.isEmpty)
        for match in matches {
            let argRange = Range(match.range(at: 1), in: source)!
            let arg = source[argRange].trimmingCharacters(in: .whitespacesAndNewlines)
            #expect(arg == "[]", "Expected read-only `toShare: []`, found `toShare: \(arg)`")
        }

        let forbiddenHealthKitWriteAPIs = [
            "store.save(",
            ".save(",
            "store.delete(",
            "deleteObjects(",
            "HKWorkoutBuilder",
            "HKWorkoutRouteBuilder",
            "HKLiveWorkoutBuilder",
            "beginCollection(",
            "endCollection(",
            "finishWorkout(",
            "finishRoute(",
            "addSamples(",
            "insertRouteData(",
            "HKCategorySample(",
            "HKQuantitySample(",
        ]
        for token in forbiddenHealthKitWriteAPIs {
            #expect(
                !source.contains(token),
                "AppleHealthClient.swift must not reference HealthKit write/delete API '\(token)'"
            )
        }
    }

    @Test("No Swift source importing HealthKit under HearthFit/ requests share permissions or writes to HealthKit")
    func allHealthKitImportersInHearthFitAreReadOnly() throws {
        let hearthFitDir = Self.repoRoot.appendingPathComponent("HearthFit")
        let enumerator = try #require(FileManager.default.enumerator(
            at: hearthFitDir,
            includingPropertiesForKeys: [.isRegularFileKey]
        ))

        var healthKitFiles: [URL] = []
        for case let fileURL as URL in enumerator where fileURL.pathExtension == "swift" {
            let contents = try String(contentsOf: fileURL, encoding: .utf8)
            if contents.contains("import HealthKit") {
                healthKitFiles.append(fileURL)
            }
        }

        #expect(healthKitFiles.contains { $0.lastPathComponent == "AppleHealthClient.swift" })

        let toShareRegex = try NSRegularExpression(pattern: #"toShare:\s*([^,)\n]+)"#)
        let forbiddenMutationAPIs = [
            "HKWorkoutBuilder",
            "HKWorkoutRouteBuilder",
            "HKLiveWorkoutBuilder",
            "deleteObjects(",
            "beginCollection(",
            "finishWorkout(",
            "finishRoute(",
            "insertRouteData(",
            "store.save(",
            "store.delete(",
        ]

        for fileURL in healthKitFiles {
            let source = try String(contentsOf: fileURL, encoding: .utf8)
            let range = NSRange(source.startIndex..<source.endIndex, in: source)
            for match in toShareRegex.matches(in: source, range: range) {
                let argRange = Range(match.range(at: 1), in: source)!
                let arg = source[argRange].trimmingCharacters(in: .whitespacesAndNewlines)
                #expect(
                    arg == "[]",
                    "\(fileURL.lastPathComponent) must only request read-only HealthKit access (`toShare: []`), found `\(arg)`"
                )
            }
            for token in forbiddenMutationAPIs {
                #expect(
                    !source.contains(token),
                    "\(fileURL.lastPathComponent) must not invoke HealthKit write/delete API '\(token)'"
                )
            }
        }
    }
}
