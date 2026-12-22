// Firebase ID token verification using only Google's public JWKS and WebCrypto.
// No Firebase Admin SDK and no service account key are required.
//
// Used by the admin-models Edge Function to authenticate the existing admin panel
// (Firebase Auth email/password + `admin: true` custom claim).

import { firebaseProjectId } from "./env.ts";

export const FIREBASE_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

export type FirebaseClaims = {
  aud?: string;
  iss?: string;
  sub?: string;
  email?: string;
  admin?: boolean;
  exp?: number;
  iat?: number;
  auth_time?: number;
  [key: string]: unknown;
};

type JsonWebKeyLike = JsonWebKey & { kid?: string };

export type Jwks = { keys: JsonWebKeyLike[] };

export class FirebaseTokenError extends Error {
  code: string;
  constructor(code: string, message: string) {
    super(message);
    this.name = "FirebaseTokenError";
    this.code = code;
  }
}

function base64UrlDecode(input: string): Uint8Array {
  const normalized = input.replace(/-/g, "+").replace(/_/g, "/");
  const padded = normalized + "=".repeat((4 - (normalized.length % 4)) % 4);
  const binary = atob(padded);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

function decodeJsonSegment(segment: string): Record<string, unknown> {
  const bytes = base64UrlDecode(segment);
  const text = new TextDecoder().decode(bytes);
  const parsed = JSON.parse(text);
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new Error("JWT segment is not a JSON object");
  }
  return parsed as Record<string, unknown>;
}

let cachedJwks: { keys: JsonWebKeyLike[]; fetchedAtMs: number } | null = null;
const JWKS_TTL_MS = 60 * 60 * 1000;

export async function fetchFirebaseJwks(
  fetchImpl: typeof fetch = fetch,
): Promise<JsonWebKeyLike[]> {
  if (cachedJwks && Date.now() - cachedJwks.fetchedAtMs < JWKS_TTL_MS) {
    return cachedJwks.keys;
  }
  const res = await fetchImpl(FIREBASE_JWKS_URL, {
    headers: { Accept: "application/json" },
  });
  if (!res.ok) {
    throw new FirebaseTokenError("jwks_unavailable", "Could not fetch Firebase public keys.");
  }
  const body = (await res.json()) as Jwks;
  if (!body || !Array.isArray(body.keys) || body.keys.length === 0) {
    throw new FirebaseTokenError("jwks_invalid", "Firebase public key set is empty.");
  }
  cachedJwks = { keys: body.keys, fetchedAtMs: Date.now() };
  return body.keys;
}

export function clearFirebaseJwksCache(): void {
  cachedJwks = null;
}

export type VerifyFirebaseOptions = {
  projectId?: string;
  nowMs?: number;
  /** Inject keys/fetch for tests (never required in production). */
  jwks?: JsonWebKeyLike[];
  fetchImpl?: typeof fetch;
  clockSkewSeconds?: number;
};

export async function verifyFirebaseIdToken(
  token: string,
  options: VerifyFirebaseOptions = {},
): Promise<FirebaseClaims> {
  if (!token || typeof token !== "string") {
    throw new FirebaseTokenError("missing_token", "Missing Firebase ID token.");
  }
  const parts = token.split(".");
  if (parts.length !== 3) {
    throw new FirebaseTokenError("invalid_token", "Malformed JWT.");
  }
  const [headerB64, payloadB64, signatureB64] = parts;

  let header: Record<string, unknown>;
  let claims: FirebaseClaims;
  try {
    header = decodeJsonSegment(headerB64);
    claims = decodeJsonSegment(payloadB64) as FirebaseClaims;
  } catch {
    throw new FirebaseTokenError("invalid_token", "Malformed JWT segments.");
  }

  if (header.alg !== "RS256") {
    throw new FirebaseTokenError("invalid_algorithm", "Unsupported JWT algorithm.");
  }
  const kid = typeof header.kid === "string" ? header.kid : "";
  if (!kid) {
    throw new FirebaseTokenError("missing_kid", "JWT is missing a key id.");
  }

  const projectId = options.projectId || firebaseProjectId();
  const nowMs = options.nowMs ?? Date.now();
  const skew = options.clockSkewSeconds ?? 60;
  const nowSec = Math.floor(nowMs / 1000);

  if (claims.aud !== projectId) {
    throw new FirebaseTokenError("invalid_audience", "Token audience does not match this project.");
  }
  if (claims.iss !== `https://securetoken.google.com/${projectId}`) {
    throw new FirebaseTokenError("invalid_issuer", "Token issuer does not match this project.");
  }
  if (typeof claims.sub !== "string" || claims.sub.length === 0 || claims.sub.length > 128) {
    throw new FirebaseTokenError("invalid_subject", "Token subject is missing or invalid.");
  }
  if (typeof claims.exp !== "number" || claims.exp <= nowSec) {
    throw new FirebaseTokenError("token_expired", "Token has expired.");
  }
  if (typeof claims.iat !== "number" || claims.iat > nowSec + skew) {
    throw new FirebaseTokenError("invalid_issued_at", "Token issue time is invalid.");
  }
  if (typeof claims.auth_time !== "number" || claims.auth_time > nowSec + skew) {
    throw new FirebaseTokenError("invalid_auth_time", "Token auth time is invalid.");
  }

  let keys = options.jwks ?? (await fetchFirebaseJwks(options.fetchImpl));
  let jwk = keys.find((key) => key.kid === kid);
  if (!jwk && !options.jwks) {
    clearFirebaseJwksCache();
    keys = await fetchFirebaseJwks(options.fetchImpl);
    jwk = keys.find((key) => key.kid === kid);
  }
  if (!jwk) {
    throw new FirebaseTokenError("unknown_key", "Token signing key is not known.");
  }

  let cryptoKey: CryptoKey;
  try {
    cryptoKey = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"],
    );
  } catch {
    throw new FirebaseTokenError("invalid_key", "Could not import Firebase signing key.");
  }

  const signingInput = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
  let signature: Uint8Array;
  try {
    signature = base64UrlDecode(signatureB64);
  } catch {
    throw new FirebaseTokenError("invalid_signature", "Malformed token signature.");
  }
  let valid = false;
  try {
    valid = await crypto.subtle.verify(
      "RSASSA-PKCS1-v1_5",
      cryptoKey,
      signature,
      signingInput,
    );
  } catch {
    throw new FirebaseTokenError("invalid_signature", "Token signature verification failed.");
  }
  if (!valid) {
    throw new FirebaseTokenError("invalid_signature", "Token signature verification failed.");
  }

  return claims;
}

/** Extracts the bearer token from an Authorization header, rejecting other schemes. */
export function bearerToken(headerValue: string | null): string {
  if (!headerValue) return "";
  const match = /^Bearer\s+(.+)$/i.exec(headerValue.trim());
  return match ? match[1].trim() : "";
}
