# Infinity Code — End-to-End QA & Release Readiness Report (Fix Pack 3)

> ⚠️ STALE (marked 2026-12-21): this report describes v1.0 / template app ID
> and its device matrix was NOT RUN. Current app is v1.0.40
> (`com.infinitycode`). Do not use this file as release evidence; re-run QA
> on a real ARM64 device and replace it.

**App Version**: `1.0` (`versionCode = 1`)  
**Application ID**: `com.aistudio.infinitycode.qxmvkr` (template ID — see Blocker #3)  
**Target / Compile / Min SDK**: `36 / 36 / 24`  
**Automated JVM & Robolectric Suite**: **91 / 91 PASS** (`./gradlew :app:testDebugUnitTest --no-daemon`)  
**Final Release Verdict**: **`NO-GO`** (see [Release Verdict & Sign-Off Checklist](#6-final-release-verdict-no-go))

---

## 1. Real-Device Test Matrix (ARM64 Phones Only)

> **Environment Disclosure**: This report was produced inside a headless cloud Android build environment with **zero physical ARM64 phones and no ADB access**. Per Fix Pack 3 rules, **emulators do not count** and **zero real-device scenarios are marked `PASS` without physical execution**. Fill in the device metadata below and execute each scenario on real ARM64 hardware before flipping the verdict to `GO`.

| Slot | Device Model | Android Version (API) | SoC / ABI | RAM | Free Storage (Pre-Test) | Build Tested |
| --- | --- | --- | --- | --- | --- | --- |
| **Device 1** | _TBD (Physical ARM64)_ | Android 10 (API 29) | `arm64-v8a` | _TBD_ | _TBD_ | _Signed Release APK_ |
| **Device 2** | _TBD (Physical ARM64)_ | Android 12 or 13 (API 31–33) | `arm64-v8a` | _TBD_ | _TBD_ | _Signed Release APK_ |
| **Device 3** | _TBD (Physical ARM64)_ | Android 14 or 15 (API 34–35) | `arm64-v8a` | _TBD_ | _TBD_ | _Signed Release APK_ |

---

## 2. Part A — End-to-End Scenarios (Scenario × Device)

| # | Scenario | Device 1 (Android 10) | Device 2 (Android 12/13) | Device 3 (Android 14/15) | Notes / Exact Errors |
| --- | --- | --- | --- | --- | --- |
| **1** | **Fresh install**: splash, permissions, choose Ubuntu, install Linux, install OpenCode, auto-start, Home with models listed | `NOT RUN` | `NOT RUN` | `NOT RUN` | Requires physical ARM64 phone & live downloads |
| **2** | **First chat (free model, no key)**: reply streams via SSE, Stop interrupts, chat survives app restart | `NOT RUN` | `NOT RUN` | `NOT RUN` | Requires live OpenCode v2 daemon on device |
| **3** | **Providers**: add OpenRouter + second provider type, models appear, set default, chat works, duplicate save updates entry, remove key updates list | `NOT RUN` | `NOT RUN` | `NOT RUN` | Duplicate-merge & revocation verified in JVM tests; live provider calls need device |
| **4** | **Project & Editor**: create from template, open in Editor, ask agent to edit, review diff, apply & reject, confirm unsaved edits never overwritten | `NOT RUN` | `NOT RUN` | `NOT RUN` | Diff/conflict policy verified in JVM tests; Sora Editor touch & live agent edit need device |
| **5** | **Terminal**: run `python`, `vim`/`nano`, `Ctrl+C`, rotate screen, 2 tabs, correct cwd, no `groups` noise | `NOT RUN` | `NOT RUN` | `NOT RUN` | Ctrl+C layout & termios `ISIG`/`VINTR` fixed and unit-tested; live kernel PTY needs device |
| **6** | **Files**: copy between Android (SAF) and Linux tabs, large file preview, permission denied, low storage | `NOT RUN` | `NOT RUN` | `NOT RUN` | Bridge logic & path guard verified in JVM tests; SAF provider permissions need device |
| **7** | **Git**: `init`, `commit`, branch, clone private repo, failed auth, merge conflict, force-push warning | `NOT RUN` | `NOT RUN` | `NOT RUN` | Ephemeral `GIT_ASKPASS` & conflict parsing verified in JVM tests; live git remote needs device |
| **8** | **MCP**: add stdio server, consent dialog, per-tool permission, bad command, timeout | `NOT RUN` | `NOT RUN` | `NOT RUN` | Consent & timeout verified in JVM tests; PRoot stdio spawn needs device |
| **9** | **Plugins**: install from user manifest, bad checksum rejected, enable, disable, uninstall | `NOT RUN` | `NOT RUN` | `NOT RUN` | Manifest/SHA-256 verification passed in JVM tests; live download needs device |
| **10** | **Lifecycle**: close app (no duplicate server), kill OpenCode (watchdog restarts), airplane mode, reboot, 1h & 8h background soak, Repair, Reinstall | `NOT RUN` | `NOT RUN` | `NOT RUN` | Requires real OEM battery manager, Phantom Process Killer, and 8h soak |
| **11** | **Settings & Chat (+) Menu**: theme switch, Clear Data (credential wipe), redacted log export, (+) bottom sheet Camera/Photos/Files/Mode/Permissions | `NOT RUN` | `NOT RUN` | `NOT RUN` | Clear Data wipe, redaction, and (+) sheet verified in Robolectric; camera hardware needs device |

---

## 3. Part B — Quality Checks (Performance, Battery, Storage, Accessibility, Security, Crashes)

| Category | Check | Automated / Static Result | Real-Device Result (D1 / D2 / D3) | Copy-Paste Real-Device Verification Command |
| --- | --- | --- | --- | --- |
| **Performance** | Cold start time & StrictMode main-thread I/O | Fixed main-thread `StatFs`/file probe in `InfinityViewModel` (`Dispatchers.IO`) | `NOT RUN` / `NOT RUN` / `NOT RUN` | `adb shell am start-activity -W com.aistudio.infinitycode.qxmvkr/com.example.MainActivity` |
| **Performance** | Memory footprint (`PSS`) during chat + editor + terminal | N/A on JVM | `NOT RUN` / `NOT RUN` / `NOT RUN` | `adb shell dumpsys meminfo com.aistudio.infinitycode.qxmvkr` |
| **Performance** | 200-message Markdown chat scroll | **PASS** (Robolectric `FixPack3QaTest` + `O(1)` `lastAssistantId` & memoized Markdown) | `NOT RUN` / `NOT RUN` / `NOT RUN` | Scroll 200-message chat with GPU Profile Bars enabled |
| **Performance** | 10,000-line file in Editor | **PASS** (`EditorBufferPolicy` + debounced `Dispatchers.Default` problem scan in `FixPack3QaTest`) | `NOT RUN` / `NOT RUN` / `NOT RUN` | Open 10,000-line `.kt` file, type continuously, confirm 0 ANR |
| **Battery** | 1-hour idle drain with FGS notification | `specialUse` FGS + `onTimeout()` verified statically | `NOT RUN` / `NOT RUN` / `NOT RUN` | `adb shell dumpsys batterystats --reset` -> wait 60m -> `adb shell dumpsys batterystats com.aistudio.infinitycode.qxmvkr` |
| **Storage** | APK, native libs, Ubuntu rootfs, OpenCode, uninstall cleanup | Measured: Debug APK = **23 MB**, `arm64-v8a` PRoot libs = **361 KB** (`libproot.so` 289K, `libtalloc.so` 33K, `libproot-loader.so` 18K, `libandroid-shmem.so` 15K, `libproot-loader32.so` 6.1K), R8 shrunk `classes.dex` ≈ **5.6 MB**. Estimated runtime: Ubuntu 24.04 rootfs ~120–350 MB, OpenCode ~60–120 MB (must measure on real phone). | `NOT RUN` / `NOT RUN` / `NOT RUN` | `adb shell du -sh /data/user/0/com.aistudio.infinitycode.qxmvkr/files/*` and verify directory removed after `adb uninstall` |
| **Accessibility** | TalkBack, 200% font scale, 48dp targets, no small-screen clipping | **PASS** (200% font scale stacked starter chips & scrollable (+) bottom sheet in `FixPack3QaTest` + `FixPack2Test`) | `NOT RUN` / `NOT RUN` / `NOT RUN` | Enable TalkBack & 200% font scale in Android Accessibility settings on 360dp phone |
| **Security** | Loopback-only listener (`127.0.0.1:4096`), Basic Auth enforced, no keys in logs/backups | **PASS** (Zero `0.0.0.0` binds, `allowBackup=false`, Keystore AES-256-GCM, `LogRedactor` tested) | `NOT RUN` / `NOT RUN` / `NOT RUN` | `adb shell ss -ltnp \| grep 4096` (must be `127.0.0.1:4096` only); `curl -i http://127.0.0.1:4096/api/info` without auth must return `401` |
| **Crashes** | 10-minute Monkey stress test | N/A on JVM | `NOT RUN` / `NOT RUN` / `NOT RUN` | `adb shell monkey -p com.aistudio.infinitycode.qxmvkr --throttle 100 -v 6000` (check `adb logcat -d -b crash` for 0 fatal exceptions) |

---

## 4. Bugs Found & Fixed During QA Audit (with Root-Cause Notes)

1. **Clear App Data Left OpenCode Credentials on Disk & in Memory (`SettingsViewModel.kt`)**
   - *Root Cause*: `clearAppDataPreservingLinux()` deleted Room provider rows and Git PATs, but did not revoke synced credentials from the running OpenCode server, left provider definitions in `/root/.config/opencode/opencode.json` and `/root/.local/share/opencode/auth.json`, and kept old runtime secrets in `LogRedactor`.
   - *Fix*: Revoke synced credentials via `openCodeClient.revokeProviderCredential(...)`, rewrite `opencode.json` with `emptyList()`, delete `root/.local/share/opencode/auth.json`, and reset `LogRedactor` runtime secrets (re-registering only the active loopback server password).
2. **Main-Thread Stall Typing in 10,000-Line Files (`EditorViewModel.kt`)**
   - *Root Cause*: `onContentEdited()` ran `computeStaticProblems(...)` synchronously on the UI thread on every keystroke.
   - *Fix*: Debounced `computeStaticProblems(...)` (350 ms) on `Dispatchers.Default` via a cancellable `problemsScanJob` while updating buffer text and dirty flag immediately.
3. **200-Message Chat Scroll Recompositions (`HomeChatScreen.kt`, `MarkdownMessageView.kt`)**
   - *Root Cause*: `HomeChatScreen` scanned `messages.lastOrNull { ... }` inside every `LazyColumn` item (`O(N)` per visible row), and `MarkdownMessageView` re-parsed inline Markdown on every recomposition without `remember`.
   - *Fix*: Hoisted `lastAssistantId` with `remember(chatState.messages)` above `LazyColumn` and memoized `parseInlineMarkdown(...)` per block.
4. **Cold-Start `StrictMode` DiskReadViolation (`InfinityViewModel.kt`)**
   - *Root Cause*: `DevicePreflightChecker.check(...)` (`StatFs` + `File.exists()`/`canExecute()`) ran synchronously on the main thread during `InfinityViewModel` initialization.
   - *Fix*: Initialized `_preflight` without disk I/O and executed `DevicePreflightChecker.check(...)` on `Dispatchers.IO`.
5. **Starter Chip Clipping at 200% Font Scale (`HomeChatScreen.kt`)**
   - *Root Cause*: The 2-column starter chip grid squeezed two chips per row even at `2.0x` font scale on narrow screens.
   - *Fix*: Automatically switch starter chips to a single-column stack when `LocalDensity.current.fontScale >= 1.5f`.
6. **Terminal `Ctrl+C` Accidental Touches & PTY Reliability (`TerminalScreen.kt`, `TerminalViewModel.kt`, `PtyTerminalSession.kt`)**
   - *Root Cause*: `Ctrl+C` was embedded tightly (`5.dp` gap) inside the scrollable key strip with a permanently filled red background (making it look stuck active and easy to brush when scrolling keys or tapping the input box). In `PtyTerminalSession.kt`, split OSC resize packets could flush partial `\x1b]99...` bytes into `master_fd`, `termios` `ISIG`/`VINTR` was not explicitly enforced on `slave_fd`, and `python3`/`script` paths were hardcoded to `/usr/bin/*`.
   - *Fix*: Moved `Ctrl+C` out of the scrollable key strip into a right-pinned slot separated by a vertical divider + generous spacing and neutral resting surface (highlighting briefly only on tap with `^C sent` status feedback), added horizontal dividers separating the key bar from the command field, cleared sticky `Ctrl`/`Alt` on interrupt, enforced `termios.ISIG` + `VINTR=\x03` and safe partial-OSC buffering in `PYTHON_PTY_SUPERVISOR`, and resolved dynamic `python3`/`script` paths + Settings terminal font size.
7. **Chat `(+)` Bottom Sheet & Small-Screen Scrollability (`ComposerAttachmentSheet.kt`, `HomeChatScreen.kt`, `ChatViewModel.kt`, `AndroidManifest.xml`)**
   - *Root Cause*: Tapping `(+)` previously jumped directly to `OpenDocument` with no Camera/Photos picker or Mode/Permissions controls; additionally, expanded Mode/Permissions options could clip on short screens without vertical scrolling.
   - *Fix*: Added dark rounded `ComposerAttachmentBottomSheet` with scrollable layout, Camera (`TakePicture` + `FileProvider` cache URI + runtime `CAMERA` permission), Photos (zero-permission `PickVisualMedia`), Files (`OpenDocument`), persisted Mode (`Agent` / `Plan` / `Ask`), and persisted Permissions (`Approve for me` / `Auto-approve` / `Read-only`).

---

## 5. Prioritized Remaining Known Issues

### Blocker (Must Resolve Before Public Release)
1. **B1 — Physical ARM64 QA Not Executed**: None of the 11 Part A scenarios or Part B hardware checks (battery, memory, 10-minute monkey, loopback `ss`, 1h/8h background soak) have been run on real Android 10, 12/13, and 14/15 phones.
2. **B2 — Production Release Signing Key Missing in Sandbox**: No real production `.jks`/`.p12` keystore exists in this environment, so a production-signed `app-release.apk` and `.sha256` checksum cannot be generated here. Use your private release keystore locally or via GitHub Actions secrets (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`).
3. **B3 — Placeholder Package ID & Missing Root `LICENSE`**: Exported production builds should replace template `applicationId = "com.aistudio.infinitycode.qxmvkr"` / `namespace = "com.example"` with your final reverse-DNS package ID, remove AI Studio template plugins (see `DISTRIBUTION.md`), and commit your chosen root `LICENSE` (noting Rosemoe Sora Editor `LGPL-2.1` obligations).

### Major
1. **M1 — Android 12–15 Phantom Process Killer**: Heavy builds inside PRoot can be killed with `Signal 9` unless the user enables **Disable child process restrictions** in Developer Options or raises `max_phantom_processes` via ADB.
2. **M2 — Experimental Alpine Linux (`musl`) OpenCode Incompatibility**: Official OpenCode binaries target `glibc`; Alpine Linux remains experimental and may exit `127`.

### Minor
1. **m1 — Syntax Highlighting Only in Editor**: No bundled LSP server; diagnostics are static local scans (`TODO`/`FIXME`, brace/quote checks).
2. **m2 — Deprecated Compose Clipboard API Warnings**: Non-fatal compiler deprecation warnings on `LocalClipboardManager` in 5 screens (functional; scheduled for future Compose migration to `LocalClipboard`).

---

## 6. Final Release Verdict: `NO-GO`

**Reasons**:
1. **0 of 3** physical ARM64 devices (Android 10, 12/13, 14/15) have been tested end-to-end (`NOT RUN`).
2. **No production-signed release APK or `.sha256` checksum** exists yet (production keystore is intentionally absent from the cloud environment).
3. Final **custom package ID** and root **`LICENSE`** file have not been supplied/committed yet.

### Concrete Checklist to Reach `GO`
1. Export to GitHub, set your final `applicationId`/`namespace`, remove AI Studio template plugins (`DISTRIBUTION.md`), and commit your root `LICENSE`.
2. Configure `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` in GitHub Actions (or local env vars) and build the signed release APK + `.sha256` checksum (`./gradlew :app:testDebugUnitTest :app:assembleRelease --no-daemon`).
3. Sideload the signed release APK onto real **Android 10**, **Android 12/13**, and **Android 14/15** ARM64 phones, execute Part A Scenarios 1–11 and all Part B checks (recording exact metrics and any failures in this file), and confirm zero Blockers remain.
