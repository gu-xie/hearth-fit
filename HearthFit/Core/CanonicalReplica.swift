import CryptoKit
import Foundation
import os
import PulseBridgeKit

struct ReplicaRequest: Equatable, Sendable {
    enum Operation: String { case snapshot, changes }
    let operation: Operation
    let cursor: String?
    var path: String { "/api/v1/sync/canonical/v1/" + operation.rawValue }
}

final class CanonicalReplica {
    let db: ReplicaDatabase
    init(_ db: ReplicaDatabase) throws {
        self.db = db
        try db.transaction {
            try db.execute("""
                CREATE TABLE IF NOT EXISTS published(
                    singleton INTEGER PRIMARY KEY CHECK(singleton=1), revision INTEGER, zone TEXT, cursor TEXT)
                """)
            try db.execute("""
                CREATE TABLE IF NOT EXISTS transfer(
                    singleton INTEGER PRIMARY KEY CHECK(singleton=1), operation TEXT, revision INTEGER,
                    zone TEXT, cursor TEXT, lastRevision INTEGER, lastKind TEXT, lastID TEXT)
                """)
            try db.execute("""
                CREATE TABLE IF NOT EXISTS receipts(operation TEXT, cursor TEXT, digest BLOB,
                    PRIMARY KEY(operation,cursor)) WITHOUT ROWID
                """)
            for table in ["live", "staging"] {
                try Self.createRows(db, table: table)
            }
            try db.execute("CREATE INDEX IF NOT EXISTS byDate ON live(kind,date)")
            try db.execute("""
                CREATE TABLE IF NOT EXISTS aliases(old TEXT PRIMARY KEY, target TEXT) WITHOUT ROWID
                """)
            try db.execute("""
                CREATE TABLE IF NOT EXISTS moves(revision INTEGER, old TEXT, target TEXT,
                    PRIMARY KEY(revision,old)) WITHOUT ROWID
                """)
            try db.execute("""
                CREATE TABLE IF NOT EXISTS origins(ecosystem TEXT, native TEXT, workout TEXT,
                    PRIMARY KEY(ecosystem,native,workout)) WITHOUT ROWID
                """)
            try db.execute("CREATE INDEX IF NOT EXISTS byWorkout ON origins(workout)")
            try db.execute("CREATE INDEX IF NOT EXISTS byTarget ON aliases(target)")
            try db.execute("""
                CREATE TABLE IF NOT EXISTS pending(ecosystem TEXT, native TEXT, payload BLOB,
                    PRIMARY KEY(ecosystem,native)) WITHOUT ROWID
                """)
        }
    }

    private static func createRows(_ db: ReplicaDatabase, table: String) throws {
        try db.execute("""
            CREATE TABLE IF NOT EXISTS \(table)(
                kind TEXT, id TEXT, revision INTEGER NOT NULL, date TEXT, json TEXT,
                PRIMARY KEY(kind,id)) WITHOUT ROWID
            """)
    }

    var request: ReplicaRequest {
        get throws {
            if let continuation = try db.query("SELECT operation,cursor FROM transfer", map: {
                ReplicaRequest(operation: $0.string(0) == "snapshot" ? .snapshot : .changes, cursor: $0.optional(1))
            }).first { return continuation }
            let last = try db.query("SELECT cursor FROM published") { $0.string(0) }.first
            return ReplicaRequest(operation: last == nil ? .snapshot : .changes, cursor: last)
        }
    }

    private func discardStage() throws {
        for table in ["staging", "moves", "transfer", "receipts"] { try db.execute("DELETE FROM \(table)") }
    }

    func expired(_ sent: ReplicaRequest) throws {
        guard try sent == request, sent.cursor != nil else { throw ReplicaFailure.invalidPage }
        try db.transaction {
            try discardStage()
            try db.execute("INSERT INTO transfer(singleton,operation) VALUES(1,'snapshot')")
        }
    }

    /// Validate the original JSON before relying on Foundation's dictionary
    /// projection, which would otherwise hide duplicate keys and round numbers.
    private func validate(_ page: CanonicalPage) throws {
        let invalid = try db.query("""
            SELECT 1 FROM json_tree(?) GROUP BY parent,key
            HAVING count(*) > 1 OR type IN ('real','true','false')
                OR (type='integer' AND atom NOT BETWEEN -9007199254740991 AND 9007199254740991)
            LIMIT 1
            """, [.text(String(decoding: page.raw, as: UTF8.self))]) { $0.int(0) }
        guard invalid.isEmpty else { throw ReplicaFailure.invalidPage }
    }

    /// A receipt and a continuation are committed with the rows they cover.
    /// Keep only changes in staging, so a one-day delta costs no history copy.
    @discardableResult
    func apply(_ page: CanonicalPage, for sent: ReplicaRequest,
               publishing: () throws -> Void = {}) throws -> Bool {
        try db.transaction {
            let key: [ReplicaDatabase.Value] = [.text(sent.operation.rawValue), .text(sent.cursor ?? "")]
            let digest = Data(SHA256.hash(data: page.raw))
            if try request != sent {
                guard try db.query("SELECT digest FROM receipts WHERE operation=? AND cursor=?", key,
                                   map: { $0.data(0) }).first == digest else { throw ReplicaFailure.stalePage }
                return false
            }
            if !page.validatedWire { try validate(page) }
            let snapshot = sent.operation == .snapshot
            let lower = try db.query("SELECT revision FROM published") { $0.int(0) }.first ?? 0
            guard page.revision >= lower else { throw ReplicaFailure.invalidPage }
            var last: (Int64, String, String)?
            let active = try db.query("SELECT revision,zone,lastRevision,lastKind,lastID FROM transfer WHERE revision IS NOT NULL") { row in
                guard row.int(0) == page.revision, row.string(1) == page.zone else { throw ReplicaFailure.invalidPage }
                if !row.isNull(2) { last = (row.int(2), row.string(3), row.string(4)) }
                return true
            }
            // Only an already-published checkpoint can be a no-op. An empty
            // terminal page of an active transfer still has to publish it.
            if !snapshot, active.isEmpty, page.rows.isEmpty, page.changes == sent.cursor,
               page.revision == lower,
               try db.query("SELECT zone FROM published", map: { $0.string(0) }).first == page.zone {
                try publishing()
                return true
            }
            if active.isEmpty { try db.execute("DELETE FROM receipts") }
            try db.execute("INSERT INTO receipts VALUES(?,?,?)", key + [.data(digest)])
            if let next = page.next {
                guard try db.query("SELECT 1 FROM receipts WHERE operation=? AND cursor=?", [.text(sent.operation.rawValue), .text(next)], map: { $0.int(0) }).isEmpty
                else { throw ReplicaFailure.invalidPage }
            }
            let insert = try db.prepare("INSERT OR REPLACE INTO staging VALUES(?,?,?,?,?)")
            for row in page.rows {
                let kind = row.kind.rawValue
                let order = snapshot ? 0 : row.revision
                if let (revision, previousKind, previousID) = last {
                    guard order > revision || (order == revision && (kind > previousKind ||
                            (kind == previousKind && CanonicalJSON.less(previousID, row.id)))) else {
                        throw ReplicaFailure.invalidPage
                    }
                }
                guard snapshot ? row.json != nil : row.revision > lower else { throw ReplicaFailure.invalidPage }
                try insert.run([.text(kind), .text(row.id), .int(row.revision), .optional(row.date),
                                .optional(row.json)])
                if !snapshot && row.kind == .workout {
                    try db.execute("INSERT INTO moves VALUES(?,?,?)", [.int(row.revision), .text(row.id), .optional(row.replacement)])
                }
                last = (order, kind, row.id)
            }
            if let next = page.next {
                try db.execute("INSERT OR REPLACE INTO transfer VALUES(1,?,?,?,?,?,?,?)",
                    [.text(sent.operation.rawValue), .int(page.revision), .text(page.zone), .text(next),
                     last.map { .int($0.0) } ?? .null, .optional(last?.1), .optional(last?.2)])
                return false
            }
            guard let cursor = page.changes else { throw ReplicaFailure.invalidPage }
            try publish(snapshot: snapshot, revision: page.revision, zone: page.zone, cursor: cursor)
            try publishing()
            for table in ["staging", "moves", "transfer"] { try db.execute("DELETE FROM \(table)") }
            return true
        }
    }

    private func publish(snapshot: Bool, revision: Int64, zone: String, cursor: String) throws {
        if snapshot {
            // A replacement snapshot can legitimately repeat keys after 410,
            // but a given mutation revision always names the same value.
            let conflict = try db.query("""
                SELECT 1 FROM live l JOIN staging s USING(kind,id)
                WHERE s.revision < l.revision OR (s.revision = l.revision AND s.json IS NOT l.json)
                LIMIT 1
                """) { $0.int(0) }
            guard conflict.isEmpty else { throw ReplicaFailure.invalidPage }
            // Publish the complete tree in place. DDL is transactional in
            // SQLite, so readers and crash recovery still see one generation.
            try db.execute("DROP TABLE live")
            try db.execute("ALTER TABLE staging RENAME TO live")
            try db.execute("CREATE INDEX byDate ON live(kind,date)")
            try Self.createRows(db, table: "staging")
            try db.execute("DELETE FROM origins")
            try db.execute("DELETE FROM aliases")
        } else {
            try db.execute("DELETE FROM origins WHERE workout IN (SELECT id FROM staging WHERE kind='workout')")
            try db.execute("DELETE FROM live WHERE (kind,id) IN (SELECT kind,id FROM staging WHERE json IS NULL)")
            try db.execute("INSERT OR REPLACE INTO live SELECT * FROM staging WHERE json IS NOT NULL")
        }
        try db.execute("""
            INSERT OR IGNORE INTO origins
            SELECT json_extract(s.value,'$.ecosystem'),
                   CASE WHEN json_extract(s.value,'$.origin_record_id') GLOB '????????-????-????-????-????????????'
                        THEN lower(json_extract(s.value,'$.origin_record_id'))
                        ELSE json_extract(s.value,'$.origin_record_id') END,r.id
            FROM \(snapshot ? "live" : "staging") r,json_each(r.json,'$.sources') s WHERE r.kind='workout'
            """)
        try db.execute("""
            DELETE FROM pending WHERE EXISTS (SELECT 1 FROM origins
                WHERE ecosystem=pending.ecosystem AND native=pending.native)
            """)
        let moves = try db.query("SELECT old,target FROM moves ORDER BY revision,old") { ($0.string(0), $0.optional(1)) }
        for (old, target) in moves {
            try db.execute("DELETE FROM aliases WHERE old=?", [.text(old)])
            if let target {
                let winner = try resolved(target)
                guard winner != old else { throw ReplicaFailure.invalidPage }
                try db.execute("UPDATE aliases SET target=? WHERE target=?", [.text(winner), .text(old)])
                try db.execute("INSERT INTO aliases VALUES(?,?)", [.text(old), .text(winner)])
            }
        }
        guard try db.query("SELECT count(*) FROM live WHERE kind IN ('today','sources')",
                           map: { $0.int(0) }).first == 2 else { throw ReplicaFailure.invalidPage }
        try db.execute("INSERT OR REPLACE INTO published VALUES(1,?,?,?)", [.int(revision), .text(zone), .text(cursor)])
    }

    func resolved(_ id: String) throws -> String {
        try db.query("SELECT target FROM aliases WHERE old=?", [.text(id)]) { $0.string(0) }.first ?? id
    }

    func enqueue<T: Encodable & Identifiable>(_ items: [T], ecosystem: String, removing: [UUID] = []) throws where T.ID == UUID {
        guard !items.isEmpty || !removing.isEmpty else { return }
        try db.transaction {
            let put = try db.prepare("""
                INSERT OR REPLACE INTO pending SELECT ?,?,?
                WHERE NOT EXISTS (SELECT 1 FROM origins WHERE ecosystem=? AND native=?)
                """)
            for item in items {
                let native = item.id.uuidString.lowercased()
                try put.run([.text(ecosystem), .text(native), .data(try JSONEncoder().encode(item)),
                             .text(ecosystem), .text(native)])
            }
            for id in removing {
                try db.execute("DELETE FROM pending WHERE ecosystem=? AND native=?",
                               [.text(ecosystem), .text(id.uuidString.lowercased())])
            }
        }
    }

    func pending<T: Decodable>(_ type: T.Type, ecosystem: String) throws -> [T] {
        try db.query("SELECT payload FROM pending WHERE ecosystem=?", [.text(ecosystem)]) {
            try JSONDecoder().decode(type, from: $0.data(0))
        }
    }

    /// The old view remains immutable until commit succeeds. Decode just the
    /// changed keys, including earlier pages recovered from the staging table.
    func applyingChanges(to prior: ReplicaProjection, page: CanonicalPage) throws -> ReplicaProjection {
        var changed: [CanonicalRecord.Kind: Set<Data>] = [:]
        var updates: [CanonicalRecord] = []
        try db.prepare("SELECT kind,id,json FROM staging").run([]) { row in
            guard let kind = CanonicalRecord.Kind(rawValue: row.string(0)) else { throw ReplicaFailure.invalidPage }
            let id = row.string(1)
            changed[kind, default: []].insert(Data(id.utf8))
            if !row.isNull(2) { updates.append(try CanonicalRecord(kind: kind, id: id, json: row.string(2))) }
        }
        if changed.isEmpty && prior.revision == page.revision && prior.zone == page.zone { return prior }
        let kept = prior.records.filter { changed[$0.kind]?.contains(Data($0.id.utf8)) != true }
        let records = (kept + updates).sorted {
            $0.kind == $1.kind ? CanonicalJSON.less($0.id, $1.id) : $0.kind.rawValue < $1.kind.rawValue
        }
        return try ReplicaProjection(revision: page.revision, zone: page.zone, records: records)
    }

    /// Only use the date index for the generation currently on screen. A new
    /// publication may have committed while its main-actor update is queued.
    func workoutIDs(_ view: ReplicaProjection, screen: ReplicaProjection.Screen, through date: Date) throws -> Set<Data>? {
        guard try db.query("SELECT revision FROM published", map: { $0.int(0) }).first == view.revision else { return nil }
        let (lower, upper) = view.bounds(screen, through: date)
        return Set(try db.query("SELECT id FROM live WHERE kind='workout' AND date>? AND date<=?",
                                [.text(lower), .text(upper)]) { $0.data(0) })
    }

    func read() throws -> ReplicaProjection? {
        guard let (revision, zone) = try db.query("SELECT revision,zone FROM published",
                                                   map: { ($0.int(0), $0.string(1)) }).first else { return nil }
        let records = try db.query("SELECT kind,id,json FROM live ORDER BY kind,id") { row in
            guard let kind = CanonicalRecord.Kind(rawValue: row.string(0)) else { throw ReplicaFailure.invalidPage }
            return try CanonicalRecord(kind: kind, id: row.string(1), json: row.string(2))
        }
        return try ReplicaProjection(revision: revision, zone: zone, records: records)
    }
}

/// Network and decoding never hold the database lock. Page validation, SQL
/// writes and materialization run off the main actor. Unlink closes the same
/// handle under that lock so a late response cannot recreate a pairing.
final class ReplicaChannel: Sendable {
    private let storage: OSAllocatedUnfairLock<CanonicalReplica>

    init(_ replica: CanonicalReplica) { storage = .init(uncheckedState: replica) }

    func access<T>(_ work: (CanonicalReplica) throws -> T) rethrows -> T {
        try storage.withLockUnchecked { try work($0) }
    }

    func pull(_ transport: AppleVaultTransport, prior: ReplicaProjection?) async throws -> ReplicaProjection {
        while true {
            try Task.checkCancellation()
            let request = try access { try $0.request }
            let query = request.cursor.map { [URLQueryItem(name: "cursor", value: $0)] } ?? []
            let bytes: Data
            do {
                bytes = try await transport.perform(path: request.path, query: query)
            } catch is ReplicaCursorExpired {
                try Task.checkCancellation()
                try access { try $0.expired(request) }
                continue
            }
            try Task.checkCancellation()
            let published: ReplicaProjection?
            do {
                let page: CanonicalPage
                do { page = try CanonicalPage(bytes) }
                catch { throw ReplicaFailure.invalidPage }
                published = try access { replica in
                    var result: ReplicaProjection?
                    let baseline = try replica.db.query("SELECT revision FROM published") { $0.int(0) }.first
                    try replica.apply(page, for: request) {
                        if let prior, baseline == prior.revision, request.operation == .changes {
                            result = try replica.applyingChanges(to: prior, page: page)
                        } else {
                            result = try replica.read()
                        }
                        guard result != nil else { throw ReplicaFailure.invalidPage }
                        try Task.checkCancellation()
                    }
                    return result
                }
            } catch ReplicaFailure.invalidPage {
                // A malformed authenticated chain is unusable. Transport and
                // storage interruptions instead keep their committed cursor.
                if request.cursor != nil { try access { try $0.expired(request) } }
                throw ReplicaFailure.invalidPage
            }
            if let published { return published }
        }
    }
}
