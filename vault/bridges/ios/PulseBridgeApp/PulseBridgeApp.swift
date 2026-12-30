#if canImport(SwiftUI)
import PulseBridgeKit
import SwiftUI

@main
public struct PulseBridgeApp: App {
    @State private var credentials: SyncCredentials?
    private let client = SyncClient()
    private let queue: DurableSyncQueue?

    public init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        self.queue = try? DurableSyncQueue(path: dir.appendingPathComponent("pulsebridge_ios.sqlite").path)
    }

    public var body: some Scene {
        WindowGroup {
            TabView {
                SyncHomeView(credentials: credentials, client: client, queue: queue)
                    .tabItem {
                        Label("Sync", systemImage: "arrow.triangle.2.circlepath")
                    }
                HearthFitCompatibilityView()
                    .tabItem {
                        Label("Hearth Fit", systemImage: "dumbbell")
                    }
                PairVaultView(client: client) { pairedCreds in
                    self.credentials = pairedCreds
                }
                .tabItem {
                    Label("Vault", systemImage: "lock.shield")
                }
            }
        }
    }
}
#endif
