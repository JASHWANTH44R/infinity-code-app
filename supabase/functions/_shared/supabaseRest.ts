import { serviceRoleKey, supabaseUrl } from "./env.ts";

export class SupabaseRestError extends Error {
  status: number;
  body: string;
  constructor(status: number, body: string) {
    super(`Supabase REST request failed (HTTP ${status})`);
    this.name = "SupabaseRestError";
    this.status = status;
    this.body = body;
  }
}

export async function restRequest(
  path: string,
  init: RequestInit = {},
  options: { service?: boolean; timeoutMs?: number } = {},
): Promise<Response> {
  const base = supabaseUrl();
  if (!base) throw new Error("SUPABASE_URL is not configured");
  const key = options.service === false ? "" : serviceRoleKey();
  if (options.service !== false && !key) {
    throw new Error("Supabase service-role key is not configured");
  }

  const url = `${base}/rest/v1/${path.replace(/^\/+/, "")}`;
  const headers = new Headers(init.headers || {});
  if (key) {
    headers.set("apikey", key);
    headers.set("Authorization", `Bearer ${key}`);
  }
  if (!headers.has("Accept")) headers.set("Accept", "application/json");
  if (init.body && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  const controller = new AbortController();
  const timeoutMs = options.timeoutMs ?? 15_000;
  const timeout = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { ...init, headers, signal: init.signal ?? controller.signal });
  } finally {
    clearTimeout(timeout);
  }
}

export async function restJson<T = unknown>(
  path: string,
  init: RequestInit = {},
  options: { service?: boolean; timeoutMs?: number } = {},
): Promise<T> {
  const res = await restRequest(path, init, options);
  const text = await res.text();
  if (!res.ok) throw new SupabaseRestError(res.status, text.slice(0, 2000));
  if (!text) return undefined as T;
  return JSON.parse(text) as T;
}

export async function rpc<T = unknown>(
  functionName: string,
  args: Record<string, unknown>,
  options: { service?: boolean; timeoutMs?: number } = {},
): Promise<T> {
  return restJson<T>(
    `rpc/${functionName}`,
    {
      method: "POST",
      body: JSON.stringify(args),
    },
    options,
  );
}

export async function insertRow<T = unknown>(
  table: string,
  row: Record<string, unknown>,
  extraHeaders: Record<string, string> = {},
): Promise<T> {
  return restJson<T>(
    table,
    {
      method: "POST",
      headers: { Prefer: "return=representation", ...extraHeaders },
      body: JSON.stringify(row),
    },
    { service: true },
  );
}

export async function patchRows<T = unknown>(
  tableWithQuery: string,
  patch: Record<string, unknown>,
): Promise<T> {
  return restJson<T>(
    tableWithQuery,
    {
      method: "PATCH",
      headers: { Prefer: "return=representation" },
      body: JSON.stringify(patch),
    },
    { service: true },
  );
}

export async function deleteRows(tableWithQuery: string): Promise<void> {
  const res = await restRequest(
    tableWithQuery,
    { method: "DELETE", headers: { Prefer: "return=minimal" } },
    { service: true },
  );
  if (!res.ok) {
    const body = await res.text().catch(() => "");
    throw new SupabaseRestError(res.status, body.slice(0, 2000));
  }
}
