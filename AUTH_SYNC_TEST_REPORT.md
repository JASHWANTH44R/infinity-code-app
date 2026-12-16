# Mandatory Google Sign-In + Cloud Sync — Test Report

Date: 2026-12-16
Release tested: **v1.0.30** (built from `main` HEAD `61eeaf9`/`c463442` in infinity-code-app;
includes the refreshed google-services.json web OAuth client and the sign-in UI redesign) — arm64
SHA-256 `350670c13e58eff577e4caffa030b63843484c97fc6e69ab345a123cffe67f03`,
armeabi-v7a `4267b73a535bfa75f92b4d0d7cdae14c0b854b3140616d06a6aa94d9c83dba0c`
(v1.0.29 hashes: arm64 `a0f5ffbd9079b03f139aa5d4c085eb4f510c43e8bbfa1a6a7373b46fa8081790`,
armeabi-v7a `d2c3c2bb3e83c37715d36a7022ecb253acfd5c2057b079b0f1ed4864578b3681`)
Debug APK: CI run 49722284445 artifact `InfinityCode-debug-apk/app-debug.apk`
(refreshed google-services.json verified baked in: Web client id present in release dex;
Google G drawable present in release resources.arsc after R8 renaming.)
Devices: RMX3081 (Android 13 / SDK 33, arm64, Google Play Services present) for prior
builds in this session; second-device cases not yet run (see BLOCKED below).

## Required Firebase console setup (do this first — everything marked BLOCKED needs it)
Project: **infinitycode-30a61** (`app/google-services.json` already matches it).

1. Authentication → Sign-in method → enable **Google** provider.
2. Register these SHA-1 fingerprints (Project settings → Your apps → Android app):
   - Release (upload key, all release APKs): `62:32:A3:40:30:EE:6F:30:F4:35:8F:79:A7:4C:65:CB:9B:C3:AE:5B`
   - Debug (pinned CI/local debug keystore): `97:44:4A:D6:77:8D:72:65:D3:0C:12:69:DD:96:B1:46:22:B5:51:90`
3. Deploy `firestore.rules` and `storage.rules` (Firebase console Rules tabs, or
   `firebase deploy --only firestore:rules,storage`). The announcements composite index
   (`active ASC`, `createdAt DESC`, collection `announcements`) must also exist.
4. After enabling Google sign-in, Firebase auto-creates the **Web OAuth client**. The
   refreshed `google-services.json` must be committed and a new build cut, because the
   Credential Manager server client id is baked in at build time
   (`BuildConfig.GOOGLE_WEB_CLIENT_ID`). Until then the app deliberately shows
   "Google sign-in is not enabled for Infinity Code yet" instead of crashing.

## Results

| # | Case | Result | Evidence / notes |
|---|------|--------|------------------|
| 1 | Fresh install cannot bypass sign-in | **CODE PASS / DEVICE BLOCKED** | Splash gate + BackHandler + root sign-out redirect implemented; Robolectric splash test (signed-out → sign-in even when setupComplete) passes. On-device: adb tunnel dropped before v1.0.29 install (phone remains on v1.0.28, data intact) — rerun after tunnel restore. |
| 2 | Successful sign-in proceeds through install flow | **BLOCKED (console)** | Provider not enabled yet; web client id blank by design. Code path: Credential Manager → Firebase credential → post-sign-in routing (unit-tested matrix). |
| 3 | Sign-out returns to mandatory sign-in screen | **CODE PASS / DEVICE BLOCKED (console)** | Sign-out clears Firebase + Credential Manager state; root effect pops back stack to sign-in. Needs a real account to exercise. |
| 4 | Settings sync appears on second device | **BLOCKED (console)** | LWW logic + serialization unit-tested; needs two signed-in devices after console setup. |
| 5 | Project file sync appears on second device | **BLOCKED (console)** | Upload/download/conflict decisions unit-tested; needs console + second device. |
| 6 | Same-file conflict shows picker, no silent overwrite | **CODE PASS / DEVICE BLOCKED (console)** | `SyncDecisions.decide` conflict matrix unit-tested; dialog forces a choice (dismiss ignored). |
| 7 | Airplane mode after sign-in: app usable, syncs on reconnect | **CODE PASS / DEVICE BLOCKED (console)** | Cached-session offline rule unit-tested (`shouldForceSignIn`); pending uploads persist in DataStore and flush on connectivity regain. |
| 8 | Delete my account data removes cloud data | **CODE PASS / DEVICE BLOCKED (console)** | Wipes `users/{uid}` in Firestore (settings, projects, fileMeta) + Storage recursively, clears local sync state, signs out. Needs console to verify server-side emptiness. |
| 9 | No Google account on device → clear message, not stuck | **CODE PASS / DEVICE BLOCKED** | `NoCredentialException` → dedicated error card + Retry (Robolectric sign-in screen test passes with NO_GOOGLE_ACCOUNT state). This phone has Google accounts; needs an account-less profile/emulator to exercise live. |
| 10 | No network during sign-in → clear message + Retry | **CODE PASS / DEVICE BLOCKED (console)** | IOException/network Firebase errors map to NO_NETWORK card. Pre-console builds short-circuit with PROVIDER_NOT_ENABLED before any network call. |
| 11 | Play Services missing/outdated → clear message | **PARTIAL** | Provider-unavailable failures map to PLAY_SERVICES_UNAVAILABLE card (type-name detection). This phone has current Play Services; not simulated. |
| 12 | CI unit/Robolectric suite | **PASS** | `:app:testDebugUnitTest` BUILD SUCCESSFUL on both repos (552+ tests incl. new sync/auth/sign-in/splash tests; the one Firebase-init Robolectric failure found during development was fixed and rerun green). |
| 13 | Release APK integrity/signature | **PASS** | Both ABI APKs pass `sha256sum -c`; both carry signing SHA-1 `62:32:A3:...:AE:5B` (extracted from APK v2 block and cross-checked against the installed app). |
| 14 | Sign-in screen visual design (glass card, top-anchored, branded Google button, light+dark) | **CODE PASS / DEVICE SCREENSHOTS BLOCKED (adb)** | Redesign implemented per spec (InfinityGlassCard, Playfair 22sp title, narrowed paragraph + ✓/✕ rows, official white Google button with multicolor G, reassurance line, theme tokens for light/dark). Before/after + large-font + light-theme device screenshots pending adb tunnel restore; APK copied to `Download/InfinityCode-v1.0.30-arm64-v8a-release.apk` for manual install/screenshot in the meantime. |
| 15 | Web OAuth client baked into build | **PASS** | Refreshed `google-services.json` (client_type 3 present; debug SHA-1 `97444ad6…55190` matches the pinned debug key) committed; `GOOGLE_WEB_CLIENT_ID` verified present in release dex strings. Note: the release SHA-1 (`62:32:…`) still needs registering in the console for release-build sign-in. |

## Known limits in this build
- Settings sync covers theme, font sizes, toggles, response timeout and default
  picker/catalog selection — by spec scope. Provider API keys never sync.
- Project file sync covers files under each project's workspace root (caps: 2000
  files/project, 20 MB/file; truly huge files stay local-only and unsynced).
- Project create/rename/delete propagate on sign-in/Sync now (metadata upsert on
  every project sync); cross-device deletes are not propagated (no tombstones yet).
- Conflict resolution keeps the losing version only until the dialog is answered
  (remote bytes held in memory); force-quit mid-conflict re-detects on next sync.
