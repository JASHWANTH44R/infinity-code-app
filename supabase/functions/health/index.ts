// Lightweight public keep-warm health check.
// Ping this URL every 2-3 days from any free external scheduler (cron-job.org,
// UptimeRobot, GitHub Actions schedule) so the Supabase free project does not
// pause after 7 days of inactivity. The handler also performs a tiny database
// query so Postgres activity is recorded as well.

import { serviceRoleKey, supabaseUrl } from "../_shared/env.ts";
import { jsonResponse, preflightResponse } from "../_shared/http.ts";
import { restRequest } from "../_shared/supabaseRest.ts";

export async function handleHealth(req: Request): Promise<Response> {
  if (req.method === "OPTIONS") return preflightResponse();
  if (req.method !== "GET" && req.method !== "POST" && req.method !== "HEAD") {
    return jsonResponse({ ok: false, error: "method_not_allowed" }, 405);
  }

  let dbOk = false;
  let dbError: string | null = null;
  if (supabaseUrl() && serviceRoleKey()) {
    try {
      const res = await restRequest(
        "adminModels?select=id&limit=1",
        { method: "GET", headers: { Prefer: "count=exact" } },
        { service: true, timeoutMs: 8000 },
      );
      dbOk = res.ok;
      if (!res.ok) dbError = `HTTP ${res.status}`;
    } catch (error) {
      console.error("health: database check failed", {
        error: error instanceof Error ? error.message : String(error),
      });
      dbError = "database_error";
    }
  } else {
    dbError = "supabase_env_missing";
  }

  return jsonResponse(
    {
      ok: dbOk,
      service: "infinity-code-models",
      time: new Date().toISOString(),
      db: dbOk ? "ok" : "error",
      dbError: dbOk ? undefined : dbError,
    },
    dbOk ? 200 : 503,
  );
}

export default {
  fetch: (req: Request) => handleHealth(req),
};
