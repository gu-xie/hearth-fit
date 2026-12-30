import CryptoKit
import Foundation

public enum E2EEError: Error, Equatable {
    case invalidHexKey
    case invalidBase64
    case invalidKeyLength
    case invalidNonceLength
    case unsupportedVersion(UInt8)
    case decryptionFailed
}

/// Wire-compatible X25519 + HKDF-SHA256 + XChaCha20-Poly1305 implementation matching Rust `pulsebridge-core::e2ee`.
public struct E2EECrypto: Sendable {
    public static func generateKeypair() -> Curve25519.KeyAgreement.PrivateKey {
        Curve25519.KeyAgreement.PrivateKey()
    }

    public static func hexEncode(_ data: Data) -> String {
        data.map { String(format: "%02x", $0) }.joined()
    }

    public static func hexDecode(_ hex: String) throws -> Data {
        let clean = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        guard clean.count % 2 == 0 else { throw E2EEError.invalidHexKey }
        var out = Data(capacity: clean.count / 2)
        var idx = clean.startIndex
        while idx < clean.endIndex {
            let next = clean.index(idx, offsetBy: 2)
            guard let byte = UInt8(clean[idx..<next], radix: 16) else {
                throw E2EEError.invalidHexKey
            }
            out.append(byte)
            idx = next
        }
        return out
    }

    /// RFC draft-irtf-cfrg-xchacha HChaCha20 subkey derivation (32-byte key + 16-byte nonce prefix -> 32-byte subkey).
    public static func hchacha20(key: Data, nonce16: Data) -> Data {
        var state: [UInt32] = [
            0x6170_7865, 0x3320_646e, 0x7962_2d32, 0x6b20_6574,
            loadLE32(key, 0), loadLE32(key, 4), loadLE32(key, 8), loadLE32(key, 12),
            loadLE32(key, 16), loadLE32(key, 20), loadLE32(key, 24), loadLE32(key, 28),
            loadLE32(nonce16, 0), loadLE32(nonce16, 4), loadLE32(nonce16, 8), loadLE32(nonce16, 12),
        ]
        for _ in 0..<10 {
            quarterRound(&state, 0, 4, 8, 12)
            quarterRound(&state, 1, 5, 9, 13)
            quarterRound(&state, 2, 6, 10, 14)
            quarterRound(&state, 3, 7, 11, 15)
            quarterRound(&state, 0, 5, 10, 15)
            quarterRound(&state, 1, 6, 11, 12)
            quarterRound(&state, 2, 7, 8, 13)
            quarterRound(&state, 3, 4, 9, 14)
        }
        var out = Data(capacity: 32)
        for i in [0, 1, 2, 3, 12, 13, 14, 15] {
            var le = state[i].littleEndian
            withUnsafeBytes(of: &le) { out.append(contentsOf: $0) }
        }
        return out
    }

    private static func loadLE32(_ data: Data, _ offset: Int) -> UInt32 {
        let b0 = UInt32(data[data.startIndex + offset])
        let b1 = UInt32(data[data.startIndex + offset + 1]) << 8
        let b2 = UInt32(data[data.startIndex + offset + 2]) << 16
        let b3 = UInt32(data[data.startIndex + offset + 3]) << 24
        return b0 | b1 | b2 | b3
    }

    private static func rotl(_ x: UInt32, _ n: UInt32) -> UInt32 {
        (x << n) | (x >> (32 - n))
    }

    private static func quarterRound(_ s: inout [UInt32], _ a: Int, _ b: Int, _ c: Int, _ d: Int) {
        s[a] = s[a] &+ s[b]; s[d] = rotl(s[d] ^ s[a], 16)
        s[c] = s[c] &+ s[d]; s[b] = rotl(s[b] ^ s[c], 12)
        s[a] = s[a] &+ s[b]; s[d] = rotl(s[d] ^ s[a], 8)
        s[c] = s[c] &+ s[d]; s[b] = rotl(s[b] ^ s[c], 7)
    }

    private static func deriveAEADKey(
        ikm: Data,
        version: UInt8,
        deviceId: String,
        method: String,
        path: String
    ) -> Data {
        let info = Data("pulsebridge-e2ee-v\(version):\(deviceId):\(method):\(path)".utf8)
        let derived = HKDF<SHA256>.deriveKey(
            inputKeyMaterial: SymmetricKey(data: ikm),
            salt: Data(),
            info: info,
            outputByteCount: 32
        )
        return derived.withUnsafeBytes { Data($0) }
    }

    /// Seals a sender-authenticated v2 E2EE envelope using Noise-IK dual-DH matching Rust `seal_authenticated_envelope`.
    public static func sealAuthenticated(
        senderPrivateKey: Curve25519.KeyAgreement.PrivateKey,
        recipientPubkeyHex: String,
        deviceId: String,
        method: String,
        path: String,
        plaintext: Data
    ) throws -> E2EEEnvelope {
        let peerBytes = try hexDecode(recipientPubkeyHex)
        guard peerBytes.count == 32 else { throw E2EEError.invalidKeyLength }
        let peerPub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: peerBytes)

        let eph = Curve25519.KeyAgreement.PrivateKey()
        let sharedEph = try eph.sharedSecretFromKeyAgreement(with: peerPub)
        let sharedStatic = try senderPrivateKey.sharedSecretFromKeyAgreement(with: peerPub)
        var ikm = Data(capacity: 64)
        sharedEph.withUnsafeBytes { ikm.append(contentsOf: $0) }
        sharedStatic.withUnsafeBytes { ikm.append(contentsOf: $0) }

        let aeadKey = deriveAEADKey(ikm: ikm, version: 2, deviceId: deviceId, method: method, path: path)
        var nonce24 = Data(count: 24)
        for i in 0..<24 { nonce24[i] = UInt8.random(in: 0...255) }

        let subkey = hchacha20(key: aeadKey, nonce16: nonce24.prefix(16))
        var chachaNonce = Data([0, 0, 0, 0])
        chachaNonce.append(nonce24.suffix(8))
        let senderHex = hexEncode(senderPrivateKey.publicKey.rawRepresentation)
        let aad = Data("\(deviceId)|\(method)|\(path)|\(senderHex)".utf8)

        let sealed = try ChaChaPoly.seal(
            plaintext,
            using: SymmetricKey(data: subkey),
            nonce: ChaChaPoly.Nonce(data: chachaNonce),
            authenticating: aad
        )
        var combined = Data(sealed.ciphertext)
        combined.append(sealed.tag)

        return E2EEEnvelope(
            version: 2,
            deviceId: deviceId,
            ephemeralPubkeyB64: eph.publicKey.rawRepresentation.base64EncodedString(),
            nonceB64: nonce24.base64EncodedString(),
            ciphertextB64: combined.base64EncodedString()
        )
    }

    /// Opens and verifies a sender-authenticated v2 E2EE envelope against `expectedSenderPubkeyHex`.
    public static func openAuthenticated(
        recipientPrivateKey: Curve25519.KeyAgreement.PrivateKey,
        expectedSenderPubkeyHex: String,
        method: String,
        path: String,
        envelope: E2EEEnvelope
    ) throws -> Data {
        guard envelope.version == 2 else {
            throw E2EEError.unsupportedVersion(envelope.version)
        }
        let senderBytes = try hexDecode(expectedSenderPubkeyHex)
        guard senderBytes.count == 32 else { throw E2EEError.invalidKeyLength }
        let senderPub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: senderBytes)

        guard let ephBytes = Data(base64Encoded: envelope.ephemeralPubkeyB64),
              let nonce24 = Data(base64Encoded: envelope.nonceB64),
              let combined = Data(base64Encoded: envelope.ciphertextB64)
        else {
            throw E2EEError.invalidBase64
        }
        guard ephBytes.count == 32 else { throw E2EEError.invalidKeyLength }
        guard nonce24.count == 24 else { throw E2EEError.invalidNonceLength }
        guard combined.count >= 16 else { throw E2EEError.decryptionFailed }

        let ephPub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: ephBytes)
        let sharedEph = try recipientPrivateKey.sharedSecretFromKeyAgreement(with: ephPub)
        let sharedStatic = try recipientPrivateKey.sharedSecretFromKeyAgreement(with: senderPub)
        var ikm = Data(capacity: 64)
        sharedEph.withUnsafeBytes { ikm.append(contentsOf: $0) }
        sharedStatic.withUnsafeBytes { ikm.append(contentsOf: $0) }

        let aeadKey = deriveAEADKey(
            ikm: ikm,
            version: 2,
            deviceId: envelope.deviceId,
            method: method,
            path: path
        )
        let subkey = hchacha20(key: aeadKey, nonce16: nonce24.prefix(16))
        var chachaNonce = Data([0, 0, 0, 0])
        chachaNonce.append(nonce24.suffix(8))
        let normSenderHex = hexEncode(senderBytes)
        let aad = Data("\(envelope.deviceId)|\(method)|\(path)|\(normSenderHex)".utf8)

        let ct = combined.prefix(combined.count - 16)
        let tag = combined.suffix(16)
        do {
            let box = try ChaChaPoly.SealedBox(
                nonce: ChaChaPoly.Nonce(data: chachaNonce),
                ciphertext: ct,
                tag: tag
            )
            return try ChaChaPoly.open(box, using: SymmetricKey(data: subkey), authenticating: aad)
        } catch {
            throw E2EEError.decryptionFailed
        }
    }

    public static func seal(
        recipientPubkeyHex: String,
        deviceId: String,
        method: String,
        path: String,
        plaintext: Data
    ) throws -> E2EEEnvelope {
        let peerBytes = try hexDecode(recipientPubkeyHex)
        guard peerBytes.count == 32 else { throw E2EEError.invalidKeyLength }
        let peerPub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: peerBytes)

        let eph = Curve25519.KeyAgreement.PrivateKey()
        let shared = try eph.sharedSecretFromKeyAgreement(with: peerPub)
        let ikm = shared.withUnsafeBytes { Data($0) }
        let aeadKey = deriveAEADKey(ikm: ikm, version: 1, deviceId: deviceId, method: method, path: path)

        var nonce24 = Data(count: 24)
        for i in 0..<24 {
            nonce24[i] = UInt8.random(in: 0...255)
        }

        let subkey = hchacha20(key: aeadKey, nonce16: nonce24.prefix(16))
        var chachaNonce = Data([0, 0, 0, 0])
        chachaNonce.append(nonce24.suffix(8))
        let aad = Data("\(deviceId)|\(method)|\(path)".utf8)

        let sealed = try ChaChaPoly.seal(
            plaintext,
            using: SymmetricKey(data: subkey),
            nonce: ChaChaPoly.Nonce(data: chachaNonce),
            authenticating: aad
        )
        var combined = Data(sealed.ciphertext)
        combined.append(sealed.tag)

        return E2EEEnvelope(
            version: 1,
            deviceId: deviceId,
            ephemeralPubkeyB64: eph.publicKey.rawRepresentation.base64EncodedString(),
            nonceB64: nonce24.base64EncodedString(),
            ciphertextB64: combined.base64EncodedString()
        )
    }

    public static func open(
        recipientPrivateKey: Curve25519.KeyAgreement.PrivateKey,
        method: String,
        path: String,
        envelope: E2EEEnvelope
    ) throws -> Data {
        guard envelope.version == 1 else {
            throw E2EEError.unsupportedVersion(envelope.version)
        }
        guard let ephBytes = Data(base64Encoded: envelope.ephemeralPubkeyB64),
              let nonce24 = Data(base64Encoded: envelope.nonceB64),
              let combined = Data(base64Encoded: envelope.ciphertextB64)
        else {
            throw E2EEError.invalidBase64
        }
        guard ephBytes.count == 32 else { throw E2EEError.invalidKeyLength }
        guard nonce24.count == 24 else { throw E2EEError.invalidNonceLength }
        guard combined.count >= 16 else { throw E2EEError.decryptionFailed }

        let ephPub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: ephBytes)
        let shared = try recipientPrivateKey.sharedSecretFromKeyAgreement(with: ephPub)
        let ikm = shared.withUnsafeBytes { Data($0) }
        let aeadKey = deriveAEADKey(
            ikm: ikm,
            version: 1,
            deviceId: envelope.deviceId,
            method: method,
            path: path
        )
        let subkey = hchacha20(key: aeadKey, nonce16: nonce24.prefix(16))
        var chachaNonce = Data([0, 0, 0, 0])
        chachaNonce.append(nonce24.suffix(8))
        let aad = Data("\(envelope.deviceId)|\(method)|\(path)".utf8)

        let ct = combined.prefix(combined.count - 16)
        let tag = combined.suffix(16)
        do {
            let box = try ChaChaPoly.SealedBox(
                nonce: ChaChaPoly.Nonce(data: chachaNonce),
                ciphertext: ct,
                tag: tag
            )
            return try ChaChaPoly.open(box, using: SymmetricKey(data: subkey), authenticating: aad)
        } catch {
            throw E2EEError.decryptionFailed
        }
    }
}
