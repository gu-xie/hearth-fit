import { beforeEach, describe, expect, it } from "vitest";
import {
  base64UrlEncode,
  clearJwksCacheForTests,
  computePairingMatchCode,
  computePublicKeyFingerprint,
  parseSingleAllowedEmail,
  pkceS256Challenge,
  verifyGoogleIdToken,
} from "../crypto";
import {
  OWNER_EMAIL,
  TEST_DEVICE_PUBKEY_A,
  TEST_DEVICE_PUBKEY_B,
  TEST_VAULT_PUBKEY_A,
  TEST_VAULT_PUBKEY_B,
} from "./testHelpers";

async function signRs256Jwt(
  privateKey: CryptoKey,
  header: Record<string, unknown>,
  payload: Record<string, unknown>,
): Promise<string> {
  const enc = new TextEncoder();
  const h = base64UrlEncode(enc.encode(JSON.stringify(header)));
  const p = base64UrlEncode(enc.encode(JSON.stringify(payload)));
  const sigBuf = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    enc.encode(`${h}.${p}`),
  );
  return `${h}.${p}.${base64UrlEncode(new Uint8Array(sigBuf))}`;
}

describe("Crypto, PKCE, Deterministic Fingerprints & Google OIDC ID Token Verification", () => {
  beforeEach(() => {
    clearJwksCacheForTests();
  });

  it("computes RFC 7636 PKCE S256 challenge deterministically", async () => {
    const challenge = await pkceS256Challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");
    expect(challenge).toBe("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
  });

  it("matches documented deterministic key fingerprint & pairing match code test vectors (criterion 8)", async () => {
    expect(await computePublicKeyFingerprint(TEST_VAULT_PUBKEY_A)).toBe("0230-5F7B");
    expect(await computePublicKeyFingerprint(TEST_DEVICE_PUBKEY_A)).toBe("32AF-5AFE");

    const baseCode = await computePairingMatchCode({
      requestId: "par-000000000000000000000001",
      deviceId: "iphone-test-1",
      devicePubkeyB64: TEST_DEVICE_PUBKEY_A,
      vaultPubkeyB64: TEST_VAULT_PUBKEY_A,
    });
    expect(baseCode).toBe("707-216");

    // Changing either public key changes the match code.
    const changedPhoneKey = await computePairingMatchCode({
      requestId: "par-000000000000000000000001",
      deviceId: "iphone-test-1",
      devicePubkeyB64: TEST_DEVICE_PUBKEY_B,
      vaultPubkeyB64: TEST_VAULT_PUBKEY_A,
    });
    const changedVaultKey = await computePairingMatchCode({
      requestId: "par-000000000000000000000001",
      deviceId: "iphone-test-1",
      devicePubkeyB64: TEST_DEVICE_PUBKEY_A,
      vaultPubkeyB64: TEST_VAULT_PUBKEY_B,
    });
    expect(changedPhoneKey).not.toBe(baseCode);
    expect(changedVaultKey).not.toBe(baseCode);
    expect(changedPhoneKey).not.toBe(changedVaultKey);
  });

  it("strictly parses single allowed account email and fails closed on empty/multiple/invalid", () => {
    expect(parseSingleAllowedEmail("  Owner@Example.COM ")).toBe("owner@example.com");
    expect(parseSingleAllowedEmail(undefined)).toBeNull();
    expect(parseSingleAllowedEmail("")).toBeNull();
    expect(parseSingleAllowedEmail("   ")).toBeNull();
    expect(parseSingleAllowedEmail("a@example.com,b@example.com")).toBeNull();
    expect(parseSingleAllowedEmail("a@example.com b@example.com")).toBeNull();
    expect(parseSingleAllowedEmail("not-an-email")).toBeNull();
  });

  it("verifies RS256 Google ID token signature, issuer, audience, expiry, nonce, and email_verified (criterion 1)", async () => {
    const keyPair = (await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"],
    )) as CryptoKeyPair;
    const otherKeyPair = (await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"],
    )) as CryptoKeyPair;

    const publicJwk = (await crypto.subtle.exportKey("jwk", keyPair.publicKey)) as JsonWebKey;
    const jwksFetch: typeof fetch = async () =>
      new Response(
        JSON.stringify({ keys: [{ ...publicJwk, kid: "kid-1", alg: "RS256", use: "sig" }] }),
        { status: 200, headers: { "content-type": "application/json", "cache-control": "max-age=300" } },
      );

    const nowSec = 1_800_000_000;
    const clientId = "client-123.apps.googleusercontent.com";
    const nonce = "nonce-xyz-999";

    const validJwt = await signRs256Jwt(
      keyPair.privateKey,
      { alg: "RS256", kid: "kid-1", typ: "JWT" },
      {
        iss: "https://accounts.google.com",
        aud: clientId,
        sub: "sub-12345",
        email: OWNER_EMAIL,
        email_verified: true,
        name: "Test Owner",
        nonce,
        iat: nowSec - 10,
        exp: nowSec + 3600,
      },
    );

    const verified = await verifyGoogleIdToken(validJwt, clientId, nonce, {
      fetchFn: jwksFetch,
      nowSec,
    });
    expect(verified).toMatchObject({
      sub: "sub-12345",
      email: OWNER_EMAIL,
      email_verified: true,
      name: "Test Owner",
    });

    // Wrong signature (signed by different RSA key)
    const badSigJwt = await signRs256Jwt(
      otherKeyPair.privateKey,
      { alg: "RS256", kid: "kid-1" },
      {
        iss: "https://accounts.google.com",
        aud: clientId,
        sub: "sub-12345",
        email: OWNER_EMAIL,
        email_verified: true,
        nonce,
        exp: nowSec + 3600,
      },
    );
    await expect(
      verifyGoogleIdToken(badSigJwt, clientId, nonce, { fetchFn: jwksFetch, nowSec }),
    ).rejects.toThrow(/signature/i);

    // Wrong issuer
    const badIssJwt = await signRs256Jwt(
      keyPair.privateKey,
      { alg: "RS256", kid: "kid-1" },
      {
        iss: "https://evil.example.com",
        aud: clientId,
        sub: "sub-12345",
        email: OWNER_EMAIL,
        email_verified: true,
        nonce,
        exp: nowSec + 3600,
      },
    );
    await expect(
      verifyGoogleIdToken(badIssJwt, clientId, nonce, { fetchFn: jwksFetch, nowSec }),
    ).rejects.toThrow(/issuer/i);

    // Wrong audience
    const badAudJwt = await signRs256Jwt(
      keyPair.privateKey,
      { alg: "RS256", kid: "kid-1" },
      {
        iss: "https://accounts.google.com",
        aud: "other-client-id",
        sub: "sub-12345",
        email: OWNER_EMAIL,
        email_verified: true,
        nonce,
        exp: nowSec + 3600,
      },
    );
    await expect(
      verifyGoogleIdToken(badAudJwt, clientId, nonce, { fetchFn: jwksFetch, nowSec }),
    ).rejects.toThrow(/audience/i);

    // Expired token
    const expiredJwt = await signRs256Jwt(
      keyPair.privateKey,
      { alg: "RS256", kid: "kid-1" },
      {
        iss: "https://accounts.google.com",
        aud: clientId,
        sub: "sub-12345",
        email: OWNER_EMAIL,
        email_verified: true,
        nonce,
        exp: nowSec - 120,
      },
    );
    await expect(
      verifyGoogleIdToken(expiredJwt, clientId, nonce, { fetchFn: jwksFetch, nowSec }),
    ).rejects.toThrow(/expired/i);

    // Nonce mismatch
    await expect(
      verifyGoogleIdToken(validJwt, clientId, "wrong-nonce", { fetchFn: jwksFetch, nowSec }),
    ).rejects.toThrow(/nonce/i);

    // Unverified email
    const unverifiedJwt = await signRs256Jwt(
      keyPair.privateKey,
      { alg: "RS256", kid: "kid-1" },
      {
        iss: "https://accounts.google.com",
        aud: clientId,
        sub: "sub-12345",
        email: OWNER_EMAIL,
        email_verified: false,
        nonce,
        exp: nowSec + 3600,
      },
    );
    await expect(
      verifyGoogleIdToken(unverifiedJwt, clientId, nonce, { fetchFn: jwksFetch, nowSec }),
    ).rejects.toThrow(/not verified/i);
  });
});
