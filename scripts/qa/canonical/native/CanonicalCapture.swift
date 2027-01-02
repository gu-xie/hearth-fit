// Compiled only in the integrated release test package, on a simulator.
import CryptoKit
import Foundation
import Testing
@testable import HearthFitCore

@Test func captureCanonicalScreens() throws {
    typealias Object = [String: Any]
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    let file = root.appending(path: "qa/history.sqlite")
    let key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
    func open() throws -> CanonicalReplica { try CanonicalReplica(ReplicaDatabase(file: file, key: key)) }
    func decode(_ data: Data) throws -> Any { try JSONSerialization.jsonObject(with: data) }
    func encode(_ value: Any) throws -> Data { try JSONSerialization.data(withJSONObject: value) }
    func models(_ records: [CanonicalRecord]) throws -> [Any] {
        try records.map { try decode(Data($0.semanticJSON.utf8)) }
    }

    for op in ["snapshot", "changes"] {
        let input = root.appending(path: "docs/sync/fixtures/canonical-v1/\(op).json")
        let pages = try #require(try decode(Data(contentsOf: input)) as? [Object])
        for exchange in pages {
            let replica = try open()
            let request = try replica.request
            #expect(request.operation.rawValue == op)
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
                let workouts = selection.compactMap(\.workout)
                input["totals"] = ["workouts": workouts.count, "active_days": Set(workouts.map(\.date)).count,
                                   "active_ms": workouts.reduce(0) { $0 + Int($1.activeMs) }]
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
