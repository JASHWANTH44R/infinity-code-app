# Admin-Provided Models — Test Report

Date: 2026-12-19
Device: Realme RMX3081 (arm64-v8a), Android 13 (API 33)
Supabase project: `infinity-code-models` — `https://ocqxiinuczgyjinjdmfk.supabase.co` (eu-central-1)
Admin panel: https://infinitycode-30a61.web.app
App debug APK: `/sdcard/Download/InfinityCode-admin-models-debug.apk` (GitHub Actions artifact `InfinityCode-debug-apk`, run `50488024354`, sha256 `4bd9b93426090ef962c4417ab9e47469c09691aa4912fc2edb1d1f2705f8c020`)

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
| Admin panel unit/DOM tests | PASS | 43/43 Node tests (Admin Models, OpenCode Free Models, App Updates validation/UI and storage rules assertions) |
| Edge Function unit tests | PASS | 42/42 Node 26 tests (JWKS, providers incl. real metadata parsing, allowlist CRUD, proxy, batch admin CRUD, `setDefaultAdminModel`, release signed-upload actions) |
| Android JVM unit tests | PASS | GitHub Actions `CI — Build & Test` run `50490134352`: 586 tests, 0 failures, including updater parse/selection/beta/mandatory/offline/SHA-256, updater UI, notifier, and Infinity Models/model-row tests |
| Debug APK build | PASS | GitHub Actions run `50488024354` `Build debug APK` green; APK copied to `/sdcard/Download/InfinityCode-admin-models-debug.apk` |
| Admin-controlled updates backend (Firestore) | PASS | `appReleases` rules deployed live: active-only public reads, admin-only writes; release fixture created with the same schema/paths and read back unauthenticated |
| Admin-controlled updates storage | PASS (Supabase fallback) / BLOCKED (Firebase Storage) | Firebase Storage default bucket cannot be created on `infinitycode-30a61` because billing is disabled (`billingEnabled=false`); admin panel auto-falls back to the existing Supabase public `app-releases` bucket via an admin-authenticated signed upload URL (`admin-models` v7). Firebase Storage rules are delivered in `storage.rules` and will work once Blaze/bucket is enabled |
| Admin App Updates UI | PASS (unit/DOM) | Tab, upload/sha256/size/progress, version validation, activate/deactivate/delete, CSP Storage origins, and test IDs all pass; no live admin browser session was available in automation, so the live fixture was written through the same Firestore/Storage schema by the project owner credentials |
| App update detection (normal) | PASS (device) | Release 1.0.35 detected admin release code 36 on launch and manual check; real changelog + 5.1 MB size shown; dialog is dismissible via Later and reappears on the next check |
| Mandatory update rules | PASS (device) | `isCritical=true` and `minSupportedVersionCode=36` both produced a “Required update” dialog; back press could not dismiss it and no Later button was present |
| Update download + SHA-256 verification | PASS (device) | Correct APK downloaded and verified; deliberately wrong Firestore SHA-256 rejected with clear error and deleted the file (no installer opened) |
| Installer handoff | PASS (device) | Verified APK passed to Package Installer through explicit `ACTION_INSTALL_PACKAGE` + FileProvider; system “Do you want to update this app?” screen appeared directly. Missing “Install unknown apps” permission showed guidance and opened the exact Android setting |
| Beta toggle | PASS (device) | With beta off only stable code 36 offered; enabling beta surfaced beta code 37 dialog; disabling restored stable behavior |
| Offline update check | PASS (device) | Wi‑Fi/data/airplane-off test showed `Couldn't check for updates (Unable to resolve host "firestore.googleapis.com"…). Check your internet connection and try again.` |
| Debug build never checks | PASS (device) | With active release 36 present, debug build showed no update dialog and Settings → Updates reported update checks disabled in debug builds |
| Deactivated release not offered | PASS (device) | After setting release `active=false`, no dialog appeared and manual check reported “You’re on the latest version (1.0.35).” |
| Daily WorkManager job | PASS (scheduled) | JobScheduler entry present with network + battery-not-low constraints; notifier/channel and once-per-version logic covered by Robolectric/unit tests. Visual notification was not directly observed from forced `jobscheduler run` (periodic WorkManager semantics), so this last visual step is noted as not observed |
| Firebase Storage free-tier/billing warning | FLAGGED | Project lacks billing/Storage bucket; Firebase Storage now requires Blaze to provision a bucket and download bandwidth is billed beyond free allowance. A tens-of-MB APK at scale can be expensive; Supabase fallback works today but is not a guarantee of free indefinite delivery |
| “Infinity Models” group rename (picker + settings) | PASS (device) | Select Model filter chip `Infinity Models (1)`, section header `INFINITY MODELS`, subtitle `Infinity Models · 500K tokens/day · 1000K context · default`; Model Settings header `Infinity Models` (no `(infinity-included)` id) + `Infinity Models · 500K tokens/day`; no leftover “Included with your account” text. Verified light theme, dark theme, and 150% font scale |
| Admin panel label consistency | PASS | Admin Models eyebrow updated to `Infinity Models`; hosting redeployed; admin tests assert new label and no old phrase |
| Admin model metadata migration | PASS | `contextWindow`, `maxOutputTokens`, `supportsTools`, `supportsVision`, `supportsReasoning`, `status` columns applied live; existing admin model backfilled with real provider metadata (`contextWindow=1000000`, `supportsTools=true`) and verified via authenticated REST |
| Composer chip shows model name (admin + OpenCode free) | PASS (device) | Admin selected: chip shows `claude-opus-5-5` (not “Included with your account…”); OpenCode free selected: chip updates to `DeepSeek V4.1 Flash 1214 Free` + Free badge. BYOK not configured on device (no saved provider key); covered by unit/Compose tests |
| Model Settings rows consistent + real metadata | PASS (device) | Admin row shows `Included · 500K tokens/day`, `Context: 1,000,000`, `Tools`, disabled `Set Default` (current default); OpenCode free row shows `Context: 200,000`, `Max out: 32,000`, `Tools`, `Status: active`, enabled `Set Default`. Missing admin fields (`Max out`, `Status`, etc.) are omitted cleanly, never fabricated |
| Section header overflow (default + large font + long name) | PASS (device) | `Included with your account (infinity-included)` + `1 model` and `opencode (opencode)` + `1 model` fully visible at default and 150% font scale; temporary long admin display name truncated to 2 lines while header count stayed fully visible; name restored to `claude-opus-5-5` |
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

## OpenCode free-model allowlist tests (this feature)

- **Schema/RLS live**: `openCodeModelAllowlist` applied; unauthenticated read -> 401; authenticated anonymous session read -> 200 `[]`; authenticated client insert -> 403.
- **Realtime live**: INSERT, UPDATE (enabled=false), DELETE events delivered on `realtime:public:openCodeModelAllowlist`; test row deleted afterwards, so the live allowlist is empty by default (admin panel shows the required warning banner until the admin adds rows).
- **Unit tests**: `OpenCodeFreeModelsTest` covers missing/disabled/unlisted -> hidden, displayNameOverride applied, typo/nonexistent id harmless, BYOK + admin-paid models untouched, empty allowlist -> zero matches, cache JSON round-trip, Realtime event apply, REST API auth/URL parsing, and Realtime protocol for the second table.
- **Admin panel tests**: 42/42 pass, including OpenCode Free Models form validation/normalisation and UI IDs/warning text.
- **Pending on-device check**: install the new APK; admin adds an exact OpenCode free model ID (e.g. from Model Settings / OpenCode's list) in the new **OpenCode Free Models** tab, verify it appears within seconds, disable/delete -> disappears, add typo id -> no effect, empty list -> picker shows “No free models currently available”, offline shows cached allowlist.

## On-device chat verification (2026-12-19, Realme RMX3081 / Android 13)

- The app was installed and exercised on the device via the automation connector.
- Root cause of earlier stuck/retrying chats: the PRoot guest `/etc/resolv.conf` used public DNS (`1.1.1.1/8.8.8.8/9.9.9.9`), and this mobile/Wi-Fi network returns a hijacked/unreachable IP for `ocqxiinuczgyjinjdmfk.supabase.co` on those resolvers (TLS reset / `ECONNRESET`), while Android's active-network DNS resolves the correct Cloudflare IP.
- Fix: `ProotRunner.syncGuestDns` now reads the phone's active-network DNS via `ConnectivityManager` and writes it to the guest `/etc/resolv.conf` at OpenCode start and before turns (with public DNS fallback only when Android reports none).
- After syncing the guest DNS, typing “Reply with OK” in the app streamed a real assistant reply (`OK`) from the included model `claude-opus-5-5` (`deepseek-v4-flash:free` through the Supabase proxy). Chat is working end-to-end on device.

## UI + behavior fixes (Model Settings / Select Model sheet)

- **Filter chips**: Select Model sheet chip row now uses `FlowRow` (wraps) with max width + ellipsis, and a `TooltipBox`/`PlainTooltip` long-press tooltip showing the full label. Prevents overlap with “Free only” / other rows at any font size.
- **Clean display names**: Active Model Routing (global default + project override) resolves the admin/catalog display name instead of raw UUIDs; raw IDs remain only as small secondary text in the model list. Select Model sheet already uses displayName as primary label.
- **Default priority**: OpenCode own free model > admin-provided model > BYOK among `usableNow=true` models; explicit admin **Set as default** overrides only deliberately. Added `DefaultModelPriorityTest` unit tests.
- **Admin panel**: Admin Models list now shows a Default badge and **Set as default / Clear default** action; backend `setDefaultAdminModel` action + `isDefault` column/single-default RPC deployed live (admin-models v5). Admin panel hosting redeployed.
- **Device verification**: on Realme RMX3081 / Android 13, installed the new APK and verified:
  - **Select Model sheet**: chips wrap into rows (All 2 on row 1, Included with your account (1) + opencode (1) on row 2, Free only below) with no overlap; model shown as `claude-opus-5-5` (not UUID); long-press tooltip implemented via TooltipBox.
  - **Large font (system font_scale 1.5)**: same sheet tested with 150% font scale — chips wrap into 3 rows (`All 2` / `Included with your account (1)` / `opencode (1)`), `Free only` below, zero overlap; model labels remain readable. Font scale restored to 1.0 afterwards.
  - **Model Settings**: Active Model Routing shows `Global default: claude-opus-5-5`; model list primary label `claude-opus-5-5`, raw UUID `af9a712a-ffec-4a9c-8a43-8636c00b8945` only as small secondary text.
  - **Settings summary**: Model Settings card subtitle shows `Default: claude-opus-5-5` (previously raw UUID).
  - Before/after screenshots: `docs/screenshots/model_picker_before.png`, `model_picker_after.png`, `model_settings_after.png`, `settings_summary_after.png`, `model_picker_largefont_after.png` (also in `/sdcard/Download/ic_*.png`).
- **Default priority / admin default**: unit tests `DefaultModelPriorityTest` pass (OpenCode free > admin-provided > BYOK; explicit admin default overrides); admin panel **Set as default / Clear default** action deployed (admin-models v5) with live single-default RPC `set_admin_model_default` and unique single-default index. Fresh-install behavior covered by unit test; existing device already had a saved default from earlier, so its data was not cleared on-device.

## Composer chip / Model Settings rows / section header fixes (2026-12-19)

- **Composer chip**: chip now reads `ChatScreenUiState.activeModelName` (resolved `ActiveModelTarget.modelDisplayName` = actual selected model displayName, never provider/group label); old provider-prefixed labels fall back to the segment after ` · `. Composer chip always shows the model name (ellipsis when constrained); long-press still opens `FullModelNameDialog` with full name + raw `provider/model` id + context window. Applied to admin-provided, OpenCode free, and BYOK resolution paths.
- **Model Settings rows**: admin-provided models now carry optional real metadata (`contextWindow`, `maxOutputTokens`, `supportsTools`, `supportsVision`, `supportsReasoning`, `status`) fetched from the provider `/models` response (never invented; absent fields stay null/omitted). Admin Models panel displays these metadata badges and preserves them on add; live `claude-opus-5-5` was backfilled from real TokenHarbor `/models` data (`context_length: 1000000`, `tool_call: true`) and app REST select includes the new columns. Every usable model row now exposes the same `Set Default` button slot (disabled when it is already the current default, enabled otherwise).
- **Section header overflow**: group header `Row` now gives the label `Modifier.weight(1f)`, `maxLines = 1`, `TextOverflow.Ellipsis`, and the count text no weight with `maxLines = 1`, `softWrap = false`, so the count always stays fully visible. Applied to both included and OpenCode groups.
- **Tests added**: `ComposerChipAndModelRowsTest` (composer chip model name for admin/OpenCode/BYOK + long-press dialog; group header count bounds at 150% font with long label; row metadata and Set Default action slots), `IncludedModelsTest` (metadata parse/cache/entity + REST select fields), Edge provider metadata parsing tests and admin-model form metadata tests.
- **Device (Realme RMX3081, Android 13 / API 33)**: installed final APK `6210fb72…`, verified before/after screenshots:
  - `docs/screenshots/composer_chip_before.png` → `composer_chip_after_admin.png` (`claude-opus-5-5`) → `composer_chip_after_free.png` (`DeepSeek V4.1 Flash 1214 Free`).
  - `docs/screenshots/model_settings_rows_before.png` → `model_settings_rows_after.png` (admin row metadata + `Set Default`; count visible).
  - `docs/screenshots/model_settings_header_largefont_after.png` (font_scale 1.5: header label + `1 model` count fully visible; font restored to 1.0).
  - `docs/screenshots/model_settings_longname_after.png` (temporary long admin display name truncated, count still visible; display name restored to `claude-opus-5-5`).
- **Pass/fail**: Admin panel 42/42 PASS, Edge Functions 41/41 PASS, Android unit tests 573/573 PASS, CI debug APK build PASS, device checks PASS (BYOK device switch N/A — no BYOK key configured; covered by tests). Existing screenshots from earlier picker fix remain in `docs/screenshots/`.

## UI rename: “Included with your account” → “Infinity Models” (2026-12-19)

- **Single shared label**: `INCLUDED_PROVIDER_DISPLAY_NAME = "Infinity Models"` in `IncludedModels.kt`; removed the duplicate `INCLUDED_PROVIDER_LABEL` literal in `ModelPickerSheet.kt`. The internal provider id `infinity-included` is unchanged in code/data.
- **Select Model sheet**: filter chip, uppercase section header, and per-model subtitle all derive from the shared label (`Infinity Models (1)`, `INFINITY MODELS`, `Infinity Models · 500K tokens/day · 1000K context · default`); ellipsis handling remains.
- **Model Settings**: included group header displays only `Infinity Models` (no parenthetical internal id; still `weight(1f)` + ellipsis with count visible); row note is `Infinity Models · 500K tokens/day` (quota retained).
- **Admin panel**: Admin Models eyebrow changed from `Included with your account` to `Infinity Models`; hosting redeployed to `https://infinitycode-30a61.web.app`; admin tests 42/42 pass.
- **Tests added**: picker/Model Settings label assertions in `ComposerChipAndModelRowsTest` (old phrase absent, `Infinity Models` present, no internal id in picker/header), plus admin HTML assertion.
- **Device verification (Realme RMX3081, Android 13 / API 33)**:
  - Light theme, default font: picker filter chip `Infinity Models (1)`, section header `INFINITY MODELS`, subtitle `Infinity Models · 500K tokens/day · 1000K context · default`; Model Settings header `Infinity Models` with `1 model` count and row note `Infinity Models · 500K tokens/day`; no leftover old phrase or internal id in these labels.
  - Large font (`font_scale 1.5`): both screens still show `Infinity Models`; picker chip fits without truncation and counts remain visible; font restored to 1.0.
  - Dark theme: both picker and Model Settings verified with `Infinity Models` labels; theme restored to Light.
  - Defaults/filtering/selection unchanged; `claude-opus-5-5` remains default and selectable.
  - Before/after screenshots: `docs/screenshots/infinity_models_picker_before.png`, `infinity_models_picker_after.png`, `infinity_models_picker_largefont_after.png`, `infinity_models_picker_dark_after.png`, `infinity_models_settings_before.png`, `infinity_models_settings_after.png`, `infinity_models_settings_largefont_after.png`, `infinity_models_settings_dark_after.png`.
- **Pass/fail**: Admin panel 42/42 PASS, Edge Functions 41/41 PASS, Android unit tests 574/574 PASS, CI debug APK build PASS, device checks PASS.

## Admin-controlled app updates (2026-12-19)

### Backend
- Firestore collection `appReleases/{versionCode}` schema and `firestore.rules` / `firestore.rules.with-usage` validation deployed live. Public queries must include `active == true`; public reads of inactive releases are denied; writes require Firebase `admin: true`.
- `storage.rules` adds `releases/{versionCode}/{fileName}` signed-in read + admin-only write/delete.
- **Firebase Storage blocker**: the project is on the free plan (`billingEnabled=false`), so Firebase Storage cannot create its default bucket (Cloud Storage for Firebase requires Blaze for projects in this state). The admin panel therefore automatically uses the existing Supabase `app-releases` public Storage bucket via an admin-authenticated signed upload URL (`admin-models` v7 actions `createReleaseUpload` / `deleteReleaseObject`), while still writing release metadata to Firestore `appReleases`. Firebase Storage code/rules are retained and will be used automatically when a bucket is available.
- **Free-tier warning**: Firebase Storage/Cloud Storage bandwidth for a multi‑MB APK downloaded by many users can exceed the free allowance; plan for Blaze billing or a different distribution strategy at scale.

### Admin panel
- New **App Updates** tab: upload APK, auto-compute SHA-256 and file size, real upload progress, versionCode/name, multi-line changelog, critical/min-supported/beta flags, reject versionCode ≤ active release, list newest-first, activate/deactivate/delete (delete removes both Firestore record and stored APK).
- Hosting deployed: https://infinitycode-30a61.web.app. Admin panel tests **43/43** and Edge Function tests **42/42** pass. CSP includes Firebase Storage endpoints. Live admin-panel browser sign-in was not available in the automation session; the release fixture was created through the same Firestore/Storage schema with project-owner credentials, and the app-side/device path was exercised end-to-end.

### App
- Release builds check on launch and via a daily WorkManager job (`NetworkType.CONNECTED`, `requiresBatteryNotLow`). Debug builds never check.
- Settings → Updates screen shows current version, real check result, last-checked time, beta toggle (default off), available release/changelog/file size, download progress, SHA-256 verification, permission guidance, and install action.
- Normal/critical/below-min dialogs implemented; mandatory dialogs cannot be dismissed by Later/back/outside tap; normal dialogs can be dismissed and reappear on the next check.
- APK is downloaded with progress, SHA-256 verified via the same streaming pattern as Linux/OpenCode downloads, mismatches deleted before install, and the verified file is passed to `PackageInstaller` through FileProvider with explicit `ACTION_INSTALL_PACKAGE`. Missing unknown-sources permission opens `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` for Infinity Code.

### Device test (Realme RMX3081, Android 13 / API 33)
- Test release `versionCode 36` (5.1 MB QA release APK, debug-keystore signature for in-place testing) published to the admin backend path; app 1.0.35 detected it at launch and on manual check.
- Normal dialog: `Update available`, real changelog, `5.1 MB`, Later + Download & install. Later dismissed; Check made it reappear.
- Critical dialog and below-minimum (`minSupportedVersionCode=36`) both showed `Required update`; back press did not dismiss; no Later button.
- Corrupt SHA-256: download rejected with clear mismatch message; cached file deleted; no installer opened.
- Valid SHA-256: Package Installer opened directly with “Do you want to update this app?” and Update/Cancel; permission-denied path showed guidance and opened the correct Android setting.
- Beta off offered stable 36; beta on offered beta 37; beta off again restored stable.
- Wi‑Fi/data/airplane offline check showed a clear Firestore host resolution error.
- Debug build showed no update dialog despite active release and displayed the debug-disabled notice.
- Deactivating release 36 removed the dialog and Check reported latest version.
- Daily WorkManager JobScheduler entry verified with network/battery constraints; quiet channel + notification/dedup logic covered by Robolectric tests.

### Screenshots
`docs/screenshots/app_updates_screen_available.png`, `app_updates_screen_after_check.png`, `app_updates_beta_dialog.png`, `app_updates_debug_disabled.png`, `app_updates_offline_error.png`, `app_updates_up_to_date.png`, `app_update_normal_dialog.png`, `app_update_critical_dialog.png`, `app_update_below_min_required.png`, `app_update_sha256_mismatch.png`, `app_update_install_permission_guidance.png`, `app_update_unknown_sources_setting.png`, `app_update_installer_handoff.png`.

### Artifacts
- Debug APK (deliverable): `/sdcard/Download/InfinityCode-admin-models-debug.apk` — SHA-256 `4bd9b93426090ef962c4417ab9e47469c09691aa4912fc2edb1d1f2705f8c020`
- QA release APK used for device update tests (debug-keystore signed, version 1.0.35): `/sdcard/Download/InfinityCode-qa-release-debugsigned.apk` — SHA-256 `d965bcd0c9c8426e3c4033339d619b99eb2a9cec3cefbadd4ab4d5ed2e7cb635`
- Production-style release workflow (`Build & Release Android APK`) remains available with normal release signing; optional `use_debug_signing=true` workflow_dispatch input is QA-only.

## Pending live verification (needs user action)

1. Sign in to the admin panel (Firebase admin account) → **Admin Models** → add a real provider key/model and enable it.
   - Also open the new **OpenCode Free Models** tab, add exact OpenCode model ID(s) you want visible, and enable them (the allowlist starts empty by design).
2. With that enabled model, verify:
   - model appears in the app picker under **Infinity Models** within seconds (Realtime),
   - chat streams through the proxy and usage increments in `usage`,
   - exceeding the quota shows the exact message,
   - disabling the model removes it from the picker and rejects in-flight/new requests,
   - BYOK providers and OpenCode free models still work.
3. Install `/sdcard/Download/InfinityCode-admin-models-debug.apk` on the phone to exercise the UI end-to-end.
