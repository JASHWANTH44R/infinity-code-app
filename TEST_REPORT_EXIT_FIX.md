# Notification “Exit app” Full-Exit Fix — Test Report (v1.0.39)

Date: 2026-12-20
Device: **Realme RMX3081** (arm64-v8a), **Android 13 (API 33)**
App under test: **Infinity Code 1.0.39** (`com.infinitycode`, versionCode **39**), production-signed arm64-v8a release APK
Fix commit: `45c6c22` (“Make notification Exit fully stop runtime with unsaved-work warning”)
Follow-up commit: `7ba39da` (“Resolve PRoot child PID without Process.pid API”)
Version bump commit: `54b916a`
CI run (green): `50576792038` (`CI — Build & Test`; 599 unit tests, 0 failures, 0 errors, 0 skipped)
Release workflow (green): `50577378911` (tag `v1.0.39`)

## Summary

| Area | Result | Evidence / Notes |
| --- | --- | --- |
| Current behavior before fix (v1.0.38, reproduced on device) | **BUG CONFIRMED** | Notification actions were **Exit app** → `PendingIntent.getService(ACTION_EXIT_SERVICE)`, **Acquire/Release wakelock**, **Float**. Tapping **Exit app** closed the task and stopped the service, but `libproot.so` (PID 32423) and `opencode serve` (PID 32426) kept running and the ongoing notification stayed visible until `am force-stop com.infinitycode`. |
| Exit action shared with another action? | **No** | Exit had its own `PendingIntent`/service action (`ACTION_EXIT_SERVICE`); wake lock (`ACTION_WAKE_LOCK` / `ACTION_WAKE_UNLOCK`) and Float (`EXTRA_FLOAT_FROM_NOTIFICATION`) are separate code paths. |
| Root cause 1: runtime left alive | **FIXED** | Old `exitService()` called `stopOpenCodeServerInternal()`, which only called `serverProcess?.destroyForcibly()`. That kills only the direct PRoot child; PRoot spawns `opencode serve` as a grandchild. `ProcessTreeKiller` now walks `/proc` and terminates the whole tree (SIGTERM then SIGKILL), with the server PID resolved via `Process.pid()` reflection / `/proc` fallback and persisted to `filesDir/opencode-server.pid`. |
| Root cause 2: silent data loss risk | **FIXED** | Exit now goes through `MainActivity` first. `ExitSafetyRegistry` tracks unsaved editor tabs, active chat streams, and install/maintenance state. If any risk exists, an **Exit Infinity Code?** dialog lists the risks and offers **Cancel** or **Discard & exit** / **Exit anyway**. |
| Root cause 3: notification survived | **FIXED** | Exit cancels pending notification refresh jobs, cancels the notification before/after cleanup, calls `stopForeground(STOP_FOREGROUND_REMOVE)`, stops local MCP/install work, finishes and removes the task, kills remaining descendants, calls `stopSelf()`, then kills the app process after 300 ms. |
| Device: normal Exit (notification intent) | **PASS** | Expanded notification shows **Exit app** (`dumpsys notification`: action `[0] "Exit app" -> PendingIntent startActivity`). Delivered the exact notification launch intent (`MainActivity`, `FLAG_ACTIVITY_SINGLE_TOP`, `EXTRA_EXIT_FROM_NOTIFICATION=true`) on v1.0.39; after 3.5 s: `APP=0`, `PROOT=0`, `NOTIF=0`, `SERVICE=0`, `TASK=0` (no `com.infinitycode`, `libproot.so`, OpenCode server, notification, foreground service, or task in recents). |
| Device: unsaved editor warning | **PASS** | Edited `cgf/README.md` (added `EXIT_TEST_EDIT`; dirty tab dot + enabled Save). Exit intent showed dialog: **“Exit Infinity Code?”**, “• You have 1 unsaved editor file. Those changes will be lost.”, buttons **Cancel** and **Discard & exit**. |
| Device: Cancel preserves edits | **PASS** | Tapping **Cancel** dismissed the dialog; README still showed `EXIT_TEST_EDIT` and the dirty dot, app process/PRoot stayed alive, no exit occurred. |
| Device: Discard & exit exits fully | **PASS** | Re-opened the dialog and tapped **Discard & exit**. After 4 s: `com.infinitycode`, InfinityCode `libproot.so`, and its `opencode serve` were gone; `NOTIF=0`, `SERVICE=0`, `TASK=0`. Only the unrelated host agent process (`ai.antigem`, PID 13999) remained. |
| Device: reopen after Exit | **PASS** | Launching Infinity Code after Exit started a fresh app process and fresh PRoot/OpenCode server; notification and foreground service returned; Home showed **“Ubuntu · OpenCode Ready · Infinity Models · qwen4-uncensored”**. |
| Device: no-risky-work path | **PASS** | With no unsaved buffers/streams/installs, the Exit intent called `requestConfirmedExit` directly without showing the confirmation dialog. |
| Risk coverage for streaming chat / active install | **PASS (unit + Robolectric)** | `ExitSafetyRegistryTest.streamingChatAndInstall_areReportedTogether` verifies active chat stream and install/maintenance flags produce separate risk lines; `ExitConfirmationDialogTest.streamingOnly_usesExitAnywayLabel` verifies “Exit anyway” when only a stream is active. Editor warning verified on device. |
| Android JVM/Robolectric tests | **PASS** | 599 tests, 0 failures, 0 errors, 0 skipped (CI run `50576389717`, code identical to v1.0.39 except version bump). Includes 8 new tests: `ExitSafetyRegistryTest` (4), `ProcessTreeKillerTest` (2), `ExitConfirmationDialogTest` (2). |
| Debug APK build | **PASS** | CI run `50576792038` `Build debug APK` green; artifact downloaded to `/sdcard/Download/InfinityCode-v1.0.39-debug.apk`, sha256 `0503a8c836b62be44189b0df5b56f182b8303dd3d04da1d98773d2969a0d48e4`. |
| Signed release APK | **PASS** | GitHub Release **v1.0.39** published with arm64-v8a + armeabi-v7a APKs and checksums; installed arm64 build on device (versionCode 39 / versionName 1.0.39). arm64 SHA-256 `6cc1f36d6fccfc3c2001d53988afe3394584e172c68f66db2ebd3550fef2d227`; armv7 SHA-256 `04a7a5df795d4f7f02ab77146418cfe3ed425edba832bee57bc8f6db0681eba3`. |

## Before / After Behavior

### Before (v1.0.38)

- Notification **Exit app** used `PendingIntent.getService(Intent(ACTION_EXIT_SERVICE))` and ran `LinuxEnvironmentService.exitService()`.
- `exitService()` set `runtimeDesiredRunning = false`, emitted `EnvironmentCoordinator.requestRuntimeExit()`, called `finishAndRemoveTask()` via `ActivityManager.appTasks`, cancelled any install, called `stopOpenCodeServerInternal()` (`serverProcess?.destroyForcibly()` only), released locks, stopped local MCP, called `stopForeground(STOP_FOREGROUND_REMOVE)`, and `stopSelf()`.
- On-device result: the Activity task closed and service stopped, but the PRoot child and its `opencode serve` grandchild kept running (`libproot.so` PID 32423, `opencode serve` PID 32426) and the ongoing notification remained posted. `adb shell am force-stop com.infinitycode` was required to fully stop the runtime.
- No protection existed for unsaved editor buffers, active chat streams, or in-progress installs/maintenance.

### After (v1.0.39)

- Notification **Exit app** is a `PendingIntent.getActivity` to `MainActivity` with `EXTRA_EXIT_FROM_NOTIFICATION=true` and `FLAG_ACTIVITY_SINGLE_TOP`.
- `MainActivity.captureExitConfirmationIntent()` reads `currentExitRiskReasons()` (live install/maintenance flags from `EnvironmentCoordinator` + `ExitSafetyRegistry` snapshot from `EditorViewModel`, `ChatViewModel`, and service state):
  - No risk → calls `LinuxEnvironmentService.requestConfirmedExit()` directly.
  - Risk present → shows `ExitConfirmationDialog` with the reason lines and **Cancel** / **Discard & exit** (or **Exit anyway** for stream/install-only risks).
- Confirmed exit starts `ACTION_EXIT_SERVICE` with `EXTRA_EXIT_CONFIRMED=true`. `performFullExit()`:
  1. Sets `runtimeDesiredRunning=false` and emits `EnvironmentCoordinator.requestRuntimeExit()` (Activity collector calls `finishAndRemoveTask()`).
  2. Cancels active installation and stops OpenCode via `ProcessTreeKiller.killTree(...)`, resolving the server PID from the `Process` handle (reflection method/field or `/proc` child cmdline fallback) or persisted `opencode-server.pid`.
  3. Releases wake lock, stops local MCP, closes terminal PTYs/chat streams via exit event, removes notification explicitly and via `stopForeground(STOP_FOREGROUND_REMOVE)`, kills remaining descendants, stops itself, then kills the process.
- `EditorViewModel` publishes dirty tab count (`tabs.count { it.isDirty }`) to `ExitSafetyRegistry` and resets it on `onCleared()`; `ChatViewModel` publishes active stream count and stops streams on exit; `TerminalViewModel` closes PTY tabs on exit.

## Device Test Details (Realme RMX3081, Android 13 / API 33)

### 1. Normal Exit (no unsaved work, notification intent)

1. Launched app, waited for runtime/notification, expanded the **Infinity Code** notification (`Exit app`, `Acquire wakelock`, `Float`). `dumpsys notification` showed action `[0] "Exit app" -> PendingIntent ... startActivity`.
2. Delivered the exact intent that notification action sends (`am start -W -n com.infinitycode/.MainActivity -f 0x20000000 --ez com.infinitycode.extra.EXIT_FROM_NOTIFICATION true`; notification `PendingIntent` uses `FLAG_ACTIVITY_SINGLE_TOP` + the same boolean extra). The live notification shade was being touched/switched during device testing, so the direct intent delivery was used for deterministic before/after measurements; the notification action binding and expanded label were verified separately (screenshots below).
3. After 3.5 s adb checks:
   - `ps` `com.infinitycode` count = 0
   - `libproot.so` count = 0
   - `dumpsys notification` InfinityCode records = 0
   - `dumpsys activity services` InfinityCode records = 0
   - `dumpsys activity activities` `Task{.*com.infinitycode` count = 0

### 2. Unsaved editor warning / Cancel / Discard & exit

1. Opened project `cgf` → Editor → `README.md`, typed `EXIT_TEST_EDIT` (dirty dot shown; Save icon active). Screenshot: `exit_unsaved_editor.png`.
2. Delivered the same single-top `MainActivity` intent the notification `PendingIntent` sends (`EXTRA_EXIT_FROM_NOTIFICATION=true`) to deterministically capture the dialog. Screenshot: `exit_confirmation_dialog.png`.
3. Verified dialog text/buttons via UI tree:
   - Title: `Exit Infinity Code?`
   - Body: `• You have 1 unsaved editor file. Those changes will be lost.` + `Exiting will stop OpenCode, the Linux environment, and the foreground service.`
   - Buttons: `Cancel` (bounds `[383,1417][587,1561]`), `Discard & exit` (bounds `[611,1417][948,1561]`).
4. Tapped **Cancel** (center `485,1489`): dialog gone (`DIALOG_COUNT=0`), screenshot showed `README.md` still dirty with `EXIT_TEST_EDIT`, app process (`32382`) and PRoot still alive. Screenshot: `exit_dialog_cancelled_edit_preserved.png`.
5. Triggered the Exit intent again and tapped **Discard & exit** (center `779,1489`): after 4 s:
   - `BEFORE_PS=4` / `BEFORE_NOTIF=1` / `BEFORE_SERVICE=1` / `BEFORE_TASK=7`
   - `AFTER_PS_COUNT=1` — only unrelated host agent (`ai.antigem` `opencode serve`, PID 13999) remained; InfinityCode app, PRoot, and its OpenCode server were gone
   - `AFTER_NOTIF=0`, `AFTER_SERVICE=0`, `AFTER_TASK=0`

### 3. Reopen after Exit

- Launching `MainActivity` after Discard & exit started new app PID `27098` and PRoot PID `27255` (and later after the notification tap, new PID `32320` / `32481`), with notification/service restored and Home showing `Ubuntu · OpenCode Ready · Infinity Models · qwen4-uncensored`.
- No stale notification, service, task, or PRoot process from the previous session remained.

## Screenshots

- Before (v1.0.38) ongoing notification: `docs/screenshots/exit_before_notification_v1038.png`
- After (v1.0.39) expanded notification actions (`Exit app`, `Acquire wakelock`, `Float`): `docs/screenshots/exit_notification_actions_after.png`
- Unsaved editor state before Exit action: `docs/screenshots/exit_unsaved_editor.png`
- Exit confirmation dialog with unsaved-work warning: `docs/screenshots/exit_confirmation_dialog.png`
- After Cancel (dialog dismissed, edit preserved): `docs/screenshots/exit_dialog_cancelled_edit_preserved.png`

## Preserved behavior / regression check

- Only the notification Exit path, safety registry, process-tree cleanup, and dialog were added; prior features were not modified: admin Infinity Models, OpenCode free allowlist, Infinity Models rename, admin-controlled app updates, 32-bit direct OpenAI-compatible chat fallback, and clean status labels (no raw IDs) all remain in place.
- Full suite 599 tests passes; 32-bit fallback remains unit/Robolectric-tested (no physical 32-bit ARM device available).

## Artifacts

- Debug APK: `/sdcard/Download/InfinityCode-v1.0.39-debug.apk` (sha256 `0503a8c836b62be44189b0df5b56f182b8303dd3d04da1d98773d2969a0d48e4`)
- GitHub Release: `v1.0.39`
  - `InfinityCode-v1.0.39-arm64-v8a-release.apk` — sha256 `6cc1f36d6fccfc3c2001d53988afe3394584e172c68f66db2ebd3550fef2d227`
  - `InfinityCode-v1.0.39-armeabi-v7a-release.apk` — sha256 `04a7a5df795d4f7f02ab77146418cfe3ed425edba832bee57bc8f6db0681eba3`

## Device restoration

- `svc power stayon false` and `screen_off_timeout=60000` restored after testing; `font_scale=1.0`; Infinity Code 1.0.39 remains installed. System night mode was left at its current device setting (`cmd uimode night` = yes; not changed during the Exit tests).
