import Foundation
import SQLite3

public enum QueueError: Error {
    case openFailed(String)
    case execFailed(String)
}

/// Crash-safe local SQLite3 WAL durable queue for iOS background sync.
/// Stores:
/// - Pending push batches (never lost if iOS terminates background delivery)
/// - HealthKit `HKQueryAnchor` opaque blobs per sample type
/// - Pull cursor (`last_applied_seq`)
/// - Mirror component index (`target_id` -> `hk_workout_uuid` + `hk_route_uuid`) preserving Hearth Fit UUIDs
public final class DurableSyncQueue: @unchecked Sendable {
    private var db: OpaquePointer?
    internal var rawHandleForTesting: OpaquePointer? { db }
    private let lock = NSLock()

    public init(path: String) throws {
        var ptr: OpaquePointer?
        if sqlite3_open(path, &ptr) != SQLITE_OK {
            let msg = ptr.flatMap { String(cString: sqlite3_errmsg($0)) } ?? "unknown error"
            sqlite3_close(ptr)
            throw QueueError.openFailed(msg)
        }
        self.db = ptr
        try exec("""
            PRAGMA journal_mode = WAL;
            CREATE TABLE IF NOT EXISTS kv_state (
                key TEXT PRIMARY KEY,
                val BLOB NOT NULL
            );
            CREATE TABLE IF NOT EXISTS pending_batches (
                batch_id TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                created_at REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS mirror_components (
                target_id TEXT NOT NULL,
                component_kind TEXT NOT NULL,
                hk_uuid TEXT NOT NULL,
                target_revision INTEGER NOT NULL,
                PRIMARY KEY (target_id, component_kind)
            );
            CREATE TABLE IF NOT EXISTS mirror_uuid_journal (
                target_id TEXT NOT NULL,
                component_kind TEXT NOT NULL,
                sync_identifier TEXT NOT NULL,
                hk_uuid TEXT NOT NULL,
                target_revision INTEGER NOT NULL,
                PRIMARY KEY (target_id, component_kind, hk_uuid)
            );
            CREATE TABLE IF NOT EXISTS pending_writes (
                target_id TEXT NOT NULL,
                component_kind TEXT NOT NULL,
                sync_identifier TEXT NOT NULL,
                desired_revision INTEGER NOT NULL,
                PRIMARY KEY (target_id, component_kind)
            );
        """)
    }

    deinit {
        if let db { sqlite3_close(db) }
    }

    private func exec(_ sql: String) throws {
        var errMsg: UnsafeMutablePointer<CChar>?
        if sqlite3_exec(db, sql, nil, nil, &errMsg) != SQLITE_OK {
            let msg = errMsg.map { String(cString: $0) } ?? "sqlite exec error"
            sqlite3_free(errMsg)
            throw QueueError.execFailed(msg)
        }
    }

    public func enqueueBatch(_ batch: PushBatchRequest) throws {
        let data = try JSONEncoder().encode(batch)
        let json = String(decoding: data, as: UTF8.self)
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "INSERT OR REPLACE INTO pending_batches (batch_id, payload_json, created_at) VALUES (?1, ?2, ?3)",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare enqueueBatch failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, batch.batchId, -1, transient)
        sqlite3_bind_text(stmt, 2, json, -1, transient)
        sqlite3_bind_double(stmt, 3, Date().timeIntervalSince1970)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step enqueueBatch failed")
        }
    }

    public func pendingBatches() throws -> [PushBatchRequest] {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "SELECT payload_json FROM pending_batches ORDER BY created_at ASC",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare pendingBatches failed")
        }
        var out: [PushBatchRequest] = []
        let decoder = JSONDecoder()
        while true {
            let rc = sqlite3_step(stmt)
            if rc == SQLITE_ROW {
                if let cStr = sqlite3_column_text(stmt, 0) {
                    let s = String(cString: cStr)
                    if let decoded = try? decoder.decode(PushBatchRequest.self, from: Data(s.utf8)) {
                        out.append(decoded)
                    }
                }
            } else if rc == SQLITE_DONE {
                break
            } else {
                throw QueueError.execFailed("step pendingBatches failed (rc=\(rc))")
            }
        }
        return out
    }

    public func removeBatch(batchId: String) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(db, "DELETE FROM pending_batches WHERE batch_id = ?1", -1, &stmt, nil) == SQLITE_OK else {
            throw QueueError.execFailed("prepare removeBatch failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, batchId, -1, transient)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step removeBatch failed")
        }
    }

    public func saveMirrorComponent(targetId: String, componentKind: String, hkUUID: String, revision: Int64) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "INSERT OR REPLACE INTO mirror_components (target_id, component_kind, hk_uuid, target_revision) VALUES (?1, ?2, ?3, ?4)",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare saveMirrorComponent failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        sqlite3_bind_text(stmt, 3, hkUUID, -1, transient)
        sqlite3_bind_int64(stmt, 4, revision)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step saveMirrorComponent failed")
        }
    }

    /// Atomically persists BOTH `mirror_components` AND the `sync:<syncIdentifier>` parent lookup
    /// mapping in a single SQLite transaction (and clears `pending_writes`), so a transient failure
    /// can NEVER leave a workout mirror persisted without its parent route-attachment lookup blob (H6-B).
    public func saveMirrorComponentWithSyncMapping(
        targetId: String,
        componentKind: String,
        syncIdentifier: String,
        hkUUID: String,
        revision: Int64
    ) throws {
        try exec("BEGIN IMMEDIATE;")
        do {
            try saveMirrorComponent(
                targetId: targetId,
                componentKind: componentKind,
                hkUUID: hkUUID,
                revision: revision
            )
            try saveBlob(key: "sync:\(syncIdentifier)", data: Data(hkUUID.utf8))
            try clearPendingWrite(targetId: targetId, componentKind: componentKind)
            try exec("COMMIT;")
        } catch {
            _ = try? exec("ROLLBACK;")
            throw error
        }
    }

    public func lookupMirrorUUID(targetId: String, componentKind: String) throws -> String? {
        try lookupMirrorRecord(targetId: targetId, componentKind: componentKind)?.hkUUID
    }

    public func lookupMirrorRecord(
        targetId: String,
        componentKind: String
    ) throws -> (hkUUID: String, revision: Int64)? {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "SELECT hk_uuid, target_revision FROM mirror_components WHERE target_id = ?1 AND component_kind = ?2",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare lookupMirrorRecord failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        let rc = sqlite3_step(stmt)
        if rc == SQLITE_ROW {
            guard let cStr = sqlite3_column_text(stmt, 0) else {
                throw QueueError.execFailed("null hk_uuid column in lookupMirrorRecord")
            }
            return (String(cString: cStr), sqlite3_column_int64(stmt, 1))
        }
        if rc == SQLITE_DONE {
            return nil
        }
        throw QueueError.execFailed("step lookupMirrorRecord failed (rc=\(rc))")
    }

    public func listMirrorComponents(targetId: String) throws -> [(componentKind: String, hkUUID: String)] {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "SELECT component_kind, hk_uuid FROM mirror_components WHERE target_id = ?1",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare listMirrorComponents failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        var out: [(componentKind: String, hkUUID: String)] = []
        while true {
            let rc = sqlite3_step(stmt)
            if rc == SQLITE_ROW {
                if let kPtr = sqlite3_column_text(stmt, 0), let uPtr = sqlite3_column_text(stmt, 1) {
                    out.append((String(cString: kPtr), String(cString: uPtr)))
                }
            } else if rc == SQLITE_DONE {
                break
            } else {
                throw QueueError.execFailed("step listMirrorComponents failed (rc=\(rc))")
            }
        }
        return out
    }

    public func deleteMirrorComponent(targetId: String, componentKind: String) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "DELETE FROM mirror_components WHERE target_id = ?1 AND component_kind = ?2",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare deleteMirrorComponent failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step deleteMirrorComponent failed")
        }
    }

    /// Write-ahead intent recorded BEFORE creating a HealthKit object so interrupted writes
    /// are recovered or swept by `syncIdentifier` even if post-write SQLite persistence fails (H6).
    public func recordPendingWrite(
        targetId: String,
        componentKind: String,
        syncIdentifier: String,
        desiredRevision: Int64
    ) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "INSERT OR REPLACE INTO pending_writes (target_id, component_kind, sync_identifier, desired_revision) VALUES (?1, ?2, ?3, ?4)",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare recordPendingWrite failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        sqlite3_bind_text(stmt, 3, syncIdentifier, -1, transient)
        sqlite3_bind_int64(stmt, 4, desiredRevision)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step recordPendingWrite failed")
        }
    }

    public func clearPendingWrite(targetId: String, componentKind: String) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "DELETE FROM pending_writes WHERE target_id = ?1 AND component_kind = ?2",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare clearPendingWrite failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step clearPendingWrite failed")
        }
    }

    /// Retains EVERY outstanding HealthKit UUID created for `(targetId, componentKind)` until
    /// superseded cleanup or retraction confirms deletion (H6).
    public func recordJournalUUID(
        targetId: String,
        componentKind: String,
        syncIdentifier: String,
        hkUUID: String,
        revision: Int64
    ) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "INSERT OR REPLACE INTO mirror_uuid_journal (target_id, component_kind, sync_identifier, hk_uuid, target_revision) VALUES (?1, ?2, ?3, ?4, ?5)",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare recordJournalUUID failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        sqlite3_bind_text(stmt, 3, syncIdentifier, -1, transient)
        sqlite3_bind_text(stmt, 4, hkUUID, -1, transient)
        sqlite3_bind_int64(stmt, 5, revision)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step recordJournalUUID failed")
        }
    }

    public func listJournalUUIDs(targetId: String, componentKind: String) throws -> [String] {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "SELECT hk_uuid FROM mirror_uuid_journal WHERE target_id = ?1 AND component_kind = ?2",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare listJournalUUIDs failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        var out: [String] = []
        while true {
            let rc = sqlite3_step(stmt)
            if rc == SQLITE_ROW {
                if let ptr = sqlite3_column_text(stmt, 0) {
                    out.append(String(cString: ptr))
                }
            } else if rc == SQLITE_DONE {
                break
            } else {
                throw QueueError.execFailed("step listJournalUUIDs failed (rc=\(rc))")
            }
        }
        return out
    }

    /// Recovers the latest journaled HealthKit UUID by `(syncIdentifier, componentKind)` when a
    /// legacy `kv_state` parent lookup blob is absent after cursor advancement (H6-B).
    public func lookupJournalUUID(syncIdentifier: String, componentKind: String) throws -> String? {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "SELECT hk_uuid FROM mirror_uuid_journal WHERE sync_identifier = ?1 AND component_kind = ?2 ORDER BY target_revision DESC LIMIT 1",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare lookupJournalUUID failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, syncIdentifier, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        let rc = sqlite3_step(stmt)
        if rc == SQLITE_ROW {
            guard let ptr = sqlite3_column_text(stmt, 0) else {
                throw QueueError.execFailed("null hk_uuid in lookupJournalUUID")
            }
            return String(cString: ptr)
        }
        if rc == SQLITE_DONE {
            return nil
        }
        throw QueueError.execFailed("step lookupJournalUUID failed (rc=\(rc))")
    }

    public func removeJournalUUID(targetId: String, componentKind: String, hkUUID: String) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "DELETE FROM mirror_uuid_journal WHERE target_id = ?1 AND component_kind = ?2 AND hk_uuid = ?3",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare removeJournalUUID failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, targetId, -1, transient)
        sqlite3_bind_text(stmt, 2, componentKind, -1, transient)
        sqlite3_bind_text(stmt, 3, hkUUID, -1, transient)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step removeJournalUUID failed")
        }
    }

    public func setLastAppliedSeq(_ seq: Int64) throws {
        var data = seq.littleEndian
        let bytes = withUnsafeBytes(of: &data) { Data($0) }
        try saveBlob(key: "last_applied_seq", data: bytes)
    }

    public func lastAppliedSeq() throws -> Int64 {
        guard let data = try loadBlob(key: "last_applied_seq"), data.count == 8 else { return 0 }
        return data.withUnsafeBytes { $0.load(as: Int64.self).littleEndian }
    }

    public func saveBlob(key: String, data: Data) throws {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(
            db,
            "INSERT OR REPLACE INTO kv_state (key, val) VALUES (?1, ?2)",
            -1,
            &stmt,
            nil
        ) == SQLITE_OK else {
            throw QueueError.execFailed("prepare saveBlob failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, key, -1, transient)
        _ = data.withUnsafeBytes { buf in
            sqlite3_bind_blob(stmt, 2, buf.baseAddress, Int32(buf.count), transient)
        }
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw QueueError.execFailed("step saveBlob failed")
        }
    }

    public func loadBlob(key: String) throws -> Data? {
        var stmt: OpaquePointer?
        defer { sqlite3_finalize(stmt) }
        guard sqlite3_prepare_v2(db, "SELECT val FROM kv_state WHERE key = ?1", -1, &stmt, nil) == SQLITE_OK else {
            throw QueueError.execFailed("prepare loadBlob failed")
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        sqlite3_bind_text(stmt, 1, key, -1, transient)
        let rc = sqlite3_step(stmt)
        if rc == SQLITE_ROW {
            let len = Int(sqlite3_column_bytes(stmt, 0))
            if let ptr = sqlite3_column_blob(stmt, 0), len > 0 {
                return Data(bytes: ptr, count: len)
            }
            return Data()
        }
        if rc == SQLITE_DONE {
            return nil
        }
        throw QueueError.execFailed("step loadBlob failed (rc=\(rc))")
    }
}
