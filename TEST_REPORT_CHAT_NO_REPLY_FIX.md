# Chat “Connecting to OpenCode…” / No Reply Fix — Test Report (v1.0.40)

Date: 2026-12-20
Device: **Realme RMX3081** (arm64-v8a), **Android 13 (API 33)**
App under test: **Infinity Code 1.0.40** (`com.infinitycode`, versionCode **40**), production-signed arm64-v8a release APK
Fix commit: `fd49ace` (“Fix fresh-chat turn identity hang and bound pre-stream chat setup”)
Follow-up / version bump commit: `071339a` (“Harden draft turn UI routing and bump app version to 1.0.40”)
Additional regression test commit: `2e4cb5a` (“Add regression test for chat draft identity self-heal”; app code identical to v1.0.40)
CI run (green): `50584626963` (`CI — Build & Test`; 605 unit tests, 0 failures, 0 errors, 0 skipped)
Release workflow (green): `50583034228` (tag `v1.0.40`)

## Summary

| Area | Result | Evidence / Notes |
| --- | --- | --- |
| Reported bug before fix (v1.0.39) | **BUG CONFIRMED** | Fresh chat showed **“Connecting to OpenCode…”** with no assistant reply; screenshots showed elapsed timers of 5:23 / 0:23 and an empty chat. Reinstalling did not help. |
| Root cause | **FIXED** | A fresh chat screen started with `activeChatId = null` and `pendingDraftToken = null`. `dispatchPrompt()` set `isStreaming = true` and `streamingStatus = "Connecting to OpenCode…"`, then `launchTurn()` computed `chatTurnKey(snapshot) = null` and returned silently. No turn job was registered, no model/session/stream work started, and no error path finalized the UI, leaving the screen stuck forever. |
| Fix 1: turn identity | **FIXED** | `ChatViewModel` now creates an initial random `pendingDraftToken` for the fresh chat screen; `ensureChatTurnIdentity()` self-heals any legacy/restored state with neither identity in `dispatchPrompt()`; `launchTurn()` finalizes an actionable error (instead of silent return) if the key is still null. |
| Fix 2: setup failure finalization | **FIXED** | `launchTurn()` catches non-cancellation setup throwables, and `failTurnSetup()` clears `isStreaming`/status/permission/form/tool-card state, shows an actionable error, marks retry availability, and drains queued prompts. Wired into saved-provider sync timeout/failure, session create/attach failures, and unexpected setup exceptions. |
| Fix 3: draft → real chat routing | **FIXED** | Added `draftChatIds`, `bindDraftTurnToChat()`, `resolveActiveTurnOwner()`, and hardened `updateUiForChatSnapshot()` so a draft turn’s setup updates/errors/cancel handling follow it to its newly created Room chat without clearing a newer turn. Active turn jobs are re-keyed from `draft:<token>` to the real chat id during setup. |
| Fix 4: bounded pre-stream setup | **FIXED** | Guest DNS sync bounded to 5 s; included-provider config sync bounded to 15 s (continues with existing config on timeout); saved-provider sync bounded to 25 s (actionable timeout error); attachment read bounded to 15 s; existing session-create bound 12 s and permission recovery bound 8 s. User bubbles are persisted immediately in existing chats so setup progress is visible. |
| Fix 5: avoid unnecessary OpenCode restart | **FIXED** | `syncIncludedProviderToOpenCode()` compares `opencode.json` before/after writing. If the config on disk is unchanged and reload is unsupported/unavailable, OpenCode is not restarted from inside the first chat turn merely because the process-local config signature started null. |
| Device: fresh/first chat produces a real reply | **PASS** | Installed production-signed v1.0.40 (versionCode 40) on Realme RMX3081. On-device UI tree after opening the app showed the recorded chat with user message **“Hi”** and assistant reply from **Code Pro**: reasoning **“Thought · 1s”**, text **“Hey! What are we working on?”**, with Copy / Share / Regenerate actions, timestamp 10:34, selected model **qwen4-uncensored** (Infinity Models). The screen was no longer stuck on “Connecting to OpenCode…”. |
| Device: live turn progress | **PASS** | During the same first turn, UI tree observed **“Waiting for a response…”** with elapsed timer **0:04** and an enabled **Stop** control, showing the turn launched and stream connected rather than hanging before setup. OpenCode server (`opencode` PID 31663 under `libproot.so` PID 31644 in `com.infinitycode`) was alive and no `AndroidRuntime` / `FATAL EXCEPTION` entries appeared in logcat. |
| Device: runtime/notification health | **PASS** | Ongoing notification showed `Infinity Code` with 3 actions (**Exit app**, **Acquire wakelock**, **Float**) and later `0 sessions` after the turn finished; process-tree checks showed the app/PRoot/OpenCode children running normally. |
| Automated regression tests | **PASS** | `ChatTurnIdentityTest` (4 tests): heals missing identity, preserves existing draft token, preserves active chat id, generates usable token. `ChatTurnStartRegressionTest` (2 tests): fresh `ChatViewModel` has a draft token and first send never stays stuck; `dispatchPrompt` self-heals a state that lost its draft identity. Full suite 605 tests pass in CI `50584626963`. |
| 32-bit direct chat fallback | **PASS (unit / Robolectric)** | Existing 32-bit direct OpenAI-compatible fallback tests remain green; no physical 32-bit ARM device available. |
| Signed release APK | **PASS** | GitHub Release **v1.0.40** published with arm64-v8a + armeabi-v7a APKs and checksums; arm64 build installed on device (versionCode 40 / versionName 1.0.40). arm64 SHA-256 `becb6d7336ca7407d7237c3955af01d7b558e1fe185f928e153a89b3e52f2549`; armv7 SHA-256 `a24d9303938aa49e51608d35fa645614ec187e3c2dd2868af4d6665d3215654f`. |
| In-app updater release | **PASS** | Firestore `appReleases/40` published with `active=true`, `versionName=1.0.40`, `fileSizeBytes=5392372`, `sha256=becb6d7336ca7407d7237c3955af01d7b558e1fe185f928e153a89b3e52f2549`, public Supabase URL `.../app-releases/releases/40/app-release.apk`; downloaded APK bytes and SHA-256 match local release APK; `appReleases/39` set `active=false`. |

## Before / After Behavior

### Before (v1.0.39)

- Initial state was `ChatScreenUiState()` with `activeChatId = null` and `pendingDraftToken = null`.
- Sending the first prompt:
  1. `dispatchPrompt()` set `isStreaming = true` and `streamingStatus = "Connecting to OpenCode…"`.
  2. `launchTurn()` called `chatTurnKey(chatSnapshot)`, which returned `null` because both ids were null.
  3. `launchTurn()` returned immediately. No coroutine was launched, no job was registered in `activeStreamJobs`, and no error message was written.
- Result: the UI stayed on “Connecting to OpenCode…” indefinitely with no user message persisted and no assistant reply. Reinstalling reproduced the same fresh-chat state.

### After (v1.0.40)

- Fresh `ChatViewModel` state includes a generated `pendingDraftToken`; `ensureChatTurnIdentity()` also heals any state that lacks both an active chat id and draft token.
- `launchTurn()` always either registers a turn job or finalizes the UI with an error; setup exceptions are logged and surfaced with retry state instead of leaving a spinner.
- Draft turns create a real Room chat, bind `draft:<token>` → real chat id, project turn state, and persist the user message; setup updates/errors route to the correct chat even if the user switches away.
- Pre-stream operations have bounded waits, and saving/reading OpenCode config avoids an unnecessary 20 s server restart when `opencode.json` is already current.
- On-device v1.0.40 chat: user **“Hi”** → assistant **“Hey! What are we working on?”** with reasoning “Thought · 1s”, no stuck connecting state.

## Device Test Details (Realme RMX3081, Android 13 / API 33)

1. Installed `/sdcard/Download/InfinityCode-v1.0.40-arm64-v8a-release.apk`; `dumpsys package com.infinitycode` confirmed `versionCode=40`, `versionName=1.0.40`.
2. Launched the app after a clean cold start; Home displayed the fresh-chat composer and the runtime status line (`Ubuntu · OpenCode Ready · Infinity Models · qwen4-uncensored`).
3. Observed the first chat turn with the default Infinity Models model `qwen4-uncensored` (user sent “Hi” while verifying):
   - Mid-turn UI tree: user bubble **“Hi”**; status **“Waiting for a response…”**; elapsed **“0:04”**; Stop control enabled.
   - Completed UI tree: assistant **“Code Pro”**, **“10:34”**, **“Thought · 1s”**, **“Hey! What are we working on?”**, actions **Copy / Share / Regenerate**.
4. Process checks during the turn: `com.infinitycode` (PID 31358), `libproot.so` (PID 31644), `opencode` (PID 31663); `logcat` showed no `FATAL EXCEPTION` / `AndroidRuntime` crash for the app.
5. Notification state after completion: title `Infinity Code`, text `0 sessions`, actions `Exit app`, `Acquire wakelock`, `Float`.
6. Published updater asset verified end-to-end: downloaded `appReleases/40.downloadUrl` and confirmed size 5,392,372 bytes and SHA-256 `becb6d7336ca7407d7237c3955af01d7b558e1fe185f928e153a89b3e52f2549` matches the local release APK.

## Automated Coverage Added

- `app/src/test/java/com/infinitycode/viewmodel/ChatTurnIdentityTest.kt`
  - `healsStateWithNeitherActiveChatNorDraftToken`
  - `keepsExistingDraftToken`
  - `keepsActiveChatIdentityEvenWithoutDraftToken`
  - `generatedDraftTokenIsUsableTurnIdentity`
- `app/src/test/java/com/infinitycode/ChatTurnStartRegressionTest.kt` (Robolectric)
  - `freshChatViewModelHasDraftTokenAndFirstSendNeverStrandsConnecting` — reproduces the original fresh-chat first-send path and asserts streaming/status clear and an actionable error appears instead of an endless connecting state.
  - `dispatchPromptSelfHealsStateThatLostItsDraftIdentity` — forces a state with no `activeChatId` or `pendingDraftToken`, sends a message, and verifies the draft identity is healed and the turn is finalized.

## Preserved behavior / regression check

- Only chat turn setup/identity/routing and included-provider restart avoidance were changed; prior features remain in place: admin Infinity Models, OpenCode free allowlist, Infinity Models rename, admin-controlled updates, 32-bit direct chat fallback, clean status labels with no raw IDs, and the notification **Exit app** full-exit/unsaved-work warning flow from v1.0.39.
- Full suite 605 tests passes; no local Gradle build on phone (offline); release artifact built and verified via GitHub Actions.

## Artifacts

- GitHub Release: `v1.0.40` (commit `071339a`)
  - `InfinityCode-v1.0.40-arm64-v8a-release.apk` — sha256 `becb6d7336ca7407d7237c3955af01d7b558e1fe185f928e153a89b3e52f2549`
  - `InfinityCode-v1.0.40-armeabi-v7a-release.apk` — sha256 `a24d9303938aa49e51608d35fa645614ec187e3c2dd2868af4d6665d3215654f`
- Local downloaded copies: `/data/user/0/ai.antigem/files/home/v1040/` (and installed arm64 APK at `/sdcard/Download/InfinityCode-v1.0.40-arm64-v8a-release.apk`)
- Updater: Firestore `appReleases/40` active; `appReleases/39` inactive.

## Device restoration

- No system settings were changed during this verification; Infinity Code 1.0.40 remains installed on the device.
