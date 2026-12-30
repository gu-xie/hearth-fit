#if canImport(SwiftUI)
import PulseBridgeKit
import SwiftUI

public struct SyncHomeView: View {
    public let credentials: SyncCredentials?
    public let client: SyncClient
    public let queue: DurableSyncQueue?

    @State private var isSyncing = false
    @State private var statusText = "Not paired — pair with Mac mini Vault first"
    @State private var lastSyncLabel = "Never"
    @State private var pushedBatchesCount = 0

    public init(
        credentials: SyncCredentials? = nil,
        client: SyncClient = SyncClient(),
        queue: DurableSyncQueue? = nil
    ) {
        self.credentials = credentials
        self.client = client
        self.queue = queue
    }

    public var body: some View {
        NavigationStack {
            List {
                Section("Apple Health → Mac mini Vault (Read-Only)") {
                    HStack {
                        Image(systemName: credentials != nil ? "checkmark.shield.fill" : "exclamationmark.shield")
                            .foregroundStyle(credentials != nil ? .green : .orange)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(credentials != nil ? statusText : "Not paired — pair with Mac mini Vault first")
                                .font(.subheadline.weight(.semibold))
                            Text("Last sync: \(lastSyncLabel) · Pushed batches: \(pushedBatchesCount)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Button {
                        Task { await runRealSync() }
                    } label: {
                        HStack {
                            Text(isSyncing ? "Uploading encrypted Apple Health deltas…" : "Sync Now")
                            Spacer()
                            if isSyncing { ProgressView() }
                        }
                    }
                    .disabled(isSyncing || credentials == nil)
                }

                Section("Read-Only Apple Health Delivery") {
                    Text("PulseBridgeKit requests read-only Apple Health access (toShare: []) and pushes anchored deltas to your encrypted Mac mini Vault via X25519 v2 envelopes. Outbound writes and deletions to Apple Health are permanently disabled.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("PulseBridge")
        }
    }

    @MainActor
    private func runRealSync() async {
        guard let credentials, let queue else {
            statusText = "Pair Vault and initialize local queue before syncing"
            return
        }
        isSyncing = true
        defer { isSyncing = false }

        do {
            var pushed = 0
            for pending in try queue.pendingBatches() {
                _ = try await client.pushBatch(credentials: credentials, batch: pending)
                try queue.removeBatch(batchId: pending.batchId)
                pushed += 1
            }

            pushedBatchesCount += pushed
            lastSyncLabel = ISO8601DateFormatter().string(from: Date())
            statusText = "Vault paired · Pushed \(pushed) batches (read-only Apple Health sync, v2 E2EE)"
        } catch SyncClientError.deviceRevoked {
            statusText = "Device access revoked in Vault — re-pair required"
        } catch SyncClientError.vaultOffline {
            statusText = "Mac mini Vault is offline — queued locally"
        } catch {
            statusText = "Sync failed: \(error.localizedDescription)"
        }
    }
}
#endif
