// Compiled only in the integrated release test package, on a simulator.
import CryptoKit
import Foundation
import Testing
@testable import HearthFitCore

@Test func captureCanonicalScreens() throws {
    typealias Object = [String: Any]
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    let workspace = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: workspace) }
    var file = workspace.appending(path: "snapshot.sqlite")
    let key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
    func open() throws -> CanonicalReplica { try CanonicalReplica(ReplicaDatabase(file: file, key: key)) }
    func decode(_ data: Data) throws -> Any { try JSONSerialization.jsonObject(with: data) }
    func encode(_ value: Any) throws -> Data { try JSONSerialization.data(withJSONObject: value) }
    func models(_ records: [CanonicalRecord]) throws -> [Any] {
        try records.map { try decode(Data($0.semanticJSON.utf8)) }
    }

    for op in ["snapshot", "changes", "new_year", "midnight", "stale"] {
        if op != "changes" { file = workspace.appending(path: "\(op).sqlite") }
        let input = root.appending(path: "docs/sync/fixtures/canonical-v1/\(op).json")
        let pages = try #require(try decode(Data(contentsOf: input)) as? [Object])
        for exchange in pages {
            let replica = try open()
            let request = try replica.request
            #expect(request.operation.rawValue == (op == "changes" ? "changes" : "snapshot"))
            #expect(request.cursor == exchange["cursor"] as? String)
            let page = try CanonicalPage(encode(try #require(exchange["response"])))
            try replica.apply(page, for: request)
            replica.db.close()
        }
        let persisted = try open()
        let rows = try persisted.db.query("SELECT kind,id,json FROM live") { row -> Object in
            ["kind": row.string(0), "id": row.string(1), "data": try decode(Data(row.string(2).utf8))]
        }
        let metadata = try persisted.db.query("SELECT revision,zone FROM published") { ($0.int(0), $0.string(1)) }
        let today = rows.first { $0["kind"] as? String == "today" }?["data"] as? Object
        let store: Object = ["version": 1, "revision": try #require(metadata.first?.0),
                             "reporting_time_zone": try #require(metadata.first?.1),
                             "reporting_date": try #require(today?["date"]), "records": rows]
        try encode(store).write(to: root.appending(path: "ios_store-\(op).json"))
        persisted.db.close()

        let reopened = try open()
        let view = try #require(try reopened.read())
        var screens = Object()
        for screen in ReplicaProjection.Screen.allCases where screen != .snapshot {
            let selection = view.rows(screen)
            var input: Object = ["records": try models(selection)]
            if screen.rawValue.hasPrefix("journal_") {
                let date = try #require(VaultTrendsDateFormat.parseDay(view.today.date, calendar: view.calendar))
                let ids = try #require(try reopened.workoutIDs(view, screen: screen, through: date))
                let all = view.records.compactMap { $0.workout?.display(id: $0.id, session: nil) }
                let filtered = ReplicaSelection(view, screen: screen, through: date, sessions: [],
                                                workouts: all, indexedIDs: ids)
                let period: TrainingJourney.Period = screen == .month ? .month : screen == .year ? .year : .all
                let journey = TrainingJourney(sessions: [], imports: filtered.workouts, period: period,
                                             search: "", at: date, calendar: view.calendar, canonical: true)
                let byID = Dictionary(uniqueKeysWithValues: selection.map { (Data($0.id.utf8), $0) })
                let entries = try journey.entries.map { entry -> CanonicalRecord in
                    guard case .imported(let workout) = entry, let id = workout.canonicalID,
                          let row = byID[Data(id.utf8)] else { throw ReplicaFailure.invalidPage }
                    return row
                }
                input["records"] = try models(entries)
                input["totals"] = ["workouts": entries.count, "active_days": journey.days,
                                   "active_ms": Int((journey.elapsed * 1000).rounded())]
            }
            screens[screen.rawValue] = input
        }
        let details = view.rows(.all).filter { $0.workout != nil }
        screens["workout_details"] = ["records": try models(details)]
        let model: Object = ["version": 1, "revision": view.revision, "reporting_time_zone": view.zone,
                             "reporting_date": view.today.date, "records": try models(view.rows(.snapshot)),
                             "screens": screens]
        try encode(model).write(to: root.appending(path: "ios_model-\(op).json"))
        reopened.db.close()
    }
}
