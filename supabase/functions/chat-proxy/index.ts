// OpenAI-compatible chat-completions proxy for admin-provided models.
//
// Flow per request:
//   1. Supabase gateway verify_jwt=true already checked the session JWT signature + expiry.
//      This handler additionally validates the claims (exp, role, issuer, subject) before
//      touching the database or provider.
//   2. The model row is read fresh from Postgres (never cached): enabled + daily quota.
//   3. Per-user and per-IP fixed-window rate limits are checked in Postgres.
//   4. Token quota is reserved atomically in Postgres (reserve_usage) so concurrent
//      requests cannot bypass the daily limit.
//   5. The real provider key is read from adminModelSecrets with the service-role key and
//      used only server-side; the upstream stream is translated to OpenAI SSE and returned.
//   6. Usage is reconciled (adjust_usage) when the stream ends; enabled state is re-checked
//      during streaming so disabling/deleting a model stops in-flight requests too.

import { env, serviceRoleKey, supabaseUrl } from "../_shared/env.ts";
import {
  CORS_HEADERS,
  HttpError,
  jsonResponse,
  openAiError,
  preflightResponse,
  readJsonBody,
  redactSecret,
} from "../_shared/http.ts";
import { rpc, restJson } from "../_shared/supabaseRest.ts";
import {
  buildUpstreamRequest,
  convertAnthropicResponseToOpenAi,
  createAnthropicToOpenAiStream,
  emptyUsage,
  extractOpenAiUsage,
  finalizeUsageCounts,
  getProvider,
  type TokenUsage,
} from "../_shared/providers.ts";

export const QUOTA_EXCEEDED_MESSAGE =
  "Daily limit reached for this model — try again tomorrow, or use your own key";
export const MODEL_DISABLED_MESSAGE =
  "This model is currently unavailable because it was disabled by the administrator.";
export const MODEL_NOT_FOUND_MESSAGE =
  "This included model was not found or is no longer available. Pick another model.";
export const MODEL_NOT_CONFIGURED_MESSAGE =
  "This included model is temporarily unavailable (server configuration incomplete).";
export const RATE_LIMITED_MESSAGE =
  "Too many requests — please wait a moment and try again.";

type AdminModelRow = {
  id: string;
  displayName: string;
  enabled: boolean;
  dailyTokenQuotaPerUser: number;
};

type SecretRow = {
  realProvider: string;
  realModelId: string;
  realApiKey: string;
  realBaseUrl?: string | null;
};

type CallerClaims = {
  sub: string;
  role: string;
  exp: number;
  iss?: string;
  is_anonymous?: boolean;
};

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function base64UrlDecodeJson(segment: string): Record<string, unknown> | null {
  try {
    const normalized = segment.replace(/-/g, "+").replace(/_/g, "/");
    const padded = normalized + "=".repeat((4 - (normalized.length % 4)) % 4);
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
    return JSON.parse(new TextDecoder().decode(bytes)) as Record<string, unknown>;
  } catch {
    return null;
  }
}

/**
 * The platform verify_jwt check validates the signature and expiry. We still validate the
 * claims here before doing anything else so the handler never trusts an unverified caller.
 */
export function authenticateCaller(req: Request, nowMs = Date.now()): CallerClaims | null {
  const header = req.headers.get("authorization") || "";
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  if (!match) return null;
  const token = match[1].trim();
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  const claims = base64UrlDecodeJson(parts[1]);
  if (!claims) return null;
  const sub = typeof claims.sub === "string" ? claims.sub : "";
  const role = typeof claims.role === "string" ? claims.role : "";
  const exp = typeof claims.exp === "number" ? claims.exp : 0;
  const iss = typeof claims.iss === "string" ? claims.iss : "";
  const nowSec = Math.floor(nowMs / 1000);
  if (!sub || sub.length > 128) return null;
  if (role !== "authenticated") return null;
  if (exp <= nowSec) return null;
  const expectedIssuer = `${supabaseUrl()}/auth/v1`;
  if (supabaseUrl() && iss && iss !== expectedIssuer) return null;
  return {
    sub,
    role,
    exp,
    iss,
    is_anonymous: claims.is_anonymous === true,
  };
}

async function sha256Hex(text: string): Promise<string> {
  const bytes = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((byte) => byte.toString(16).padStart(2, "0"))
    .join("");
}

function clientIp(req: Request): string {
  const trusted =
    req.headers.get("cf-connecting-ip") ||
    req.headers.get("true-client-ip") ||
    req.headers.get("x-real-ip");
  if (trusted && trusted.trim()) return trusted.trim();
  const forwarded = req.headers.get("x-forwarded-for") || "";
  if (forwarded.trim()) {
    const parts = forwarded.split(",").map((p) => p.trim()).filter(Boolean);
    if (parts.length > 0) return parts[parts.length - 1];
  }
  return "unknown";
}

async function getAdminModel(id: string): Promise<AdminModelRow | null> {
  const rows = await restJson<AdminModelRow[]>(
    `adminModels?id=eq.${encodeURIComponent(id)}&select=id,displayName,enabled,dailyTokenQuotaPerUser&limit=1`,
  );
  return Array.isArray(rows) && rows.length ? rows[0] : null;
}

async function isModelEnabled(id: string): Promise<boolean> {
  const rows = await restJson<{ enabled: boolean }[]>(
    `adminModels?id=eq.${encodeURIComponent(id)}&select=enabled&limit=1`,
  );
  return Array.isArray(rows) && rows.length > 0 && rows[0].enabled === true;
}

async function getSecret(modelId: string): Promise<SecretRow | null> {
  const rows = await restJson<SecretRow[]>(
    `adminModelSecrets?modelId=eq.${encodeURIComponent(modelId)}&select=realProvider,realModelId,realApiKey,realBaseUrl&limit=1`,
  );
  return Array.isArray(rows) && rows.length ? rows[0] : null;
}

function utcDateString(nowMs = Date.now()): string {
  return new Date(nowMs).toISOString().slice(0, 10);
}

function estimateTokens(text: string): number {
  if (!text) return 0;
  return Math.max(1, Math.ceil(text.length / 4));
}

type RateLimitResult = {
  allowed: boolean;
  count: number;
  limit: number;
  retryAfterSeconds: number;
};

async function checkRateLimit(
  key: string,
  limit: number,
  windowSeconds: number,
): Promise<RateLimitResult> {
  return rpc<RateLimitResult>("check_rate_limit", {
    p_key: key,
    p_limit: limit,
    p_window_seconds: windowSeconds,
  });
}

type ReservationResult = {
  allowed: boolean;
  tokensUsed: number;
  quota: number;
  reserved?: number;
};

/**
 * Wraps an OpenAI-compatible SSE stream:
 * - forwards bytes unchanged,
 * - taps SSE `usage` chunks and assistant text for fallback token estimates,
 * - periodically re-checks the model's enabled state and aborts if disabled/deleted,
 * - calls onFinalize exactly once with the billed usage.
 */
export function createMonitoredSseStream(
  upstream: ReadableStream<Uint8Array>,
  options: {
    modelId: string;
    promptTokens: number;
    recheckIntervalMs: number;
    secretToRedact?: string;
    isStillEnabled: (modelId: string) => Promise<boolean>;
    onFinalize: (usage: TokenUsage) => Promise<void>;
  },
): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder();
  const decoder = new TextDecoder();
  let finalized = false;
  const usage = emptyUsage();
  let completionText = "";
  let buffer = "";
  let lastCheck = Date.now();
  let disabledAbort = false;
  let reader: ReadableStreamDefaultReader<Uint8Array> | null = null;

  const finalize = async () => {
    if (finalized) return;
    finalized = true;
    const result = finalizeUsageCounts(usage);
    if (result.totalTokens <= 0) {
      result.promptTokens = Math.max(0, options.promptTokens);
      result.completionTokens = estimateTokens(completionText);
      result.totalTokens = result.promptTokens + result.completionTokens;
    }
    try {
      await options.onFinalize(result);
    } catch (error) {
      console.error("chat-proxy: failed to reconcile usage", {
        modelId: options.modelId,
        error: error instanceof Error ? error.message : String(error),
      });
    }
  };

  const scanLines = (chunkText: string) => {
    buffer += chunkText;
    let newlineIndex = buffer.indexOf("\n");
    while (newlineIndex !== -1) {
      const line = buffer.slice(0, newlineIndex).trim();
      buffer = buffer.slice(newlineIndex + 1);
      newlineIndex = buffer.indexOf("\n");
      if (!line.startsWith("data:")) continue;
      const data = line.slice(5).trim();
      if (!data || data === "[DONE]") continue;
      try {
        const parsed = JSON.parse(data) as Record<string, unknown>;
        const extracted = extractOpenAiUsage(parsed);
        if (extracted) {
          usage.promptTokens = Math.max(usage.promptTokens, extracted.promptTokens);
          usage.completionTokens = Math.max(usage.completionTokens, extracted.completionTokens);
          usage.totalTokens = Math.max(usage.totalTokens, extracted.totalTokens);
        }
        const choices = Array.isArray(parsed.choices) ? parsed.choices : [];
        for (const choice of choices) {
          if (!choice || typeof choice !== "object") continue;
          const delta = (choice as Record<string, unknown>).delta;
          if (delta && typeof delta === "object") {
            const deltaRec = delta as Record<string, unknown>;
            const content = deltaRec.content;
            if (typeof content === "string") completionText += content;
            const reasoningContent = deltaRec.reasoning_content;
            if (typeof reasoningContent === "string") completionText += reasoningContent;
            const reasoning = deltaRec.reasoning;
            if (typeof reasoning === "string") completionText += reasoning;
            const toolCalls = deltaRec.tool_calls;
            if (Array.isArray(toolCalls)) {
              for (const call of toolCalls) {
                if (call && typeof call === "object") {
                  const fn = (call as Record<string, unknown>).function;
                  if (fn && typeof fn === "object") {
                    const args = (fn as Record<string, unknown>).arguments;
                    if (typeof args === "string") completionText += args;
                  }
                }
              }
            }
          }
        }
      } catch {
        // Ignore malformed keep-alive / partial frames.
      }
    }
  };

  return new ReadableStream<Uint8Array>({
    async start(controller) {
      reader = upstream.getReader();
      try {
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          if (value && value.byteLength > 0) {
            scanLines(decoder.decode(value, { stream: true }));
            controller.enqueue(value);
          }
          if (options.recheckIntervalMs >= 0 && Date.now() - lastCheck >= options.recheckIntervalMs) {
            lastCheck = Date.now();
            let stillEnabled = true;
            try {
              stillEnabled = await options.isStillEnabled(options.modelId);
            } catch {
              // A transient database error must not kill a healthy stream; the next check retries.
              stillEnabled = true;
            }
            if (!stillEnabled) {
              disabledAbort = true;
              try {
                await reader.cancel();
              } catch {
                // ignore
              }
              const errorFrame = {
                error: {
                  message: MODEL_DISABLED_MESSAGE,
                  type: "model_disabled",
                  code: "model_disabled",
                  param: null,
                },
              };
              controller.enqueue(
                encoder.encode(`data: ${JSON.stringify(errorFrame)}\n\ndata: [DONE]\n\n`),
              );
              break;
            }
          }
        }
      } catch (error) {
        if (!disabledAbort) {
          const rawMessage = error instanceof Error ? error.message : "Upstream stream failed.";
          const message = options.secretToRedact
            ? redactSecret(rawMessage, options.secretToRedact)
            : rawMessage;
          const errorFrame = {
            error: {
              message: `Upstream provider stream failed: ${message}`,
              type: "upstream_error",
              code: "upstream_error",
              param: null,
            },
          };
          try {
            controller.enqueue(
              encoder.encode(`data: ${JSON.stringify(errorFrame)}\n\ndata: [DONE]\n\n`),
            );
          } catch {
            // controller may already be closed
          }
        }
      } finally {
        await finalize();
        try {
          reader?.releaseLock();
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
    async cancel(reason) {
      try {
        await reader?.cancel(reason);
      } catch {
        // ignore
      }
      await finalize();
    },
  });
}

function extractErrorMessage(bodyText: string, apiKey: string): string {
  let message = bodyText || "";
  try {
    const parsed = JSON.parse(bodyText) as Record<string, unknown>;
    const error = parsed.error;
    if (error && typeof error === "object") {
      const msg = (error as Record<string, unknown>).message;
      if (typeof msg === "string" && msg) message = msg;
    } else if (typeof parsed.message === "string") {
      message = parsed.message;
    }
  } catch {
    // keep raw text
  }
  return redactSecret(message, apiKey).replace(/\s+/g, " ").trim().slice(0, 400);
}

async function handleModelsList(caller: CallerClaims): Promise<Response> {
  void caller;
  try {
    const rows = await restJson<
      { id: string; displayName: string; createdAt?: string }[]
    >(`adminModels?enabled=eq.true&select=id,displayName,createdAt&order=createdAt.asc`);
    const data = (rows || []).map((row) => ({
      id: row.id,
      object: "model",
      created: row.createdAt ? Math.floor(new Date(row.createdAt).getTime() / 1000) : 0,
      owned_by: "infinity-code",
      name: row.displayName,
    }));
    return jsonResponse({ object: "list", data });
  } catch (error) {
    console.error("chat-proxy: models list failed", {
      error: error instanceof Error ? error.message : String(error),
    });
    return openAiError(
      503,
      "service_unavailable",
      "server_error",
      "The included-models service is temporarily unavailable.",
    );
  }
}

export async function handleChatProxy(req: Request): Promise<Response> {
  if (req.method === "OPTIONS") return preflightResponse();

  // Step 1: verify the caller before doing anything else.
  const caller = authenticateCaller(req);
  if (!caller) {
    return openAiError(
      401,
      "invalid_token",
      "authentication_error",
      "Missing, invalid, or expired session token.",
    );
  }

  if (req.method === "GET") {
    return handleModelsList(caller);
  }
  if (req.method !== "POST") {
    return openAiError(405, "method_not_allowed", "invalid_request_error", "Use POST.");
  }

  let body: Record<string, unknown>;
  try {
    const parsed = await readJsonBody(req, 2_000_000);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      throw new HttpError(400, "invalid_request", "Request body must be a JSON object.");
    }
    body = parsed as Record<string, unknown>;
  } catch (error) {
    if (error instanceof HttpError) {
      return openAiError(error.status, error.code, "invalid_request_error", error.message);
    }
    return openAiError(400, "invalid_json", "invalid_request_error", "Invalid JSON body.");
  }

  const requestedModel = typeof body.model === "string" ? body.model.trim() : "";
  if (!requestedModel || !UUID_RE.test(requestedModel)) {
    return openAiError(
      404,
      "model_not_found",
      "invalid_request_error",
      MODEL_NOT_FOUND_MESSAGE,
    );
  }

  // Step 2: read current model state fresh from Postgres on EVERY request.
  let model: AdminModelRow | null = null;
  try {
    model = await getAdminModel(requestedModel);
  } catch (error) {
    console.error("chat-proxy: model lookup failed", {
      modelId: requestedModel,
      error: error instanceof Error ? error.message : String(error),
    });
    return openAiError(
      503,
      "service_unavailable",
      "server_error",
      "The included-models service is temporarily unavailable.",
    );
  }
  if (!model) {
    return openAiError(404, "model_not_found", "invalid_request_error", MODEL_NOT_FOUND_MESSAGE);
  }
  if (model.enabled !== true) {
    return openAiError(403, "model_disabled", "model_disabled", MODEL_DISABLED_MESSAGE);
  }

  // Step 3: per-user and per-IP request-rate limits (independent of the daily token quota).
  try {
    const windowSeconds = Number(env("CHAT_RATE_LIMIT_WINDOW_SECONDS", "60")) || 60;
    const perUserLimit = Number(env("CHAT_RATE_LIMIT_PER_MINUTE", "30")) || 30;
    const perIpLimit = Number(env("CHAT_IP_RATE_LIMIT_PER_MINUTE", "60")) || 60;

    const userRate = await checkRateLimit(`uid:${caller.sub}`, perUserLimit, windowSeconds);
    if (!userRate.allowed) {
      return openAiError(
        429,
        "rate_limited",
        "rate_limit_error",
        RATE_LIMITED_MESSAGE,
        { "Retry-After": String(Math.max(1, userRate.retryAfterSeconds || windowSeconds)) },
      );
    }
    const ipHash = await sha256Hex(clientIp(req));
    const ipRate = await checkRateLimit(`ip:${ipHash}`, perIpLimit, windowSeconds);
    if (!ipRate.allowed) {
      return openAiError(
        429,
        "rate_limited",
        "rate_limit_error",
        RATE_LIMITED_MESSAGE,
        { "Retry-After": String(Math.max(1, ipRate.retryAfterSeconds || windowSeconds)) },
      );
    }
  } catch (error) {
    console.error("chat-proxy: rate limit check failed", {
      modelId: model.id,
      error: error instanceof Error ? error.message : String(error),
    });
    return openAiError(
      503,
      "service_unavailable",
      "server_error",
      "The included-models service is temporarily unavailable.",
    );
  }

  // Step 4: read the real provider key server-side and atomically reserve quota.
  let secret: SecretRow | null = null;
  try {
    secret = await getSecret(model.id);
  } catch (error) {
    console.error("chat-proxy: secret lookup failed", {
      modelId: model.id,
      error: error instanceof Error ? error.message : String(error),
    });
    return openAiError(
      503,
      "service_unavailable",
      "server_error",
      "The included-models service is temporarily unavailable.",
    );
  }
  if (!secret || !secret.realApiKey || !secret.realModelId || !secret.realProvider) {
    return openAiError(
      503,
      "model_not_configured",
      "server_error",
      MODEL_NOT_CONFIGURED_MESSAGE,
    );
  }
  const provider = getProvider(secret.realProvider);
  if (!provider) {
    return openAiError(
      503,
      "provider_not_supported",
      "server_error",
      "This included model uses an unsupported provider configuration.",
    );
  }

  const streamRequested = body.stream !== false;
  const promptText = JSON.stringify(body.messages ?? body.input ?? "");
  const promptTokens = estimateTokens(promptText);
  const requestedMax = Number(body.max_tokens ?? body.max_completion_tokens ?? 0);
  const maxOutputTokens = Number.isFinite(requestedMax) && requestedMax > 0
    ? Math.min(requestedMax, 200_000)
    : 2048;
  const desiredReserve = Math.max(1, promptTokens + maxOutputTokens);
  const today = utcDateString();

  let reservation: ReservationResult;
  try {
    reservation = await rpc<ReservationResult>("reserve_usage", {
      p_uid: caller.sub,
      p_date: today,
      p_model_id: model.id,
      p_quota: model.dailyTokenQuotaPerUser,
      p_reserve: desiredReserve,
    });
  } catch (error) {
    console.error("chat-proxy: quota reservation failed", {
      modelId: model.id,
      error: error instanceof Error ? error.message : String(error),
    });
    return openAiError(
      503,
      "service_unavailable",
      "server_error",
      "The included-models service is temporarily unavailable.",
    );
  }
  if (!reservation || reservation.allowed !== true) {
    return openAiError(429, "daily_quota_exceeded", "quota_exceeded", QUOTA_EXCEEDED_MESSAGE);
  }
  const reserved = Math.max(0, Number(reservation.reserved ?? desiredReserve) || 0);

  let usageFinalized = false;
  const finalizeUsage = async (actualTokens: number) => {
    if (usageFinalized) return;
    usageFinalized = true;
    try {
      await rpc("adjust_usage", {
        p_uid: caller.sub,
        p_date: today,
        p_model_id: model.id,
        p_delta: Math.round(actualTokens - reserved),
      });
    } catch (error) {
      console.error("chat-proxy: usage reconciliation failed", {
        modelId: model.id,
        error: error instanceof Error ? error.message : String(error),
      });
    }
  };
  const releaseReservation = async () => finalizeUsage(0);

  let upstreamRequest;
  try {
    upstreamRequest = buildUpstreamRequest(
      secret.realProvider,
      secret.realModelId,
      secret.realApiKey,
      body,
      streamRequested,
      secret.realBaseUrl || undefined,
    );
  } catch (error) {
    await releaseReservation();
    console.error("chat-proxy: request build failed", {
      modelId: model.id,
      error: error instanceof Error ? error.message : String(error),
    });
    return openAiError(
      503,
      "provider_not_supported",
      "server_error",
      "This included model uses an unsupported provider configuration.",
    );
  }

  let upstream: Response;
  try {
    upstream = await fetch(upstreamRequest.url, {
      method: "POST",
      headers: upstreamRequest.headers,
      body: JSON.stringify(upstreamRequest.body),
      signal: req.signal,
    });
  } catch (error) {
    await releaseReservation();
    const message = redactSecret(
      error instanceof Error ? error.message : "network error",
      secret.realApiKey,
    );
    console.error("chat-proxy: upstream fetch failed", {
      modelId: model.id,
      provider: secret.realProvider,
      error: message,
    });
    return openAiError(
      502,
      "upstream_unavailable",
      "upstream_error",
      `Could not reach the model provider (${message.slice(0, 160)}).`,
    );
  }

  if (!upstream.ok) {
    const rawText = await upstream.text().catch(() => "");
    await releaseReservation();
    const detail = extractErrorMessage(rawText, secret.realApiKey);
    console.error("chat-proxy: upstream error", {
      modelId: model.id,
      provider: secret.realProvider,
      status: upstream.status,
    });
    const status = upstream.status === 429 ? 429 : 502;
    return openAiError(
      status,
      upstream.status === 429 ? "provider_rate_limited" : "upstream_error",
      "upstream_error",
      `Provider error (HTTP ${upstream.status}): ${detail || "request failed"}`,
    );
  }

  const baseHeaders: Record<string, string> = {
    ...CORS_HEADERS,
    "Cache-Control": "no-cache, no-transform",
    "X-Accel-Buffering": "no",
  };

  if (streamRequested) {
    const recheckIntervalMs = Number(env("CHAT_ENABLED_RECHECK_MS", "2000"));
    let upstreamBody: ReadableStream<Uint8Array> | null = upstream.body;
    if (!upstreamBody) {
      await releaseReservation();
      return openAiError(
        502,
        "upstream_error",
        "upstream_error",
        "Provider returned an empty stream.",
      );
    }

    if (upstreamRequest.kind === "anthropic") {
      const state = { usage: emptyUsage(), text: "" };
      upstreamBody = createAnthropicToOpenAiStream(
        upstreamBody,
        model.id,
        state,
        secret.realApiKey,
      );
    }

    const monitored = createMonitoredSseStream(upstreamBody, {
      modelId: model.id,
      promptTokens,
      recheckIntervalMs: Number.isFinite(recheckIntervalMs) ? recheckIntervalMs : 2000,
      secretToRedact: secret.realApiKey,
      isStillEnabled: (id) => isModelEnabled(id),
      onFinalize: (usage) => finalizeUsage(usage.totalTokens),
    });

    return new Response(monitored, {
      status: 200,
      headers: {
        ...baseHeaders,
        "Content-Type": "text/event-stream; charset=utf-8",
      },
    });
  }

  // Non-streaming response.
  let responseText = "";
  try {
    responseText = await upstream.text();
  } catch (error) {
    await releaseReservation();
    const message = redactSecret(
      error instanceof Error ? error.message : "network error",
      secret.realApiKey,
    );
    return openAiError(
      502,
      "upstream_error",
      "upstream_error",
      `Provider response failed: ${message.slice(0, 160)}`,
    );
  }

  let responseJson: Record<string, unknown> | null = null;
  try {
    const parsed = JSON.parse(responseText) as unknown;
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      responseJson = parsed as Record<string, unknown>;
    }
  } catch {
    responseJson = null;
  }

  if (!responseJson) {
    await releaseReservation();
    return openAiError(
      502,
      "upstream_error",
      "upstream_error",
      "Provider returned an invalid JSON response.",
    );
  }

  let outputBody = responseJson;
  let usage = extractOpenAiUsage(responseJson);
  if (upstreamRequest.kind === "anthropic") {
    const converted = convertAnthropicResponseToOpenAi(responseJson, model.id);
    outputBody = converted.body;
    usage = converted.usage;
  }
  if (!usage || usage.totalTokens <= 0) {
    let completionText = "";
    const choices = Array.isArray(outputBody.choices) ? outputBody.choices : [];
    for (const choice of choices) {
      if (!choice || typeof choice !== "object") continue;
      const message = (choice as Record<string, unknown>).message;
      if (message && typeof message === "object") {
        const content = (message as Record<string, unknown>).content;
        if (typeof content === "string") completionText += content;
        const toolCalls = (message as Record<string, unknown>).tool_calls;
        if (Array.isArray(toolCalls)) completionText += JSON.stringify(toolCalls);
      }
    }
    const total = promptTokens + estimateTokens(completionText);
    usage = { promptTokens, completionTokens: Math.max(0, total - promptTokens), totalTokens: total };
  }
  await finalizeUsage(usage.totalTokens);

  return new Response(JSON.stringify(outputBody), {
    status: 200,
    headers: {
      ...baseHeaders,
      "Content-Type": "application/json; charset=utf-8",
    },
  });
}

export default {
  fetch: (req: Request) => handleChatProxy(req),
};

// Ensure the service-role key is present at boot (never log its value).
if (!supabaseUrl() || !serviceRoleKey()) {
  console.warn("chat-proxy: Supabase environment variables are not fully configured.");
}
