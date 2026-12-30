import Foundation

/// Race-free pairing state machine preventing in-flight completion callbacks from overwriting
/// an expired code or mismatched fingerprint state.
public struct PairingStateMachine: Sendable, Equatable {
    public enum Phase: String, Sendable, Equatable {
        case idle
        case codeEntered
        case exchanging
        case paired
        case expired
        case fingerprintMismatch
    }

    public private(set) var phase: Phase = .idle
    public private(set) var generation: UInt64 = 0

    public init() {}

    public mutating func enterCode() {
        guard phase != .exchanging else { return }
        generation &+= 1
        phase = .codeEntered
    }

    /// Starts async X25519 pairing exchange and returns a generation token that MUST match on completion.
    public mutating func beginExchange() -> UInt64? {
        guard phase == .codeEntered else { return nil }
        generation &+= 1
        phase = .exchanging
        return generation
    }

    public mutating func markExpired() {
        generation &+= 1
        phase = .expired
    }

    public mutating func markFingerprintMismatch() {
        generation &+= 1
        phase = .fingerprintMismatch
    }

    /// Applies success ONLY if the exchange is still in flight for the exact matching generation.
    @discardableResult
    public mutating func completeExchange(generation token: UInt64) -> Bool {
        guard phase == .exchanging, token == generation else {
            return false
        }
        phase = .paired
        return true
    }
}
