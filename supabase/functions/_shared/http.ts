export const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type, accept, x-requested-with",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Max-Age": "86400",
};

export function jsonResponse(
  body: unknown,
  status = 200,
  extraHeaders: Record<string, string> = {},
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...CORS_HEADERS,
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...extraHeaders,
    },
  });
}

/**
 * OpenAI-compatible typed error body. OpenCode surfaces `error.message` to the chat UI,
 * and `error.code` lets clients map exact conditions (quota, disabled, rate limit).
 */
export function openAiError(
  status: number,
  code: string,
  type: string,
  message: string,
  extraHeaders: Record<string, string> = {},
): Response {
  return jsonResponse(
    {
      error: {
        message,
        type,
        code,
        param: null,
      },
    },
    status,
    extraHeaders,
  );
}

export function preflightResponse(): Response {
  return new Response(null, { status: 204, headers: CORS_HEADERS });
}

export function redactSecret(text: string, secret: string): string {
  if (!text) return text;
  if (!secret || secret.length < 6) return text;
  return text.split(secret).join("[redacted]");
}

export async function readJsonBody(req: Request, maxBytes = 2_000_000): Promise<unknown> {
  const declaredLength = Number(req.headers.get("content-length") || "");
  if (Number.isFinite(declaredLength) && declaredLength > maxBytes) {
    throw new HttpError(413, "payload_too_large", "Request body is too large.");
  }
  const text = await req.text();
  if (new TextEncoder().encode(text).byteLength > maxBytes) {
    throw new HttpError(413, "payload_too_large", "Request body is too large.");
  }
  if (!text.trim()) return {};
  try {
    return JSON.parse(text);
  } catch {
    throw new HttpError(400, "invalid_json", "Request body must be valid JSON.");
  }
}

export class HttpError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "HttpError";
    this.status = status;
    this.code = code;
  }
}
