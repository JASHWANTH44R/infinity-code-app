import test from "node:test";
import assert from "node:assert/strict";
import { createRsaKey, signJwt } from "./helpers.ts";
import {
  bearerToken,
  clearFirebaseJwksCache,
  FirebaseTokenError,
  verifyFirebaseIdToken,
} from "../functions/_shared/firebaseJwt.ts";

const PROJECT = "infinitycode-30a61";

function baseClaims(overrides: Record<string, unknown> = {}) {
  const nowSec = Math.floor(Date.now() / 1000);
  return {
    aud: PROJECT,
    iss: `https://securetoken.google.com/${PROJECT}`,
    sub: "user-123",
    email: "admin@example.com",
    admin: true,
    iat: nowSec - 60,
    auth_time: nowSec - 120,
    exp: nowSec + 3600,
    ...overrides,
  };
}

test("verifies a valid Firebase RS256 ID token against injected JWKS", async () => {
  const key = await createRsaKey();
  const token = await signJwt(key, baseClaims());
  const claims = await verifyFirebaseIdToken(token, {
    projectId: PROJECT,
    jwks: [key.publicJwk],
  });
  assert.equal(claims.sub, "user-123");
  assert.equal(claims.admin, true);
});

test("rejects expired tokens", async () => {
  const key = await createRsaKey();
  const token = await signJwt(key, baseClaims({ exp: Math.floor(Date.now() / 1000) - 5 }));
  await assert.rejects(
    () => verifyFirebaseIdToken(token, { projectId: PROJECT, jwks: [key.publicJwk] }),
    (error: unknown) => error instanceof FirebaseTokenError && error.code === "token_expired",
  );
});

test("rejects wrong audience, issuer, and forged signatures", async () => {
  const key = await createRsaKey();
  const otherKey = await createRsaKey("other");
  const wrongAud = await signJwt(key, baseClaims({ aud: "other-project" }));
  const wrongIss = await signJwt(key, baseClaims({ iss: "https://securetoken.google.com/other" }));
  const forged = await signJwt(otherKey, baseClaims(), { kid: key.kid });

  await assert.rejects(
    () => verifyFirebaseIdToken(wrongAud, { projectId: PROJECT, jwks: [key.publicJwk] }),
    /audience/i,
  );
  await assert.rejects(
    () => verifyFirebaseIdToken(wrongIss, { projectId: PROJECT, jwks: [key.publicJwk] }),
    /issuer/i,
  );
  await assert.rejects(
    () => verifyFirebaseIdToken(forged, { projectId: PROJECT, jwks: [key.publicJwk] }),
    /signature/i,
  );
});

test("rejects non-RS256 algorithms and unknown kids", async () => {
  const key = await createRsaKey();
  const hsToken = `${Buffer.from(JSON.stringify({ alg: "HS256", kid: key.kid })).toString("base64url")}.${Buffer.from(
    JSON.stringify(baseClaims()),
  ).toString("base64url")}.sig`;
  await assert.rejects(
    () => verifyFirebaseIdToken(hsToken, { projectId: PROJECT, jwks: [key.publicJwk] }),
    /algorithm/i,
  );

  const token = await signJwt(key, baseClaims(), { kid: "missing-kid" });
  await assert.rejects(
    () => verifyFirebaseIdToken(token, { projectId: PROJECT, jwks: [key.publicJwk] }),
    /key/i,
  );
});

test("fetches and caches Google's JWKS when no keys are injected", async () => {
  clearFirebaseJwksCache();
  const key = await createRsaKey("google-key");
  const token = await signJwt(key, baseClaims());
  let calls = 0;
  const fakeFetch = (async () => {
    calls += 1;
    return new Response(JSON.stringify({ keys: [key.publicJwk] }), {
      status: 200,
      headers: { "Content-Type": "application/json" },
    });
  }) as unknown as typeof fetch;

  const first = await verifyFirebaseIdToken(token, {
    projectId: PROJECT,
    fetchImpl: fakeFetch,
  });
  const second = await verifyFirebaseIdToken(token, {
    projectId: PROJECT,
    fetchImpl: fakeFetch,
  });
  assert.equal(first.admin, true);
  assert.equal(second.sub, "user-123");
  assert.equal(calls, 1);
  clearFirebaseJwksCache();
});

test("bearerToken parses only Bearer credentials", () => {
  assert.equal(bearerToken("Bearer abc.def.ghi"), "abc.def.ghi");
  assert.equal(bearerToken("bearer   token"), "token");
  assert.equal(bearerToken("Basic abc"), "");
  assert.equal(bearerToken(null), "");
});
