// Run from the checkout root. See serve.sh. Only synthetic fixture keys.
import CryptoKit
import Foundation

let id = UUID(uuidString: CommandLine.arguments[1])!.uuidString
func key(_ role: String) throws -> Curve25519.KeyAgreement.PrivateKey {
    try .init(rawRepresentation: Data(SHA256.hash(data: Data((id + role).utf8))))
}
let device = try E2EECrypto.hexEncode(key("device").publicKey.rawRepresentation)
let vault = try key("vault")
let fixture = URL(filePath: "docs/sync/fixtures/canonical-v1")
typealias Object = [String: Any]
var responses = [String: Any]()
for operation in ["snapshot", "changes"] {
    let path = "/api/v1/sync/canonical/v1/" + operation
    let data = try Data(contentsOf: fixture.appending(path: operation + ".json"))
    let pages = try JSONSerialization.jsonObject(with: data) as! [Object]
    for page in pages {
        let query = (page["cursor"] as? String).map { "?cursor=" + $0 } ?? ""
        let body = try JSONSerialization.data(withJSONObject: page["response"]!)
        let envelope = try E2EECrypto.sealAuthenticated(senderPrivateKey: vault, recipientPubkeyHex: device,
            deviceId: id, method: "GET", path: path, plaintext: body)
        responses[path + query] = [responses.count, try JSONSerialization.jsonObject(with: JSONEncoder().encode(envelope))]
    }
}
FileHandle.standardOutput.write(try JSONSerialization.data(withJSONObject: responses))
