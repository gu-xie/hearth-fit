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
    for i in 0..<20 {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
        func open() throws -> CanonicalReplica {
            try CanonicalReplica(ReplicaDatabase(file: directory.appending(path: "pages.sqlite"), key: key))
        }
        let replica = try open()
        let start = DispatchTime.now().uptimeNanoseconds
        try socketFile.write(contentsOf: Data([UInt8(i)]))
        while true {
            let request = try replica.request
            let length = try receive(4).reduce(0) { $0 * 256 + Int($1) }
            let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: receive(length))
            let body = try E2EECrypto.openAuthenticated(recipientPrivateKey: phone, expectedSenderPubkeyHex: vault,
                                                       method: "GET", path: request.path, envelope: envelope)
            if try replica.apply(CanonicalPage(body), for: request) { break }
        }
        samples.append(DispatchTime.now().uptimeNanoseconds - start)
        replica.db.close()
        let reopened = try open()
        let rows = try reopened.db.query("SELECT COUNT(*), COUNT(DISTINCT date) FROM live") {
            ($0.int(0), $0.int(1))
        }
        try #require(rows.first?.0 == 18002 && rows.first?.1 == 90)
        try #require(try reopened.db.query("SELECT revision FROM published") { $0.int(0) }.first == 242)
        reopened.db.close()
    }
    try JSONEncoder().encode(samples).write(to: root.appending(path: "durable.json"))
}
