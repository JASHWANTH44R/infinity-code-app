// Environment helpers shared by the Supabase Edge Functions.
// Works in Deno (Supabase hosted/local) and under Node 26 for unit tests.

type EnvSource = { get(name: string): string | undefined };

function envSource(): EnvSource | null {
  const deno = (globalThis as any).Deno;
  if (deno?.env?.get) {
    return { get: (name: string) => deno.env.get(name) };
  }
  const proc = (globalThis as any).process;
  if (proc?.env) {
    return { get: (name: string) => proc.env[name] };
  }
  return null;
}

export function env(name: string, fallback = ""): string {
  const source = envSource();
  const value = source?.get(name);
  return value === undefined || value === null || value === "" ? fallback : value;
}

export function supabaseUrl(): string {
  return env("SUPABASE_URL").replace(/\/+$/, "");
}

function firstJsonValue(raw: string): string {
  if (!raw) return "";
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object") {
      const preferred = (parsed as Record<string, unknown>).default;
      if (typeof preferred === "string" && preferred) return preferred;
      for (const value of Object.values(parsed)) {
        if (typeof value === "string" && value) return value;
      }
    }
  } catch {
    // Ignore malformed JSON and fall back to empty.
  }
  return "";
}

/** Service-role / secret key used only inside Edge Functions. Never send to a client. */
export function serviceRoleKey(): string {
  const legacy = env("SUPABASE_SERVICE_ROLE_KEY");
  if (legacy) return legacy;
  const single = env("SUPABASE_SECRET_KEY");
  if (single) return single;
  return firstJsonValue(env("SUPABASE_SECRET_KEYS"));
}

/** Publishable / anon key (safe for clients, used as the `apikey` gateway header). */
export function publishableKey(): string {
  const legacy = env("SUPABASE_ANON_KEY");
  if (legacy) return legacy;
  const single = env("SUPABASE_PUBLISHABLE_KEY");
  if (single) return single;
  return firstJsonValue(env("SUPABASE_PUBLISHABLE_KEYS"));
}

export function firebaseProjectId(): string {
  return env("FIREBASE_PROJECT_ID", "infinitycode-30a61");
}

export function allowedAdminOrigins(): string[] {
  const raw = env("ADMIN_ALLOWED_ORIGINS", "");
  const defaults = [
    "https://infinitycode-30a61.web.app",
    "https://infinitycode-30a61.firebaseapp.com",
    "http://localhost:5000",
    "http://127.0.0.1:5000",
  ];
  if (!raw) return defaults;
  return raw
    .split(",")
    .map((item) => item.trim())
    .filter(Boolean);
}
