import Foundation
import Testing
@testable import HearthFitCore

struct VaultConflictInboxTests {
    @Test func deviceEndpointKeepsBothChoicesUntilAcknowledged() async throws {
        let base = try #require(URL(string: "https://vault.invalid"))
        let item = """
        {"conflict_id":"c-1","entity_id":"a|b","accepted_value":"pair","incoming_value":"keep_separate",
         "accepted_by_device_id":"a","incoming_by_device_id":"b","status":"open"}
        """
        let inbox = VaultConflictInbox(base: base, deviceToken: { "fixture" }) { request in
            let url = try #require(request.url)
            #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer fixture")
            var status = 200
            let body: String
            if request.httpMethod == "GET" {
                #expect(url.path == "/api/v1/sync/conflicts")
                #expect(url.query == "status=open&entity_type=triage_decision")
                body = #"{"open_count":1,"conflicts":[\#(item)]}"#
            } else {
                #expect(request.httpMethod == "POST")
                #expect(url.path == "/api/v1/sync/conflicts/c-1/resolve")
                let decision = try JSONDecoder().decode([String: String].self, from: #require(request.httpBody))
                if decision["choice"] == "keep_accepted" { status = 409 }
                else { #expect(decision["choice"] == "apply_incoming") }
                let resolved = item.replacingOccurrences(of: "open", with: "resolved_apply_incoming")
                body = #"{"ok":true,"conflict":\#(resolved)}"#
            }
            let response = try #require(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil))
            return (Data(body.utf8), response)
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
}
