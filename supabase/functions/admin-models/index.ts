// Admin Models management Edge Function.
//
// Called by the existing Firebase-authenticated admin panel. The caller's Firebase ID
// token is verified server-side against Google's public JWKS (no Firebase Admin SDK /
// service account needed), and the token's `admin: true` custom claim is required.
//
// All database writes use the Supabase service-role key and happen only here. The
// admin panel can list models with a `keySet` boolean, but `realApiKey` is NEVER returned
// to any client and never logged.

import {
  allowedAdminOrigins,
  firebaseProjectId,
  serviceRoleKey,
  supabaseUrl,
} from "../_shared/env.ts";
import {
  bearerToken,
  FirebaseTokenError,
  verifyFirebaseIdToken,
  type FirebaseClaims,
} from "../_shared/firebaseJwt.ts";
import { HttpError, readJsonBody, redactSecret } from "../_shared/http.ts";
import {
  deleteRows,
  insertRow,
  patchRows,
  restJson,
  rpc,
  SupabaseRestError,
} from "../_shared/supabaseRest.ts";
import {
  listProviderModels,
  normaliseCustomBaseUrl,
  PROVIDER_LIST,
  validateProviderKey,
} from "../_shared/providers.ts";

type ModelRow = {
  id: string;
  displayName: string;
  enabled: boolean;
  dailyTokenQuotaPerUser: number;
  isDefault?: boolean;
  contextWindow?: number | null;
  maxOutputTokens?: number | null;
  supportsTools?: boolean | null;
  supportsVision?: boolean | null;
  supportsReasoning?: boolean | null;
  status?: string | null;
  createdAt?: string;
  updatedAt?: string;
};

type AdminModelView = ModelRow & { keySet: boolean };

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const MAX_QUOTA = 10_000_000_000; // 10 billion tokens/day

class AdminError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "AdminError";
    this.status = status;
    this.code = code;
  }
}

function corsHeaders(req: Request): Record<string, string> {
  const origin = req.headers.get("origin") || "";
  const allowed = allowedAdminOrigins();
  const headers: Record<string, string> = {
    "Access-Control-Allow-Headers":
      "authorization, x-client-info, apikey, content-type, accept, x-requested-with",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Access-Control-Max-Age": "86400",
    Vary: "Origin",
  };
  if (origin && allowed.includes(origin)) {
    headers["Access-Control-Allow-Origin"] = origin;
  } else if (!origin) {
    // Non-browser callers (curl/tests) do not send Origin.
    headers["Access-Control-Allow-Origin"] = allowed[0] || "null";
  }
  return headers;
}

function respond(
  req: Request,
  body: unknown,
  status = 200,
  extraHeaders: Record<string, string> = {},
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...corsHeaders(req),
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...extraHeaders,
    },
  });
}

function errorResponse(req: Request, status: number, code: string, message: string): Response {
  return respond(req, { error: { code, message } }, status);
}

function asRecord(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) return {};
  return value as Record<string, unknown>;
}

function requireString(value: unknown, field: string, min: number, max: number): string {
  if (typeof value !== "string") {
    throw new AdminError(400, "invalid_input", `${field} is required.`);
  }
  const trimmed = value.trim();
  if (trimmed.length < min || trimmed.length > max) {
    throw new AdminError(
      400,
      "invalid_input",
      `${field} must be between ${min} and ${max} characters.`,
    );
  }
  return trimmed;
}

function optionalString(value: unknown, field: string, min: number, max: number): string | undefined {
  if (value === undefined || value === null) return undefined;
  return requireString(value, field, min, max);
}

function requireQuota(value: unknown): number {
  const num = typeof value === "number" ? value : Number(value);
  if (!Number.isFinite(num) || !Number.isInteger(num) || num <= 0 || num > MAX_QUOTA) {
    throw new AdminError(
      400,
      "invalid_input",
      "dailyTokenQuotaPerUser must be a positive integer (tokens per day).",
    );
  }
  return num;
}

function optionalBoolean(value: unknown, field: string): boolean | undefined {
  if (value === undefined || value === null) return undefined;
  if (typeof value !== "boolean") {
    throw new AdminError(400, "invalid_input", `${field} must be true or false.`);
  }
  return value;
}

function requireModelId(value: unknown): string {
  if (typeof value !== "string" || !UUID_RE.test(value.trim())) {
    throw new AdminError(400, "invalid_input", "A valid model id is required.");
  }
  return value.trim();
}

function requireProvider(value: unknown): string {
  const providerId = requireString(value, "realProvider", 1, 64).toLowerCase();
  if (!PROVIDER_LIST.some((provider) => provider.id === providerId)) {
    throw new AdminError(
      400,
      "invalid_input",
      `Unsupported provider. Choose one of: ${PROVIDER_LIST.map((p) => p.id).join(", ")}.`,
    );
  }
  return providerId;
}

function requireApiKey(value: unknown, field = "realApiKey"): string {
  const key = requireString(value, field, 4, 4096);
  if (/\s/.test(key)) {
    throw new AdminError(400, "invalid_input", "The API key must not contain whitespace.");
  }
  return key;
}

async function authenticateAdmin(req: Request): Promise<FirebaseClaims> {
  const token = bearerToken(req.headers.get("authorization"));
  if (!token) {
    throw new AdminError(401, "missing_token", "Admin sign-in is required.");
  }
  let claims: FirebaseClaims;
  try {
    claims = await verifyFirebaseIdToken(token, { projectId: firebaseProjectId() });
  } catch (error) {
    const code = error instanceof FirebaseTokenError ? error.code : "invalid_token";
    const message = error instanceof FirebaseTokenError ? error.message : "Invalid admin token.";
    throw new AdminError(401, code, message);
  }
  if (claims.admin !== true) {
    throw new AdminError(403, "admin_required", "This account does not have the admin claim.");
  }
  const allowedEmails = (DenoOrProcessEnv("ADMIN_EMAILS") || "")
    .split(",")
    .map((email) => email.trim().toLowerCase())
    .filter(Boolean);
  if (
    allowedEmails.length > 0 &&
    (!claims.email || !allowedEmails.includes(String(claims.email).toLowerCase()))
  ) {
    throw new AdminError(403, "admin_required", "This admin email is not allowed.");
  }
  return claims;
}

function DenoOrProcessEnv(name: string): string {
  const deno = (globalThis as any).Deno;
  if (deno?.env?.get) return deno.env.get(name) || "";
  const proc = (globalThis as any).process;
  return proc?.env?.[name] || "";
}

/* ---------- OpenCode free-model allowlist (no key, no proxy) ---------- */

type OpenCodeFreeModelRow = {
  modelId: string;
  displayNameOverride: string | null;
  enabled: boolean;
  createdAt?: string;
  updatedAt?: string;
};

function requireFreeModelId(value: unknown): string {
  return requireString(value, "modelId", 1, 200);
}

function optionalDisplayOverride(value: unknown): string | null {
  if (value === undefined || value === null) return null;
  if (typeof value !== "string") {
    throw new AdminError(400, "invalid_input", "displayNameOverride must be text.");
  }
  const trimmed = value.trim();
  if (!trimmed) return null;
  if (trimmed.length > 120) {
    throw new AdminError(400, "invalid_input", "Display name override must be 120 characters or fewer.");
  }
  return trimmed;
}

async function listOpenCodeFreeModels(): Promise<{ models: OpenCodeFreeModelRow[] }> {
  const rows = await restJson<OpenCodeFreeModelRow[]>(
    `openCodeModelAllowlist?select=modelId,displayNameOverride,enabled,createdAt,updatedAt&order=createdAt.desc`,
  );
  return { models: Array.isArray(rows) ? rows : [] };
}

async function createOpenCodeFreeModel(
  input: Record<string, unknown>,
): Promise<{ model: OpenCodeFreeModelRow }> {
  const modelId = requireFreeModelId(input.modelId);
  const displayNameOverride = optionalDisplayOverride(input.displayNameOverride);
  const enabled = optionalBoolean(input.enabled, "enabled") ?? true;
  try {
    const inserted = await insertRow<OpenCodeFreeModelRow[]>("openCodeModelAllowlist", {
      modelId,
      displayNameOverride,
      enabled,
    });
    const model = Array.isArray(inserted) ? inserted[0] : (inserted as unknown as OpenCodeFreeModelRow);
    return { model };
  } catch (error) {
    if (error instanceof SupabaseRestError && error.status === 409) {
      throw new AdminError(409, "already_exists", "This model ID is already in the allowlist.");
    }
    throw error;
  }
}

async function updateOpenCodeFreeModel(
  input: Record<string, unknown>,
): Promise<{ model: OpenCodeFreeModelRow }> {
  const modelId = requireFreeModelId(input.modelId);
  const patch: Record<string, unknown> = {};
  if (input.enabled !== undefined) {
    const enabled = optionalBoolean(input.enabled, "enabled");
    if (enabled !== undefined) patch.enabled = enabled;
  }
  if (Object.prototype.hasOwnProperty.call(input, "displayNameOverride")) {
    patch.displayNameOverride = optionalDisplayOverride(input.displayNameOverride);
  }
  if (Object.keys(patch).length === 0) {
    throw new AdminError(400, "invalid_input", "Nothing to update.");
  }
  patch.updatedAt = new Date().toISOString();
  const updated = await patchRows<OpenCodeFreeModelRow[]>(
    `openCodeModelAllowlist?modelId=eq.${encodeURIComponent(modelId)}`,
    patch,
  );
  if (!Array.isArray(updated) || updated.length === 0) {
    throw new AdminError(404, "not_found", "Allowlist model not found.");
  }
  return { model: updated[0] };
}

async function deleteOpenCodeFreeModel(input: Record<string, unknown>): Promise<{ ok: true }> {
  const modelId = requireFreeModelId(input.modelId);
  await deleteRows(`openCodeModelAllowlist?modelId=eq.${encodeURIComponent(modelId)}`);
  return { ok: true };
}

async function secretModelIds(): Promise<Set<string>> {
  // Only the primary key column is selected. The real key is never read here.
  const rows = await restJson<{ modelId: string }[]>(
    `adminModelSecrets?select=modelId`,
  );
  return new Set((rows || []).map((row) => row.modelId));
}

function optionalMetadataPatch(raw: unknown): Record<string, unknown> {
  const obj = asRecord(raw);
  const patch: Record<string, unknown> = {};
  for (const key of ["contextWindow", "maxOutputTokens"] as const) {
    const value = obj[key];
    if (value === undefined || value === null || value === "") continue;
    const number = typeof value === "number" ? value : Number(value);
    if (Number.isFinite(number) && Number.isInteger(number) && number > 0) {
      patch[key] = number;
    }
  }
  for (const key of ["supportsTools", "supportsVision", "supportsReasoning"] as const) {
    const value = obj[key];
    if (typeof value === "boolean") patch[key] = value;
  }
  if (typeof obj.status === "string") {
    const status = obj.status.trim().slice(0, 64);
    if (status) patch.status = status;
  }
  return patch;
}

function toView(model: ModelRow, keyIds: Set<string>): AdminModelView {
  return {
    id: model.id,
    displayName: model.displayName,
    enabled: model.enabled === true,
    dailyTokenQuotaPerUser: Number(model.dailyTokenQuotaPerUser),
    isDefault: model.isDefault === true,
    contextWindow: model.contextWindow == null ? null : Number(model.contextWindow),
    maxOutputTokens: model.maxOutputTokens == null ? null : Number(model.maxOutputTokens),
    supportsTools: typeof model.supportsTools === "boolean" ? model.supportsTools : null,
    supportsVision: typeof model.supportsVision === "boolean" ? model.supportsVision : null,
    supportsReasoning: typeof model.supportsReasoning === "boolean" ? model.supportsReasoning : null,
    status: typeof model.status === "string" && model.status.trim() ? model.status : null,
    createdAt: model.createdAt,
    updatedAt: model.updatedAt,
    keySet: keyIds.has(model.id),
  };
}

async function listModels(): Promise<AdminModelView[]> {
  const [models, keyIds] = await Promise.all([
    restJson<ModelRow[]>(`adminModels?select=*&order=createdAt.desc`),
    secretModelIds(),
  ]);
  return (models || []).map((model) => toView(model, keyIds));
}

async function createModel(input: Record<string, unknown>): Promise<AdminModelView> {
  const displayName = requireString(input.displayName, "displayName", 1, 120);
  const dailyTokenQuotaPerUser = requireQuota(input.dailyTokenQuotaPerUser);
  const enabled = optionalBoolean(input.enabled, "enabled") ?? false;
  const realProvider = requireProvider(input.realProvider);
  const realModelId = requireString(input.realModelId, "realModelId", 1, 200);
  const realApiKey = requireApiKey(input.realApiKey);
  let realBaseUrl: string | null = null;
  if (realProvider === "custom") {
    const rawBaseUrl = typeof input.realBaseUrl === "string" ? input.realBaseUrl.trim() : "";
    if (!rawBaseUrl) {
      throw new AdminError(400, "invalid_input", "Base URL is required for a custom provider.");
    }
    try {
      realBaseUrl = normaliseCustomBaseUrl(rawBaseUrl);
    } catch (error) {
      throw new AdminError(
        400,
        "invalid_input",
        error instanceof Error ? error.message : "Invalid custom provider base URL.",
      );
    }
  }

  // Real test call before saving anything.
  const validation = await validateProviderKey(
    realProvider,
    realModelId,
    realApiKey,
    fetch,
    realBaseUrl || undefined,
  );
  if (!validation.ok) {
    throw new AdminError(
      400,
      "key_validation_failed",
      validation.message || "The provider key/model test call failed.",
    );
  }

  const metadata = optionalMetadataPatch(input.modelMetadata ?? input);
  const inserted = await insertRow<ModelRow[]>("adminModels", {
    displayName,
    enabled,
    dailyTokenQuotaPerUser,
    ...metadata,
  });
  const model = Array.isArray(inserted) ? inserted[0] : (inserted as unknown as ModelRow);
  if (!model || !model.id) {
    throw new AdminError(500, "server_error", "Could not create the model row.");
  }
  try {
    await insertRow("adminModelSecrets", {
      modelId: model.id,
      realProvider,
      realModelId,
      realApiKey,
      realBaseUrl,
    });
  } catch (error) {
    // Best-effort rollback so a half-created model never stays enabled without a secret.
    try {
      await deleteRows(`adminModels?id=eq.${encodeURIComponent(model.id)}`);
    } catch {
      // ignore rollback failure
    }
    console.error("admin-models: failed storing secret after model insert", {
      modelId: model.id,
      error: error instanceof Error ? error.message : String(error),
    });
    throw new AdminError(500, "server_error", "Could not store the provider key securely.");
  }
  return toView(model, new Set([model.id]));
}

async function fetchProviderModelsAction(
  input: Record<string, unknown>,
): Promise<{ models: { id: string; name?: string }[] }> {
  const realProvider = requireProvider(input.realProvider);
  const realApiKey = requireApiKey(input.realApiKey);
  let realBaseUrl: string | undefined;
  if (realProvider === "custom") {
    const rawBaseUrl = typeof input.realBaseUrl === "string" ? input.realBaseUrl.trim() : "";
    if (!rawBaseUrl) {
      throw new AdminError(400, "invalid_input", "Base URL is required for a custom provider.");
    }
    try {
      realBaseUrl = normaliseCustomBaseUrl(rawBaseUrl);
    } catch (error) {
      throw new AdminError(
        400,
        "invalid_input",
        error instanceof Error ? error.message : "Invalid custom provider base URL.",
      );
    }
  }
  const result = await listProviderModels(realProvider, realApiKey, fetch, realBaseUrl);
  if (!result.ok) {
    throw new AdminError(400, "models_fetch_failed", result.message || "Could not fetch models.");
  }
  return { models: result.models || [] };
}

async function createManyModels(input: Record<string, unknown>): Promise<{ models: AdminModelView[] }> {
  const displayName = requireString(input.displayName, "displayName", 1, 120);
  const dailyTokenQuotaPerUser = requireQuota(input.dailyTokenQuotaPerUser);
  const enabled = optionalBoolean(input.enabled, "enabled") ?? false;
  const realProvider = requireProvider(input.realProvider);
  const realApiKey = requireApiKey(input.realApiKey);

  const rawIds = Array.isArray(input.realModelIds)
    ? input.realModelIds
    : typeof input.realModelId === "string"
    ? [input.realModelId]
    : [];
  const seen = new Set<string>();
  const realModelIds: string[] = [];
  for (const rawId of rawIds) {
    if (typeof rawId !== "string") continue;
    const id = rawId.trim();
    if (!id || id.length > 200 || seen.has(id)) continue;
    seen.add(id);
    realModelIds.push(id);
    if (realModelIds.length >= 100) break;
  }
  if (realModelIds.length === 0) {
    throw new AdminError(400, "invalid_input", "Select or enter at least one real model id.");
  }

  let realBaseUrl: string | null = null;
  if (realProvider === "custom") {
    const rawBaseUrl = typeof input.realBaseUrl === "string" ? input.realBaseUrl.trim() : "";
    if (!rawBaseUrl) {
      throw new AdminError(400, "invalid_input", "Base URL is required for a custom provider.");
    }
    try {
      realBaseUrl = normaliseCustomBaseUrl(rawBaseUrl);
    } catch (error) {
      throw new AdminError(
        400,
        "invalid_input",
        error instanceof Error ? error.message : "Invalid custom provider base URL.",
      );
    }
  }

  // Real test call with the first selected model validates the key before anything is saved.
  const validation = await validateProviderKey(
    realProvider,
    realModelIds[0],
    realApiKey,
    fetch,
    realBaseUrl || undefined,
  );
  if (!validation.ok) {
    throw new AdminError(
      400,
      "key_validation_failed",
      validation.message || "The provider key/model test call failed.",
    );
  }

  const metadataById = asRecord(input.modelMetadata);
  const created: ModelRow[] = [];
  try {
    for (const modelId of realModelIds) {
      const modelDisplayName = (
        realModelIds.length === 1 ? displayName : `${displayName} · ${modelId}`
      ).slice(0, 120);
      const metadata = optionalMetadataPatch(metadataById[modelId]);
      const inserted = await insertRow<ModelRow[]>("adminModels", {
        displayName: modelDisplayName,
        enabled,
        dailyTokenQuotaPerUser,
        ...metadata,
      });
      const model = Array.isArray(inserted) ? inserted[0] : (inserted as unknown as ModelRow);
      if (!model || !model.id) throw new Error("Could not create the model row.");
      try {
        await insertRow("adminModelSecrets", {
          modelId: model.id,
          realProvider,
          realModelId: modelId,
          realApiKey,
          realBaseUrl,
        });
      } catch (secretError) {
        try {
          await deleteRows(`adminModels?id=eq.${encodeURIComponent(model.id)}`);
        } catch {
          // ignore rollback failure
        }
        throw secretError;
      }
      created.push(model);
    }
  } catch (error) {
    // Best-effort rollback of rows already inserted so a partial batch never remains.
    for (const model of created) {
      try {
        await deleteRows(`adminModels?id=eq.${encodeURIComponent(model.id)}`);
      } catch {
        // ignore rollback failure
      }
    }
    console.error("admin-models: batch create failed", {
      count: created.length,
      error: error instanceof Error ? error.message : String(error),
    });
    throw new AdminError(500, "server_error", "Could not store the selected models securely.");
  }

  const keyIds = new Set(created.map((model) => model.id));
  return { models: created.map((model) => toView(model, keyIds)) };
}

async function updateModel(input: Record<string, unknown>): Promise<AdminModelView> {
  const id = requireModelId(input.id);
  const patch: Record<string, unknown> = {};
  const displayName = optionalString(input.displayName, "displayName", 1, 120);
  if (displayName !== undefined) patch.displayName = displayName;
  const enabled = optionalBoolean(input.enabled, "enabled");
  if (enabled !== undefined) patch.enabled = enabled;
  if (input.dailyTokenQuotaPerUser !== undefined) {
    patch.dailyTokenQuotaPerUser = requireQuota(input.dailyTokenQuotaPerUser);
  }
  if (input.modelMetadata !== undefined) {
    Object.assign(patch, optionalMetadataPatch(input.modelMetadata));
  }
  if (Object.keys(patch).length === 0) {
    throw new AdminError(400, "invalid_input", "Nothing to update.");
  }
  patch.updatedAt = new Date().toISOString();

  const updated = await patchRows<ModelRow[]>(
    `adminModels?id=eq.${encodeURIComponent(id)}`,
    patch,
  );
  if (!Array.isArray(updated) || updated.length === 0) {
    throw new AdminError(404, "not_found", "Model not found.");
  }
  const keyIds = await secretModelIds();
  return toView(updated[0], keyIds);
}

async function replaceKey(input: Record<string, unknown>): Promise<{ ok: true; keySet: true }> {
  const id = requireModelId(input.id);
  const realApiKey = requireApiKey(input.realApiKey);

  const existingRows = await restJson<
    { realProvider: string; realModelId: string; realBaseUrl?: string | null }[]
  >(
    `adminModelSecrets?modelId=eq.${encodeURIComponent(id)}&select=realProvider,realModelId,realBaseUrl&limit=1`,
  );
  const existing = Array.isArray(existingRows) && existingRows.length ? existingRows[0] : null;
  if (!existing) {
    throw new AdminError(404, "not_found", "Model secret not found.");
  }

  const validation = await validateProviderKey(
    existing.realProvider,
    existing.realModelId,
    realApiKey,
    fetch,
    existing.realBaseUrl || undefined,
  );
  if (!validation.ok) {
    throw new AdminError(
      400,
      "key_validation_failed",
      validation.message || "The provider key test call failed.",
    );
  }

  const updated = await patchRows<{ modelId: string }[]>(
    `adminModelSecrets?modelId=eq.${encodeURIComponent(id)}`,
    { realApiKey, updatedAt: new Date().toISOString() },
  );
  if (!Array.isArray(updated) || updated.length === 0) {
    throw new AdminError(404, "not_found", "Model secret not found.");
  }
  return { ok: true, keySet: true };
}

async function setDefaultAdminModel(
  input: Record<string, unknown>,
): Promise<{ model?: AdminModelView; ok: true }> {
  const id = requireModelId(input.id);
  const makeDefault = optionalBoolean(input.isDefault, "isDefault") ?? true;
  if (!makeDefault) {
    await patchRows(
      `adminModels?isDefault=eq.true`,
      { isDefault: false, updatedAt: new Date().toISOString() },
    );
    return { ok: true };
  }
  const existing = await restJson<ModelRow[]>(
    `adminModels?id=eq.${encodeURIComponent(id)}&select=*&limit=1`,
  );
  if (!Array.isArray(existing) || existing.length === 0) {
    throw new AdminError(404, "not_found", "Model not found.");
  }
  const updated = await rpc<ModelRow>("set_admin_model_default", { p_model_id: id });
  const keyIds = await secretModelIds();
  return { ok: true, model: toView(updated, keyIds) };
}

async function deleteModel(input: Record<string, unknown>): Promise<{ ok: true }> {
  const id = requireModelId(input.id);
  await deleteRows(`adminModels?id=eq.${encodeURIComponent(id)}`);
  return { ok: true };
}

const APP_RELEASE_BUCKET = "app-releases";

function requireReleaseVersionCode(value: unknown): number {
  const number = typeof value === "number" ? value : Number(String(value ?? "").trim());
  if (!Number.isFinite(number) || !Number.isInteger(number) || number <= 0 || number > 2_100_000_000) {
    throw new AdminError(400, "invalid_input", "versionCode must be a positive whole number.");
  }
  return number;
}

function releaseObjectPath(versionCode: number): string {
  return `releases/${versionCode}/app-release.apk`;
}

function storageAuthHeaders(extra: Record<string, string> = {}): Record<string, string> {
  const key = serviceRoleKey();
  return {
    apikey: key,
    Authorization: `Bearer ${key}`,
    ...extra,
  };
}

async function createReleaseUpload(
  input: Record<string, unknown>,
): Promise<{ bucket: string; path: string; token: string; signedUploadUrl: string; publicUrl: string }> {
  const versionCode = requireReleaseVersionCode(input.versionCode);
  const path = releaseObjectPath(versionCode);
  const base = supabaseUrl().replace(/\/+$/, "");
  const response = await fetch(
    `${base}/storage/v1/object/upload/sign/${APP_RELEASE_BUCKET}/${path}`,
    {
      method: "POST",
      headers: storageAuthHeaders({ "Content-Type": "application/json", "x-upsert": "true" }),
      body: "{}",
    },
  );
  const raw = await response.text().catch(() => "");
  if (!response.ok) {
    throw new AdminError(
      500,
      "storage_error",
      `Could not create a signed upload URL (HTTP ${response.status}).`,
    );
  }
  let data: Record<string, unknown> = {};
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object") data = parsed as Record<string, unknown>;
  } catch {
    data = {};
  }
  const relativeUrl = typeof data.url === "string" ? data.url.trim() : "";
  let token = "";
  try {
    token = relativeUrl ? new URL(relativeUrl, base).searchParams.get("token") || "" : "";
  } catch {
    token = "";
  }
  if (!relativeUrl || !token) {
    throw new AdminError(500, "storage_error", "Storage did not return a signed upload token.");
  }
  const signedUploadUrl = relativeUrl.startsWith("http")
    ? relativeUrl
    : `${base}/storage/v1${relativeUrl.startsWith("/") ? "" : "/"}${relativeUrl}`;
  return {
    bucket: APP_RELEASE_BUCKET,
    path,
    token,
    signedUploadUrl,
    publicUrl: `${base}/storage/v1/object/public/${APP_RELEASE_BUCKET}/${path}`,
  };
}

async function deleteReleaseObject(input: Record<string, unknown>): Promise<{ ok: true }> {
  const versionCode = requireReleaseVersionCode(input.versionCode);
  const path = releaseObjectPath(versionCode);
  const base = supabaseUrl().replace(/\/+$/, "");
  const response = await fetch(
    `${base}/storage/v1/object/${APP_RELEASE_BUCKET}/${path}`,
    {
      method: "DELETE",
      headers: storageAuthHeaders(),
    },
  );
  if (!response.ok && response.status !== 404) {
    throw new AdminError(
      500,
      "storage_error",
      `Could not delete the release APK from storage (HTTP ${response.status}).`,
    );
  }
  return { ok: true };
}

async function usageSummary(): Promise<{ models: unknown[] }> {
  const rows = await rpc<unknown[]>("admin_usage_summary", {});
  return { models: Array.isArray(rows) ? rows : [] };
}

export async function handleAdminModels(req: Request): Promise<Response> {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders(req) });
  }
  if (req.method !== "POST") {
    return errorResponse(req, 405, "method_not_allowed", "Use POST.");
  }

  let claims: FirebaseClaims;
  try {
    claims = await authenticateAdmin(req);
  } catch (error) {
    if (error instanceof AdminError) {
      return errorResponse(req, error.status, error.code, error.message);
    }
    console.error("admin-models: auth verification failed", {
      error: error instanceof Error ? error.message : String(error),
    });
    return errorResponse(req, 401, "invalid_token", "Could not verify admin token.");
  }

  let body: Record<string, unknown>;
  try {
    const parsed = await readJsonBody(req, 2_000_000);
    body = asRecord(parsed);
  } catch (error) {
    if (error instanceof HttpError) {
      return errorResponse(req, error.status, error.code, error.message);
    }
    return errorResponse(req, 400, "invalid_json", "Request body must be valid JSON.");
  }
  const action = typeof body.action === "string" ? body.action : "";
  if (!action) {
    return errorResponse(req, 400, "invalid_input", "Missing action.");
  }

  try {
    let result: unknown;
    switch (action) {
      case "list":
        result = { models: await listModels() };
        break;
      case "create":
        result = { model: await createModel(body) };
        break;
      case "createMany":
        result = await createManyModels(body);
        break;
      case "fetchProviderModels":
        result = await fetchProviderModelsAction(body);
        break;
      case "update":
        result = { model: await updateModel(body) };
        break;
      case "replaceKey":
        result = await replaceKey(body);
        break;
      case "delete":
        result = await deleteModel(body);
        break;
      case "setDefaultAdminModel":
        result = await setDefaultAdminModel(body);
        break;
      case "createReleaseUpload":
        result = await createReleaseUpload(body);
        break;
      case "deleteReleaseObject":
        result = await deleteReleaseObject(body);
        break;
      case "usageSummary":
        result = await usageSummary();
        break;
      case "listOpenCodeFreeModels":
        result = await listOpenCodeFreeModels();
        break;
      case "createOpenCodeFreeModel":
        result = await createOpenCodeFreeModel(body);
        break;
      case "updateOpenCodeFreeModel":
        result = await updateOpenCodeFreeModel(body);
        break;
      case "deleteOpenCodeFreeModel":
        result = await deleteOpenCodeFreeModel(body);
        break;
      default:
        return errorResponse(req, 400, "invalid_action", `Unknown action: ${action}`);
    }
    console.log("admin-models", {
      action,
      admin: String(claims.sub || "").slice(0, 64),
    });
    const createdStatus =
      action === "create" ||
      action === "createMany" ||
      action === "createOpenCodeFreeModel"
        ? 201
        : 200;
    return respond(req, result, createdStatus);
  } catch (error) {
    if (error instanceof AdminError) {
      return errorResponse(req, error.status, error.code, error.message);
    }
    const rawMessage = error instanceof Error ? error.message : String(error);
    // Never leak provider keys or service credentials in logs/responses.
    const safeMessage = redactSecret(rawMessage, serviceRoleKey());
    console.error("admin-models: action failed", {
      action,
      error: safeMessage.slice(0, 300),
    });
    return errorResponse(req, 500, "server_error", "The admin request failed. Check server logs.");
  }
}

export default {
  fetch: (req: Request) => handleAdminModels(req),
};

if (!supabaseUrl() || !serviceRoleKey()) {
  console.warn("admin-models: Supabase environment variables are not fully configured.");
}
