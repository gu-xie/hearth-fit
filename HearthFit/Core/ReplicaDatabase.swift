import CryptoKit
import Foundation
import PulseBridgeKit
import Security
import SQLCipher

enum ReplicaFailure: Error, Equatable {
    case keychain(OSStatus), database(Int32), invalidKey, invalidPage, stalePage, closed
}

/// Scope by the account vault and the pairing keys. A bearer rotation must
/// neither strand pending additions nor grant access to another pairing.
struct ReplicaLocation {
    let directory: URL
    let account: String
    var file: URL { directory.appending(path: "history.sqlite") }

    init(_ credentials: SyncCredentials, root: URL = .applicationSupportDirectory) {
        let identity = [credentials.vaultPubkeyHex.lowercased(), credentials.deviceId,
                        E2EECrypto.hexEncode(credentials.devicePrivateKey.publicKey.rawRepresentation)]
        account = E2EECrypto.hexEncode(Data(SHA256.hash(data: Data(identity.joined(separator: ":").utf8))))
        directory = root.appending(path: "CanonicalReplica/v1").appending(path: account)
    }

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "app.hearthfit.canonical.v1",
         kSecAttrAccount as String: account,
         kSecAttrSynchronizable as String: false]
    }

    func open() throws -> ReplicaDatabase {
        var lookup = query
        lookup[kSecReturnData as String] = true
        var value: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &value)
        let key: Data
        switch status {
        case errSecSuccess:
            guard let bytes = value as? Data else { throw ReplicaFailure.invalidKey }
            key = bytes
        case errSecItemNotFound:
            // A locked or inaccessible existing database must never be rekeyed.
            guard !FileManager.default.fileExists(atPath: file.path) else { throw ReplicaFailure.invalidKey }
            key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
            var item = query
            item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            item[kSecValueData as String] = key
            let added = SecItemAdd(item as CFDictionary, nil)
            guard added == errSecSuccess else { throw ReplicaFailure.keychain(added) }
        default: throw ReplicaFailure.keychain(status)
        }
        return try ReplicaDatabase(file: file, key: key)
    }

    func destroy() throws {
        let status = SecItemDelete(query as CFDictionary)
        if FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.removeItem(at: directory)
        }
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw ReplicaFailure.keychain(status)
        }
    }
}

/// One owner serializes access. No suspension points between BEGIN and COMMIT.
/// Keep the key out of SQL text and never expose SQL or payloads in errors.
final class ReplicaDatabase {
    private var handle: OpaquePointer?

    init(file: URL, key: Data) throws {
        guard key.count == 32 else { throw ReplicaFailure.invalidKey }
        var directory = file.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var flags = URLResourceValues()
        flags.isExcludedFromBackup = true
        try directory.setResourceValues(flags)

        try Self.check(sqlite3_open_v2(file.path, &handle, SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE, nil))
        // SQLCipher raw key syntax avoids treating the random key as a passphrase.
        var bytes = Array(("x'" + E2EECrypto.hexEncode(key) + "'").utf8)
        defer { bytes.resetBytes(in: bytes.indices) }
        try bytes.withUnsafeBytes { try Self.check(sqlite3_key(handle, $0.baseAddress, Int32($0.count))) }
        guard try query("PRAGMA cipher_version", map: { $0.string(0) }).first?.isEmpty == false else {
            throw ReplicaFailure.invalidKey
        }
        try execute("PRAGMA temp_store = MEMORY")
        try execute("PRAGMA journal_mode = WAL")
        try execute("PRAGMA synchronous = FULL")
    }

    deinit { close() }

    func close() {
        if let handle { sqlite3_close_v2(handle) }
        handle = nil
    }

    private static func check(_ code: Int32) throws {
        guard code == SQLITE_OK else { throw ReplicaFailure.database(code) }
    }

    enum Value {
        case text(String), int(Int64), data(Data), null
        static func optional(_ text: String?) -> Self { text.map(Self.text) ?? .null }
    }

    final class Statement {
        private let pointer: OpaquePointer
        init(_ db: OpaquePointer, _ sql: String) throws {
            var result: OpaquePointer?
            try check(sqlite3_prepare_v2(db, sql, -1, &result, nil))
            guard let result else { throw ReplicaFailure.database(SQLITE_MISUSE) }
            pointer = result
        }

        deinit { sqlite3_finalize(pointer) }

        func run(_ values: [Value], row: (Statement) throws -> Void = { _ in }) throws {
            defer { sqlite3_reset(pointer) }
            guard values.count == sqlite3_bind_parameter_count(pointer) else {
                throw ReplicaFailure.database(SQLITE_RANGE)
            }
            let copy = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
            for (offset, value) in values.enumerated() {
                let i = Int32(offset + 1)
                switch value {
                case .text(let text):
                    try check(sqlite3_bind_text(pointer, i, text, Int32(text.utf8.count), copy))
                case .int(let n): try check(sqlite3_bind_int64(pointer, i, n))
                case .data(let data):
                    try data.withUnsafeBytes { try check(sqlite3_bind_blob(pointer, i, $0.baseAddress, Int32($0.count), copy)) }
                case .null: try check(sqlite3_bind_null(pointer, i))
                }
            }
            while true {
                switch sqlite3_step(pointer) {
                case SQLITE_DONE: return
                case SQLITE_ROW: try row(self)
                case let error: throw ReplicaFailure.database(error)
                }
            }
        }

        func int(_ i: Int32) -> Int64 { sqlite3_column_int64(pointer, i) }
        func isNull(_ i: Int32) -> Bool { sqlite3_column_type(pointer, i) == SQLITE_NULL }
        func string(_ i: Int32) -> String {
            let p = sqlite3_column_text(pointer, i)
            return String(decoding: UnsafeBufferPointer(start: p, count: Int(sqlite3_column_bytes(pointer, i))), as: UTF8.self)
        }
        func optional(_ i: Int32) -> String? { isNull(i) ? nil : string(i) }
        func data(_ i: Int32) -> Data {
            guard let p = sqlite3_column_blob(pointer, i) else { return Data() }
            return Data(bytes: p, count: Int(sqlite3_column_bytes(pointer, i)))
        }
    }

    func prepare(_ sql: String) throws -> Statement {
        guard let handle else { throw ReplicaFailure.closed }
        return try Statement(handle, sql)
    }

    func execute(_ sql: String, _ values: [Value] = []) throws { try prepare(sql).run(values) }

    func query<T>(_ sql: String, _ values: [Value] = [], map: (Statement) throws -> T) throws -> [T] {
        var rows: [T] = []
        try prepare(sql).run(values) { rows.append(try map($0)) }
        return rows
    }

    #if os(macOS) && DEBUG
    // Set only by the process-death test after opening its disposable database.
    var beforeCommit: (() -> Void)?
    #endif

    func transaction<T>(_ work: () throws -> T) throws -> T {
        try execute("BEGIN IMMEDIATE")
        do {
            let result = try work()
            #if os(macOS) && DEBUG
            beforeCommit?()
            #endif
            try execute("COMMIT")
            return result
        } catch {
            try? execute("ROLLBACK")
            throw error
        }
    }
}
