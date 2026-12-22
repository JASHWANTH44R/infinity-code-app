// Provider registry and request/response translation for the admin-model proxy.
//
// OpenAI-compatible providers are forwarded directly (SSE or JSON). Anthropic's
// Messages API is translated in both directions so OpenCode always sees an
// OpenAI-compatible chat-completions API.

import { redactSecret } from "./http.ts";

export type ProviderKind = "openai" | "anthropic";

export type ProviderDef = {
  id: string;
  label: string;
  kind: ProviderKind;
  baseUrl: string;
};

export const PROVIDER_LIST: ProviderDef[] = [
  { id: "openai", label: "OpenAI", kind: "openai", baseUrl: "https://api.openai.com/v1" },
  { id: "openrouter", label: "OpenRouter", kind: "openai", baseUrl: "https://openrouter.ai/api/v1" },
  { id: "deepseek", label: "DeepSeek", kind: "openai", baseUrl: "https://api.deepseek.com/v1" },
  { id: "groq", label: "Groq", kind: "openai", baseUrl: "https://api.groq.com/openai/v1" },
  { id: "mistral", label: "Mistral", kind: "openai", baseUrl: "https://api.mistral.ai/v1" },
  { id: "together", label: "Together AI", kind: "openai", baseUrl: "https://api.together.xyz/v1" },
  { id: "xai", label: "xAI", kind: "openai", baseUrl: "https://api.x.ai/v1" },
  {
    id: "gemini",
    label: "Google Gemini",
    kind: "openai",
    baseUrl: "https://generativelanguage.googleapis.com/v1beta/openai",
  },
  { id: "anthropic", label: "Anthropic", kind: "anthropic", baseUrl: "https://api.anthropic.com/v1" },
  { id: "custom", label: "Custom OpenAI-Compatible", kind: "openai", baseUrl: "" },
];

export const ANTHROPIC_VERSION = "2023-06-01";

export function getProvider(id: string): ProviderDef | undefined {
  return PROVIDER_LIST.find((provider) => provider.id === id);
}

/**
 * Validates an admin-supplied custom OpenAI-compatible base URL. Only public HTTPS
 * endpoints are allowed so the proxy cannot be pointed at localhost or private networks.
 */
export function normaliseCustomBaseUrl(raw: string): string {
  const trimmed = String(raw || "").trim().replace(/\/+$/, "");
  if (!trimmed) throw new Error("Base URL is required for a custom provider.");
  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    throw new Error("Base URL is not a valid URL.");
  }
  if (parsed.protocol !== "https:") {
    throw new Error("Custom provider base URL must start with https://.");
  }
  if (parsed.username || parsed.password) {
    throw new Error("Custom provider base URL must not contain credentials.");
  }
  const rawHost = parsed.hostname.toLowerCase();
  const host = rawHost.startsWith("[") && rawHost.endsWith("]")
    ? rawHost.slice(1, -1)
    : rawHost;
  const isPrivateIpv4 = (addr: string) =>
    /^127\./.test(addr) ||
    /^10\./.test(addr) ||
    /^192\.168\./.test(addr) ||
    /^169\.254\./.test(addr) ||
    /^172\.(1[6-9]|2\d|3[0-1])\./.test(addr) ||
    /^0\./.test(addr) ||
    /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(addr);
  const isIpv6Literal = host.includes(":");
  const isPrivateIpv6 = isIpv6Literal && (
    host === "::" ||
    host === "::1" ||
    /^(0+:){7}0*1$/.test(host) ||
    /^(0+:){7}0+$/.test(host) ||
    /^fc[0-9a-f]{2}:/.test(host) ||
    /^fd[0-9a-f]{2}:/.test(host) ||
    /^fe[89ab][0-9a-f]:/.test(host) ||
    /^::ffff:/.test(host)
  );
  const isPrivate =
    host === "localhost" ||
    host.endsWith(".localhost") ||
    host.endsWith(".local") ||
    host.endsWith(".internal") ||
    isPrivateIpv4(host) ||
    isPrivateIpv6;
  if (isPrivate || (!isIpv6Literal && !host.includes("."))) {
    throw new Error("Custom provider base URL must be a public HTTPS endpoint.");
  }
  return trimmed;
}

export type UpstreamRequest = {
  url: string;
  headers: Record<string, string>;
  body: Record<string, unknown>;
  kind: ProviderKind;
};

type OpenAiMessage = {
  role?: string;
  content?: unknown;
  tool_calls?: unknown;
  tool_call_id?: string;
  name?: string;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function contentToAnthropic(content: unknown): unknown {
  if (typeof content === "string") return content;
  if (!Array.isArray(content)) return content === undefined || content === null ? "" : String(content);
  const blocks: unknown[] = [];
  for (const part of content) {
    if (typeof part === "string") {
      blocks.push({ type: "text", text: part });
      continue;
    }
    if (!isRecord(part)) continue;
    const type = String(part.type || "");
    if (type === "text" || type === "input_text") {
      blocks.push({ type: "text", text: String(part.text || "") });
    } else if (type === "image_url") {
      const image = isRecord(part.image_url) ? part.image_url : { url: String(part.image_url || "") };
      const url = String(image.url || "");
      const dataMatch = /^data:([^;]+);base64,(.+)$/.exec(url);
      if (dataMatch) {
        blocks.push({
          type: "image",
          source: { type: "base64", media_type: dataMatch[1], data: dataMatch[2] },
        });
      } else if (url) {
        blocks.push({
          type: "image",
          source: { type: "url", url },
        });
      }
    }
  }
  return blocks;
}

function convertMessagesToAnthropic(messages: OpenAiMessage[]): {
  system: string;
  messages: unknown[];
} {
  const systemParts: string[] = [];
  const converted: unknown[] = [];

  for (const message of messages) {
    const role = String(message.role || "user");
    if (role === "system" || role === "developer") {
      if (typeof message.content === "string") systemParts.push(message.content);
      else if (Array.isArray(message.content)) {
        for (const part of message.content) {
          if (isRecord(part) && typeof part.text === "string") systemParts.push(part.text);
        }
      }
      continue;
    }
    if (role === "tool") {
      const toolResultBlock = {
        type: "tool_result",
        tool_use_id: String(message.tool_call_id || ""),
        content:
          typeof message.content === "string"
            ? message.content
            : JSON.stringify(message.content ?? ""),
      };
      const prev = converted.length > 0 ? converted[converted.length - 1] : null;
      if (
        isRecord(prev) &&
        prev.role === "user" &&
        Array.isArray(prev.content) &&
        prev.content.length > 0 &&
        prev.content.every((b) => isRecord(b) && b.type === "tool_result")
      ) {
        prev.content.push(toolResultBlock);
      } else {
        converted.push({
          role: "user",
          content: [toolResultBlock],
        });
      }
      continue;
    }
    if (role === "assistant" && Array.isArray(message.tool_calls) && message.tool_calls.length > 0) {
      const blocks: unknown[] = [];
      if (typeof message.content === "string" && message.content) {
        blocks.push({ type: "text", text: message.content });
      }
      for (const call of message.tool_calls) {
        if (!isRecord(call)) continue;
        const fn = isRecord(call.function) ? call.function : {};
        const args = String(fn.arguments || "{}");
        let parsedArgs: unknown = {};
        try {
          parsedArgs = JSON.parse(args);
        } catch {
          parsedArgs = { _raw: args };
        }
        blocks.push({
          type: "tool_use",
          id: String(call.id || `toolu_${blocks.length}`),
          name: String(fn.name || "tool"),
          input: parsedArgs,
        });
      }
      converted.push({ role: "assistant", content: blocks });
      continue;
    }
    converted.push({
      role: role === "assistant" ? "assistant" : "user",
      content: contentToAnthropic(message.content),
    });
  }

  return { system: systemParts.join("\n\n"), messages: converted };
}

function convertToolsToAnthropic(tools: unknown): unknown[] | undefined {
  if (!Array.isArray(tools)) return undefined;
  const result: unknown[] = [];
  for (const tool of tools) {
    if (!isRecord(tool) || !isRecord(tool.function)) continue;
    const fn = tool.function;
    const entry: Record<string, unknown> = {
      name: String(fn.name || ""),
      input_schema: isRecord(fn.parameters)
        ? fn.parameters
        : { type: "object", properties: {} },
    };
    if (typeof fn.description === "string" && fn.description) entry.description = fn.description;
    result.push(entry);
  }
  return result.length ? result : undefined;
}

function convertToolChoice(toolChoice: unknown): unknown {
  if (toolChoice === undefined || toolChoice === null) return undefined;
  if (toolChoice === "auto") return { type: "auto" };
  if (toolChoice === "required") return { type: "any" };
  if (toolChoice === "none") return undefined;
  if (isRecord(toolChoice) && isRecord(toolChoice.function)) {
    return { type: "tool", name: String(toolChoice.function.name || "") };
  }
  return undefined;
}

export function buildUpstreamRequest(
  providerId: string,
  realModelId: string,
  apiKey: string,
  clientBody: Record<string, unknown>,
  stream: boolean,
  customBaseUrl?: string,
): UpstreamRequest {
  const provider = getProvider(providerId);
  if (!provider) throw new Error(`Unsupported provider: ${providerId}`);
  if (!realModelId || !apiKey) throw new Error("Provider model id and API key are required");
  const providerBaseUrl =
    provider.id === "custom" ? normaliseCustomBaseUrl(customBaseUrl || "") : provider.baseUrl;

  if (provider.kind === "anthropic") {
    const rawMessages = Array.isArray(clientBody.messages) ? clientBody.messages : [];
    const { system, messages } = convertMessagesToAnthropic(rawMessages as OpenAiMessage[]);
    const maxTokens = Number(
      clientBody.max_tokens ?? clientBody.max_completion_tokens ?? 4096,
    );
    const body: Record<string, unknown> = {
      model: realModelId,
      max_tokens: Number.isFinite(maxTokens) && maxTokens > 0 ? maxTokens : 4096,
      messages,
      stream,
    };
    if (system) body.system = system;
    if (typeof clientBody.temperature === "number") body.temperature = clientBody.temperature;
    if (typeof clientBody.top_p === "number") body.top_p = clientBody.top_p;
    const tools = convertToolsToAnthropic(clientBody.tools);
    if (tools) {
      body.tools = tools;
      const toolChoice = convertToolChoice(clientBody.tool_choice);
      if (toolChoice) body.tool_choice = toolChoice;
    }
    const stop = clientBody.stop;
    if (typeof stop === "string" && stop) body.stop_sequences = [stop];
    else if (Array.isArray(stop)) body.stop_sequences = stop.filter((s) => typeof s === "string");
    return {
      url: `${providerBaseUrl}/messages`,
      headers: {
        "Content-Type": "application/json",
        "x-api-key": apiKey,
        "anthropic-version": ANTHROPIC_VERSION,
      },
      body,
      kind: "anthropic",
    };
  }

  const body: Record<string, unknown> = { ...clientBody, model: realModelId, stream };
  delete body.provider;
  if (stream) {
    const existingOptions = isRecord(body.stream_options) ? body.stream_options : {};
    body.stream_options = { ...existingOptions, include_usage: true };
  } else {
    delete body.stream_options;
  }
  return {
    url: `${providerBaseUrl}/chat/completions`,
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`,
      Accept: stream ? "text/event-stream" : "application/json",
    },
    body,
    kind: "openai",
  };
}

// ---------------------------------------------------------------------------
// Anthropic response translation
// ---------------------------------------------------------------------------

function mapStopReason(reason: unknown): string {
  switch (String(reason || "")) {
    case "max_tokens":
      return "length";
    case "tool_use":
      return "tool_calls";
    case "stop_sequence":
    case "end_turn":
    default:
      return "stop";
  }
}

export type TokenUsage = {
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
};

export function emptyUsage(): TokenUsage {
  return { promptTokens: 0, completionTokens: 0, totalTokens: 0 };
}

export function finalizeUsageCounts(usage: TokenUsage): TokenUsage {
  if (usage.totalTokens <= 0) {
    usage.totalTokens = usage.promptTokens + usage.completionTokens;
  }
  return usage;
}

export function extractOpenAiUsage(obj: Record<string, unknown>): TokenUsage | null {
  const usage = obj.usage;
  if (!isRecord(usage)) return null;
  const promptTokens = Number(usage.prompt_tokens ?? usage.input_tokens ?? 0) || 0;
  const completionTokens = Number(usage.completion_tokens ?? usage.output_tokens ?? 0) || 0;
  const totalTokens = Number(usage.total_tokens ?? 0) || promptTokens + completionTokens;
  if (promptTokens === 0 && completionTokens === 0 && totalTokens === 0) return null;
  return { promptTokens, completionTokens, totalTokens };
}

export function convertAnthropicResponseToOpenAi(
  payload: Record<string, unknown>,
  requestedModel: string,
): { body: Record<string, unknown>; usage: TokenUsage } {
  const contentBlocks = Array.isArray(payload.content) ? payload.content : [];
  const textParts: string[] = [];
  const toolCalls: unknown[] = [];
  for (const block of contentBlocks) {
    if (!isRecord(block)) continue;
    if (block.type === "text" && typeof block.text === "string") textParts.push(block.text);
    if (block.type === "tool_use") {
      toolCalls.push({
        id: String(block.id || ""),
        type: "function",
        function: {
          name: String(block.name || ""),
          arguments: JSON.stringify(block.input ?? {}),
        },
      });
    }
  }
  const usageRaw = isRecord(payload.usage) ? payload.usage : {};
  const promptTokens = Number(usageRaw.input_tokens ?? 0) || 0;
  const completionTokens = Number(usageRaw.output_tokens ?? 0) || 0;
  const usage: TokenUsage = {
    promptTokens,
    completionTokens,
    totalTokens: promptTokens + completionTokens,
  };
  const message: Record<string, unknown> = {
    role: "assistant",
    content: textParts.join("") || (toolCalls.length ? null : ""),
  };
  if (toolCalls.length) message.tool_calls = toolCalls;

  return {
    body: {
      id: `chatcmpl-${String(payload.id || "anthropic")}`,
      object: "chat.completion",
      created: Math.floor(Date.now() / 1000),
      model: requestedModel,
      choices: [
        {
          index: 0,
          message,
          finish_reason: mapStopReason(payload.stop_reason),
        },
      ],
      usage: {
        prompt_tokens: promptTokens,
        completion_tokens: completionTokens,
        total_tokens: usage.totalTokens,
      },
    },
    usage,
  };
}

/**
 * Converts Anthropic's Messages SSE stream into OpenAI chat.completion.chunk SSE
 * frames. `state.usage` and `state.text` are updated as frames are consumed.
 */
export function createAnthropicToOpenAiStream(
  upstream: ReadableStream<Uint8Array>,
  requestedModel: string,
  state: { usage: TokenUsage; text: string },
  secretToRedact?: string,
): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder();
  const decoder = new TextDecoder();
  let buffer = "";
  let created = Math.floor(Date.now() / 1000);
  let id = `chatcmpl-${Math.random().toString(36).slice(2, 12)}`;
  let roleSent = false;
  let finished = false;
  let inputTokens = 0;
  let outputTokens = 0;
  const toolBlockIndexes = new Map<number, number>();
  let nextToolIndex = 0;

  const frame = (chunk: Record<string, unknown>) =>
    encoder.encode(`data: ${JSON.stringify(chunk)}\n\n`);
  const deltaChunk = (delta: Record<string, unknown>, finishReason: string | null = null) => ({
    id,
    object: "chat.completion.chunk",
    created,
    model: requestedModel,
    choices: [{ index: 0, delta, finish_reason: finishReason }],
  });
  const usageChunk = () => ({
    id,
    object: "chat.completion.chunk",
    created,
    model: requestedModel,
    choices: [],
    usage: {
      prompt_tokens: inputTokens,
      completion_tokens: outputTokens,
      total_tokens: inputTokens + outputTokens,
    },
  });

  const emitError = (message: string) =>
    encoder.encode(
      `data: ${JSON.stringify({ error: { message, type: "upstream_error", code: "upstream_error" } })}\n\n`,
    );

  return new ReadableStream<Uint8Array>({
    async start(controller) {
      const reader = upstream.getReader();
      const processEvent = (rawEvent: string, output: Uint8Array[]) => {
        const dataLines = rawEvent
          .split(/\r?\n/)
          .filter((line) => line.startsWith("data:"))
          .map((line) => line.slice(5).trim());
        if (!dataLines.length) return;
        const data = dataLines.join("\n");
        if (!data || data === "[DONE]") return;
        let event: Record<string, unknown>;
        try {
          event = JSON.parse(data) as Record<string, unknown>;
        } catch {
          return;
        }
        const type = String(event.type || "");
        if (type === "message_start") {
          const message = isRecord(event.message) ? event.message : {};
          if (typeof message.id === "string" && message.id) id = `chatcmpl-${message.id}`;
          if (typeof message.usage === "object" && message.usage) {
            inputTokens = Number((message.usage as Record<string, unknown>).input_tokens ?? 0) || 0;
          }
          if (!roleSent) {
            roleSent = true;
            output.push(frame(deltaChunk({ role: "assistant", content: "" })));
          }
          return;
        }
        if (type === "content_block_start") {
          const block = isRecord(event.content_block) ? event.content_block : {};
          if (block.type === "text" && typeof block.text === "string" && block.text) {
            state.text += block.text;
            output.push(frame(deltaChunk({ content: block.text })));
          } else if (block.type === "tool_use") {
            const index = Number(event.index ?? 0);
            const toolIndex = nextToolIndex++;
            toolBlockIndexes.set(index, toolIndex);
            output.push(
              frame(
                deltaChunk({
                  tool_calls: [
                    {
                      index: toolIndex,
                      id: String(block.id || `call_${toolIndex}`),
                      type: "function",
                      function: { name: String(block.name || ""), arguments: "" },
                    },
                  ],
                }),
              ),
            );
          }
          return;
        }
        if (type === "content_block_delta") {
          const delta = isRecord(event.delta) ? event.delta : {};
          if (delta.type === "text_delta" && typeof delta.text === "string") {
            state.text += delta.text;
            output.push(frame(deltaChunk({ content: delta.text })));
          } else if (delta.type === "input_json_delta" && typeof delta.partial_json === "string") {
            const index = Number(event.index ?? 0);
            const toolIndex = toolBlockIndexes.get(index) ?? 0;
            output.push(
              frame(
                deltaChunk({
                  tool_calls: [{ index: toolIndex, function: { arguments: delta.partial_json } }],
                }),
              ),
            );
          } else if (delta.type === "thinking_delta" && typeof delta.thinking === "string") {
            output.push(frame(deltaChunk({ reasoning_content: delta.thinking })));
          }
          return;
        }
        if (type === "message_delta") {
          const delta = isRecord(event.delta) ? event.delta : {};
          const usage = isRecord(event.usage) ? event.usage : {};
          if (usage.output_tokens !== undefined) {
            outputTokens = Number(usage.output_tokens) || outputTokens;
          }
          output.push(frame(deltaChunk({}, mapStopReason(delta.stop_reason))));
          return;
        }
        if (type === "message_stop") {
          finished = true;
          output.push(frame(usageChunk()));
          output.push(encoder.encode("data: [DONE]\n\n"));
          return;
        }
        if (type === "error") {
          const error = isRecord(event.error) ? event.error : {};
          output.push(emitError(String(error.message || "Anthropic stream error.")));
        }
      };

      try {
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          let boundary = buffer.search(/\r?\n\r?\n/);
          while (boundary !== -1) {
            const rawEvent = buffer.slice(0, boundary);
            const separatorLength = /\r\n\r\n/.test(buffer.slice(boundary, boundary + 4)) ? 4 : 2;
            buffer = buffer.slice(boundary + separatorLength);
            const output: Uint8Array[] = [];
            processEvent(rawEvent, output);
            for (const chunk of output) controller.enqueue(chunk);
            boundary = buffer.search(/\r?\n\r?\n/);
          }
        }
        if (buffer.trim()) {
          const output: Uint8Array[] = [];
          processEvent(buffer, output);
          for (const chunk of output) controller.enqueue(chunk);
        }
        if (!finished) {
          state.usage.promptTokens = inputTokens;
          state.usage.completionTokens = outputTokens;
          state.usage.totalTokens = inputTokens + outputTokens;
          controller.enqueue(frame(usageChunk()));
          controller.enqueue(encoder.encode("data: [DONE]\n\n"));
        } else {
          state.usage.promptTokens = inputTokens;
          state.usage.completionTokens = outputTokens;
          state.usage.totalTokens = inputTokens + outputTokens;
        }
      } catch (error) {
        state.usage.promptTokens = inputTokens;
        state.usage.completionTokens = outputTokens;
        state.usage.totalTokens = inputTokens + outputTokens;
        const rawError = error instanceof Error ? error.message : "Upstream stream failed.";
        controller.enqueue(
          emitError(secretToRedact ? redactSecret(rawError, secretToRedact) : rawError),
        );
      } finally {
        try {
          reader.releaseLock();
        } catch {
          // ignore
        }
        try {
          controller.close();
        } catch {
          // already closed
        }
      }
    },
  });
}

// ---------------------------------------------------------------------------
// Provider model listing (admin panel "Fetch models")
// ---------------------------------------------------------------------------

export type ProviderModel = {
  id: string;
  name?: string;
  contextWindow?: number;
  maxOutputTokens?: number;
  supportsTools?: boolean;
  supportsVision?: boolean;
  supportsReasoning?: boolean;
  status?: string;
};
export type ProviderModelsResult = {
  ok: boolean;
  models?: ProviderModel[];
  message?: string;
};

function positiveIntFrom(...values: unknown[]): number | undefined {
  for (const value of values) {
    const parsed = typeof value === "number"
      ? value
      : typeof value === "string" && /^\d+$/.test(value.trim())
      ? Number(value.trim())
      : Number.NaN;
    if (Number.isFinite(parsed) && Number.isInteger(parsed) && parsed > 0) return parsed;
  }
  return undefined;
}

function boolFrom(...values: unknown[]): boolean | undefined {
  for (const value of values) {
    if (typeof value === "boolean") return value;
  }
  return undefined;
}

export async function listProviderModels(
  providerId: string,
  apiKey: string,
  fetchImpl: typeof fetch = fetch,
  customBaseUrl?: string,
): Promise<ProviderModelsResult> {
  const provider = getProvider(providerId);
  if (!provider) return { ok: false, message: `Unsupported provider: ${providerId}` };
  const key = apiKey.trim();
  if (!key) return { ok: false, message: "API key is required." };

  let baseUrl: string;
  try {
    baseUrl = provider.id === "custom"
      ? normaliseCustomBaseUrl(customBaseUrl || "")
      : provider.baseUrl;
  } catch (error) {
    return { ok: false, message: error instanceof Error ? error.message : "Invalid base URL." };
  }

  const url = provider.kind === "anthropic"
    ? `${baseUrl}/models?limit=100`
    : `${baseUrl}/models`;
  const headers: Record<string, string> = provider.kind === "anthropic"
    ? {
      "x-api-key": key,
      "anthropic-version": ANTHROPIC_VERSION,
      Accept: "application/json",
    }
    : {
      Authorization: `Bearer ${key}`,
      Accept: "application/json",
    };

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 25_000);
  try {
    const res = await fetchImpl(url, { method: "GET", headers, signal: controller.signal });
    const bodyText = await res.text().catch(() => "");
    if (!res.ok) {
      const providerMessage = sanitizeProviderError(bodyText, key);
      const lower = providerMessage.toLowerCase();
      const accountHint = lower.includes("no active plan") || lower.includes("wallet balance") || lower.includes("pass") || lower.includes("request id")
        ? " It is not a proxy/configuration error: this provider account or API key may need an active plan, wallet credits, or valid account permissions."
        : "";
      return {
        ok: false,
        message: `Provider rejected the model list request (HTTP ${res.status}): ${providerMessage}${accountHint}`,
      };
    }
    let parsed: unknown;
    try {
      parsed = JSON.parse(bodyText);
    } catch {
      return { ok: false, message: "Provider returned an invalid model list." };
    }
    const candidates: unknown[] = Array.isArray(parsed)
      ? parsed
      : isRecord(parsed) && Array.isArray(parsed.data)
      ? parsed.data
      : isRecord(parsed) && Array.isArray(parsed.models)
      ? parsed.models
      : [];
    const byId = new Map<string, ProviderModel>();
    for (const item of candidates) {
      if (typeof item === "string") {
        const id = item.trim();
        if (id) byId.set(id, { id });
        continue;
      }
      if (!isRecord(item)) continue;
      let id = String(item.id || item.model || item.name || "").trim();
      if (!id) continue;
      if (id.startsWith("models/")) id = id.slice("models/".length);
      const rawName = item.display_name ?? item.displayName ?? item.name ?? item.label;
      const name = typeof rawName === "string" && rawName.trim() && rawName.trim() !== id
        ? rawName.trim()
        : undefined;
      const limit = isRecord(item.limit) ? item.limit : isRecord(item.limits) ? item.limits : {};
      const caps = isRecord(item.capabilities) ? item.capabilities : {};
      const reasoning = isRecord(item.reasoning) ? item.reasoning : {};
      const entry: ProviderModel = { id };
      if (name) entry.name = name;
      const contextWindow = positiveIntFrom(
        item.context_length,
        item.context_window,
        item.contextWindow,
        limit.context,
        limit.context_window,
      );
      if (contextWindow !== undefined) entry.contextWindow = contextWindow;
      const maxOutputTokens = positiveIntFrom(
        item.max_output_tokens,
        item.max_output,
        item.maxOutputTokens,
        limit.output,
        limit.max_output,
        limit.maxOutputTokens,
      );
      if (maxOutputTokens !== undefined) entry.maxOutputTokens = maxOutputTokens;
      const supportsTools = boolFrom(
        item.tool_call,
        item.supports_tools,
        item.supportsTools,
        item.function_call,
        caps.tool_call,
        caps.toolcall,
        caps.tools,
        caps.function_call,
      );
      if (supportsTools !== undefined) entry.supportsTools = supportsTools;
      const supportsVision = boolFrom(
        item.supports_vision,
        item.supportsVision,
        item.vision,
        item.attachment,
        caps.vision,
        caps.attachment,
      );
      if (supportsVision !== undefined) entry.supportsVision = supportsVision;
      const supportsReasoning = boolFrom(
        item.supports_reasoning,
        item.supportsReasoning,
        item.reasoning,
        reasoning.supported,
        caps.reasoning,
      );
      if (supportsReasoning !== undefined) entry.supportsReasoning = supportsReasoning;
      if (typeof item.status === "string" && item.status.trim()) {
        entry.status = item.status.trim().slice(0, 64);
      }
      const existing = byId.get(id);
      byId.set(id, existing ? { ...existing, ...entry } : entry);
    }
    const models = Array.from(byId.values())
      .sort((a, b) => a.id.localeCompare(b.id))
      .slice(0, 500);
    if (models.length === 0) {
      return { ok: false, message: "The provider returned no models." };
    }
    return { ok: true, models };
  } catch (error) {
    const message = error instanceof Error ? error.message : "Network error";
    return {
      ok: false,
      message: `Could not fetch models from ${provider.label}: ${
        redactSecret(message, key).slice(0, 200)
      }`,
    };
  } finally {
    clearTimeout(timeout);
  }
}

// ---------------------------------------------------------------------------
// Key validation (real test call before saving)
// ---------------------------------------------------------------------------

export type KeyValidationResult = { ok: boolean; message?: string };

function sanitizeProviderError(bodyText: string, apiKey: string): string {
  let message = bodyText || "";
  try {
    const parsed = JSON.parse(bodyText) as Record<string, unknown>;
    const error = parsed.error;
    if (isRecord(error) && typeof error.message === "string") message = error.message;
    else if (typeof parsed.message === "string") message = parsed.message;
  } catch {
    // keep text
  }
  message = redactSecret(message, apiKey).replace(/\s+/g, " ").trim();
  return message.slice(0, 300) || "Provider rejected the request.";
}

export async function validateProviderKey(
  providerId: string,
  realModelId: string,
  apiKey: string,
  fetchImpl: typeof fetch = fetch,
  customBaseUrl?: string,
): Promise<KeyValidationResult> {
  const provider = getProvider(providerId);
  if (!provider) return { ok: false, message: `Unsupported provider: ${providerId}` };
  if (!realModelId.trim()) return { ok: false, message: "Real model id is required." };
  if (!apiKey.trim()) return { ok: false, message: "API key is required." };
  let normalisedBaseUrl: string | undefined;
  if (provider.id === "custom") {
    try {
      normalisedBaseUrl = normaliseCustomBaseUrl(customBaseUrl || "");
    } catch (error) {
      return { ok: false, message: error instanceof Error ? error.message : "Invalid base URL." };
    }
  }

  const makeRequest = async (useMaxCompletionTokens: boolean): Promise<Response> => {
    const clientBody: Record<string, unknown> = {
      messages: [{ role: "user", content: "Reply with OK." }],
      max_tokens: 16,
    };
    if (useMaxCompletionTokens) {
      delete clientBody.max_tokens;
      clientBody.max_completion_tokens = 16;
    }
    const upstream = buildUpstreamRequest(
      providerId,
      realModelId.trim(),
      apiKey.trim(),
      clientBody,
      false,
      normalisedBaseUrl,
    );
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 25_000);
    try {
      return await fetchImpl(upstream.url, {
        method: "POST",
        headers: upstream.headers,
        body: JSON.stringify(upstream.body),
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timeout);
    }
  };

  try {
    let res = await makeRequest(false);
    let bodyText = await res.text().catch(() => "");
    if (
      !res.ok &&
      provider.kind === "openai" &&
      res.status === 400 &&
      /max_tokens/i.test(bodyText) &&
      !/max_completion_tokens/i.test(bodyText)
    ) {
      res = await makeRequest(true);
      bodyText = await res.text().catch(() => "");
    }
    if (!res.ok) {
      const providerMessage = sanitizeProviderError(bodyText, apiKey);
      const lower = providerMessage.toLowerCase();
      const accountHint = lower.includes("no active plan") || lower.includes("wallet balance") || lower.includes("pass")
        ? " This provider is rejecting the account/key before the model call; check the provider dashboard, active plan, wallet balance and key permissions."
        : "";
      return {
        ok: false,
        message: `Provider rejected the key/model (HTTP ${res.status}): ${providerMessage}${accountHint}`,
      };
    }
    // A 200 response proves the key and model work; we do not need the content.
    void bodyText;
    return { ok: true };
  } catch (error) {
    const message = error instanceof Error ? error.message : "Network error";
    return {
      ok: false,
      message: `Could not reach ${provider.label} to verify the key: ${redactSecret(message, apiKey).slice(0, 200)}`,
    };
  }
}
