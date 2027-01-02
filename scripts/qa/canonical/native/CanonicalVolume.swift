import Foundation
import Testing
import zlib
@testable import HearthFitCore

private final class Stream {
    private var file: gzFile?

    init(_ url: URL) throws {
        file = gzopen(url.path, "wb1")
        guard file != nil else { throw ReplicaFailure.invalidPage }
    }

    func append(_ line: String) throws {
        var text = line
        let written = text.withUTF8 { gzwrite(file, $0.baseAddress, UInt32($0.count)) }
        guard written == text.utf8.count else { throw ReplicaFailure.invalidPage }
    }

    func finish() throws {
        defer { file = nil }
        guard gzclose(file) == Z_OK else { throw ReplicaFailure.invalidPage }
    }

    deinit { if let file { gzclose(file) } }
}

// Read the complete B-tree in contract order. The synthetic keys group
// workouts by reporting day. Each partition uses the same projection,
// selection and TrainingJourney constructors as the single-screen probe.
func exportVolume(_ replica: CanonicalReplica, _ root: URL) throws {
    let store = try Stream(root.appending(path: "ios_store.body.gz"))
    let model = try Stream(root.appending(path: "ios_model.body.gz"))
    let head = try #require(replica.db.query("SELECT revision,zone FROM published") {
        ($0.int(0), $0.string(1))
    }.first)
    let singletons = try replica.db.query("SELECT kind,id,json FROM live WHERE kind IN ('sources','today')") {
        try CanonicalRecord(kind: $0.string(0) == "sources" ? .sources : .today, id: $0.string(1), json: $0.string(2))
    }
    let home = try ReplicaProjection(revision: head.0, zone: head.1, records: singletons)
    let date = try #require(VaultTrendsDateFormat.parseDay(home.today.date, calendar: home.calendar))
    let periods: [(ReplicaProjection.Screen, TrainingJourney.Period)] = [
        (.month, .month), (.year, .year), (.all, .all)
    ]
    var totals = Dictionary(uniqueKeysWithValues: periods.map {
        ($0.0.rawValue, ["workouts": 0, "active_days": 0, "active_ms": 0])
    })
    var partition: [CanonicalRecord] = []
    func flush() throws {
        guard let first = partition.first else { return }
        let singleton = first.kind == .sources || first.kind == .today
        let view = try ReplicaProjection(revision: head.0, zone: head.1,
                                         records: singleton ? singletons : partition + singletons)
        var selected: [String: [String]] = [:]
        for screen in ReplicaProjection.Screen.allCases where screen != .snapshot {
            let rows = view.rows(screen, through: date)
            if let period = periods.first(where: { $0.0 == screen })?.1 {
                if rows.isEmpty { continue }
                let items = rows.compactMap { $0.workout?.display(id: $0.id, session: nil) }
                let visible = ReplicaSelection(view, screen: screen, through: date,
                    sessions: [], workouts: items)
                let journey = TrainingJourney(sessions: [], imports: visible.workouts, period: period,
                    search: "", at: date, calendar: view.calendar, canonical: true)
                var expected = Set(rows.map(\.id))
                for entry in journey.entries {
                    guard case .imported(let workout) = entry, let id = workout.canonicalID,
                          expected.remove(id) != nil else { throw ReplicaFailure.invalidPage }
                    selected[id, default: []].append(screen.rawValue)
                }
                guard expected.isEmpty else { throw ReplicaFailure.invalidPage }
                totals[screen.rawValue]!["workouts"]! += journey.entries.count
                totals[screen.rawValue]!["active_days"]! += journey.days
                totals[screen.rawValue]!["active_ms"]! += Int((journey.elapsed * 1000).rounded())
            } else {
                for row in rows where row.kind == first.kind {
                    selected[row.id, default: []].append(screen.rawValue)
                }
            }
        }
        for row in view.rows(.all, through: date) where row.workout != nil {
            selected[row.id, default: []].append("workout_details")
        }
        for row in partition {
            let input = row.semanticJSON
            let fields = selected.removeValue(forKey: row.id) ?? []
            let screens = fields.map { "\"" + $0 + "\":" + input }.joined(separator: ",")
            try model.append("{\"record\":" + input + ",\"screens\":{" + screens + "}}\n")
        }
        guard selected.isEmpty else { throw ReplicaFailure.invalidPage }
        partition.removeAll(keepingCapacity: true)
    }
    try replica.db.prepare("SELECT kind,id,date,json FROM live ORDER BY kind,id").run([]) { row in
        guard let kind = CanonicalRecord.Kind(rawValue: row.string(0)) else { throw ReplicaFailure.invalidPage }
        let id = row.string(1), json = row.string(3)
        let raw = #"{"data":\#(json),"id":\#(CanonicalJSON.quote(id)),"kind":"\#(kind.rawValue)"}"#
        try store.append("{\"record\":" + raw + "}\n")
        if let first = partition.first, first.kind != kind || first.date != row.optional(2) { try flush() }
        partition.append(try CanonicalRecord(kind: kind, id: id, json: json))
    }
    try flush()
    try store.finish()
    try model.finish()
    let info: [String: Any] = ["version": 1, "revision": head.0, "reporting_date": home.today.date,
                               "reporting_time_zone": head.1, "totals": totals]
    try JSONSerialization.data(withJSONObject: info).write(to: root.appending(path: "volume.json"))
}
