# AI Providers migration plan (AntiGem → Infinity Code)

## 1. Current Infinity Code provider architecture
- `ProviderConfigEntity` (Room) = one provider row: name, `providerTypeId`, encrypted key,
  `openCodeProviderId`, baseUrl, modelId, isDefault, sync state.
- `ProviderRepository` + `KeystoreSecretStore` (AES-GCM, Android Keystore) own storage/encryption.
- `ProviderSetupScreen` is the basic form (name/key/model/fetch/default/test/save).
- `ChatViewModel`/`ChatProviderSyncDelegate` write provider config through
  `OpenCodeClient.writeOpenCodeConfig` (via `OpenCodeConfigEditor`, atomic, order-preserving) and
  sync API keys with `POST /api/credential`. Config secrets never go into `opencode.json`.
- `ChatModelCatalogDelegate` + `CachedCatalogModelEntity` (has `contextWindow`,
  `supportsReasoning/Tools/Vision`) drive the model picker; `ModelSettingsScreen` groups by
  provider with search/default/project overrides.
- `OpenCodeClient` already has the live provider/model catalog and (added earlier) guarded
  `GET /api/integration`, `POST /api/integration/{id}/connect/key|external`, `GET /api/credential`,
  `POST /api/credential/{id}/activate`, `DELETE /api/credential/{id}`.

## 2. AntiGem architecture being adapted
- `ui/opencode/OpenCodeProvidersPage.kt` — Your providers, Models, Connect grid, Manual.
- `data/agent/opencode/OpenCodeAuth.kt` — parses `GET /integration`: methods (key / oauth /
  external), form fields, connections; OAuth attempt (`id`, `url`, `instructions`, `mode`,
  `paste`, expiry).
- `OpenCodeBridgeClient.kt` — `/integration`, `/integration/{id}/connect/oauth`,
  `.../oauth/{attempt}`, `.../complete`, DELETE, `/connect/external`, `/connect/key`,
  `/credentials`, `/credential/{id}/activate|delete`.
- Go bridge `pkg/opencode/providers.go`, `capabilities.go`, `auth.go` — custom providers,
  endpoint model capabilities (models.dev + endpoint answers), OAuth callback.

## 3. Licence
- AntiGem: **GPL-3.0** (`LICENSE`).
- Infinity Code default: **GPL-3.0-or-later** (`LICENSE`). Compatible, so AntiGem code may be
  reused with attribution. Reuse architecture/behaviour; do not copy unrelated AntiGem modules.

## 4. Migration phases
1. **Catalog from the real registry** — Connect card and the "All N providers" sheet are built
   from `GET /api/integration` (the running OpenCode registry), never a hardcoded count. When the
   endpoint is absent (404/405), show API-key/manual guidance instead of fake tiles.
2. **Authentication adapters** — method-aware sign-in: `key` (key field), `oauth` (start →
   poll status → paste code when the attempt asks), `external` (server-side credentials),
   plus the method's form fields as answers. No simulated success.
3. **Your providers** — connected accounts from integrations' `connections` and `GET
   /api/credential` (active/disconnect), plus the app's own encrypted providers used by chat.
4. **Models** — keep the live catalog; surface `contextWindow`/`supportsTools/Vision/Reasoning`,
   search, per-provider lists, default selection, and the hidden provider/model toggles (already
   respected by the picker).
5. **Custom providers** — manual OpenAI-/Anthropic-compatible endpoint form via the existing
   encrypted provider storage; model fetch uses the endpoint's own `/models`.
6. **Chat integration** — the default provider/model still flow through
   `writeOpenCodeConfig`/`/api/credential`; changing the default affects new chats; existing
   sessions keep their model (`switchSessionModel`).

## 5. Security invariants (kept)
- Keys via Android Keystore AES-GCM; never in `opencode.json`, logs, UI or exports.
- Config `chmod 700`/`600`; endpoint URLs validated; auth failures surfaced honestly.

## 6. Not carried over
- AntiGem's Go bridge (Infinity Code talks to OpenCode directly).
- AntiGem's i18n (`L.*`) and theme; Infinity Code uses its own strings/theme.
- Antigravity/Codex/DSH/Teams/pets provider paths.
