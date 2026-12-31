import Foundation
import PulseBridgeKit
import Testing
@testable import HearthFitCore

struct VaultConflictInboxTests {
    @Test func deviceEndpointEnforcesV2E2EEAndKeepsBothChoicesUntilAcknowledged() async throws {
        let base = try #require(URL(string: "https://vault.invalid"))
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let vaultPubHex = E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation)
        let devicePubHex = E2EECrypto.hexEncode(deviceKey.publicKey.rawRepresentation)
        let credentials = SyncCredentials(
            baseURL: base,
            deviceId: "ios-test-device",
            deviceToken: "fixture",
            vaultPubkeyHex: vaultPubHex,
            devicePrivateKey: deviceKey
        )

        let item = """
        {"conflict_id":"c-1","entity_id":"a::b","accepted_value":"pair","incoming_value":"keep_separate",
         "accepted_by_device_id":"a","incoming_by_device_id":"b","status":"open"}
        """
        let inbox = VaultConflictInbox(credentials: credentials) { request in
            let url = try #require(request.url)
            let method = try #require(request.httpMethod)
            #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture")
            #expect(request.value(forHTTPHeaderField: "x-pulsebridge-e2ee") == "1")
            #expect(request.value(forHTTPHeaderField: "Accept") == "application/vnd.pulsebridge.e2ee+json")
            var status = 200
            let body: String
            if method == "GET" {
                #expect(url.path == "/api/v1/sync/conflicts")
                #expect(url.query == "status=open&entity_type=triage_decision")
                body = #"{"open_count":1,"conflicts":[\#(item)]}"#
            } else {
                #expect(method == "POST")
                #expect(url.path == "/api/v1/sync/conflicts/c-1/resolve")
                #expect(request.value(forHTTPHeaderField: "Content-Type") == "application/vnd.pulsebridge.e2ee+json")
                let envelope = try JSONDecoder().decode(E2EEEnvelope.self, from: #require(request.httpBody))
                let plainRequest = try E2EECrypto.openAuthenticated(
                    recipientPrivateKey: vaultKey,
                    expectedSenderPubkeyHex: devicePubHex,
                    method: method,
                    path: url.path,
                    envelope: envelope
                )
                let decision = try JSONDecoder().decode([String: String].self, from: plainRequest)
                if decision["choice"] == "keep_accepted" { status = 409 }
                else { #expect(decision["choice"] == "apply_incoming") }
                let resolved = item.replacingOccurrences(of: "open", with: "resolved_apply_incoming")
                body = #"{"ok":true,"conflict":\#(resolved)}"#
            }
            let responseEnvelope = try E2EECrypto.sealAuthenticated(
                senderPrivateKey: vaultKey,
                recipientPubkeyHex: devicePubHex,
                deviceId: credentials.deviceId,
                method: method,
                path: url.path,
                plaintext: Data(body.utf8)
            )
            let wireResponse = try JSONEncoder().encode(responseEnvelope)
            let response = try #require(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil))
            return (wireResponse, response)
        }
        let items = try await inbox.refresh()
        let conflict = try #require(items.first)
        #expect(conflict.acceptedValue == "pair")
        #expect(conflict.incomingValue == "keep_separate")
        do {
            try await inbox.resolve(conflict, choice: .keepAccepted)
            Issue.record("Expected stale decision rejection")
        } catch VaultConflictInbox.Failure.rejected(409) {}
        #expect(await inbox.conflicts == items)
        try await inbox.resolve(conflict, choice: .applyIncoming)
        #expect(await inbox.conflicts.isEmpty)
    }

    @Test func deviceEndpointRejectsPlaintextResponseWithoutFallback() async throws {
        let base = try #require(URL(string: "https://vault.invalid"))
        let vaultKey = E2EECrypto.generateKeypair()
        let deviceKey = E2EECrypto.generateKeypair()
        let credentials = SyncCredentials(
            baseURL: base,
            deviceId: "ios-test-device",
            deviceToken: "fixture",
            vaultPubkeyHex: E2EECrypto.hexEncode(vaultKey.publicKey.rawRepresentation),
            devicePrivateKey: deviceKey
        )
        let inbox = VaultConflictInbox(credentials: credentials) { request in
            let url = try #require(request.url)
            let response = try #require(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
            return (Data(#"{"open_count":0,"conflicts":[]}"#.utf8), response)
        }
        do {
            _ = try await inbox.refreshAllOpen()
            Issue.record("Expected plaintext response to fail E2EE envelope decoding")
        } catch {
            // Expected: mandatory v2 E2EE rejects plaintext JSON responses.
        }
    }
}
