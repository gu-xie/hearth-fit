// Compile with the same Foundation models as the iOS application on Linux CI.
import Foundation

func verify() throws -> Bool {
    let data = FileHandle.standardInput.readDataToEndOfFile()
    let cache = CachedSleep(vault: "qa", syncedAt: Date(timeIntervalSince1970: 0), data: data)
    let restored = try JSONDecoder().decode(CachedSleep.self, from: JSONEncoder().encode(cache))
    guard let response = try restored.response(for: "qa"), response.days.count == 1,
          let selected = response.days[0].mainSleep else { return false }
    return selected.date == "2027-01-01" && selected.endMs == 1_798_804_800_000
        && selected.asleepDurationMs == 28_800_000 && selected.stages?.map(\.stage) == ["deep", "core"]
}

guard (try? verify()) == true else {
    FileHandle.standardError.write(Data("Swift cache lost the synthetic night\n".utf8))
    exit(1)
}
