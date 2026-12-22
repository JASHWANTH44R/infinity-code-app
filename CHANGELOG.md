# Changelog

All notable changes to **Infinity Code (Android)** are documented in this file.
Format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [1.0.42] - 2026-12-22

### Added
- Universal production-signed APK containing both `arm64-v8a` and `armeabi-v7a` native libraries, so one download from the admin panel updates both 64-bit and 32-bit ARM phones.
- 32-bit direct AI chat now reads attached text files, sends images to vision-capable models, honours Mode / Custom Agents / permission preferences as a system prompt, supports Anthropic-compatible providers, and enforces the configured model response timeout.
- Release workflow now verifies the production signing certificate, version code/name, and both ABIs in the universal and split APKs.

### Fixed
- 32-bit phones no longer lose local-only features: New chat, Chats/History, chat overflow actions (Fork, Rename, Share, Export, Plan mode, Delete), response timeout, floating chat bubble and Model Settings are available again.
- Opening a saved chat on 32-bit no longer shows a false "OpenCode session missing" banner, and history/fork/delete copy no longer mentions OpenCode in direct-chat mode.
- OpenCode-only tools (OpenCode Manager, MCP Servers, REA, Plugin Manager, server slash commands) stay visible on 32-bit as disabled rows with a clear "64-bit only" badge instead of silently disappearing.
- Provider connection testing and saving no longer wait for or mention the unavailable local OpenCode server on 32-bit devices.

## [1.0.41] - 2026-12-22

### Security
- Hardened sandbox and rootfs path containment, plugin network/SSRF protections, and in-app HTML preview isolation.
- Protected exit confirmation and notification actions, and restricted external links to http/https.
- Hardened Firebase security rules and Supabase backend functions (health, chat-proxy, admin-models, JWT handling).

### Fixed
- OpenCode installs and updates always use SHA-256 verified archives extracted host-side (no reuse of unverified guest binaries).
- Chat: queued prompts no longer interrupt an active draft reply; recovered permission prompts survive process restarts; large attachments are streamed with size caps.
- Editor and terminal: safer concurrent saves/external reloads, serialized terminal input, and fixed leaked terminal sessions and cursor callbacks.
- Downloads validate resumed ranges strictly and custom environment variables are encrypted on-device.
- Provider, MCP and OAuth flows: stale async results are ignored, MCP test settings and pending reloads are preserved.
- UI and Compose fixes across Home, Projects, Settings, Diagnostics, and provider/model screens (scrolling, pinch-zoom, saveable state, crash guards).

## [1.0.40] - 2026-12-20

> Note: entries for 1.0.18–1.0.39 were not recorded here; see git history and
> the `TEST_REPORT_*.md` files for that period. This entry only marks the
> current version so the changelog no longer appears to end at 1.0.17.

### Fixed
- Chat no-reply / draft-turn identity regressions (see
  `TEST_REPORT_CHAT_NO_REPLY_FIX.md`).

## [1.0.17] - 2026-12-14

### Added
- Split release APK publishing for ARM64 and armeabi-v7a, each with a SHA-256 checksum.
- Bundled the official Termux ARMv7 PRoot, loader, talloc and android-shmem binaries. The ARMv7 APK supports Linux setup/terminal/editor; OpenCode is unsupported on ARMv7 (no 32-bit runtime). (Corrected 2026-12-21 to match README/code.)

### Changed
- Bumped Android `versionCode`/`versionName` to `17`/`1.0.17`.
- Release workflow verifies ABI-specific libraries and preserves the existing ARM64 rolling-release download names.

## [1.0.0] - Unreleased (Pending Real-Device QA Sign-Off)

### Added
- **Milestone 0 — Feasibility Diagnostics**: Sequential 8-step hardware/PRoot/Ubuntu/OpenCode/10-minute background soak verification screen with live stdout/stderr and Markdown `FEASIBILITY_REPORT.md` export.
- **Milestone 1 — First-Run Onboarding & Runtime Installer**:
  - Splash routing, Notifications + SAF Workspace Folder permissions, Ubuntu 24.04.5 LTS (Recommended) & Alpine Linux (Experimental) selection gated by real preflight checks.
  - Resumable OkHttp `Range`/`If-Range` downloader with SHA-256 verification and safe tar.gz extraction blocking path traversal and escaping symlinks.
  - Pinned OpenCode `v2.4.5` installation with mandatory SHA-256 verification before extraction (no unverified `curl | bash` fallback).
- **Milestone 2 — Home Chat & Room FTS History**:
  - Minimal Light/Dark/System Material 3 UI with 4-item bottom navigation (`Home`, `Projects`, `Terminal`, `Settings`) and left drawer.
  - Real OpenCode v2 Server-Sent Events (`GET /api/event` + `POST /api/session/:id/prompt`) streaming with Stop (`POST /api/session/:id/interrupt`), Markdown + syntax-highlighted code blocks, Copy code/response, and Regenerate.
  - Room `@Fts4` full-text search across chat titles and message bodies, date grouping, rename/archive/delete, and missing-session recovery.
  - Auto-start OpenCode foreground service (`LinuxEnvironmentService`, `specialUse` FGS, 3-attempt backoff watchdog, loopback daemon adoption to prevent duplicate servers) and live metadata-driven Free model discovery.
- **IDE Workspace Suite**:
  - **Projects**: Create from blank or templates (`Python`, `Node/TS`, `Kotlin`, `Web`, `Shell`), SAF folder import/export, rename, duplicate, confirm-delete, search, sort, and strict `WorkspacePathGuard` containment.
  - **Dual-Tab File Manager**: Linux Project and Android SAF tabs with explicit streaming copy bridge, hidden/symlink/large-file preview handling, low-storage checks, and `SecurityException` recovery.
  - **Code Editor (Rosemoe Sora Editor `0.24.7`)**: Multi-tab editing, syntax highlighting (no LSP), line numbers, undo/redo, search/replace, themes, font sizing, sticky scroll headers, animated completion, provider-backed diagnostics, Bottom Panel (`Terminal`, `Problems`, `Output`), AI actions (`Explain`, `Fix`, `Refactor`, `Tests`) with unified line-diff Apply/Reject, bounded read-only mode for `>1 MB` files, and SHA-256 external-edit protection.
  - **PTY-Backed Multi-Tab Terminal**: Pure-Kotlin VT100/xterm-256color emulator (`TerminalScreenBuffer`) with wide-character/emoji cells, 24-bit colour, soft-wrap–aware copy, autowrap/insert modes and a 2,000-line scrollback; custom Canvas `TerminalView` with a real blinking cursor, gesture scrollback, long-press word selection and copy; direct IME/hardware-key input with application-cursor, bracketed-paste and Ctrl/Alt encoding; streaming UTF-8 PTY decoding; kernel PTY via `python3` `pty.openpty()` with `TIOCSWINSZ` resize and raw `Ctrl+C`; alternate screen buffer (`vim`/`nano`); theme-derived terminal palette; and a sticky modifier key row.
  - **Linux Environment & OpenCode Manager**: Start/Stop/Restart/Update/Repair/Reinstall/Uninstall controls, custom env vars, `apt`/`apk` package updates, live logs, and redacted Raw Catalog Response inspector.
  - **Providers, Models, MCP, Plugins & Git**:
    - 7 provider presets with Android Keystore AES-256-GCM encryption, real connection tests, deduplicated saves, and credential revocation.
    - Per-project model overrides and live model ID validation.
    - MCP stdio & HTTP server management with pre-execution consent, encrypted env vars, timeouts, and per-server/per-tool permissions.
    - User-manifest Plugin Manager with schema + SHA-256 verification and trust-boundary approval.
    - Workspace-confined Git client with ephemeral `chmod 700` `GIT_ASKPASS` PAT auth, merge conflict detection, and force-push / hard-reset confirmations.
  - **Settings & About**: Theme, font sizing, haptics, storage breakdown, cache cleanup, `LogRedactor`-scrubbed diagnostics export, Clear App Data (preserving Linux), and in-app Third-Party Notices.
- **Build, Packaging & CI**:
  - `android:allowBackup="false"` with explicit `backup_rules.xml` and `data_extraction_rules.xml` excluding Linux rootfs, OpenCode files, Room DBs, DataStore, and SharedPreferences.
  - R8 minification & resource shrinking (`arm64-v8a` only in release; `x86_64` debug-only), `dependenciesInfo.includeInApk = false`, and `.github/workflows/release-apk.yml` automated release workflow with SHA-256 checksums.

### Fixed
- **Fix Pack 1**: Fixed `0 models` catalog parsing bug, duplicate provider saves + DB migration, OpenCode startup config reload + `syncPending` retries, strict HTTPS URL validation, secret redaction across logs/captures, SHA-256 OpenCode archive enforcement, and terminal `groups:` noise.
- **Fix Pack 2**: Updated dependencies (OkHttp `4.12.0`, Compose BOM `2026.02.01`, Lifecycle `2.10.0`, Navigation `2.9.7`, Room `2.8.4`, Material3, DataStore), removed `runBlocking` from `McpViewModel`, enabled debug `StrictMode`, fixed keyboard typing/IME overlap in Home Chat, added explicit Alpine musl error guidance, and improved accessibility/dialog sizing at large font scales.
- **Fix Pack 3 (QA Audit Bug Fixes)**:
  - **Clear App Data credential leak (`SettingsViewModel.kt`)**: Clearing app data now revokes synced credentials from the live OpenCode server, rewrites `/root/.config/opencode/opencode.json` empty, deletes `/root/.local/share/opencode/auth.json`, and resets runtime secrets in `LogRedactor`.
  - **Editor main-thread stall on 10,000-line files (`EditorViewModel.kt`)**: Debounced `computeStaticProblems()` onto `Dispatchers.Default` (350 ms) instead of running synchronously on every keystroke.
  - **200-message chat scroll jank (`HomeChatScreen.kt`, `MarkdownMessageView.kt`)**: Precomputed `lastAssistantId` once per list update (`O(1)` per item instead of `O(N)` per visible row) and memoized `parseInlineMarkdown(...)` per block.
  - **Cold-start main-thread `StrictMode` disk read (`InfinityViewModel.kt`)**: Moved `DevicePreflightChecker.check(...)` (`StatFs` + executable probes) off the main thread onto `Dispatchers.IO`.
  - **200% font scale chip clipping (`HomeChatScreen.kt`)**: Starter chips automatically switch from 2-column rows to a single column when `fontScale >= 1.5f`.
