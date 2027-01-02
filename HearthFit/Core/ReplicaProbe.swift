#if DEBUG && targetEnvironment(simulator)
import CryptoKit
import Darwin
import Foundation
import PulseBridgeKit

/// Simulator-only, per-run synthetic identity. No real pairing, log or
/// HealthKit source participates in the loopback launch measurement.
enum ReplicaProbe {
    @MainActor private static var finished = false

    static var id: String? {
        HealthV5DebugLaunch.argumentValue(after: "-replica-probe").flatMap(UUID.init(uuidString:))?.uuidString
    }

    @MainActor static func prepare() {
        guard let id else { return }
        mark("app-init")
        func key(_ role: String) -> Curve25519.KeyAgreement.PrivateKey {
            try! .init(rawRepresentation: Data(SHA256.hash(data: Data((id + role).utf8))))
        }
        setenv("HEARTH_UI_TEST_STORE", id, 1)
        setenv("HEARTH_TEST_LIVE_ACTIVITY", "disabled", 1)
        setenv("HEARTH_VAULT_URL", "http://127.0.0.1:18427", 1)
        setenv("HEARTH_VAULT_DEVICE_ID", id, 1)
        setenv("HEARTH_VAULT_TOKEN", "synthetic", 1)
        setenv("HEARTH_VAULT_PUBKEY", E2EECrypto.hexEncode(key("vault").publicKey.rawRepresentation), 1)
        setenv("HEARTH_VAULT_PRIVKEY_HEX", E2EECrypto.hexEncode(key("device").rawRepresentation), 1)
    }

    @MainActor static func visible(_ projection: ReplicaProjection?, count: Int) {
        guard id != nil, let projection, count > 0 else { return }
        mark("Journal appeared revision=\(projection.revision) workouts=\(count)")
        finished = true
    }

    @MainActor static func mark(_ stage: String) {
        guard !finished, id != nil else { return }
        var info = kinfo_proc()
        var bytes = MemoryLayout.size(ofValue: info)
        var keys = [CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid()]
        guard sysctl(&keys, 4, &info, &bytes, nil, 0) == 0 else { return }
        let start = info.kp_proc.p_starttime
        let elapsed = (Date().timeIntervalSince1970 - Double(start.tv_sec)) * 1000 - Double(start.tv_usec) / 1000
        let result = "Replica \(stage) process_ms=\(Int(elapsed))\n"
        // Console capture may disconnect while the simulator app is still alive.
        try? FileHandle.standardOutput.write(contentsOf: Data(result.utf8))
    }
}
#endif
