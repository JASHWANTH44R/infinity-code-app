# Admin-Provided Models — Architecture

This document describes how an administrator adds a real provider API key once and enables
models that every app user can use immediately — without any provider key ever reaching a
device, the app, the admin panel DOM, or a log.

## Components

| Component | Location | Purpose |
| --- | --- | --- |
| Postgres schema + RLS + RPCs | `supabase/migrations/20261219000000_admin_models.sql` (admin project) | Tables, RLS policies, Realtime publication, atomic quota/rate-limit functions |
| `chat-proxy` Edge Function | `supabase/functions/chat-proxy/index.ts` | OpenAI-compatible streaming proxy; verifies session JWT, checks model enabled/quota fresh per request, forwards to provider, bills tokens |
| `admin-models` Edge Function | `supabase/functions/admin-models/index.ts` | Admin CRUD; verifies Firebase admin ID token via Google JWKS; validates keys with a real provider test call; service-role DB access |
| `health` Edge Function | `supabase/functions/health/index.ts` | Public keep-warm ping with a tiny DB query |
| Admin panel tab | NOT IN THIS REPO (panel is hosted separately; `public/` here holds only image assets) | "Admin Models" tab + Supabase backend config in Settings |
| App integration | `app/src/main/java/com/infinitycode/included/` + `ChatViewModel`, `ChatProviderSyncHelper`, `OpenCodeClient` | Anonymous Supabase session, Realtime subscription, cached catalog, hidden OpenCode provider, typed errors |

### Identity note (explicit deviation directed by the product owner)

The original brief specified Firebase Authentication as the app identity source. The app
had already removed Firebase sign-in (commit `e6c8026`, v1.0.33) and the product owner
directed: **no Firebase Auth in the app — Supabase for identity**. (Announcements/updates still use public Firestore REST reads and the admin panel uses Firebase Auth; FCM is play-flavor only.) Therefore:

- **App users**: the app creates a **Supabase Anonymous Auth** session in the background
  (no sign-in screen, no email/name, no user action). Anonymous users carry the
  `authenticated` Postgres role, so RLS still enforces "signed-in only" and the daily quota
  is keyed to the anonymous user's `sub` (one stable identity per app install).
- **Admin panel**: keeps its existing Firebase Auth email/password login and `admin: true`
  custom claim. `admin-models` verifies that Firebase ID token server-side with standard
  RS256 JWT verification against Google's public JWKS — no Firebase Admin SDK and no
  service account key.

## Request flow (chat)

```
App (OpenCode) ──HTTPS──> Supabase Edge Function chat-proxy (verify_jwt = true)
                              │ 1. Gateway verifies Supabase JWT signature + expiry
                              │ 2. Handler re-checks exp/role/issuer/sub
                              │ 3. SELECT adminModels WHERE id = requested model   (fresh every request)
                              │    -> disabled / missing => typed 403/404
                              │ 4. check_rate_limit(uid) + check_rate_limit(ip hash) (Postgres RPC)
                              │ 5. reserve_usage(uid, UTC date, modelId, quota, reserve) (atomic)
                              │    -> denied => 429 daily_quota_exceeded (exact message)
                              │ 6. SELECT adminModelSecrets (service role only)
                              │ 7. Forward to provider with real key, stream SSE
                              │    (periodically re-checks enabled state; aborts if disabled)
                              │ 8. adjust_usage(actual - reserved) on completion/error/cancel
                              ▼
                         Real provider (OpenAI / OpenRouter / DeepSeek / Groq / Mistral /
                         Together / xAI / Gemini OpenAI-compat / Anthropic Messages adapter /
                         Custom OpenAI-compatible endpoint with stored public HTTPS realBaseUrl)
```

The function is mounted at:

```
https://<project-ref>.supabase.co/functions/v1/chat-proxy
```

OpenCode's hidden provider base URL is:

```
https://<project-ref>.supabase.co/functions/v1/chat-proxy/v1
```

### Request authentication and headers

- The app stores the Supabase anonymous session (access token, refresh token, expiry,
  anonymous user id) in app-private `SharedPreferences`.
- The access token is synced into OpenCode's credential store for the hidden provider
  `infinity-included` (`POST /api/credential`). OpenCode sends it as
  `Authorization: Bearer <access-token>`. The public publishable key is also attached as
  an `apikey` model header.
- The access token is refreshed proactively when < 5 minutes remain (30 s background
  check), on REST 401, and before chat turns. On rotation the new token is re-synced to
  OpenCode's credential store and Realtime receives an `access_token` update.
- `chat-proxy` is deployed with `verify_jwt = true`, so the Supabase gateway rejects a
  missing/tampered/expired JWT before the handler runs. The handler still validates
  `exp`, `role == authenticated`, issuer, and `sub` before touching Postgres or a provider.

## Where keys live

| Secret | Stored where | Reachable by client? |
| --- | --- | --- |
| Real provider API keys | `public."adminModelSecrets"."realApiKey"` in Postgres | **No** — RLS enabled with no policies, all privileges revoked from `anon`/`authenticated`; only the Edge Function service-role key reads it |
| Supabase service-role key | Supabase Edge Functions environment only | **No** — never in admin panel, app, repo, logs, or responses |
| Supabase publishable key | App `BuildConfig`, admin panel localStorage/Settings | Yes by design (public identifier, RLS still applies) |
| Admin's Firebase ID token | Admin browser (Firebase Auth SDK) | Only the admin's own browser; sent to `admin-models` over HTTPS |
| App's Supabase session token | App-private SharedPreferences + OpenCode credential store | On the device only (required to call the proxy) |
| Daily usage counters | `public.usage` | User can read only own rows via RLS; writes only via service-role RPCs |

`admin-models` never selects `realApiKey` in list responses; `list` selects only
`modelId` from `adminModelSecrets` to compute a `keySet` boolean. Create/replace-key
validate the key with a real non-streaming test call before saving. Keys are redacted from
any upstream error text returned to a caller and are never logged.

## Quota and rate limiting

- **Atomic quota**: `reserve_usage` takes a transaction advisory lock on
  `(uid, date, modelId)`, inserts the usage row if needed, denies when `tokensUsed >= quota`,
  otherwise reserves `min(desiredReserve, remainingQuota)` in one transaction. Concurrent
  requests therefore cannot both consume the last remaining quota.
- `reserve_usage` uses a conservative estimate (prompt text + requested `max_tokens`,
  default 2048 output tokens). When the stream ends, `adjust_usage(actual - reserved)`
  reconciles using the provider's reported `usage` (or a character-based estimate if the
  provider omitted it). Errors/cancellations release the full reservation.
- Quota date is **UTC** (`YYYY-MM-DD`); the user-facing message says "try again tomorrow".
- **Rate limiting** is independent of quota: `check_rate_limit` is a fixed-window counter
  in Postgres keyed by `uid:<sub>` (default 30 req/min) and `ip:<sha256(ip)>` (default 60
  req/min), configurable via `CHAT_RATE_LIMIT_PER_MINUTE`, `CHAT_IP_RATE_LIMIT_PER_MINUTE`,
  `CHAT_RATE_LIMIT_WINDOW_SECONDS`. Over-limit returns HTTP 429 with `Retry-After` and
  typed code `rate_limited`.
- The enabled/disabled state and quota are read from Postgres on **every** request — never
  cached. During a stream the function re-checks `enabled` every 2 s
  (`CHAT_ENABLED_RECHECK_MS`); disabling or deleting a model aborts in-flight streams with
  a typed `model_disabled` SSE error.

## Realtime propagation and offline cache

- `adminModels` is added to the `supabase_realtime` publication with
  `REPLICA IDENTITY FULL`.
- RLS policy `adminModels readable by authenticated users` allows `SELECT` for
  `authenticated`; Realtime applies that policy to Postgres Changes events.
- The app opens a Phoenix-protocol WebSocket to
  `wss://<ref>.supabase.co/realtime/v1/websocket?apikey=<publishable>&vsn=1.0.0`, joins
  `realtime:public:adminModels` with `postgres_changes` for `event: "*"`, and sends the
  Supabase access token in the join payload and via `access_token` messages on refresh.
- INSERT/UPDATE/DELETE events are applied to the in-memory list and the last-known list is
  persisted in `SharedPreferences` (`included_models_v1`). On startup and after any
  disconnect the app shows the cached list immediately, then reconciles with a fresh REST
  read (`GET /rest/v1/adminModels?select=id,displayName,enabled,dailyTokenQuotaPerUser,createdAt`)
  and resubscribes with exponential backoff (1 s → 30 s).
- Enabled models are merged into the existing catalog as provider
  `infinity-included` / shared public display name **`INCLUDED_PROVIDER_DISPLAY_NAME` = "Infinity Models"**
  (the internal provider id is never shown in the user-facing group label), always
  `usableNow = true`, with their daily quota shown (e.g. `500K tokens/day`). Disabled or
  deleted models disappear immediately from the merged list.
- If Supabase/Realtime/REST is unreachable, cached included models remain visible with a
  clear **"Temporarily unavailable"** state and are not selectable. BYOK providers and
  OpenCode's own free models are completely independent and continue working.

## Hidden provider sync to OpenCode

- `OpenCodeClient.writeOpenCodeConfig` always writes the `infinity-included` provider
  (name, `@ai-sdk/openai-compatible`, `options.baseURL = .../functions/v1/chat-proxy/v1`,
  enabled model ids/display names, public `apikey` model header) and preserves all other
  config keys. Real provider keys are never written to `opencode.json`.
- The Supabase access token is stored via OpenCode's official credential API
  (`POST /api/credential`), never in `opencode.json`.
- When the enabled model list changes, the app rewrites the config and calls OpenCode's
  reload endpoint; if reload is unsupported it performs the existing safe restart flow.
  Token-only rotations only update the credential.

## Typed errors surfaced in chat

| Code | HTTP | User-facing message |
| --- | --- | --- |
| `daily_quota_exceeded` | 429 | `Daily limit reached for this model — try again tomorrow, or use your own key` |
| `model_disabled` | 403 / SSE | `This model is currently unavailable because it was disabled by the administrator.` |
| `model_not_found` | 404 | `This included model is no longer available. Pick another model.` |
| `rate_limited` | 429 | `Too many requests — please wait a moment and try again.` |
| `model_not_configured` / `service_unavailable` / `upstream_unavailable` | 503/502 | `Included models are temporarily unavailable. Your own providers and OpenCode free models still work.` |

`IncludedModelErrors.humanize` maps these even when OpenCode wraps the provider error body.

## Keep-warm (Supabase free tier)

Supabase free projects pause after **7 days without activity**. A paused project's first
request can fail or take minutes to wake, which the app handles as "Temporarily
unavailable" and retries automatically.

Approach:

1. Deploy the public `health` function (`verify_jwt = false`).
2. Create a free external scheduler job (e.g. cron-job.org, UptimeRobot, or the included
   GitHub Actions workflow `.github/workflows/keep-warm.yml`, which is scheduled every 2
   days) that calls
   `GET https://<project-ref>.supabase.co/functions/v1/health` **every 2–3 days** (e.g.
   every 48 hours). The function performs a trivial `adminModels` REST query with the
   service role so both Edge Functions and Postgres see activity.
   The live endpoint for this project is
   `https://ocqxiinuczgyjinjdmfk.supabase.co/functions/v1/health`.
3. Optional in-database backup using `pg_cron` + `pg_net` to call the same URL daily
   (stored URL/secret in Vault) — this does **not** help while the project is already
   paused because `pg_cron` also stops, so an external scheduler remains required.

Limits to document honestly:

- Keep-warm only works while the external scheduler itself is active and the URL/project
  ref is correct; if the scheduler is paused, deleted, or misconfigured for 7 days, the
  project pauses.
- A paused project cannot be kept warm by any in-project mechanism; the first request
  after a pause may take minutes or fail with 503. The app shows "Temporarily unavailable"
  and keeps retrying/resubscribing.
- Supabase free tier also has project/egress limits; keep-warm does not change those.

## OpenCode free-model allowlist (separate, key-free curation layer)

This is a **separate, simpler visibility gate** for OpenCode's *own built-in free models*
(provider `opencode`, flagged `isFree` in OpenCode's live catalog). It is intentionally
distinct from Admin Models / the paid proxy above:

- **No API key, no provider validation, no proxy.** OpenCode still calls its own free
  model endpoints directly. The backend only stores which `modelId`s are allowed.
- **Table**: `public."openCodeModelAllowlist"` (`modelId` PK, `displayNameOverride`,
  `enabled` default true, `createdAt`, `updatedAt`).
  - RLS enabled; `authenticated` (including the app's anonymous Supabase session) has
    `SELECT` only; clients have no INSERT/UPDATE/DELETE privileges.
  - Writes happen only through the `admin-models` Edge Function (service-role key after
    Firebase admin token verification): `listOpenCodeFreeModels`,
    `createOpenCodeFreeModel`, `updateOpenCodeFreeModel`, `deleteOpenCodeFreeModel`.
  - Added to `supabase_realtime` publication with replica identity full.
- **Default is explicit/deny**: a model with no row or `enabled = false` is hidden. On a
  fresh setup users see **zero** OpenCode free models until the admin adds at least one
  enabled row. The admin tab shows the banner
  "No OpenCode free models are currently visible to users — add at least one model to the allowlist."
  when zero rows are enabled.
- **App cross-reference**: the app subscribes to `openCodeModelAllowlist` via Supabase
  Realtime (same Phoenix WebSocket client, table/topic generalized), caches the last-known
  allowlist in `SharedPreferences` (`opencode_free_models_v1`), and filters the per-device
  OpenCode live/cached catalog in `OpenCodeFreeModels.applyAllowlist`:
  - only `providerId == "opencode"` free models are gated,
  - a model survives only if its exact `modelId` has an enabled allowlist row,
  - `displayNameOverride` replaces `modelName` when set,
  - allowlist ids that don't exist in OpenCode's catalog simply never match.
- **Empty state**: when the live OpenCode free-model catalog and the enabled allowlist have
  zero overlap, the model picker and Model Settings show
  **"No free models currently available"** while the normal BYOK / Admin Models paths stay
  available.
- **Unaffected**: user BYOK providers, third-party providers, and Admin Models (paid proxy
  models, provider `infinity-included`) are not filtered by this feature.
- **Disabled selection**: if the currently selected OpenCode model is removed/disabled
  from the allowlist, the app clears that selection and `resolveActiveModelTarget` refuses
  to resolve an OpenCode model that is no longer present in the curated catalog.
- **Offline**: the app uses the last cached allowlist with the cached OpenCode catalog;
  Realtime reconnects/reconciles automatically and REST failures keep cached entries.

## Model labels, admin metadata, and Settings layout

- Composer model chip displays `ActiveModelTarget.modelDisplayName` (the selected model's
  real `displayName`, never the provider/group label); long-press opens the full-name dialog.
- Admin-provided models may store optional real metadata from provider `/models` responses:
  `contextWindow`, `maxOutputTokens`, `supportsTools`, `supportsVision`, `supportsReasoning`,
  `status`. These propagate to the app cache, OpenCode config (`limit`, `tool_call`,
  `reasoning`, `attachment`), and Model Settings notes; missing values stay null and are omitted.
- Model Settings rows share one `CatalogModelRow` layout and always expose the `Set Default`
  action slot; group headers give the label weight + ellipsis and keep the `N model(s)` count
  unweighted so it never overflows at large font sizes.

## Default model priority and explicit admin default

- On first run / when no global default is saved, `ModelCatalogRepository.pickFirstRunFreeDefault`
  chooses only among `usableNow = true` models in this order:
  1. an explicit admin-chosen default (`adminModels.isDefault = true`, if enabled & present),
  2. OpenCode's own built-in free model (`providerId = opencode`, `isFree = true`, and allowlisted),
  3. admin-provided models (`infinity-included`),
  4. BYOK / user-keyed providers.
- Admin Models has an explicit **Set as default** / **Clear default** action (Edge Function
  action `setDefaultAdminModel`, Postgres RPC `set_admin_model_default`, single-default unique
  index). Enabling a model never changes the default by itself; only this action sets
  `isDefault = true` and propagates via Realtime. The app applies an explicit admin default as
  the global default and clears/replaces any previous admin default.

## Admin-controlled app updates

- Firestore `appReleases/{versionCode}` stores release metadata (`versionCode`, `versionName`,
  `changelog`, `downloadUrl`, `fileSizeBytes`, `sha256`, `isCritical`,
  `minSupportedVersionCode`, `isBeta`, `createdAt`, `active`). Public reads are restricted to
  `active == true`; all writes require the Firebase `admin: true` claim.
- Admin panel **App Updates** uploads the APK with real progress, computes SHA-256 and size in the
  browser, writes the release doc, and supports activate/deactivate/delete (delete removes the
  stored APK too). Firebase Storage path is `releases/{versionCode}/app-release.apk` with
  `storage.rules` (`releases/**` signed-in read, admin-only write). Because project
  `infinitycode-30a61` has billing disabled and no Firebase Storage bucket, the panel falls back to
  the existing Supabase public `app-releases` bucket through an admin-authenticated signed upload
  URL (`admin-models` Edge Function actions `createReleaseUpload` / `deleteReleaseObject`).
- Release builds query active releases on launch and via a daily WorkManager job
  (`NetworkType.CONNECTED`, `requiresBatteryNotLow`). Debug builds never check. Newer versions show
  a dismissible dialog, or a mandatory non-dismissible dialog when `isCritical` or installed
  `versionCode < minSupportedVersionCode`. Beta releases are included only when the user enables
  **Get beta updates** in Settings → Updates.
- Downloads stream to app cache with progress, are SHA-256 verified before use (mismatches are
  deleted with a clear error), and are handed to Android's Package Installer via FileProvider and
  explicit `ACTION_INSTALL_PACKAGE` (with unknown-sources permission guidance).

## Current deployed project (2026-12-19)

- Supabase project: `infinity-code-models` (`ocqxiinuczgyjinjdmfk`, region `eu-central-1`)
- Public URL: `https://ocqxiinuczgyjinjdmfk.supabase.co`
- Publishable key is compiled into the app and set as the admin panel default.
- Anonymous sign-ins enabled; migration applied; `chat-proxy` (verify_jwt=true),
  `admin-models` (verify_jwt=false), `health` (verify_jwt=false) deployed.

## Deployment checklist

1. Create a Supabase project and apply `supabase/migrations/20261219000000_admin_models.sql`
   (SQL Editor or `psql`).
2. Enable **Anonymous Sign-Ins** (Dashboard → Authentication → Providers, or
   `supabase/config.toml`).
3. Deploy functions:
   - `chat-proxy` with `verify_jwt = true`
   - `admin-models` with `verify_jwt = false` (it verifies Firebase tokens itself)
   - `health` with `verify_jwt = false`
   Set `FIREBASE_PROJECT_ID=infinitycode-30a61` (default) and optionally
   `ADMIN_EMAILS`, rate-limit env vars. Service-role key is provided by Supabase's
   function environment (`SUPABASE_SERVICE_ROLE_KEY`, or `SUPABASE_SECRET_KEY` /
   `SUPABASE_SECRET_KEYS` on newer projects).
4. Build the app with public backend config:
   `-PsupabaseUrl=https://<ref>.supabase.co -PsupabasePublishableKey=sb_publishable_...`
   (or `SUPABASE_URL` / `SUPABASE_PUBLISHABLE_KEY` env vars).
5. Admin panel: Settings → Models backend → paste the same project URL + publishable
   (anon) key. Never paste a secret/service-role key (the UI refuses it).
6. Deploy the admin panel Hosting config (CSP now allows `https://*.supabase.co`).
7. Set up the external keep-warm scheduler.
