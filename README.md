# Infinity Code (Android)

An Android AI coding IDE running an unprivileged Linux userspace (**PRoot**) with **Ubuntu 24.04.5 LTS**, **Debian 13 Trixie** or Experimental **Alpine Linux** on both **ARM64 (`arm64-v8a`)** and **32-bit ARM (`armeabi-v7a`)**, plus **OpenCode** (`v2.4.5`) on loopback (`127.0.0.1:4096`) on ARM64, kept alive by a foreground service.

## Documentation Index
- **[Quick Start](#quick-start)** & **[Known Limitations by Android Version & OEM](#known-limitations-by-android-version--oem)** (below)
- **[Admin-Provided Models Architecture (`ARCHITECTURE.md`)](ARCHITECTURE.md)**
- **[Troubleshooting Guide (`TROUBLESHOOTING.md`)](TROUBLESHOOTING.md)**
- **[QA Report & Release Readiness (`QA_REPORT.md`)](QA_REPORT.md)**
- **[Changelog (`CHANGELOG.md`)](CHANGELOG.md)** & **[Release Notes (`RELEASE_NOTES.md`)](RELEASE_NOTES.md)**
- **[Distribution Plan (`DISTRIBUTION.md`)](DISTRIBUTION.md)**, **[Privacy Policy (`PRIVACY.md`)](PRIVACY.md)** & **[Third-Party Notices (`THIRD_PARTY_NOTICES.md`)](THIRD_PARTY_NOTICES.md)**

## Quick Start
1. **Requirements**: A physical **ARM64 (`arm64-v8a`)** or **32-bit ARM (`armeabi-v7a`)** Android phone running **Android 10+ (API 29+)** (minSdk 24, recommended Android 10–15), at least **2 GB free storage** (for the rootfs + packages; add OpenCode on ARM64), **4 GB+ RAM**, and an active internet connection for first-run downloads. The OpenCode AI agent requires ARM64 because OpenCode publishes no 32-bit ARM build; 32-bit devices get the Linux terminal, editor, files and package management.
2. **Install & Verify Checksum**:
   - Download `InfinityCode-<version>-signed.apk` and `InfinityCode-<version>-signed.apk.sha256` from GitHub Releases (or build locally with your release keystore — see [Building a Signed Release APK](#building-a-signed-release-apk)).
   - Verify integrity before sideloading:
     ```bash
     sha256sum -c InfinityCode-<version>-signed.apk.sha256
     ```
3. **First-Run Onboarding**:
   - Grant **Notifications** (Android 13+) so the background Linux runtime notification stays visible, and optionally choose an Android workspace folder via Android's Storage Access Framework (`OpenDocumentTree`).
   - Select **Ubuntu 24.04 LTS (Recommended)**, **Debian 13 Trixie**, or **Alpine Linux**; the app detects the device ABI and downloads the matching rootfs with resumable, SHA-256 verified transfer and safe extraction.
   - Let **OpenCode (`v2.4.5`)** install and auto-start on `127.0.0.1:4096`.
4. **Start Coding Immediately**:
   - On the Home screen, wait for the status pill to turn green (`Ubuntu running · OpenCode healthy`) and send a message immediately using a metadata-verified **Free** model — no API key required.
   - If the administrator has enabled **Included with your account** models, they appear in the model picker automatically (with their daily token quota, e.g. `500K tokens/day`) — no key setup or sign-in screen is needed.
   - To use your own models, tap the model pill -> **Manage Providers** (or **Settings -> Providers**) and add **OpenAI, Anthropic, Google Gemini, OpenRouter, DeepSeek, Ollama/Local**, or a **Custom OpenAI-Compatible** endpoint.
   - Create or import a project under **Projects**, edit files with AI diffs in **Editor**, run real PTY commands in **Terminal**, and manage branches/remotes in **Git**.

## Known Limitations by Android Version & OEM

### By Android Version
- **Android 7–9 (API 24–28)**: Compiles against `minSdk = 24`, but primary QA and PRoot packaging target **Android 10+ on ARM64 and armv7**; older kernels may lack seccomp/syscall behavior required by modern Ubuntu 24.04 binaries.
- **Android 10 (API 29)**: Strict SELinux W^X prevents executing binaries from app-writable `filesDir`. Infinity Code packages `libproot.so` and loaders in `nativeLibraryDir` (`useLegacyPackaging = true`), while OpenCode runs through PRoot's user-space loader. Some vendor kernels still restrict `ptrace` or `seccomp` syscalls.
- **Android 12–13 (API 31–33)**:
  - **Phantom Process Killer**: Android 12+ enforces a default limit of `32` phantom child processes (`max_phantom_processes`) across all apps and terminates background PRoot trees with `Signal 9` if exceeded (e.g., during heavy `npm`/`pip`/compiler builds). Workaround: disable **Disable child process restrictions** in Developer Options (Android 12L/13+) or raise the cap via ADB (see `TROUBLESHOOTING.md`).
  - **Foreground Service Restrictions**: Apps cannot start a foreground service silently from the background (including after device reboot); open Infinity Code once after reboot to auto-start OpenCode.
- **Android 14–15 (API 34–35)**:
  - **16 KB Page Size & `specialUse` FGS**: `LinuxEnvironmentService` uses `foregroundServiceType="specialUse"` with graceful `onTimeout()` handling. Long unattended background sessions (8+ hours) may still be throttled or reclaimed by Doze / OEM battery managers unless Infinity Code is set to **Unrestricted** battery usage.
  - **Storage**: Broad storage permissions (`MANAGE_EXTERNAL_STORAGE`, `READ_MEDIA_*`) are never requested; Android folders are accessed strictly through Storage Access Framework (`OpenDocumentTree`) and copied explicitly across the Android <-> Linux bridge.

### By OEM (Aggressive Background Process Management)
- **Xiaomi / Redmi / POCO (MIUI / HyperOS)**: Aggressively kills foreground services and child PRoot processes when the screen turns off. Set **Battery saver -> No restrictions**, enable **Autostart**, and lock Infinity Code in Recents.
- **Samsung (One UI)**: Put Infinity Code in **Battery -> Unrestricted** and remove it from **Sleeping apps / Deep sleeping apps** under Device Care.
- **OnePlus / OPPO / Realme (OxygenOS / ColorOS)**: Enable **Allow background activity** and **Allow auto launch** under App Info -> Battery usage; disable **Pause app activity if unused**.
- **Huawei / Honor (EMUI / MagicOS)**: Switch App Launch from Automatic to **Manage manually** and enable **Auto-launch**, **Secondary launch**, and **Run in background**.
- **Google Pixel / AOSP**: Generally stable once Battery usage is set to **Unrestricted** and **Disable child process restrictions** is enabled in Developer Options on Android 12L–15.

### Runtime & Feature Scope Notes
- **Alpine Linux is Experimental**: Official OpenCode binaries target glibc (`Ubuntu 24.04 LTS` / `Debian 13`); Alpine (`musl`) may fail to launch `opencode` with `exit 127` / relocation errors. Use **Ubuntu 24.04 LTS** or **Debian 13** for daily work.
- **32-bit ARM (armeabi-v7a)**: PRoot, Ubuntu armhf, Debian armhf, Alpine armv7, the terminal, editor, file manager and package management work. The OpenCode local agent and REA toolset are ARM64-only upstream; on 32-bit devices the Home screen now provides **direct AI chat mode** for Infinity Models (admin-provided) and OpenAI-compatible BYOK providers over HTTPS, with an on-screen notice and terminal shortcut. Local agent features (tools/permissions/agent workflows) still require ARM64.
- **Editor Highlighting**: Rosemoe Sora Editor provides syntax highlighting, line numbers, search/replace, themes, and AI diffs; it is **syntax highlighting only** (no bundled LSP server).
- **Loopback Only**: OpenCode binds exclusively to `127.0.0.1:4096` with Keystore-encrypted HTTP Basic Auth and is never exposed to LAN/Wi-Fi interfaces.

## Milestones Included
- **Milestone 0 (Feasibility Spike)**: Accessible from Permissions, Settings, or Drawer via **Milestone 0 Diagnostics**. Runs real sequential checks (Steps 1–8), halts immediately on failure, shows live stdout/stderr, probes `127.0.0.1:4096/api/info` (v2) / `/global/health` (v1), and exports a Markdown feasibility report (`FEASIBILITY_REPORT.md`).
- **Milestone 1 (First-Run Onboarding Flow)**:
  1. **Splash**: Reads persisted DataStore install state; routes straight to Home on subsequent launches once setup is complete.
  2. **Permissions**: Notifications (Android 13+), Workspace Folder via Storage Access Framework (`OpenDocumentTree`, zero broad storage permissions), and Background Running guidance.
  3. **Choose Linux**: Ubuntu 24.04 LTS (Recommended), Debian 13 Trixie & Alpine Linux (Experimental) gated by real ABI, Android/PRoot, storage, and network preflight checks. The readiness card shows the detected CPU architecture and selects the arm64 or armhf/armv7 archive automatically.
  4. **Installing Linux**: Resumable OkHttp download (`Range` + `If-Range` ETag, real bytes/percentages/speed, automatic network-loss retries), live upstream SHA-256 verification, safe tar.gz extraction blocking path traversal & unsafe symlinks, DNS + `apt update`/`apk update`, and real `uname -m` + `/etc/os-release` smoke test.
  5. **Installing OpenCode**: 9 real stages downloading a pinned OpenCode v2 release (`v2.4.5`) with SHA-256 verification before extraction (aborting and deleting corrupt archives, with no silent `curl | bash` fallback), preserving Linux if OpenCode fails so users can retry OpenCode only.
  6. **Installation Complete -> Home Workspace**: Real verified summary, live loopback server controls, and component Repair/Reinstall/Uninstall actions.
- **Milestone 2 (Home Chat & Real OpenCode Streaming)**:
  - Calm minimal Home workspace (Light, Dark, and System themes) with 4-item bottom navigation (`Home`, `Projects`, `Terminal`, `Settings`) and a Left Navigation Drawer.
  - **Provider Setup**: OpenAI, Anthropic, Google Gemini, OpenRouter, or custom OpenAI-compatible URL with real **Test connection** checks. API keys are encrypted at rest with **Android Keystore (`AES/GCM/NoPadding`)**, never logged, and registered with OpenCode via its official credential API (`POST /api/credential`) and `/root/.config/opencode/opencode.json` (mode `0600`).
  - **Real SSE Streaming**: Subscribes to OpenCode v2's official `GET /api/event` Server-Sent Events stream before posting `POST /api/session/:sessionID/prompt`, rendering live `session.text.delta` / `session.text.ended` tokens as Markdown with syntax-highlighted code blocks, Copy code, Copy response, Regenerate, and real Stop cancellation (`POST /api/session/:sessionID/interrupt`).
- **Milestone 2b (New Chat & Chat History with Room FTS)**:
  - **Chats History**: Back arrow, New Chat, debounced Room `@Fts4` full-text search across **both titles and message text** with highlighted match spans, `All` / `Projects` / `Archived` filters, and `Today` / `Yesterday` / `Previous 7 Days` / `Older` date groups.
  - **Actions**: Rename, Archive/Restore, and Delete (with confirmation) accessible via swipe gestures, long-press, overflow menu, and TalkBack custom accessibility actions.

## How Chats Map to OpenCode Sessions
Every conversation in Infinity Code is backed by a local **Room** record (`chat_sessions` + `chat_messages` + `chat_search_fts`) paired 1:1 with a real **OpenCode v2 session** (`openCodeSessionId`, e.g. `ses_...`):

1. **Creation**: Starting a new chat (or sending the first prompt) calls `POST /api/session` on `127.0.0.1:4096` with the selected `{ providerID, id }` model reference and stores the returned `ses_...` ID in `chat_sessions.openCodeSessionId`.
2. **Messaging & Streaming**: Each prompt opens `GET /api/event` (SSE), awaits `server.connected`, then sends `POST /api/session/:sessionID/prompt`. Events are filtered strictly by `sessionID`. User messages and final (or interrupted partial) assistant messages are stored in `chat_messages` and indexed in `chat_search_fts` inside Room transactions so history survives app restarts cleanly.
3. **Auto-Title & Mutations**: The first user message auto-titles the chat unless renamed. Renaming (`PATCH /api/session/:id { title }`), archiving/restoring (`PATCH /api/session/:id { archived }`), switching models (`POST /api/session/:id/model`), and deleting (`DELETE /api/session/:id`) propagate to OpenCode when the local server is running and always stay consistent in Room.
4. **Reopening & Missing-Session Recovery**: When reopening a saved chat while OpenCode is running, Infinity Code calls `GET /api/session/:sessionID`. OpenCode v2 persists sessions in its own local database inside the Linux rootfs; however, if the rootfs was repaired/reinstalled or a session was deleted externally (HTTP `404`), Infinity Code never fakes restored server context. Instead, it preserves all local Room messages, displays a clear notice, and offers **"Continue in a new session"**, which creates a fresh `POST /api/session` ID and attaches it to the existing local conversation.

## IDE Subsystems (Projects, File Manager, Editor, Terminal & Linux Environment)
- **Projects & Single Workspace Root**: Create from blank or template (`Python`, `Node/TS`, `Kotlin`, `Web`, `Shell`), import an Android folder via Storage Access Framework (`OpenDocumentTree`), rename, duplicate, export via SAF, delete (confirmed), search, and sort. Each project has one root under `/root/workspace/<slug>` shared across Chat, File Manager, Editor, Terminal, and future Git. Every path resolution passes through `WorkspacePathGuard` (blocks `..`, absolute escapes, and escaping symlinks).
- **Dual-Tab File Manager & Explicit Storage Bridge**: Separate **Linux Project** and **Android Folders** (user-approved SAF) tabs with an explicit streaming copy bridge (`ContentResolver` <-> Linux rootfs; never assumes paths map directly). Supports create, rename, move, copy, confirm-delete, hidden-file toggle, symlink inspection, bounded 128 KB preview for large files (`>2 MB`), `StatFs` low-storage checks, and `SecurityException` handling.
- **Code Editor (Rosemoe Sora Editor)**:
  - **Pinned Dependency & License Audit**: Uses `io.github.rosemoe:editor-bom:0.24.7` and `io.github.rosemoe:editor:0.24.7` (**LGPL-2.1**, matching `compileSdk 37`) as a Maven dependency. Inspected `AndroidCSIDE/ACSIDE` on GitHub — **no open-source license file is present**, so **zero code was copied from ACSIDE**.
  - **Capabilities**: Multi-tab editing, syntax highlighting (honestly labeled **Syntax only — no LSP server configured**), line numbers, undo/redo, search/replace (`EditorSearcher`), themes (`Darcula`, `VS2019`, `GitHub Light`, `Eclipse`), sticky scope headers, animated completion, font sizing, Bottom Panel (`Terminal`, `Problems`, `Output`), AI actions (`Explain`, `Fix`, `Refactor`, `Tests` routed through live OpenCode SSE with unified line diff **Apply / Reject**), large-file bounded read-only mode (`>1 MB`), and SHA-256 external modification detection that **never overwrites unsaved edits**.
- **PTY-Backed Multi-Tab Terminal**: Pure-Kotlin VT100/xterm-256color emulator (`TerminalScreenBuffer`) supporting 16/256/24-bit ANSI colors, wide glyphs/emoji cells, autowrap and insert modes, a 2,000-line scrollback, dynamic `BoxWithConstraints` resize on screen rotation, and alternate screen buffer (`?1049h/l`) for `vim`/`nano`. A custom Canvas `TerminalView` draws cells, a real blinking cursor, scrollback gestures, long-press word selection and theme-derived colours; direct IME/hardware input emits application-cursor and bracketed-paste sequences, and a streaming UTF-8 decoder keeps split multibyte output intact. Launches in the active project directory using a real kernel PTY (`python3` `pty.openpty()` + `TIOCSWINSZ` resize + raw `\x03` Ctrl+C forwarding, falling back to `script` or interactive `bash`/`ash`), detects `bash` vs `ash` and `apt` vs `apk`, and shows real stdout, stderr, and exit codes alongside a sticky modifier key row (`Esc`, `Tab`, `Ctrl`, `Alt`, `Ctrl+C`, arrows).
- **Linux Environment & Decoupled Lifecycle**: Dedicated **Linux Environment** screen showing installed distros, status, recursive storage used & device free space, **Start / Stop / Restart / Repair / Reinstall / Uninstall** (with explicit data-loss confirmation dialogs), `apt`/`apk` package updates, custom environment variables, live logs, and loopback health check. `LinuxEnvironmentService` runs as `START_STICKY` with `android:stopWithTask="false"` and persists `runtimeDesiredRunning` in DataStore so the Linux runtime stays decoupled from the UI lifecycle and recovers (adopting a surviving daemon or restarting cleanly) after process death.

## Auto-Start OpenCode, Watchdog, Free Models & Operations Suite
- **Root-Cause Report — Why OpenCode Required Manual Start & Why Free Models Were Missing**:
  1. **Manual Start Root Cause**: `SplashScreen` and `InfinityViewModel` did not invoke `LinuxEnvironmentService` when Linux + OpenCode were already installed, `HomeChatScreen` rendered a manual Start button in the status bar, and `LinuxEnvironmentService`'s monitor loop exited on process death with zero restart retry. **Fix**: `InfinityViewModel` + `SplashScreen` + `InstallCompleteScreen` automatically send `ACTION_AUTO_START_SERVER` on app launch / install completion; `serverStartMutex` + live loopback adoption prevents duplicate servers; a bounded 3-attempt backoff watchdog (`2s`, `5s`, `10s`) recovers crashed processes before transitioning to `FAILED` with real startup logs and Retry/Repair actions (only on failure).
  2. **Missing Free Models Root Cause**: `OpenCodeClient` had no `/api/provider` (fallback `/provider`, `/config/providers`) model catalog query, `HomeChatScreen` only displayed Room's `providers` table (empty until the user saved an API key), and `ChatViewModel.sendMessage()` blocked sending whenever no saved provider row existed. **Fix**: `OpenCodeClient.fetchModelCatalog()` queries OpenCode's live provider catalog, marks models as `Free` **strictly from OpenCode metadata** (`cost.input == 0.0 && cost.output == 0.0` or `free == true` — never guessed), caches the last good list in Room (`cached_catalog_models`), auto-refreshes when OpenCode becomes healthy or providers change, and auto-selects a working free model on first run so users can chat immediately without an API key.
- **Android 12 / 13 / 14+ Foreground Service Policy**:
  - **Android 12+ (API 31+)**: Foreground services cannot be launched silently from the background (e.g., `BOOT_COMPLETED` throws `ForegroundServiceStartNotAllowedException`); Infinity Code therefore auto-starts OpenCode whenever the user opens the app in the foreground and keeps it alive via `START_STICKY` + `stopWithTask="false"`.
  - **Android 13+ (API 33+)**: `POST_NOTIFICATIONS` is requested in onboarding so the persistent status notification is visible.
  - **Android 14+ (API 34+)**: `LinuxEnvironmentService` declares `foregroundServiceType="specialUse"` (`FOREGROUND_SERVICE_SPECIAL_USE`) with a `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` manifest explanation and graceful `onTimeout()` shutdown for local PRoot Linux + loopback OpenCode hosting.
- **OpenCode Manager, Providers & Model Settings**: Dedicated **OpenCode Manager** (version, arch, binary/PATH checks, loopback health, Restart/Stop/Update/Repair/Reinstall preserving Linux & `/root/workspace`, live logs), 7 provider presets (**OpenAI, Anthropic, Gemini, OpenRouter, DeepSeek, Ollama/Local, Custom OpenAI-Compatible**) with Keystore AES-256-GCM encryption and real credential revocation, and **Model Settings** (global default, per-project overrides, typed model ID live validation handling retired/unauthorized/not-found errors, metadata-only capability notes).
- **MCP Servers & Plugin Manager**:
  - **MCP**: Stdio and HTTP transports, Keystore-encrypted env vars, explicit pre-execution consent dialog before running untrusted stdio commands, real JSON-RPC 2.0 `initialize` + `tools/list` connection tests with timeouts, per-server and per-tool `ASK` / `ALLOW` / `DENY` permissions, and untrusted output sanitization.
  - **Plugins**: Zero fake marketplace entries — fetches only user-supplied catalog/manifest URLs or local manifest JSON, validates schema & SHA-256 checksums, requires explicit permission & PRoot trust-boundary approval before install, and supports enable/disable, JSON config, update, and uninstall.
- **Git Client & Settings / About**:
  - **Git**: Strictly confined to the active project root (`WorkspacePathGuard`), supporting `init`, `clone`, `status` (including merge conflict detection), `stage`/`unstage`, `commit`, branch create/rename/switch/delete, `pull`, `push`, history, and author identity. HTTPS PATs are encrypted in Android Keystore and supplied exclusively via an ephemeral `chmod 700` `GIT_ASKPASS` script deleted in `finally` (never embedded in URLs or `.git/config`). Destructive actions (`push --force-with-lease`, `reset --hard`) require explicit confirmation dialogs, and mutating Git operations trigger `EditorViewModel.checkExternalDiskChanges()` without overwriting unsaved edits.
  - **Settings & About**: Theme, editor & terminal font sizes, haptics, notifications, real storage breakdown & cache cleanup, **redacted log export** (`LogRedactor` scrubs API keys, PATs, Bearer/Basic headers, MCP env secrets, and loopback passwords), clear app data (confirm), privacy disclosures, Android permission shortcuts, and open-source licenses/notices.

## Native PRoot Packaging (Android 10+)
`app/src/main/jniLibs/<abi>/` bundles `libproot.so`, `libproot-loader.so`, `libproot-loader32.so`, `libtalloc.so`, and `libandroid-shmem.so` with `packaging.jniLibs.useLegacyPackaging = true` so Android extracts them into `applicationInfo.nativeLibraryDir` where SELinux W^X permits execution. Split releases include **`arm64-v8a`** (full Linux + OpenCode) and **`armeabi-v7a`** (full Linux, terminal, editor and files; OpenCode unavailable because no 32-bit ARM runtime is published). Debug builds additionally include `x86_64` for emulator testing. ARMv7 binary provenance and SHA-256 values are recorded in `gradle/termux-armv7a-artifacts.sha256`.

## Backup & Data-Extraction Policy
`AndroidManifest.xml` keeps `android:allowBackup="false"` and explicitly configures both `app/src/main/res/xml/backup_rules.xml` (API 24–30) and `app/src/main/res/xml/data_extraction_rules.xml` (API 31+ `<cloud-backup>` and `<device-transfer>`):
- **Explicitly Excluded from BOTH Cloud Backup and Device-to-Device Transfer**:
  - Linux root filesystem (`files/linux/`) and OpenCode binaries/config/data (`files/opencode/`)
  - Keystore-encrypted secrets and Room databases (`database/` holding encrypted provider API keys, MCP env secrets, and chat history)
  - DataStore preference files holding the encrypted loopback server password (`files/datastore/`)
  - SharedPreferences (`sharedpref/`, including encrypted Git PAT storage)
  - Downloads, plugins, caches, and temp files (`files/downloads/`, `files/tmp/`, `files/plugins/`, external files)
- **What Is Backed Up**: **Nothing** is backed up automatically by Android Auto Backup or device transfer. Because Android Keystore keys are hardware-bound to the originating device and Linux rootfs images are hundreds of megabytes, excluding all local state prevents broken encrypted blobs and leaked credentials. Export workspace projects explicitly via **Projects -> Export** (SAF) or **Git -> Push**.

## Licenses, Notices & Distribution
- **App License & Compatibility Audit**: See [`LICENSE`](LICENSE) (analyzes `GPL-3.0-or-later`, `Apache-2.0`, `MIT`, and `proprietary` against bundled `GPL-2.0-or-later` PRoot and `LGPL-2.1` Rosemoe Sora Editor).
- **Third-Party Notices**: See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and `app/src/main/assets/THIRD_PARTY_NOTICES.txt`.
- **Settings -> About**: Per operator specification, the in-app **Settings -> About Infinity Code** card displays the installed app version from `BuildConfig.VERSION_NAME` (e.g. `Version 1.0.40`), developer (`Developer: Infinity codes free`), and Telegram link (`https://t.me/Infinitycodesfree`).
- **Distribution Plan (F-Droid & GitHub Releases)**: See [`DISTRIBUTION.md`](DISTRIBUTION.md).
- **Privacy & Public Announcements (`PRIVACY.md`)**: The app fetches public announcements; with push enabled it receives messages from Firebase; no personal account, no analytics, no personal data is sent. Admin-provided models use an anonymous Supabase session and are proxied through Infinity Code's backend under a daily quota (no personal provider key involved).
  - **Firestore REST Query (All Builds)**: Queries `POST https://firestore.googleapis.com/v1/projects/infinitycode-30a61/databases/(default)/documents:runQuery` (`active == true`, ordered by `createdAt` descending, `limit = 5`) with zero authentication headers, API keys, or device identifiers.
  - **Required Firestore Security Rules & Composite Index (`infinitycode-30a61`)**: To serve unauthenticated REST queries without HTTP 403 `PERMISSION_DENIED`, configure public read access on active announcements (`allow read: if resource.data.active == true; allow write: if false;`) and create a composite index on collection `announcements` (`active ASC`, `createdAt DESC`).
  - **Optional FCM Push (`play` flavor only)**: Building with `-PenableFlavors=true` enables two flavors: `fdroid` (zero Google/Firebase libraries, Google Services tasks disabled) and `play` (applies `com.google.gms.google-services` + `firebase-messaging` for public `"announcements"` topic push, transmitting only FCM's required token). Keep `app/google-services.json` out of public git commits (ignored via `.gitignore`).

## Admin-Provided Models (Supabase Backend)

The admin panel's **Admin Models** tab lets an administrator save a real provider API key once (validated with a real test call, write-only, stored only in Supabase's `adminModelSecrets` table) and enable models for every app user. Changes propagate to open app instances within seconds via Supabase Realtime; the app auto-configures a hidden `CUSTOM_OPENAI_COMPATIBLE` provider (`infinity-included`) pointed at the Supabase `chat-proxy` Edge Function. The proxy re-checks the model's enabled state and daily per-user token quota from Postgres on every request, streams an OpenAI-compatible SSE response, and returns typed errors such as `Daily limit reached for this model — try again tomorrow, or use your own key`.

- **Identity**: the app is auth-free — it creates an **anonymous Supabase session** in the background (no sign-in screen; no Firebase Auth/SDK in the default build — announcements/updates use public Firestore REST reads, and FCM is play-flavor only). Daily quota is keyed to the anonymous user id; RLS limits `adminModels` reads to authenticated sessions and `usage` reads to the owner.
- **No keys on device**: real provider API keys and the service-role key never reach the app, admin panel DOM, client-readable tables/API responses, or logs. Only the public Supabase URL + publishable (anon) key are compiled into the app (build flags `-PsupabaseUrl=... -PsupabasePublishableKey=...` or env `SUPABASE_URL` / `SUPABASE_PUBLISHABLE_KEY`).
- **Resilience**: the last-known model list is cached on-device; if Supabase/the proxy is unreachable the models show “Temporarily unavailable” while BYOK providers and OpenCode's own free models keep working. The app resubscribes and reconciles automatically when back online.
- **Backend source & deployment**: see [`ARCHITECTURE.md`](ARCHITECTURE.md) and the admin project's `supabase/` folder (schema/RLS migration, `chat-proxy`, `admin-models`, `health`, tests). Keep-warm: ping the public `/functions/v1/health` URL every 2–3 days from a free external scheduler to avoid Supabase free-tier 7-day pause.
- **Privacy**: for these models the prompt is proxied through Infinity Code's backend, authenticated with the anonymous session, subject to a daily quota, and no personal provider key is involved (see [`PRIVACY.md`](PRIVACY.md)).

## Admin-Controlled App Updates (Admin Panel → App)

Admins publish app updates from the admin panel's **App Updates** tab — no GitHub release, Play Store, or separate hosting is used by the app.

### Cutting a release from the admin panel
1. Bump `versionCode` / `versionName` in `app/build.gradle.kts` and build a **signed release APK** (for example via the existing `Build & Release Android APK` workflow or locally with your release keystore). Debug-signed builds are intentionally excluded from update checks.
2. Sign in to https://infinitycode-30a61.web.app → **App Updates**.
3. Under **Publish new release**, choose the APK file, enter `versionCode` (must be higher than every existing **active** release), `versionName`, changelog (one bullet per line), `minSupportedVersionCode` (use `0` for none), and optionally **Critical update** / **Beta release**. Click **Publish release**.
4. The panel computes the APK's **SHA-256** and file size automatically in the browser, uploads with real progress to `releases/{versionCode}/app-release.apk`, and writes `appReleases/{versionCode}` in Firestore (`versionCode`, `versionName`, `changelog`, `downloadUrl`, `fileSizeBytes`, `sha256`, `isCritical`, `minSupportedVersionCode`, `isBeta`, `createdAt`, `active: true`).
5. Use **Deactivate** to stop offering a release, **Activate** to restore it, or **Delete** to remove the Firestore document and its stored APK.

### App behavior
- Release builds check on launch and via a daily WorkManager job (requires network + battery not low). A quiet notification is posted only once per newly available `versionCode`.
- Newer versions show a dismissible update dialog unless `isCritical` is true or the installed `versionCode` is below `minSupportedVersionCode` — then the dialog is mandatory and cannot be dismissed.
- **Settings → Updates** shows current version, **Check for updates** with a real result, last-checked time, and **Get beta updates** (off by default; includes `isBeta` releases when on). The app downloads the APK with progress, verifies SHA-256 before touching the installer, deletes mismatched files with a clear error, and hands the verified APK to Android's package installer via `FileProvider`. If `Install unknown apps` is not granted, the app opens that system setting.
- **Debug builds never check for updates.**

### Backend rules & Storage note (important)
- Firestore rules (`firestore.rules`, `firestore.rules.with-usage`) allow public reads of `appReleases` only when `active == true`; writes are admin-only (`admin: true` claim).
- Firebase Storage rules (`storage.rules`) protect `releases/{versionCode}/{fileName}`: signed-in reads, admin-only writes.
- **Firebase Storage free-tier / billing warning:** Cloud Storage for Firebase now requires the **Blaze pay-as-you-go plan** to provision a default bucket for projects created after Oct 30, 2024, and downloads beyond the free daily allowance are billed. A tens-of-MB APK downloaded by many users can consume meaningful bandwidth; do not assume Firebase Storage stays free indefinitely at scale. On `infinitycode-30a61`, billing is currently **not enabled**, so **Firebase Storage cannot create a bucket yet**.
- **Working fallback built in:** if Firebase Storage is unavailable, the admin panel automatically uses the existing Supabase project's public `app-releases` Storage bucket through an admin-authenticated signed-upload URL (`admin-models` action `createReleaseUpload` / `deleteReleaseObject`), still storing metadata in Firestore `appReleases` and computing SHA-256 in the browser. Once Blaze is enabled and a Firebase Storage bucket exists, the panel automatically uses Firebase Storage again. Storage rules remain the intended path for that bucket and should be deployed with `firebase deploy --only storage` after enabling Storage.

## Running Automated Tests & Flavor Builds
```bash
# Default Google-free build & unit tests
./gradlew :app:testDebugUnitTest :app:assembleDebug

# Multi-flavor F-Droid (Google-free) and Play (FCM push enabled) tests & debug APKs
./gradlew -PenableFlavors=true :app:testFdroidDebugUnitTest :app:testPlayDebugUnitTest :app:assembleFdroidDebug :app:assemblePlayDebug
```

## Building a Signed Release APK
Never commit a `.jks`/`.p12` release keystore or passwords into git. Generate or supply your private upload keystore locally and run:
```bash
export KEYSTORE_PATH=/secure/path/to/my-upload-key.jks
export STORE_PASSWORD='your-store-password'
export KEY_PASSWORD='your-key-password'
./gradlew :app:testDebugUnitTest :app:assembleRelease --no-daemon
sha256sum app/build/outputs/apk/release/app-release.apk > InfinityCode-v1.0.0-signed.apk.sha256
```

## GitHub Actions Release APK Workflow
`.github/workflows/release-apk.yml` automatically builds, signs, checksums, and publishes the Android Release APK:
- **Automatic GitHub Release**: Push a version tag (e.g., `git tag v1.0.0 && git push origin v1.0.0`) to run unit tests, assemble `app-release.apk`, generate a `.sha256` checksum, upload the workflow artifact, and publish a GitHub Release with both files attached.
- **Manual Run**: Trigger **Build & Release Android APK** from the GitHub **Actions** tab (`workflow_dispatch`) to download the APK artifact or optionally publish a release tag.
- **Permanent Release Signing Secrets** (Repository Settings -> Secrets and variables -> Actions):
  - `KEYSTORE_BASE64`: Base64-encoded `.jks`/`.p12` keystore containing key alias `upload` (`base64 -w 0 my-upload-key.jks`)
  - `STORE_PASSWORD`: Keystore password
  - `KEY_PASSWORD`: `upload` key password
  - *(If these secrets are not yet configured, the workflow signs with an ephemeral CI keystore and labels the artifact `*-ci-signed.apk` so manual builds still succeed out of the box.)*



