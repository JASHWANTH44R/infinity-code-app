# Admin-Provided Models — Test Report

Date: 2026-12-19
Device: Realme RMX3081 (arm64-v8a), Android 13 (API 33)
Supabase project: `infinity-code-models` — `https://ocqxiinuczgyjinjdmfk.supabase.co` (eu-central-1)
Admin panel: https://infinitycode-30a61.web.app
App debug APK: `/sdcard/Download/InfinityCode-admin-models-debug.apk` (GitHub Actions artifact `InfinityCode-debug-apk`, run `50451286458`)

## Summary

| Area | Result | Notes |
| --- | --- | --- |
| Supabase schema + RLS migration | PASS | Applied via Management API; 5 tables (incl. `openCodeModelAllowlist`), 4 RPCs, Realtime publications |
| Anonymous Supabase Auth | PASS | `POST /auth/v1/signup` returns `is_anonymous: true` session |
| Edge Functions deploy | PASS | `chat-proxy` (verify_jwt=true), `admin-models` (verify_jwt=false), `health` (verify_jwt=false) |
| RLS: unauthenticated `adminModels` read | PASS (denied) | HTTP 401 `permission denied for table adminModels` |
| RLS: authenticated `adminModels` read | PASS | HTTP 200, public fields only |
| RLS: `adminModelSecrets` client read | PASS (denied) | HTTP 403 permission denied |
| RLS: client insert `adminModels` | PASS (denied) | HTTP 403 permission denied |
| RPC: client `reserve_usage` call | PASS (denied) | HTTP 403 permission denied for function |
| Proxy: missing/invalid/forged JWT | PASS (rejected) | Gateway 401 `UNAUTHORIZED_LEGACY_JWT` for forged JWT; handler 401 for missing token |
| Proxy: unknown model id | PASS | HTTP 404 typed `model_not_found` |
| Proxy: disabled model | PASS | HTTP 403 typed `model_disabled` (tested live) |
| Proxy: quota exceeded | PASS | HTTP 429 typed `daily_quota_exceeded` with exact message `Daily limit reached for this model — try again tomorrow, or use your own key` (tested live) |
| Atomic quota concurrency | PASS | 10 concurrent reserve(100) against quota 500 → exactly 5 allowed, tokensUsed = 500 |
| Realtime adminModels update | PASS | Anonymous session joined `realtime:public:adminModels` and received `postgres_changes` UPDATE |
| Health / keep-warm endpoint | PASS | HTTP 200 `{ok:true, db:"ok"}` |
| OpenCode free-model allowlist schema + RLS | PASS | Table `openCodeModelAllowlist` live; unauth read 401, auth read 200 `[]`, auth insert 403 |
| OpenCode free-model allowlist Realtime | PASS | Live INSERT/UPDATE/DELETE `postgres_changes` events received on `openCodeModelAllowlist`; test row cleaned up (allowlist empty by default) |
| Admin panel unit/DOM tests | PASS | 42/42 Node tests (Admin Models + OpenCode Free Models validation/UI) |
| Edge Function unit tests | PASS | 39/39 Node 26 tests (JWKS, providers, allowlist CRUD, proxy, batch admin CRUD) |
| Android JVM unit tests | PASS | GitHub Actions `CI — Build & Test` run 50460872120 (rerun): 567 tests, including new `OpenCodeFreeModelsTest` (allowlist filter/override/disabled/typo/cache/realtime/API) |
| Debug APK build | PASS | GitHub Actions run 50460872120 `Build debug APK` green; APK copied to `/sdcard/Download/InfinityCode-admin-models-debug.apk` |
| Live admin add-model with real provider key | PASS | Live model `claude-opus-5-5` (`custom` / `deepseek-v4-flash:free` @ `https://tokenharbor.ai/v1`) present & enabled |
| Live proxy chat (non-stream) | PASS | `POST /functions/v1/chat-proxy/v1/chat/completions` -> 200, assistant content `OK`, usage 7 tokens |
| Live proxy chat (stream) | PASS | `stream:true` -> 200 `text/event-stream`, 9 `data:` chunks, ends with `[DONE]` |
| Live app chat stream through proxy | PASS (backend) / needs new APK install | App-side stuck-Running fixes built green in CI run `50458978437`; install new APK and verify UI |
| Keep-warm scheduler | PASS (configured) | `.github/workflows/keep-warm.yml` every 2 days (public repo, Actions free) + live `pg_cron`/`pg_net` job `infinity-code-keep-warm` every 2 days; health endpoint verified 200 |

## Live backend test details

1. **Health**: `GET /functions/v1/health` → `200 {"ok":true,"service":"infinity-code-models","db":"ok"}`.
2. **Anonymous signup**: `POST /auth/v1/signup` with publishable key → 200; user `is_anonymous: true`.
3. **RLS**:
   - publishable key only → `GET /rest/v1/adminModels` 401 `42501 permission denied`.
   - anonymous user JWT → `GET /rest/v1/adminModels` 200 `[]`.
   - anonymous user JWT → `GET /rest/v1/adminModelSecrets` 403 `42501`.
   - anonymous user JWT → `POST /rest/v1/adminModels` 403 `42501`.
   - anonymous user JWT → `POST /rest/v1/rpc/reserve_usage` 403 `42501`.
4. **Proxy**:
   - no token → 401 `invalid_token`.
   - forged HS256 JWT with future exp → gateway 401 `UNAUTHORIZED_LEGACY_JWT` (signature verified before handler).
   - nonexistent UUID → 404 `model_not_found`.
   - seeded disabled model → 403 `model_disabled` (no provider call).
   - seeded enabled model with pre-exhausted usage row → 429 `daily_quota_exceeded` with exact required message.
5. **Atomic quota**: service-role calls to `reserve_usage` in parallel (10 × 100 tokens, quota 500) allowed exactly 5 and left `tokensUsed = 500`.
6. **Realtime**: WebSocket joined `realtime:public:adminModels` with anonymous access token; SQL UPDATE produced a `postgres_changes` event delivered to the client.
7. **Admin function auth**: no token → 401 `missing_token`; non-Firebase token → 401 `invalid_algorithm`. (Admin CRUD with a real Firebase admin ID token is covered by unit tests and will be exercised when an admin adds a real model in the panel.)
8. **Admin panel deployment**: Firebase Hosting deployed with CSP allowing `https://*.supabase.co`; default Supabase URL + publishable key present in live `/js/app.js`.

## Security checks

- Real provider API keys are stored only in `adminModelSecrets`; no client grants/policies.
- Service-role key never appears in app/admin panel; only Supabase Edge Function environment.
- `admin-models` verifies Firebase ID tokens against Google JWKS (RS256, exp, iss, aud, sub) and requires `admin: true`.
- Provider keys are validated with a real test call before save; list responses only return `keySet: boolean`.
- Provider error bodies are redacted before returning; no keys are logged.
- Proxy re-reads `enabled` + quota from Postgres per request and re-checks `enabled` during streaming (unit-tested abort path).

## Build / test commands run

- Admin panel: `node --test tests/util.test.js tests/push.test.js tests/ui.test.js tests/users.test.js tests/adminModels.test.js` → 40/40 pass.
- Edge Functions: `node --test supabase/tests/*.test.ts` → 33/33 pass.
- Custom provider: admin panel `Custom (OpenAI-compatible)` option + `realBaseUrl` column applied live; Edge Functions redeployed (v2).
- Android + APK: GitHub Actions `CI — Build & Test` (run `50451286458`) → unit tests and debug APK both green.
- Live backend checks: Node script against `https://ocqxiinuczgyjinjdmfk.supabase.co` (results above).
- Admin panel Hosting: deployed to `https://infinitycode-30a61.web.app`; live JS contains the Supabase URL/publishable key and CSP allows `https://*.supabase.co`.

## Follow-up fixes (chat stuck on “Running”)

- OpenCode SSE parser now handles `session.status` `failed`/`error` (with status code), `session.error`, and `message.failed` as typed failures (so provider 402/429/502 errors surface instead of leaving the UI on “Running”).
- Included-model credential/config sync now runs only when the selected target is the hidden included provider, and before creating the OpenCode session for that turn (serialized with the provider config mutex), so the hidden provider/config is loaded before chat.
- BYOK/OpenCode free-model turns are never delayed by Supabase auth/network.
- Robolectric tests no longer contact the live Supabase project.
- Added regression tests in `OpenCodeClientMilestone2Test`; CI run `50458978437` green (unit tests + debug APK).

## Pending live verification (needs user action)

1. Sign in to the admin panel (Firebase admin account) → **Admin Models** → add a real provider key/model and enable it.
2. With that enabled model, verify:
   - model appears in the app picker under **Included with your account** within seconds (Realtime),
   - chat streams through the proxy and usage increments in `usage`,
   - exceeding the quota shows the exact message,
   - disabling the model removes it from the picker and rejects in-flight/new requests,
   - BYOK providers and OpenCode free models still work.
3. Install `/sdcard/Download/InfinityCode-admin-models-debug.apk` on the phone to exercise the UI end-to-end.
