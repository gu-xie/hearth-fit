import CryptoKit
import Darwin
import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

/// Disposable test target only. The socket carries synthetic v2 envelopes.
@Test func measureCanonicalPages() throws {
    let root = URL(filePath: #filePath).deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    let port = try #require(UInt16(String(contentsOf: root.appending(path: "qa-port"), encoding: .utf8)))
    let fd = socket(AF_INET, SOCK_STREAM, 0)
    try #require(fd >= 0)
    let socketFile = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
    defer { try? socketFile.close() }
    var address = sockaddr_in()
    address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
    address.sin_family = sa_family_t(AF_INET)
    address.sin_port = port.bigEndian
    address.sin_addr.s_addr = inet_addr("127.0.0.1")
    let status = withUnsafePointer(to: &address) {
        $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
            Darwin.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
        }
    }
    try #require(status == 0)
    func receive(_ count: Int) throws -> Data {
        var data = Data()
        while data.count < count {
            guard let bytes = try socketFile.read(upToCount: count - data.count), !bytes.isEmpty else {
                throw ReplicaFailure.invalidPage
            }
            data.append(bytes)
        }
        return data
    }
    let phone = Curve25519.KeyAgreement.PrivateKey()
    try socketFile.write(contentsOf: Data(E2EECrypto.hexEncode(phone.publicKey.rawRepresentation).utf8))
    let vault = String(decoding: try receive(64), as: UTF8.self)
    var samples: [UInt64] = []
    let full = FileManager.default.fileExists(atPath: root.appending(path: "qa-full").path)
    var phases = [[UInt64]]()
    for i in (full ? [255] : Array(0..<20)) {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
        func open() throws -> CanonicalReplica {
            try CanonicalReplica(ReplicaDatabase(file: directory.appending(path: "pages.sqlite"), key: key))
        }
        let replica = try open()
        let before = try replica.db.query("SELECT count(*) FROM live") { $0.int(0) }
        try #require(before == [0])
        var received: UInt64 = 0
        let start = DispatchTime.now().uptimeNanoseconds
        try socketFile.write(contentsOf: Data([UInt8(i)]))
        var costs = Array(repeating: UInt64(0), count: 4)
        var mark = start
        func split(_ n: Int) {
            let now = DispatchTime.now().uptimeNanoseconds
            costs[n] += now - mark
            mark = now
        }
        while true {
            let request = try replica.request
            let length = try receive(4).reduce(0) { $0 * 256 + Int($1) }
            received += UInt64(length + 4)
            let packet = try receive(length)
            split(0)
            let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: packet)
            let body = try E2EECrypto.openAuthenticated(recipientPrivateKey: phone, expectedSenderPubkeyHex: vault,
                                                       method: "GET", path: request.path, envelope: envelope)
            split(1)
            let page = try CanonicalPage(body)
            split(2)
            let done = try replica.apply(page, for: request)
            split(3)
            if done { break }
        }
        let durable = DispatchTime.now().uptimeNanoseconds
        samples.append(durable - start)
        phases.append(costs)
        print("COST", i, Thread.isMainThread, costs)
        replica.db.close()
        let reopened = try open()
        let rows = try reopened.db.query("SELECT COUNT(*), COUNT(DISTINCT date) FROM live") {
            ($0.int(0), $0.int(1))
        }
        let count: UInt64 = full ? 4_800_002 : 18_002
        try #require(rows.first?.0 == Int64(count) && rows.first?.1 == (full ? 24_000 : 90))
        try #require(try reopened.db.query("SELECT revision FROM published") { $0.int(0) }.first == 242)
        if i == 0 || full {
            let plan = try reopened.db.query("""
                EXPLAIN QUERY PLAN SELECT id FROM live WHERE kind='workout' AND date>? AND date<=?
                """, [.text("2026-10-03"), .text("2027-01-01")]) { $0.string(3) }
            print("Date plan", plan)
            try #require(plan.contains { $0.contains("byDate") })
        }
        if full {
            let pull = ["start_ns": start, "durable_ns": durable, "before": 0, "after": count,
                        "expected": count, "records": count, "bytes": received]
            try JSONEncoder().encode(pull).write(to: root.appending(path: "pull.json"))
            if FileManager.default.fileExists(atPath: root.appending(path: "qa-export").path) {
                try exportVolume(reopened, root)
            }
            func changes(_ replica: CanonicalReplica, _ op: UInt8) throws -> UInt64 {
                let request = try replica.request
                try #require(request.operation == .changes)
                var revision = try #require(replica.db.query("SELECT revision FROM published") { $0.int(0) }.first).bigEndian
                var query = Data([op])
                withUnsafeBytes(of: &revision) { query.append(contentsOf: $0) }
                try socketFile.write(contentsOf: query)
                let length = try receive(4).reduce(0) { $0 * 256 + Int($1) }
                let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: receive(length))
                let body = try E2EECrypto.openAuthenticated(recipientPrivateKey: phone, expectedSenderPubkeyHex: vault,
                                                           method: "GET", path: request.path, envelope: envelope)
                let committed = try replica.apply(CanonicalPage(body), for: request)
                try #require(committed)
                return UInt64(length + 4 + query.count)
            }
            _ = try changes(reopened, 253)
            reopened.db.close()
            let resumed = try open()
            let original = try resumed.request
            let bytes = try changes(resumed, 254)
            let changed = try resumed.db.query("SELECT total_changes()") { $0.int(0) }
            let population = try resumed.db.query("SELECT count(*) FROM live") { $0.int(0) }
            try #require(try resumed.request == original)
            try #require(changed == [0] && population == [Int64(count)])
            let unchanged = ["requests": 1, "bytes": bytes, "changed": 0, "records": count]
            try JSONEncoder().encode(unchanged).write(to: root.appending(path: "unchanged.json"))
            resumed.db.close()
        } else {
            reopened.db.close()
        }
    }
    try JSONEncoder().encode(phases).write(to: root.appending(path: "phases.json"))
    try JSONEncoder().encode(samples).write(to: root.appending(path: "durable.json"))
}
