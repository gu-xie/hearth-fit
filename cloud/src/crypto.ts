import type { GoogleOAuthClient, VerifiedGoogleIdentity } from "./types";

const GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
const GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token";
const GOOGLE_ISSUERS = new Set(["https://accounts.google.com", "accounts.google.com"]);

export const PAIRING_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

interface CachedJwks {
  keys: JsonWebKeyWithKid[];
  expiresAtMs: number;
}

interface JsonWebKeyWithKid extends JsonWebKey {
  kid?: string;
  alg?: string;
}

let cachedJwks: CachedJwks | null = null;

export function clearJwksCacheForTests(): void {
  cachedJwks = null;
}

export function randomHex(byteLength: number): string {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

export function base64Encode(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

export function base64Decode(input: string): Uint8Array | null {
  try {
    const cleaned = input.trim();
    if (!cleaned || /[^A-Za-z0-9+/=]/.test(cleaned) || cleaned.length % 4 !== 0) {
      return null;
    }
    const binary = atob(cleaned);
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) {
      out[i] = binary.charCodeAt(i);
    }
    return out;
  } catch {
    return null;
  }
}

export function base64UrlEncode(bytes: Uint8Array): string {
  return base64Encode(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function base64UrlDecode(input: string): Uint8Array {
  const padded = input.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((input.length + 3) % 4);
  const binary = atob(padded);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export function randomBase64Url(byteLength: number): string {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return base64UrlEncode(bytes);
}

export async function sha256Bytes(input: string | Uint8Array): Promise<Uint8Array> {
  const data = typeof input === "string" ? new TextEncoder().encode(input) : input;
  const copy = new Uint8Array(data.byteLength);
  copy.set(data);
  const digest = await crypto.subtle.digest("SHA-256", copy.buffer);
  return new Uint8Array(digest);
}

export async function sha256Hex(input: string): Promise<string> {
  const bytes = await sha256Bytes(input);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

export async function pkceS256Challenge(verifier: string): Promise<string> {
  const digest = await sha256Bytes(verifier);
  return base64UrlEncode(digest);
}

export function timingSafeEqual(a: string, b: string): boolean {
  const aBytes = new TextEncoder().encode(a);
  const bBytes = new TextEncoder().encode(b);
  if (aBytes.length !== bBytes.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < aBytes.length; i++) {
    diff |= aBytes[i] ^ bBytes[i];
  }
  return diff === 0;
}

export function normalizeEmail(raw: string): string {
  return raw.trim().toLowerCase();
}

export function isValidEmail(raw: string): boolean {
  const email = normalizeEmail(raw);
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) && email.length <= 254;
}

/**
 * Strictly parses the single allowed account email from `ALLOWED_ACCOUNT_EMAIL`.
 * Fails closed (`null`) if empty, invalid, or containing multiple addresses.
 */
export function parseSingleAllowedEmail(raw?: string): string | null {
  if (!raw) return null;
  const trimmed = raw.trim();
  if (!trimmed || /[\s,;]+/.test(trimmed)) {
    return null;
  }
  const normalized = trimmed.toLowerCase();
  return isValidEmail(normalized) ? normalized : null;
}

/** Generates an 8-character single-use vault link code formatted `XXXX-XXXX`. */
export function generatePairingCode(): string {
  const bytes = new Uint8Array(8);
  crypto.getRandomValues(bytes);
  let raw = "";
  for (let i = 0; i < 8; i++) {
    raw += PAIRING_CODE_ALPHABET[bytes[i] % PAIRING_CODE_ALPHABET.length];
  }
  return `${raw.slice(0, 4)}-${raw.slice(4)}`;
}

export function normalizePairingCode(raw: string): string {
  const cleaned = raw.trim().toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (cleaned.length !== 8) return "";
  for (const ch of cleaned) {
    if (!PAIRING_CODE_ALPHABET.includes(ch)) {
      return "";
    }
  }
  return `${cleaned.slice(0, 4)}-${cleaned.slice(4)}`;
}

/**
 * Validates and canonicalizes a base64-encoded 32-byte X25519 public key.
 * Returns `{ canonicalBase64, bytes }` or `null` if invalid.
 */
export function parseX25519PublicKey(
  raw: unknown,
): { canonicalBase64: string; bytes: Uint8Array } | null {
  if (typeof raw !== "string") return null;
  const bytes = base64Decode(raw);
  if (!bytes || bytes.byteLength !== 32) return null;
  return {
    canonicalBase64: base64Encode(bytes),
    bytes,
  };
}

/**
 * Deterministic public key fingerprint (`XXXX-XXXX`) per `docs/ACCOUNT_API.md` §2.1:
 * `SHA-256("hearthfit-pubkey-fp-v1:" || raw_32_bytes)[0..4]` in uppercase hex.
 */
export async function computePublicKeyFingerprint(pubkeyBase64: string): Promise<string> {
  const parsed = parseX25519PublicKey(pubkeyBase64);
  if (!parsed) {
    throw new Error("Invalid 32-byte X25519 public key");
  }
  const prefix = new TextEncoder().encode("hearthfit-pubkey-fp-v1:");
  const combined = new Uint8Array(prefix.byteLength + parsed.bytes.byteLength);
  combined.set(prefix, 0);
  combined.set(parsed.bytes, prefix.byteLength);
  const digest = await sha256Bytes(combined);
  const hex = Array.from(digest.subarray(0, 4), (b) => b.toString(16).padStart(2, "0"))
    .join("")
    .toUpperCase();
  return `${hex.slice(0, 4)}-${hex.slice(4)}`;
}

/**
 * Deterministic 6-digit pairing match code (`XXX-XXX`) per `docs/ACCOUNT_API.md` §2.2.
 * Derived from `(requestId, deviceId, devicePubkeyB64, vaultPubkeyB64)`.
 */
export async function computePairingMatchCode(params: {
  requestId: string;
  deviceId: string;
  devicePubkeyB64: string;
  vaultPubkeyB64: string;
}): Promise<string> {
  const canonical = [
    "hearthfit-pair-match-v1",
    params.requestId,
    params.deviceId,
    params.devicePubkeyB64,
    params.vaultPubkeyB64,
  ].join("\n");
  const digest = await sha256Bytes(canonical);
  const n = ((digest[0] << 16) | (digest[1] << 8) | digest[2]) % 1_000_000;
  const padded = String(n).padStart(6, "0");
  return `${padded.slice(0, 3)}-${padded.slice(3)}`;
}

export interface VerifyGoogleIdTokenOptions {
  fetchFn?: typeof fetch;
  nowSec?: number;
}

async function fetchGoogleJwks(
  forceRefresh: boolean,
  fetchFn: typeof fetch,
  nowMs: number,
): Promise<JsonWebKeyWithKid[]> {
  if (!forceRefresh && cachedJwks && cachedJwks.expiresAtMs > nowMs) {
    return cachedJwks.keys;
  }

  const resp = await fetchFn(GOOGLE_JWKS_URL);
  if (!resp.ok) {
    throw new Error(`Failed to fetch Google JWKS (HTTP ${resp.status})`);
  }
  const cacheControl = resp.headers.get("cache-control") ?? "";
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/i);
  const ttlSec = maxAgeMatch ? Math.min(Number(maxAgeMatch[1]), 3600) : 300;
  const body = (await resp.json()) as { keys?: JsonWebKeyWithKid[] };
  if (!Array.isArray(body.keys) || body.keys.length === 0) {
    throw new Error("Google JWKS response contained no keys");
  }
  cachedJwks = {
    keys: body.keys,
    expiresAtMs: nowMs + Math.max(ttlSec, 60) * 1000,
  };
  return body.keys;
}

interface JwtHeader {
  alg?: string;
  kid?: string;
}

interface GoogleIdTokenClaims {
  iss?: string;
  aud?: string;
  sub?: string;
  email?: string;
  email_verified?: boolean | string;
  name?: string;
  picture?: string;
  nonce?: string;
  exp?: number;
  iat?: number;
}

export async function verifyGoogleIdToken(
  idToken: string,
  expectedClientId: string,
  expectedNonce: string,
  options: VerifyGoogleIdTokenOptions = {},
): Promise<VerifiedGoogleIdentity> {
  const fetchFn = options.fetchFn ?? fetch;
  const nowSec = options.nowSec ?? Math.floor(Date.now() / 1000);
  const nowMs = nowSec * 1000;

  const parts = idToken.split(".");
  if (parts.length !== 3) {
    throw new Error("Invalid Google ID token format");
  }
  const [headerB64, payloadB64, sigB64] = parts;
  let header: JwtHeader;
  try {
    header = JSON.parse(new TextDecoder().decode(base64UrlDecode(headerB64))) as JwtHeader;
  } catch {
    throw new Error("Malformed Google ID token header");
  }
  if (header.alg !== "RS256" || !header.kid) {
    throw new Error("Unsupported Google ID token algorithm or missing kid");
  }

  let keys = await fetchGoogleJwks(false, fetchFn, nowMs);
  let jwk = keys.find((k) => k.kid === header.kid);
  if (!jwk) {
    keys = await fetchGoogleJwks(true, fetchFn, nowMs);
    jwk = keys.find((k) => k.kid === header.kid);
  }
  if (!jwk) {
    throw new Error("Matching Google signing key not found");
  }

  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    jwk,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"],
  );
  const signingInput = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
  const signature = base64UrlDecode(sigB64);
  const sigCopy = new Uint8Array(signature.byteLength);
  sigCopy.set(signature);
  const validSig = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    sigCopy.buffer,
    signingInput,
  );
  if (!validSig) {
    throw new Error("Google ID token signature verification failed");
  }

  let claims: GoogleIdTokenClaims;
  try {
    claims = JSON.parse(
      new TextDecoder().decode(base64UrlDecode(payloadB64)),
    ) as GoogleIdTokenClaims;
  } catch {
    throw new Error("Malformed Google ID token claims");
  }

  if (!claims.iss || !GOOGLE_ISSUERS.has(claims.iss)) {
    throw new Error("Invalid Google ID token issuer");
  }
  if (claims.aud !== expectedClientId) {
    throw new Error("Google ID token audience mismatch");
  }
  if (typeof claims.exp !== "number" || claims.exp <= nowSec - 60) {
    throw new Error("Google ID token is expired");
  }
  if (typeof claims.iat === "number" && claims.iat > nowSec + 300) {
    throw new Error("Google ID token issued in the future");
  }
  if (!claims.nonce || !timingSafeEqual(claims.nonce, expectedNonce)) {
    throw new Error("Google ID token nonce mismatch");
  }
  const emailVerified = claims.email_verified === true || claims.email_verified === "true";
  if (!emailVerified) {
    throw new Error("Google account email is not verified");
  }
  if (!claims.sub || !claims.email || !isValidEmail(claims.email)) {
    throw new Error("Google ID token missing required sub or email claims");
  }

  const normalizedEmail = normalizeEmail(claims.email);
  return {
    sub: claims.sub,
    email: normalizedEmail,
    email_verified: true,
    name: claims.name?.trim() || normalizedEmail.split("@")[0] || "Owner",
    picture: claims.picture ?? null,
  };
}

export const defaultGoogleOAuthClient: GoogleOAuthClient = {
  async exchangeAndVerify({
    code,
    codeVerifier,
    redirectUri,
    expectedNonce,
    clientId,
    clientSecret,
  }): Promise<VerifiedGoogleIdentity> {
    const form = new URLSearchParams({
      code,
      client_id: clientId,
      client_secret: clientSecret,
      redirect_uri: redirectUri,
      grant_type: "authorization_code",
      code_verifier: codeVerifier,
    });

    const resp = await fetch(GOOGLE_TOKEN_URL, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: form.toString(),
    });
    if (!resp.ok) {
      throw new Error(`Google token exchange failed (HTTP ${resp.status})`);
    }
    const tokenPayload = (await resp.json()) as { id_token?: string };
    if (!tokenPayload.id_token) {
      throw new Error("Google token response omitted id_token");
    }
    return verifyGoogleIdToken(tokenPayload.id_token, clientId, expectedNonce);
  },
};
