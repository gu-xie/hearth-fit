import CloudKit
import Foundation

/// Construct only after opt-in, with the CloudKit user record name pinned at
/// pairing. A different signed-in account must be paired separately.
actor PrivateCloudKitStore: ReplicaStore {
    private lazy var container = CKContainer(identifier: "iCloud.app.hearthfit.ios")
    private let pairedUser: String

    init(pairedUser: String) {
        self.pairedUser = pairedUser
    }

    private func checkAccount() async throws {
        guard !pairedUser.isEmpty, try await container.accountStatus() == .available,
              try await container.userRecordID().recordName == pairedUser else { throw ReplicaError.unavailable }
    }

    private func recordID(_ vaultID: UUID) -> CKRecord.ID {
        CKRecord.ID(recordName: "native-training-v1-" + vaultID.uuidString)
    }

    private func fetch(_ id: CKRecord.ID) async throws -> CKRecord? {
        try await checkAccount()
        do {
            return try await container.privateCloudDatabase.record(for: id)
        } catch let error as CKError where error.code == .unknownItem {
            return nil
        }
    }

    func read(vaultID: UUID) async throws -> ReplicaVersion? {
        guard let record = try await fetch(recordID(vaultID)) else { return nil }
        guard let tag = record.recordChangeTag, let asset = record["archive"] as? CKAsset,
              let url = asset.fileURL else { throw ReplicaError.invalid }
        let snapshot = try JSONDecoder().decode(ReplicaSnapshot.self, from: Data(contentsOf: url))
        guard snapshot.vaultID == vaultID, snapshot.revision >= 0,
              snapshot.rows.values.allSatisfy({ $0.revision > 0 && $0.revision <= snapshot.revision })
        else { throw ReplicaError.invalid }
        return ReplicaVersion(snapshot: snapshot, tag: tag)
    }

    func save(_ snapshot: ReplicaSnapshot, matching tag: String?) async throws {
        let id = recordID(snapshot.vaultID)
        let existing = try await fetch(id)
        guard existing?.recordChangeTag == tag else { throw ReplicaError.changed }
        let record = existing ?? CKRecord(recordType: "TrainingReplica", recordID: id)

        // One asset commits both the rows and their cursor, including tombstones.
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        let data = try JSONEncoder().encode(snapshot)
        #if os(iOS)
        try data.write(to: file, options: [.atomic, .completeFileProtection])
        #else
        try data.write(to: file, options: .atomic)
        #endif
        record["archive"] = CKAsset(fileURL: file)
        try await checkAccount()
        do {
            let result = try await container.privateCloudDatabase.modifyRecords(
                saving: [record], deleting: [], savePolicy: .ifServerRecordUnchanged, atomically: false
            )
            guard let saved = result.saveResults[id] else { throw ReplicaError.unavailable }
            _ = try saved.get()
        } catch let error as CKError where error.code == .serverRecordChanged {
            throw ReplicaError.changed
        }
    }
}
