import test from "node:test";
import assert from "node:assert/strict";
import { handleAdminModels } from "../functions/admin-models/index.ts";
import { clearFirebaseJwksCache, FIREBASE_JWKS_URL } from "../functions/_shared/firebaseJwt.ts";
import { createRsaKey, jsonFetchResponse, signJwt, withEnv } from "./helpers.ts";

const SUPABASE_URL = "https://demo.supabase.co";
const PROJECT_ID = "infinitycode-30a61";
const MODEL_ID = "33333333-3333-4333-8333-333333333333";

const envReset = withEnv({
  SUPABASE_URL,
  SUPABASE_SERVICE_ROLE_KEY: "service-role-secret",
  FIREBASE_PROJECT_ID: PROJECT_ID,
  ADMIN_ALLOWED_ORIGINS: "https://admin.example.com",
});
process.on("exit", envReset);

async function adminToken(
  claims: Record<string, unknown> = {},
  existingKey?: Awaited<ReturnType<typeof createRsaKey>>,
) {
  const key = existingKey ?? (await createRsaKey("admin-key"));
  const nowSec = Math.floor(Date.now() / 1000);
  const token = await signJwt(key, {
    aud: PROJECT_ID,
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    sub: "admin-uid-1",
    email: "admin@example.com",
    admin: true,
    iat: nowSec - 10,
    auth_time: nowSec - 20,
    exp: nowSec + 3600,
    ...claims,
  });
  return { key, token };
}

type Call = { url: string; method: string; headers: Record<string, string>; body: unknown };

function mockFetch(handler: (call: Call) => Response | null) {
  const calls: Call[] = [];
  const original = globalThis.fetch;
  globalThis.fetch = (async (input: any, init?: RequestInit) => {
    const url = typeof input === "string" ? input : String(input.url);
    const headers: Record<string, string> = {};
    if (init?.headers) {
      const h = new Headers(init.headers as HeadersInit);
      h.forEach((value, key) => {
        headers[key.toLowerCase()] = value;
      });
    }
    const call: Call = {
      url,
      method: (init?.method || "GET").toUpperCase(),
      headers,
      body: init?.body ? JSON.parse(String(init.body)) : undefined,
    };
    calls.push(call);
    const res = handler(call);
    if (!res) return original(input, init);
    return res;
  }) as typeof fetch;
  return {
    calls,
    restore: () => {
      globalThis.fetch = original;
    },
  };
}

function adminRequest(body: Record<string, unknown>, token: string): Request {
  return new Request(`${SUPABASE_URL}/functions/v1/admin-models`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${token}`,
      Origin: "https://admin.example.com",
    },
    body: JSON.stringify(body),
  });
}

function baseHandler(key: Awaited<ReturnType<typeof createRsaKey>>) {
  return (call: Call): Response | null => {
    if (call.url === FIREBASE_JWKS_URL) {
      return jsonFetchResponse({ keys: [key.publicJwk] });
    }
    if (call.url.startsWith("https://api.openai.com/v1/chat/completions")) {
      return jsonFetchResponse({ id: "ok", choices: [] });
    }
    if (call.url.includes("/rest/v1/adminModelSecrets") && call.method === "GET") {
      return jsonFetchResponse([{ modelId: MODEL_ID }]);
    }
    if (call.url.includes("/rest/v1/adminModels") && call.method === "GET") {
      return jsonFetchResponse([
        {
          id: MODEL_ID,
          displayName: "Included GPT",
          enabled: true,
          dailyTokenQuotaPerUser: 500000,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.includes("/rest/v1/rpc/admin_usage_summary")) {
      return jsonFetchResponse([{ modelId: MODEL_ID, displayName: "Included GPT", tokensUsed: 42 }]);
    }
    return null;
  };
}

test("rejects non-admin and missing tokens before touching the database", async () => {
  clearFirebaseJwksCache();
  const { key } = await adminToken();
  const mock = mockFetch(baseHandler(key));
  try {
    const noToken = await handleAdminModels(
      new Request(`${SUPABASE_URL}/functions/v1/admin-models`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action: "list" }),
      }),
    );
    assert.equal(noToken.status, 401);

    const { token: userToken } = await adminToken({ admin: false }, key);
    const notAdmin = await handleAdminModels(adminRequest({ action: "list" }, userToken));
    assert.equal(notAdmin.status, 403);
    const body = await notAdmin.json();
    assert.equal(body.error.code, "admin_required");
    assert.equal(mock.calls.length, 1); // only the JWKS fetch
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("list returns keySet flags and never returns or selects the real API key", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  const mock = mockFetch(baseHandler(key));
  try {
    const res = await handleAdminModels(adminRequest({ action: "list" }, token));
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("Access-Control-Allow-Origin"), "https://admin.example.com");
    const body = await res.json();
    assert.equal(body.models.length, 1);
    assert.equal(body.models[0].keySet, true);
    assert.equal(body.models[0].displayName, "Included GPT");
    const secretCalls = mock.calls.filter((call) => call.url.includes("adminModelSecrets"));
    assert.ok(secretCalls.length > 0);
    for (const call of secretCalls) {
      assert.match(call.url, /select=modelId/);
      assert.doesNotMatch(call.url, /realApiKey/);
    }
    assert.doesNotMatch(JSON.stringify(body), /realApiKey|sk-test/);
    const restCalls = mock.calls.filter((call) => call.url.includes("/rest/v1/"));
    assert.ok(restCalls.every((call) => call.headers.apikey === "service-role-secret"));
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("create validates the key with a real test call, stores it server-side, and never echoes it", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.startsWith("https://api.openai.com/v1/chat/completions")) {
      return jsonFetchResponse({ id: "ok", choices: [] });
    }
    if (call.url.endsWith("/rest/v1/adminModels") && call.method === "POST") {
      return jsonFetchResponse([
        {
          id: MODEL_ID,
          displayName: "New Model",
          enabled: true,
          dailyTokenQuotaPerUser: 500000,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.endsWith("/rest/v1/adminModelSecrets") && call.method === "POST") {
      return jsonFetchResponse([{ modelId: MODEL_ID }]);
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest(
        {
          action: "create",
          displayName: "New Model",
          enabled: true,
          dailyTokenQuotaPerUser: 500000,
          realProvider: "openai",
          realModelId: "gpt-4.1-mini",
          realApiKey: "sk-test-super-secret",
          modelMetadata: {
            contextWindow: 1000000,
            maxOutputTokens: 32000,
            supportsTools: true,
            status: "active",
          },
        },
        token,
      ),
    );
    assert.equal(res.status, 201);
    const body = await res.json();
    assert.equal(body.model.keySet, true);
    assert.equal(body.model.id, MODEL_ID);
    assert.equal(body.model.contextWindow, null);
    assert.doesNotMatch(JSON.stringify(body), /sk-test-super-secret|realApiKey/);

    const modelInsert = mock.calls.find(
      (call) => call.url.endsWith("/rest/v1/adminModels") && call.method === "POST",
    );
    assert.ok(modelInsert);
    const insertedModel = modelInsert.body as Record<string, unknown>;
    assert.equal(insertedModel.contextWindow, 1000000);
    assert.equal(insertedModel.maxOutputTokens, 32000);
    assert.equal(insertedModel.supportsTools, true);
    assert.equal(insertedModel.status, "active");
    assert.equal("supportsVision" in insertedModel, false);

    const providerCall = mock.calls.find((call) => call.url.includes("api.openai.com"));
    assert.ok(providerCall, "expected a real provider test call before save");
    const providerBody = providerCall.body as Record<string, unknown>;
    assert.equal(providerBody.model, "gpt-4.1-mini");

    const secretInsert = mock.calls.find(
      (call) => call.url.endsWith("/rest/v1/adminModelSecrets") && call.method === "POST",
    );
    assert.ok(secretInsert);
    assert.equal((secretInsert.body as Record<string, unknown>).realApiKey, "sk-test-super-secret");
    assert.equal((secretInsert.body as Record<string, unknown>).modelId, MODEL_ID);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("create supports the custom OpenAI-compatible provider and stores realBaseUrl", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let secretBody: Record<string, unknown> | null = null;
  let providerUrl = "";
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.startsWith("https://custom.example.com/v1/chat/completions")) {
      providerUrl = call.url;
      return jsonFetchResponse({ id: "ok", choices: [] });
    }
    if (call.url.endsWith("/rest/v1/adminModels") && call.method === "POST") {
      return jsonFetchResponse([
        {
          id: MODEL_ID,
          displayName: "Custom Model",
          enabled: false,
          dailyTokenQuotaPerUser: 250000,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.endsWith("/rest/v1/adminModelSecrets") && call.method === "POST") {
      secretBody = call.body as Record<string, unknown>;
      return jsonFetchResponse([{ modelId: MODEL_ID }]);
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest(
        {
          action: "create",
          displayName: "Custom Model",
          dailyTokenQuotaPerUser: 250000,
          realProvider: "custom",
          realBaseUrl: "https://custom.example.com/v1/",
          realModelId: "my-model",
          realApiKey: "sk-custom-secret",
        },
        token,
      ),
    );
    assert.equal(res.status, 201);
    assert.equal(providerUrl, "https://custom.example.com/v1/chat/completions");
    assert.ok(secretBody);
    assert.equal((secretBody as Record<string, unknown>).realBaseUrl, "https://custom.example.com/v1");
    assert.equal((secretBody as Record<string, unknown>).realProvider, "custom");
    assert.doesNotMatch(JSON.stringify(await res.json()), /sk-custom-secret/);

    // A custom provider without a base URL is rejected before any provider call.
    const invalid = await handleAdminModels(
      adminRequest(
        {
          action: "create",
          displayName: "Missing URL",
          dailyTokenQuotaPerUser: 1000,
          realProvider: "custom",
          realModelId: "my-model",
          realApiKey: "sk-custom-secret",
        },
        token,
      ),
    );
    assert.equal(invalid.status, 400);
    const invalidBody = await invalid.json();
    assert.equal(invalidBody.error.code, "invalid_input");
    assert.match(invalidBody.error.message, /Base URL/i);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("fetchProviderModels lists custom provider models without saving anything", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url === "https://tokenharbor.ai/v1/models") {
      return jsonFetchResponse({
        data: [
          {
            id: "deepseek-v4.1-flash",
            name: "DeepSeek V4.1 Flash",
            context_length: 1000000,
            tool_call: true,
          },
          { id: "gpt-4.1-mini" },
        ],
      });
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest(
        {
          action: "fetchProviderModels",
          realProvider: "custom",
          realBaseUrl: "https://tokenharbor.ai/v1",
          realApiKey: "sk-live-secret",
        },
        token,
      ),
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.deepEqual(body.models.map((model: any) => model.id), ["deepseek-v4.1-flash", "gpt-4.1-mini"]);
    assert.equal(body.models[0].contextWindow, 1000000);
    assert.equal(body.models[0].supportsTools, true);
    assert.doesNotMatch(JSON.stringify(body), /sk-live-secret/);
    assert.equal(mock.calls.some((call) => call.url.includes("/rest/v1/")), false);
    const providerCall = mock.calls.find((call) => call.url === "https://tokenharbor.ai/v1/models");
    assert.equal(providerCall?.headers.authorization, "Bearer sk-live-secret");
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("createMany validates once and adds all selected models with the same key/base URL", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let providerCalls = 0;
  let nextId = 0;
  const secretRows: Record<string, unknown>[] = [];
  const modelRows: Record<string, unknown>[] = [];
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.startsWith("https://tokenharbor.ai/v1/chat/completions")) {
      providerCalls += 1;
      return jsonFetchResponse({ id: "ok", choices: [] });
    }
    if (call.url.endsWith("/rest/v1/adminModels") && call.method === "POST") {
      nextId += 1;
      const row = {
        id: `00000000-0000-4000-8000-00000000000${nextId}`,
        displayName: (call.body as Record<string, unknown>).displayName,
        enabled: false,
        dailyTokenQuotaPerUser: 500000,
        createdAt: "2026-12-19T00:00:00.000Z",
      };
      modelRows.push(call.body as Record<string, unknown>);
      return jsonFetchResponse([row]);
    }
    if (call.url.endsWith("/rest/v1/adminModelSecrets") && call.method === "POST") {
      secretRows.push(call.body as Record<string, unknown>);
      return jsonFetchResponse([{ modelId: (call.body as Record<string, unknown>).modelId }]);
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest(
        {
          action: "createMany",
          displayName: "TokenHarbor",
          enabled: false,
          dailyTokenQuotaPerUser: 500000,
          realProvider: "custom",
          realBaseUrl: "https://tokenharbor.ai/v1",
          realModelIds: ["deepseek-v4.1-flash", "gpt-4.1-mini"],
          realApiKey: "sk-tokenharbor-secret",
        },
        token,
      ),
    );
    assert.equal(res.status, 201);
    const body = await res.json();
    assert.equal(body.models.length, 2);
    assert.equal(body.models[0].displayName, "TokenHarbor · deepseek-v4.1-flash");
    assert.equal(body.models[1].displayName, "TokenHarbor · gpt-4.1-mini");
    assert.doesNotMatch(JSON.stringify(body), /sk-tokenharbor-secret/);
    assert.equal(providerCalls, 1, "key should be validated once for the batch");
    assert.equal(modelRows.length, 2);
    assert.equal(secretRows.length, 2);
    assert.ok(secretRows.every((row) => row.realBaseUrl === "https://tokenharbor.ai/v1"));
    assert.ok(secretRows.every((row) => row.realApiKey === "sk-tokenharbor-secret"));
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("create fails without saving when the provider rejects the key", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.startsWith("https://api.openai.com/v1/chat/completions")) {
      return jsonFetchResponse(
        { error: { message: "Incorrect API key provided: sk-bad-secret" } },
        401,
      );
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest(
        {
          action: "create",
          displayName: "Bad Model",
          dailyTokenQuotaPerUser: 1000,
          realProvider: "openai",
          realModelId: "gpt-4.1-mini",
          realApiKey: "sk-bad-secret",
        },
        token,
      ),
    );
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error.code, "key_validation_failed");
    assert.doesNotMatch(JSON.stringify(body), /sk-bad-secret/);
    assert.equal(mock.calls.some((call) => call.url.includes("/rest/v1/")), false);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("update toggles enabled/quota/name without touching the secret", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let patchBody: Record<string, unknown> | null = null;
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.includes("/rest/v1/adminModels?id=eq.") && call.method === "PATCH") {
      patchBody = call.body as Record<string, unknown>;
      return jsonFetchResponse([
        {
          id: MODEL_ID,
          displayName: "Renamed",
          enabled: false,
          dailyTokenQuotaPerUser: 12345,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.includes("/rest/v1/adminModelSecrets") && call.method === "GET") {
      return jsonFetchResponse([{ modelId: MODEL_ID }]);
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest(
        { action: "update", id: MODEL_ID, displayName: "Renamed", enabled: false, dailyTokenQuotaPerUser: 12345 },
        token,
      ),
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.model.enabled, false);
    assert.equal(body.model.dailyTokenQuotaPerUser, 12345);
    assert.ok(patchBody);
    assert.equal((patchBody as Record<string, unknown>).enabled, false);
    assert.equal((patchBody as Record<string, unknown>).realApiKey, undefined);
    assert.equal(mock.calls.some((call) => call.method === "PATCH" && call.url.includes("adminModelSecrets")), false);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("replaceKey validates the new key and writes it without echoing it", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let patchBody: Record<string, unknown> | null = null;
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.startsWith("https://api.openai.com/v1/chat/completions")) {
      return jsonFetchResponse({ id: "ok", choices: [] });
    }
    if (call.url.includes("/rest/v1/adminModelSecrets") && call.method === "GET") {
      return jsonFetchResponse([{ realProvider: "openai", realModelId: "gpt-4.1-mini" }]);
    }
    if (call.url.includes("/rest/v1/adminModelSecrets") && call.method === "PATCH") {
      patchBody = call.body as Record<string, unknown>;
      return jsonFetchResponse([{ modelId: MODEL_ID }]);
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest({ action: "replaceKey", id: MODEL_ID, realApiKey: "sk-new-key" }, token),
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.deepEqual(body, { ok: true, keySet: true });
    assert.ok(patchBody);
    assert.equal((patchBody as Record<string, unknown>).realApiKey, "sk-new-key");
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("OpenCode free-model allowlist CRUD actions work with service role", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let insertedBody: Record<string, unknown> | null = null;
  let patchBody: Record<string, unknown> | null = null;
  let deleteUrl = "";
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.includes("/rest/v1/openCodeModelAllowlist") && call.method === "GET") {
      return jsonFetchResponse([
        {
          modelId: "deepseek-v4.1-flash-free",
          displayNameOverride: "Flash Free",
          enabled: true,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.endsWith("/rest/v1/openCodeModelAllowlist") && call.method === "POST") {
      insertedBody = call.body as Record<string, unknown>;
      return jsonFetchResponse([
        {
          modelId: "gpt-oss-free",
          displayNameOverride: null,
          enabled: true,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.includes("/rest/v1/openCodeModelAllowlist?modelId=eq.") && call.method === "PATCH") {
      patchBody = call.body as Record<string, unknown>;
      return jsonFetchResponse([
        {
          modelId: "deepseek-v4.1-flash-free",
          displayNameOverride: "Flash Free",
          enabled: false,
          createdAt: "2026-12-19T00:00:00.000Z",
        },
      ]);
    }
    if (call.url.includes("/rest/v1/openCodeModelAllowlist?modelId=eq.") && call.method === "DELETE") {
      deleteUrl = call.url;
      return new Response(null, { status: 204 });
    }
    return null;
  });
  try {
    const list = await handleAdminModels(adminRequest({ action: "listOpenCodeFreeModels" }, token));
    assert.equal(list.status, 200);
    const listBody = await list.json();
    assert.equal(listBody.models.length, 1);
    assert.equal(listBody.models[0].modelId, "deepseek-v4.1-flash-free");

    const create = await handleAdminModels(
      adminRequest(
        { action: "createOpenCodeFreeModel", modelId: "gpt-oss-free", displayNameOverride: "" },
        token,
      ),
    );
    assert.equal(create.status, 201);
    assert.ok(insertedBody);
    assert.equal((insertedBody as Record<string, unknown>).modelId, "gpt-oss-free");
    assert.equal((insertedBody as Record<string, unknown>).displayNameOverride, null);
    assert.equal((insertedBody as Record<string, unknown>).enabled, true);

    const update = await handleAdminModels(
      adminRequest(
        {
          action: "updateOpenCodeFreeModel",
          modelId: "deepseek-v4.1-flash-free",
          enabled: false,
          displayNameOverride: "Flash Free",
        },
        token,
      ),
    );
    assert.equal(update.status, 200);
    assert.ok(patchBody);
    assert.equal((patchBody as Record<string, unknown>).enabled, false);
    assert.equal((patchBody as Record<string, unknown>).displayNameOverride, "Flash Free");

    const del = await handleAdminModels(
      adminRequest({ action: "deleteOpenCodeFreeModel", modelId: "gpt-oss-free" }, token),
    );
    assert.equal(del.status, 200);
    assert.match(deleteUrl, /openCodeModelAllowlist\?modelId=eq\.gpt-oss-free/);

    const bad = await handleAdminModels(
      adminRequest({ action: "createOpenCodeFreeModel", modelId: "   " }, token),
    );
    assert.equal(bad.status, 400);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("createReleaseUpload returns a signed upload target and deleteReleaseObject removes it", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let deletedUrl = "";
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url === `${SUPABASE_URL}/storage/v1/object/upload/sign/app-releases/releases/36/app-release.apk` && call.method === "POST") {
      return jsonFetchResponse({
        url: "/object/upload/sign/app-releases/releases/36/app-release.apk?token=signed-token-123",
      });
    }
    if (call.url === `${SUPABASE_URL}/storage/v1/object/app-releases/releases/36/app-release.apk` && call.method === "DELETE") {
      deletedUrl = call.url;
      return jsonFetchResponse({ ok: true });
    }
    return null;
  });
  try {
    const res = await handleAdminModels(adminRequest({ action: "createReleaseUpload", versionCode: 36 }, token));
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.path, "releases/36/app-release.apk");
    assert.equal(body.token, "signed-token-123");
    assert.match(body.signedUploadUrl, /token=signed-token-123/);
    assert.match(body.publicUrl, /\/storage\/v1\/object\/public\/app-releases\/releases\/36\/app-release\.apk$/);

    const del = await handleAdminModels(adminRequest({ action: "deleteReleaseObject", versionCode: 36 }, token));
    assert.equal(del.status, 200);
    assert.equal(deletedUrl, `${SUPABASE_URL}/storage/v1/object/app-releases/releases/36/app-release.apk`);

    const bad = await handleAdminModels(adminRequest({ action: "createReleaseUpload", versionCode: "abc" }, token));
    assert.equal(bad.status, 400);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("setDefaultAdminModel sets one explicit default via RPC and can clear it", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  let rpcBody: Record<string, unknown> | null = null;
  let cleared = false;
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.includes("/rest/v1/adminModels?id=eq.") && call.method === "GET") {
      return jsonFetchResponse([
        {
          id: MODEL_ID,
          displayName: "Included GPT",
          enabled: true,
          dailyTokenQuotaPerUser: 500000,
          isDefault: false,
        },
      ]);
    }
    if (call.url.includes("/rest/v1/rpc/set_admin_model_default")) {
      rpcBody = call.body as Record<string, unknown>;
      return jsonFetchResponse({
        id: MODEL_ID,
        displayName: "Included GPT",
        enabled: true,
        dailyTokenQuotaPerUser: 500000,
        isDefault: true,
      });
    }
    if (call.url.includes("/rest/v1/adminModels?isDefault=eq.true") && call.method === "PATCH") {
      cleared = true;
      return jsonFetchResponse([]);
    }
    if (call.url.includes("/rest/v1/adminModelSecrets") && call.method === "GET") {
      return jsonFetchResponse([{ modelId: MODEL_ID }]);
    }
    return null;
  });
  try {
    const res = await handleAdminModels(
      adminRequest({ action: "setDefaultAdminModel", id: MODEL_ID, isDefault: true }, token),
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.model.isDefault, true);
    assert.ok(rpcBody);
    assert.equal((rpcBody as Record<string, unknown>).p_model_id, MODEL_ID);

    const clearRes = await handleAdminModels(
      adminRequest({ action: "setDefaultAdminModel", id: MODEL_ID, isDefault: false }, token),
    );
    assert.equal(clearRes.status, 200);
    assert.equal(cleared, true);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});

test("delete removes the model row and usage summary proxies the aggregate RPC", async () => {
  clearFirebaseJwksCache();
  const { key, token } = await adminToken();
  const mock = mockFetch((call) => {
    if (call.url === FIREBASE_JWKS_URL) return jsonFetchResponse({ keys: [key.publicJwk] });
    if (call.url.includes("/rest/v1/adminModels?id=eq.") && call.method === "DELETE") {
      return new Response(null, { status: 204 });
    }
    if (call.url.includes("/rest/v1/rpc/admin_usage_summary")) {
      return jsonFetchResponse([{ modelId: MODEL_ID, displayName: "Included", tokensUsed: 99 }]);
    }
    return null;
  });
  try {
    const del = await handleAdminModels(adminRequest({ action: "delete", id: MODEL_ID }, token));
    assert.equal(del.status, 200);
    assert.deepEqual(await del.json(), { ok: true });

    const usage = await handleAdminModels(adminRequest({ action: "usageSummary" }, token));
    assert.equal(usage.status, 200);
    const usageBody = await usage.json();
    assert.equal(usageBody.models[0].tokensUsed, 99);
  } finally {
    clearFirebaseJwksCache();
    mock.restore();
  }
});
