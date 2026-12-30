#if canImport(SwiftUI)
import CryptoKit
import PulseBridgeKit
import SwiftUI

public struct PairVaultView: View {
    public let client: SyncClient
    public let onPaired: ((SyncCredentials) -> Void)?

    @State private var vaultURLText: String = ""
    @State private var code: String = ""
    @State private var expectedVaultPubkeyHex: String = ""
    @State private var machine = PairingStateMachine()
    @State private var errorMessage: String?

    public init(client: SyncClient = SyncClient(), onPaired: ((SyncCredentials) -> Void)? = nil) {
        self.client = client
        self.onPaired = onPaired
    }

    public var body: some View {
        NavigationStack {
            Form {
                Section("Pair Mac mini Privacy Vault (Pinned QR)") {
                    TextField("Vault or Relay URL (https://your-relay.example.workers.dev)", text: $vaultURLText)
                        .autocorrectionDisabled()
                        .disabled(machine.phase == .exchanging)

                    TextField("Pairing Code (XXXX-XXXX)", text: $code)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .disabled(machine.phase == .exchanging)
                        .onChange(of: code) { _, newValue in
                            if !newValue.trimmingCharacters(in: .whitespaces).isEmpty {
                                machine.enterCode()
                            }
                        }

                    TextField("Vault X25519 Fingerprint (64-hex from Mac QR)", text: $expectedVaultPubkeyHex)
                        .autocorrectionDisabled()
                        .disabled(machine.phase == .exchanging)

                    Button("Confirm Pinned X25519 Key Exchange") {
                        Task { await performRealPairing() }
                    }
                    .disabled(machine.phase != .codeEntered || expectedVaultPubkeyHex.trimmingCharacters(in: .whitespacesAndNewlines).count != 64)
                }

                Section("Pairing State") {
                    LabeledContent("Status", value: machine.phase.rawValue)
                    if let errorMessage {
                        Text(errorMessage)
                            .font(.footnote)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Pair Vault")
        }
    }

    @MainActor
    private func performRealPairing() async {
        guard let baseURL = URL(string: vaultURLText.trimmingCharacters(in: .whitespacesAndNewlines)),
              let gen = machine.beginExchange()
        else {
            errorMessage = "Invalid Vault URL or pairing code state"
            return
        }
        errorMessage = nil
        do {
            let kp = E2EECrypto.generateKeypair()
            let resp = try await client.pairComplete(
                baseURL: baseURL,
                pairingCode: code,
                expectedVaultPubkeyHex: expectedVaultPubkeyHex,
                deviceId: "iphone_primary",
                displayName: "iPhone",
                watchName: "Apple Watch",
                devicePrivateKey: kp
            )
            if machine.completeExchange(generation: gen) {
                let creds = SyncCredentials(
                    baseURL: baseURL,
                    deviceId: resp.deviceId,
                    deviceToken: resp.deviceToken,
                    vaultPubkeyHex: resp.vaultPubkeyX25519,
                    devicePrivateKey: kp
                )
                onPaired?(creds)
            }
        } catch SyncClientError.vaultPubkeyMismatch {
            machine.markFingerprintMismatch()
            errorMessage = "Security alert: Vault X25519 public key did not match scanned QR fingerprint!"
        } catch {
            machine.markExpired()
            errorMessage = "Pairing failed: \(error.localizedDescription)"
        }
    }
}
#endif
