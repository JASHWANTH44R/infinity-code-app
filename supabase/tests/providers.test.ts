import test from "node:test";
import assert from "node:assert/strict";
import {
  buildUpstreamRequest,
  convertAnthropicResponseToOpenAi,
  createAnthropicToOpenAiStream,
  emptyUsage,
  extractOpenAiUsage,
  listProviderModels,
  normaliseCustomBaseUrl,
  validateProviderKey,
} from "../functions/_shared/providers.ts";

test("OpenAI-compatible request overrides model and requests stream usage", () => {
  const req = buildUpstreamRequest(
    "openai",
    "gpt-4.1-mini",
    "sk-test",
    {
      model: "public-model-id",
      messages: [{ role: "user", content: "hi" }],
      temperature: 0.2,
      stream_options: { include_usage: false },
    },
    true,
  );
  assert.equal(req.url, "https://api.openai.com/v1/chat/completions");
  assert.equal(req.headers.Authorization, "Bearer sk-test");
  assert.equal(req.body.model, "gpt-4.1-mini");
  assert.equal(req.body.stream, true);
  assert.deepEqual(req.body.stream_options, { include_usage: true });
});

test("Gemini uses its OpenAI-compatible endpoint with bearer auth", () => {
  const req = buildUpstreamRequest(
    "gemini",
    "gemini-2.0-flash",
    "gm-key",
    { messages: [{ role: "user", content: "hi" }] },
    false,
  );
  assert.equal(req.url, "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions");
  assert.equal(req.headers.Authorization, "Bearer gm-key");
  assert.equal(req.body.stream, false);
});

test("Custom OpenAI-compatible provider uses the stored HTTPS base URL", () => {
  const req = buildUpstreamRequest(
    "custom",
    "my-model",
    "sk-custom",
    { model: "public-id", messages: [{ role: "user", content: "hi" }] },
    true,
    "https://api.example.com/v1/",
  );
  assert.equal(req.url, "https://api.example.com/v1/chat/completions");
  assert.equal(req.headers.Authorization, "Bearer sk-custom");
  assert.equal(req.body.model, "my-model");
  assert.equal(req.body.stream, true);
  assert.deepEqual(req.body.stream_options, { include_usage: true });
});

test("Custom base URL rejects http, localhost, private IPs and credentials", () => {
  assert.equal(normaliseCustomBaseUrl("https://api.example.com/v1/"), "https://api.example.com/v1");
  for (const bad of [
    "http://api.example.com/v1",
    "https://localhost:8080/v1",
    "https://127.0.0.1/v1",
    "https://192.168.1.5/v1",
    "https://10.0.0.2/v1",
    "https://[::1]/v1",
    "https://[0:0:0:0:0:0:0:1]/v1",
    "https://[fc00::1]/v1",
    "https://[fd12:3456::1]/v1",
    "https://[fe80::1]/v1",
    "https://[::ffff:127.0.0.1]/v1",
    "https://100.64.0.1/v1",
    "https://user:pass@api.example.com/v1",
    "not-a-url",
  ]) {
    assert.throws(() => normaliseCustomBaseUrl(bad), `expected reject: ${bad}`);
  }
  assert.throws(() => buildUpstreamRequest("custom", "m", "k", { messages: [] }, false, ""), /Base URL/);
});

test("Anthropic request merges consecutive tool messages into a single user turn", () => {
  const req = buildUpstreamRequest(
    "anthropic",
    "claude-sonnet-4-5",
    "sk-ant-test",
    {
      messages: [
        { role: "user", content: "Check files" },
        {
          role: "assistant",
          content: "",
          tool_calls: [
            { id: "t1", type: "function", function: { name: "a", arguments: "{}" } },
            { id: "t2", type: "function", function: { name: "b", arguments: "{}" } },
          ],
        },
        { role: "tool", tool_call_id: "t1", content: "res1" },
        { role: "tool", tool_call_id: "t2", content: "res2" },
      ],
    },
    false,
  );
  const messages = req.body.messages as Array<{ role: string; content: Array<{ type: string; tool_use_id?: string }> }>;
  assert.equal(messages.length, 3);
  assert.equal(messages[2].role, "user");
  assert.equal(messages[2].content.length, 2);
  assert.equal(messages[2].content[0].tool_use_id, "t1");
  assert.equal(messages[2].content[1].tool_use_id, "t2");
});

test("validateProviderKey validates a custom provider through its base URL", async () => {
  let calledUrl = "";
  const fakeFetch = (async (url: string) => {
    calledUrl = String(url);
    return new Response(JSON.stringify({ id: "ok" }), { status: 200 });
  }) as unknown as typeof fetch;
  const ok = await validateProviderKey(
    "custom",
    "my-model",
    "sk-custom",
    fakeFetch,
    "https://api.example.com/v1",
  );
  assert.equal(ok.ok, true);
  assert.equal(calledUrl, "https://api.example.com/v1/chat/completions");

  const bad = await validateProviderKey(
    "custom",
    "my-model",
    "sk-custom",
    fakeFetch,
    "http://localhost:1234/v1",
  );
  assert.equal(bad.ok, false);
  assert.match(bad.message || "", /https/i);
});

test("listProviderModels fetches and normalises models from an OpenAI-compatible endpoint", async () => {
  let calledUrl = "";
  let authHeader = "";
  const fakeFetch = (async (url: string, init?: RequestInit) => {
    calledUrl = String(url);
    authHeader = String((init?.headers as Record<string, string>)?.Authorization || "");
    return new Response(
      JSON.stringify({
        object: "list",
        data: [
          { id: "deepseek-v4.1-flash", name: "DeepSeek V4.1 Flash" },
          { id: "gpt-5-mini", display_name: "GPT-5 mini" },
          { id: "deepseek-v4.1-flash" },
        ],
      }),
      { status: 200 },
    );
  }) as unknown as typeof fetch;

  const result = await listProviderModels(
    "custom",
    "sk-custom-key",
    fakeFetch,
    "https://tokenharbor.ai/v1/",
  );
  assert.equal(result.ok, true);
  assert.equal(calledUrl, "https://tokenharbor.ai/v1/models");
  assert.equal(authHeader, "Bearer sk-custom-key");
  assert.deepEqual(result.models?.map((model) => model.id), ["deepseek-v4.1-flash", "gpt-5-mini"]);
  assert.equal(result.models?.[0].name, "DeepSeek V4.1 Flash");
});

test("listProviderModels captures only real provider metadata fields", async () => {
  const fakeFetch = (async () =>
    new Response(
      JSON.stringify({
        data: [
          {
            id: "deepseek-v4-flash:free",
            label: "DeepSeek V4 Flash (Free)",
            context_length: 1000000,
            tool_call: true,
            function_call: true,
            reasoning: {},
            status: " active ",
          },
          {
            id: "no-meta",
            limit: { context: 128000, output: 8192 },
            capabilities: { vision: true, tools: false },
            supports_reasoning: false,
          },
          { id: "bogus", context_length: -5, max_output_tokens: "abc" },
        ],
      }),
      { status: 200 },
    )) as unknown as typeof fetch;
  const result = await listProviderModels("custom", "sk-key", fakeFetch, "https://tokenharbor.ai/v1");
  assert.equal(result.ok, true);
  const byId = new Map((result.models || []).map((model) => [model.id, model]));
  const free = byId.get("deepseek-v4-flash:free")!;
  assert.equal(free.name, "DeepSeek V4 Flash (Free)");
  assert.equal(free.contextWindow, 1000000);
  assert.equal(free.supportsTools, true);
  assert.equal(free.supportsReasoning, undefined);
  assert.equal(free.status, "active");
  assert.equal("maxOutputTokens" in free, false);
  const limited = byId.get("no-meta")!;
  assert.equal(limited.contextWindow, 128000);
  assert.equal(limited.maxOutputTokens, 8192);
  assert.equal(limited.supportsVision, true);
  assert.equal(limited.supportsTools, false);
  assert.equal(limited.supportsReasoning, false);
  const bogus = byId.get("bogus")!;
  assert.equal("contextWindow" in bogus, false);
  assert.equal("maxOutputTokens" in bogus, false);
});

test("listProviderModels supports Anthropic headers and Gemini-style models arrays", async () => {
  let anthropicHeaders: Record<string, string> = {};
  const anthropicFetch = (async (_url: string, init?: RequestInit) => {
    anthropicHeaders = init?.headers as Record<string, string>;
    return new Response(JSON.stringify({ data: [{ id: "claude-sonnet-4-5", display_name: "Claude Sonnet 4.5" }] }), {
      status: 200,
    });
  }) as unknown as typeof fetch;
  const anthropic = await listProviderModels("anthropic", "sk-ant", anthropicFetch);
  assert.equal(anthropic.ok, true);
  assert.equal(anthropicHeaders["x-api-key"], "sk-ant");
  assert.equal(anthropicHeaders["anthropic-version"], "2023-06-01");
  assert.equal(anthropic.models?.[0].id, "claude-sonnet-4-5");

  const geminiFetch = (async () =>
    new Response(JSON.stringify({ models: [{ name: "models/gemini-2.5-flash" }] }), { status: 200 })) as unknown as typeof fetch;
  const gemini = await listProviderModels("gemini", "gm-key", geminiFetch);
  assert.equal(gemini.ok, true);
  assert.deepEqual(gemini.models?.map((model) => model.id), ["gemini-2.5-flash"]);
});

test("listProviderModels rejects invalid custom URLs and redacts provider errors", async () => {
  const bad = await listProviderModels("custom", "sk-secret", fetch, "http://localhost:1234/v1");
  assert.equal(bad.ok, false);
  assert.match(bad.message || "", /https/i);

  const failingFetch = (async () =>
    new Response(JSON.stringify({ error: { message: "Invalid key sk-secret-123" } }), { status: 401 })) as unknown as typeof fetch;
  const failed = await listProviderModels("openai", "sk-secret-123", failingFetch);
  assert.equal(failed.ok, false);
  assert.match(failed.message || "", /HTTP 401/);
  assert.doesNotMatch(failed.message || "", /sk-secret-123/);
});

test("Anthropic request converts system, messages, tools and stop", () => {
  const req = buildUpstreamRequest(
    "anthropic",
    "claude-sonnet-4-5",
    "sk-ant",
    {
      messages: [
        { role: "system", content: "Be concise." },
        { role: "user", content: "Hello" },
      ],
      max_tokens: 256,
      temperature: 0.3,
      tools: [
        {
          type: "function",
          function: {
            name: "read_file",
            description: "Read a file",
            parameters: { type: "object", properties: { path: { type: "string" } } },
          },
        },
      ],
      tool_choice: "auto",
      stop: "END",
    },
    true,
  );
  assert.equal(req.url, "https://api.anthropic.com/v1/messages");
  assert.equal(req.headers["x-api-key"], "sk-ant");
  assert.equal(req.body.model, "claude-sonnet-4-5");
  assert.equal(req.body.system, "Be concise.");
  assert.equal(req.body.max_tokens, 256);
  assert.equal(req.body.stream, true);
  assert.equal((req.body.messages as unknown[]).length, 1);
  assert.equal((req.body.tools as unknown[]).length, 1);
  assert.deepEqual(req.body.tool_choice, { type: "auto" });
  assert.deepEqual(req.body.stop_sequences, ["END"]);
});

test("Anthropic non-stream response converts to OpenAI shape with usage", () => {
  const converted = convertAnthropicResponseToOpenAi(
    {
      id: "msg_1",
      type: "message",
      role: "assistant",
      content: [
        { type: "text", text: "Hello " },
        { type: "tool_use", id: "toolu_1", name: "read_file", input: { path: "a.txt" } },
      ],
      stop_reason: "tool_use",
      usage: { input_tokens: 12, output_tokens: 7 },
    },
    "public-model-id",
  );
  assert.equal(converted.body.model, "public-model-id");
  assert.equal(converted.usage.totalTokens, 19);
  const choices = converted.body.choices as any[];
  assert.equal(choices[0].finish_reason, "tool_calls");
  assert.equal(choices[0].message.content, "Hello ");
  assert.equal(choices[0].message.tool_calls[0].function.name, "read_file");
  assert.equal((converted.body.usage as any).total_tokens, 19);
});

test("Anthropic SSE stream is translated into OpenAI chunks including usage", async () => {
  const events = [
    `event: message_start\ndata: {"type":"message_start","message":{"id":"msg_2","usage":{"input_tokens":10}}}\n\n`,
    `event: content_block_start\ndata: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}\n\n`,
    `event: content_block_delta\ndata: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hi"}}\n\n`,
    `event: content_block_delta\ndata: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":" there"}}\n\n`,
    `event: message_delta\ndata: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}\n\n`,
    `event: message_stop\ndata: {"type":"message_stop"}\n\n`,
  ];
  const encoder = new TextEncoder();
  const upstream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const event of events) controller.enqueue(encoder.encode(event));
      controller.close();
    },
  });
  const state = { usage: emptyUsage(), text: "" };
  const output = createAnthropicToOpenAiStream(upstream, "public-model", state);
  const text = await new Response(output).text();
  assert.match(text, /"role":"assistant"/);
  assert.match(text, /"content":"Hi"/);
  assert.match(text, /"content":" there"/);
  assert.match(text, /"finish_reason":"stop"/);
  assert.match(text, /"total_tokens":13/);
  assert.match(text, /data: \[DONE\]/);
});

test("extractOpenAiUsage reads streamed usage chunks", () => {
  const usage = extractOpenAiUsage({
    choices: [],
    usage: { prompt_tokens: 4, completion_tokens: 6, total_tokens: 10 },
  });
  assert.deepEqual(usage, { promptTokens: 4, completionTokens: 6, totalTokens: 10 });
  assert.equal(extractOpenAiUsage({ choices: [] }), null);
});

test("validateProviderKey performs a real call and redacts the key on failure", async () => {
  let calledUrl = "";
  const okFetch = (async (url: string) => {
    calledUrl = String(url);
    return new Response(JSON.stringify({ id: "ok" }), { status: 200 });
  }) as unknown as typeof fetch;
  const ok = await validateProviderKey("openai", "gpt-4.1-mini", "sk-secret-key", okFetch);
  assert.equal(ok.ok, true);
  assert.equal(calledUrl, "https://api.openai.com/v1/chat/completions");

  const failFetch = (async () =>
    new Response(JSON.stringify({ error: { message: "Incorrect API key provided: sk-secret-key" } }), {
      status: 401,
    })) as unknown as typeof fetch;
  const failed = await validateProviderKey("openai", "gpt-4.1-mini", "sk-secret-key", failFetch);
  assert.equal(failed.ok, false);
  assert.match(failed.message || "", /HTTP 401/);
  assert.doesNotMatch(failed.message || "", /sk-secret-key/);
});

test("validateProviderKey retries with max_completion_tokens when max_tokens is rejected", async () => {
  const bodies: any[] = [];
  const fetchImpl = (async (_url: string, init?: RequestInit) => {
    const body = JSON.parse(String(init?.body || "{}"));
    bodies.push(body);
    if (bodies.length === 1) {
      return new Response(JSON.stringify({ error: { message: "Unsupported parameter: 'max_tokens'" } }), {
        status: 400,
      });
    }
    return new Response(JSON.stringify({ id: "ok" }), { status: 200 });
  }) as unknown as typeof fetch;
  const result = await validateProviderKey("openai", "o4-mini", "sk-test", fetchImpl);
  assert.equal(result.ok, true);
  assert.equal(bodies.length, 2);
  assert.equal(bodies[1].max_completion_tokens, 16);
});
