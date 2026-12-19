import test from "node:test";
import assert from "node:assert/strict";
import { handleChatProxy } from "../functions/chat-proxy/index.ts";
import {
  jsonFetchResponse,
  makeSupabaseToken,
  sseResponse,
  withEnv,
} from "./helpers.ts";

const SUPABASE_URL = "https://demo.supabase.co";
const SERVICE_KEY = "service-role-secret";
const PUBLISHABLE_KEY = "sb_publishable_demo";
const MODEL_ID = "22222222-2222-4222-8222-222222222222";

const envReset = withEnv({
  SUPABASE_URL,
  SUPABASE_SERVICE_ROLE_KEY: SERVICE_KEY,
  SUPABASE_ANON_KEY: PUBLISHABLE_KEY,
});
process.on("exit", envReset);

function chatRequest(body: Record<string, unknown>, token?: string): Request {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    apikey: PUBLISHABLE_KEY,
  };
  if (token !== undefined) headers.Authorization = `Bearer ${token}`;
  else headers.Authorization = `Bearer ${makeSupabaseToken()}`;
  return new Request(`${SUPABASE_URL}/functions/v1/chat-proxy/v1/chat/completions`, {
    method: "POST",
    headers,
    body: JSON.stringify({ model: MODEL_ID, messages: [{ role: "user", content: "Hi" }], stream: true, ...body }),
  });
}

type Router = (url: string, init?: RequestInit) => Response | Promise<Response> | null;

function mockFetch(router: Router) {
  const calls: { url: string; init?: RequestInit }[] = [];
  const original = globalThis.fetch;
  globalThis.fetch = (async (input: any, init?: RequestInit) => {
    const url = typeof input === "string" ? input : String(input.url);
    calls.push({ url, init });
    const response = await router(url, init);
    if (!response) throw new Error(`Unexpected fetch: ${url}`);
    return response;
  }) as typeof fetch;
  return {
    calls,
    restore: () => {
      globalThis.fetch = original;
    },
  };
}

function baseRouter(overrides: Partial<Record<string, () => Response | Promise<Response>>> = {}): Router {
  return (url, init) => {
    for (const [prefix, handler] of Object.entries(overrides)) {
      if (handler && url.startsWith(prefix)) return handler();
    }
    if (url.includes("/rest/v1/adminModels?id=eq.") && url.includes("select=enabled")) {
      return jsonFetchResponse([{ enabled: true }]);
    }
    if (url.includes("/rest/v1/adminModels?id=eq.")) {
      return jsonFetchResponse([
        {
          id: MODEL_ID,
          displayName: "Demo Model",
          enabled: true,
          dailyTokenQuotaPerUser: 500000,
        },
      ]);
    }
    if (url.includes("/rest/v1/rpc/check_rate_limit")) {
      return jsonFetchResponse({ allowed: true, count: 1, limit: 30, retryAfterSeconds: 60 });
    }
    if (url.includes("/rest/v1/rpc/reserve_usage")) {
      return jsonFetchResponse({ allowed: true, tokensUsed: 100, quota: 500000, reserved: 100 });
    }
    if (url.includes("/rest/v1/adminModelSecrets")) {
      return jsonFetchResponse([
        {
          realProvider: "openai",
          realModelId: "gpt-4.1-mini",
          realApiKey: "sk-real-provider-key",
        },
      ]);
    }
    if (url.includes("/rest/v1/rpc/adjust_usage")) {
      return jsonFetchResponse(100);
    }
    if (url === "https://api.openai.com/v1/chat/completions") {
      return sseResponse([
        'data: {"id":"chatcmpl-1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"role":"assistant","content":"Hello"},"finish_reason":null}]}\n\n',
        'data: {"id":"chatcmpl-1","object":"chat.completion.chunk","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":15,"total_tokens":25}}\n\n',
        "data: [DONE]\n\n",
      ]);
    }
    return null;
  };
}

test("rejects missing/invalid/expired tokens before any database or provider call", async () => {
  const mock = mockFetch(baseRouter());
  try {
    const missing = await handleChatProxy(
      new Request(`${SUPABASE_URL}/functions/v1/chat-proxy`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ model: MODEL_ID, messages: [] }),
      }),
    );
    assert.equal(missing.status, 401);
    assert.equal((await missing.json()).error.code, "invalid_token");

    const expiredToken = makeSupabaseToken({
      exp: Math.floor(Date.now() / 1000) - 10,
    });
    const expired = await handleChatProxy(chatRequest({}, expiredToken));
    assert.equal(expired.status, 401);

    const wrongRole = makeSupabaseToken({ role: "anon" });
    const wrongRoleRes = await handleChatProxy(chatRequest({}, wrongRole));
    assert.equal(wrongRoleRes.status, 401);

    assert.equal(mock.calls.length, 0);
  } finally {
    mock.restore();
  }
});

test("rejects a disabled model with a typed error and never calls the provider", async () => {
  const mock = mockFetch(
    baseRouter({
      [`${SUPABASE_URL}/rest/v1/adminModels?id=eq.${MODEL_ID}`]: () =>
        jsonFetchResponse([
          {
            id: MODEL_ID,
            displayName: "Disabled",
            enabled: false,
            dailyTokenQuotaPerUser: 1000,
          },
        ]),
    }),
  );
  try {
    const res = await handleChatProxy(chatRequest({}));
    assert.equal(res.status, 403);
    const body = await res.json();
    assert.equal(body.error.code, "model_disabled");
    assert.match(body.error.message, /disabled/i);
    assert.equal(mock.calls.some((call) => call.url.includes("api.openai.com")), false);
    assert.equal(mock.calls.some((call) => call.url.includes("adminModelSecrets")), false);
  } finally {
    mock.restore();
  }
});

test("returns the exact quota-exceeded message when daily quota is exhausted", async () => {
  const mock = mockFetch(
    baseRouter({
      [`${SUPABASE_URL}/rest/v1/rpc/reserve_usage`]: () =>
        jsonFetchResponse({ allowed: false, tokensUsed: 500000, quota: 500000 }),
    }),
  );
  try {
    const res = await handleChatProxy(chatRequest({}));
    assert.equal(res.status, 429);
    const body = await res.json();
    assert.equal(body.error.code, "daily_quota_exceeded");
    assert.equal(
      body.error.message,
      "Daily limit reached for this model — try again tomorrow, or use your own key",
    );
    assert.equal(mock.calls.some((call) => call.url.includes("api.openai.com")), false);
  } finally {
    mock.restore();
  }
});

test("returns a typed rate-limit error independent of quota", async () => {
  const mock = mockFetch(
    baseRouter({
      [`${SUPABASE_URL}/rest/v1/rpc/check_rate_limit`]: () =>
        jsonFetchResponse({ allowed: false, count: 31, limit: 30, retryAfterSeconds: 42 }),
    }),
  );
  try {
    const res = await handleChatProxy(chatRequest({}));
    assert.equal(res.status, 429);
    assert.equal(res.headers.get("Retry-After"), "42");
    const body = await res.json();
    assert.equal(body.error.code, "rate_limited");
    assert.equal(mock.calls.some((call) => call.url.includes("reserve_usage")), false);
  } finally {
    mock.restore();
  }
});

test("streams SSE through, rewrites model, captures usage and reconciles quota", async () => {
  const mock = mockFetch(baseRouter());
  try {
    const res = await handleChatProxy(chatRequest({}));
    assert.equal(res.status, 200);
    assert.match(res.headers.get("Content-Type") || "", /text\/event-stream/);
    const text = await res.text();
    assert.match(text, /"content":"Hello"/);
    assert.match(text, /data: \[DONE\]/);
    assert.doesNotMatch(text, /sk-real-provider-key/);

    const providerCall = mock.calls.find((call) => call.url.includes("api.openai.com"));
    assert.ok(providerCall);
    const upstreamBody = JSON.parse(String(providerCall.init?.body));
    assert.equal(upstreamBody.model, "gpt-4.1-mini");
    assert.deepEqual(upstreamBody.stream_options, { include_usage: true });
    assert.equal((providerCall.init?.headers as Record<string, string>).Authorization, "Bearer sk-real-provider-key");

    const adjustCall = mock.calls.find((call) => call.url.includes("rpc/adjust_usage"));
    assert.ok(adjustCall);
    const adjustBody = JSON.parse(String(adjustCall.init?.body));
    assert.equal(adjustBody.p_delta, 25 - 100);
    assert.equal(adjustBody.p_uid, "11111111-1111-4111-8111-111111111111");
  } finally {
    mock.restore();
  }
});

test("non-stream responses are returned as OpenAI JSON and billed from usage", async () => {
  const mock = mockFetch(
    baseRouter({
      "https://api.openai.com/v1/chat/completions": () =>
        jsonFetchResponse({
          id: "chatcmpl-1",
          object: "chat.completion",
          choices: [{ index: 0, message: { role: "assistant", content: "Hi" }, finish_reason: "stop" }],
          usage: { prompt_tokens: 5, completion_tokens: 7, total_tokens: 12 },
        }),
    }),
  );
  try {
    const res = await handleChatProxy(chatRequest({ stream: false }));
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.choices[0].message.content, "Hi");
    const adjustCall = mock.calls.find((call) => call.url.includes("rpc/adjust_usage"));
    assert.ok(adjustCall);
    assert.equal(JSON.parse(String(adjustCall.init?.body)).p_delta, 12 - 100);
  } finally {
    mock.restore();
  }
});

test("admin disabling a model mid-stream aborts the stream with a typed error", async () => {
  const envReset2 = withEnv({ CHAT_ENABLED_RECHECK_MS: "0" });
  let enabledChecks = 0;
  const mock = mockFetch((url) => {
    if (url.includes("/rest/v1/adminModels?id=eq.") && url.includes("select=enabled")) {
      enabledChecks += 1;
      return jsonFetchResponse([{ enabled: enabledChecks === 1 }]);
    }
    if (url.includes("/rest/v1/adminModels?id=eq.")) {
      return jsonFetchResponse([
        { id: MODEL_ID, displayName: "Demo", enabled: true, dailyTokenQuotaPerUser: 500000 },
      ]);
    }
    if (url.includes("/rest/v1/rpc/check_rate_limit")) {
      return jsonFetchResponse({ allowed: true, count: 1, limit: 30, retryAfterSeconds: 60 });
    }
    if (url.includes("/rest/v1/rpc/reserve_usage")) {
      return jsonFetchResponse({ allowed: true, tokensUsed: 100, quota: 500000, reserved: 100 });
    }
    if (url.includes("/rest/v1/adminModelSecrets")) {
      return jsonFetchResponse([
        { realProvider: "openai", realModelId: "gpt-4.1-mini", realApiKey: "sk-key" },
      ]);
    }
    if (url.includes("/rest/v1/rpc/adjust_usage")) return jsonFetchResponse(0);
    if (url === "https://api.openai.com/v1/chat/completions") {
      return sseResponse([
        'data: {"choices":[{"index":0,"delta":{"content":"First"}}]}\n\n',
        'data: {"choices":[{"index":0,"delta":{"content":"Second"}}]}\n\n',
        'data: {"choices":[],"usage":{"prompt_tokens":2,"completion_tokens":4,"total_tokens":6}}\n\n',
        "data: [DONE]\n\n",
      ]);
    }
    return null;
  });
  try {
    const res = await handleChatProxy(chatRequest({}));
    assert.equal(res.status, 200);
    const text = await res.text();
    assert.match(text, /model_disabled/);
    assert.ok(enabledChecks >= 2);
    const adjustCall = mock.calls.find((call) => call.url.includes("rpc/adjust_usage"));
    assert.ok(adjustCall);
  } finally {
    envReset2();
    mock.restore();
  }
});

test("upstream errors release the reservation and redact the provider key", async () => {
  const mock = mockFetch(
    baseRouter({
      "https://api.openai.com/v1/chat/completions": () =>
        jsonFetchResponse(
          { error: { message: "Incorrect API key provided: sk-real-provider-key" } },
          401,
        ),
    }),
  );
  try {
    const res = await handleChatProxy(chatRequest({}));
    assert.equal(res.status, 502);
    const body = await res.json();
    assert.equal(body.error.code, "upstream_error");
    assert.doesNotMatch(JSON.stringify(body), /sk-real-provider-key/);
    const adjustCall = mock.calls.find((call) => call.url.includes("rpc/adjust_usage"));
    assert.ok(adjustCall);
    assert.equal(JSON.parse(String(adjustCall.init?.body)).p_delta, -100);
  } finally {
    mock.restore();
  }
});
