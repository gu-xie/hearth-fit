#if canImport(SwiftUI)
import PulseBridgeKit
import SwiftUI
#if canImport(HealthKit)
import HealthKit
#endif

public struct SyncHomeView: View {
    public let credentials: SyncCredentials?
    public let client: SyncClient
    public let queue: DurableSyncQueue?

    @State private var isSyncing = false
    @State private var statusText = "Not paired — pair with Mac mini Vault first"
    @State private var lastSyncLabel = "Never"
    @State private var appliedCount = 0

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
                Section("Apple Health ↔ Mac mini Vault") {
                    HStack {
                        Image(systemName: credentials != nil ? "checkmark.shield.fill" : "exclamationmark.shield")
                            .foregroundStyle(credentials != nil ? .green : .orange)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(credentials != nil ? statusText : "Not paired — pair with Mac mini Vault first")
                                .font(.subheadline.weight(.semibold))
                            Text("Last sync: \(lastSyncLabel) · Applied ops: \(appliedCount)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Button {
                        Task { await runRealSync() }
                    } label: {
                        HStack {
                            Text(isSyncing ? "Syncing encrypted outbox…" : "Sync Now")
                            Spacer()
                            if isSyncing { ProgressView() }
                        }
                    }
                    .disabled(isSyncing || credentials == nil)
                }

                Section("Background HealthKit Delivery") {
                    Text("PulseBridgeKit owns HKObserverQuery and HKAnchoredObjectQuery natively with crash-safe SQLite WAL queues and authenticated X25519 v2 envelopes.")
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
            for pending in try queue.pendingBatches() {
                _ = try await client.pushBatch(credentials: credentials, batch: pending)
                try queue.removeBatch(batchId: pending.batchId)
            }

            let afterSeq = try queue.lastAppliedSeq()
            let pull = try await client.pullTargets(credentials: credentials, afterSeq: afterSeq)

            #if canImport(HealthKit) && os(iOS)
            let hk = HealthKitBridge()
            guard hk.isAvailable() else {
                statusText = "HealthKit unavailable on this device; operations held for retry"
                return
            }

            let execResult = await OutboxSyncExecutor.apply(
                operations: pull.operations,
                store: LiveHealthKitSyncStore(bridge: hk),
                queue: queue
            )
            let acks = execResult.acks
            let allApplied = execResult.allApplied

            var ackRejected = false
            if !acks.isEmpty {
                let ackResp = try await client.ackTargets(credentials: credentials, acks: acks)
                if ackResp.ignoredStale > 0 || ackResp.applied < acks.count {
                    ackRejected = true
                }
            }
            if allApplied && !ackRejected {
                try queue.setLastAppliedSeq(pull.nextSeq)
            }
            let succeeded = acks.filter { $0.status != "failed" }.count
            appliedCount += ackRejected ? 0 : succeeded
            lastSyncLabel = ISO8601DateFormatter().string(from: Date())
            statusText = (allApplied && !ackRejected)
                ? "Vault paired · Applied \(succeeded) HealthKit ops (v2 E2EE)"
                : "Applied \(succeeded)/\(acks.count) ops — rejected/failed ops retained for retry"
            #else
            statusText = "Pulled \(pull.operations.count) ops (HealthKit writes require iOS device)"
            #endif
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
