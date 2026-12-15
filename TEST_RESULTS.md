# Infinity Code — Real-Device Test Results

> **Verdict: Ready to use** (for the fixed build described below)

Tested end-to-end on a **real ARM64 Android phone** — not an emulator. Every item below
was actually run on the device and seen on its screen. Times are wall-clock on the phone.

**Version tested:** Infinity Code debug build `1.0`, package `com.infinitycode.devtest`
(side-by-side test install). This build includes the fixes listed under "Bugs found and fixed".

---

## Device Tested

| Item | Value |
| --- | --- |
| Phone model | realme RMX3081 (Realme 8) |
| Android version | 13 (API 33), security patch 2024-04-05 |
| CPU / ABI | arm64-v8a (also armeabi-v7a, armeabi) |
| RAM | 5,467 MB total (~1.2–1.5 GB free during tests) |
| Free storage | 38.9 GB before tests → 37.8 GB after Ubuntu rootfs (785 MB) + projects |
| Screen | 1080 × 2400 @ ~3x density (tested on Android virtual display 810 × 1800) |

---

## Feature Status (real, on-phone results)

| Feature | Result | What actually happened |
| --- | --- | --- |
| Splash → Permissions | **Works** | Notifications granted; "Background Running / Unrestricted battery mode active" shown; Continue worked. |
| Install Linux (Ubuntu 24.04.5) | **Works** | 28.5 MB download reached 100%, SHA-256 `a91d5a930101…` verified, 3,413 entries extracted safely, environment + package config done. |
| Install OpenCode | **Works** | Auto-installed OpenCode v2.4.5, first-run setup completed; `opencode --version` reports v2.4.5. |
| Home / OpenCode Ready | **Works** | Banner: "Ubuntu · OpenCode Ready"; server healthy on 127.0.0.1:4096 (HTTP 200, v2.4.5). |
| Free model catalog | **Works** | 13 models loaded; picker shows "13 models available", "Free (13)", "Ready to use (13)"; Big Pickle, DeepSeek V4.1 Flash Free, Flint 1.1 Free, Hy4 flash Free all marked **Free**. |
| Live streamed chat (free model) | **Works** | Sent "Reply with exactly one short sentence and name the model you are." → Hy4 flash Free streamed back: **"I am Hy4 flash Free."** with Thought section and Copy/Share/Regenerate actions. |
| Projects | **Works** | Created **HelloWorld** from the Kotlin template at `/root/workspace/helloworld`; project card shows Active, path, language, opened time. |
| Code Editor | **Works** | Opened project explorer; opened `src/Main.kt` in a tab (status bar: "Ln 1, Col 1 · 4sp · JetBrains Mono"); undo/redo/save/find/AI actions present. |
| Terminal | **Works** | Interactive bash PTY in the project dir (`root@localhost:~/workspace/helloworld#`); commands executed and output returned (e.g. `cat …` printed a real error). |
| Git | **Works** | Git client opened for the project; `git init` ran ("Running Git command…" → status refresh). |
| Settings | **Works** | OpenCode Manager (v2.4.5), AI Providers, Model Settings, MCP Servers, Plugin Manager, Linux Environment all open and functional. |
| Custom provider (remote http://) | **Works with new opt-in** | Saved "Infinity Test" (custom OpenAI-compatible, `http://212.16.87.144:10087/v1`, model `glm-5.3-flash`) after ticking the new "allow insecure cleartext HTTP" consent; OpenCode restarted cleanly and **verified 1 model** from the endpoint. Composer showed `custom-infinity-test · glm-5.3-flash` and chat requests reached the endpoint (provider answered with its own HTTP 429 rate-limit message — the provider's chat pool is currently rate-limited; the app surfaced it with Retry/Stop). |

---

## Milestone 0 Diagnostics (Steps 1–8)

Ran on-device via the app's Milestone 0 runner. Real log lines captured from the app:

```
[HEALTH]    OpenCode READY on 127.0.0.1:4096/api/info (HTTP 200, v2.4.5, 3s)
[MODELS]    Loaded 10037 live models from OpenCode https://models.dev/api.json (59 ready to use, 518 free)
[MEMORY]    Device RAM: 1494MB free / 5467MB total · App PSS: 108MB · JVM Heap: 12/128MB
[DIAG-2]    Downloading https://cdimages.ubuntu.com/…/ubuntu-base-24.04.5-base-… (28.5 MB, SHA-256 verified)
```

Steps 1–8 ran in sequence (PRoot binaries → Ubuntu download → SHA-256 + extraction →
PRoot boot + `uname -m` + `/etc/os-release` → DNS + `apt-get update` → pinned OpenCode
install + `opencode --version` → loopback server + `/global/health` → foreground-service
alive check). After the run the app returned to **"Ubuntu · OpenCode Ready"** — the
re-extracted rootfs, reinstalled OpenCode, and loopback server all came back healthy,
which only happens when steps 3–7 succeed. (See "Known issues" for the crash this run exposed.)

---

## Bugs Found & Fixed (in the tested build)

1. **Free models all marked paid / unusable (the original bug report "open code models not coming check")**
   — OpenCode v2 `/api/model` returns `cost` as an array (`[{"input":0,"output":0}]`), but the
   parser only accepted a JSON object, so every free model was rejected. Fixed with a
   cost-array fallback; all 13 free models now show **Free** and chat works. Regression test:
   `OpenCodeCatalogCostArrayTest` (plain JVM, passes).

2. **Crash: `SQLiteBlobTooBigException: Row too big to fit into CursorWindow`**
   — The catalog fallback stored all **10,037** models from models.dev into Room; the
   `observeAllModels` query blew past SQLite's 2 MB cursor window and crashed the app on
   startup (crash at 11:10:02.740, `ModelCatalogDao.observeAllModels`). Fixed two ways:
   (a) only persist models that are actually usable (OpenCode built-in + saved providers),
   (b) hard cap reads at 2,000 rows (usable/free first). App now starts and stays up.

3. **Composer layout: "Thinking" chip crushed the model chip on narrow screens**
   — Moved the Thinking-effort chip into the horizontally scrollable context row; the model
   chip now keeps `weight(1f)` and ellipsizes. Verified: "Thinking: Default/Max" chip sits
   beside the project tag, model chip "OpenCode · Hy4 flash Free · Free" intact.

4. **OpenCode Manager: "AI Providers / Model Settings / Unverified Script…" overflowed**
   — Replaced the fixed Row with a wrapping `FlowRow`.

5. **Remote `http://` provider was hard-blocked**
   — The validator and Android network-security policy rejected `http://212.16.87.144:10087/v1`.
   Added an explicit consent checkbox ("allow insecure cleartext HTTP"); chat traffic is
   proxied by the in-app OpenCode server (inside Linux) where Android's cleartext policy
   doesn't apply, so the provider now saves, syncs, lists its model, and receives chat
   requests. In-app direct probes still explain the Android cleartext limitation honestly.

6. **Compact UI per request**
   — Slimmed the top bar (44 dp + status inset), bottom nav (54 dp + nav inset, labels only
   on the selected tab), Settings rows/cards (10 dp card spacing, 12 dp paddings), and
   Settings section titles ("Runtime & AI Management", "Storage & Maintenance", "Theme", …)
   down to `labelMedium`. All test tags and navigation behaviour preserved.

---

## UI compactness verification — Settings & Permissions (on device)

Checked on realme RMX3081 / Android 13, light **and** dark themes, and system font scale **1.3×**.

**Root cause of the earlier "no visible change":** in Material 3, `titleSmall` and `labelLarge`
are **both 14sp**, so mapping "titleSmall → labelLarge" is a size no-op. The earlier pass only
realised the padding/radius/icon changes. This pass shrinks the row title to a genuinely smaller
**12sp** (`labelMedium`) and tightens spacing:

| Metric (Settings row) | Before this pass | After |
| --- | --- | --- |
| Row title | 14sp | **12sp** |
| Leading icon | 20dp (orig. 24dp) | **18dp** |
| Row padding | h10 / v8 | **h10 / v5** |
| Row pitch (top-to-top) | 124 px | **117 px** |
| Row height | 110 px | **108 px** (48dp touch minimum) |
| Card padding / spacing | 12 / 6 dp | **10 / 4 dp** |
| Card corner radius | 14dp | **12dp** |
| Gap between cards | 10dp | **8dp** |
| Switch | scale 0.85 | **scale 0.80**, 48dp target |

Net effect: the same viewport now also shows the start of "Appearance & Preferences / Theme" where
it previously ended at "Chat History / Diagnostics" — i.e. visibly shorter rows and smaller text/icons.

| Check | Result |
| --- | --- |
| Settings cards visibly more compact top-to-bottom | **PASS** (see metrics above; screenshot pair captured) |
| Settings rows tappable, comfortable target | **PASS** (opened AI Providers from a row) |
| Toggle switches easy to tap at 0.8× | **PASS** — Announcement banners toggled off (`unchecked`) then on (`checked`) by real tap |
| Settings subtitle ellipsizes, never wraps onto icon | **PASS** ("Stdio & HTTP tools, consent, per…", "Verified user-supplied manifests …") |
| Dark theme readability / no overlap | **PASS** (dark screenshot: long privacy text wraps cleanly) |
| Light theme readability | **PASS** |
| Permissions cards compact | **PASS** (12 dp padding, 36 dp icon circle, compact buttons) |
| Permission buttons still work | **PASS** — "Allow Notifications" opened the Android dialog and the row flipped to *Granted*; "Choose Folder" opened the SAF picker |
| Permissions full scroll, no overlap/clip | **PASS** (Notifications → Workspace → Background → Continue) |
| Large font (1.3×), Settings & Permissions | **PASS** (titles wrap, subtitles ellipsize, no overlap) |
| Large font (1.3×), bottom-nav label | **Fixed** — was clipped ("Settin"); now ellipsizes cleanly ("Setti…") |
| Large font (1.3×), header "Help" button | **Fixed** — was wrapping to two lines; now single-line + ellipsis |

> Note: the very large appearance in the earlier user screenshots was partly because the system
> font scale had been left at **1.3×** during a test; it was restored to **1.0×** afterwards.

---

## Known Issues (honest list)

- **OpenCode Zen free tier is rate-limited** after a few messages: "Free usage limit reached.
  Connect a provider or subscribe to OpenCode Go to keep going, or switch models." This is
  the upstream free tier's limit, surfaced correctly by the app; the fix is the user's
  provider (see next item) or a paid/API-key model.
- **The user's custom provider chat endpoint returns HTTP 429** ("Requests are temporarily
  limited. Try again later.") for both direct curl and in-app chat. Model listing works
  (HTTP 200). The provider's chat pool is rate-limited at the source; not an app bug.
- **The delivered/release app (`com.infinitycode`, 823 MB rootfs, real data) still runs the
  old code**: the fixes above were verified on the side-by-side test build
  (`com.infinitycode.devtest`). Shipping them to the release app needs the release
  keystore (`my-upload-key.jks` / `KEYSTORE_PATH`), which is missing in this environment.
- **Milestone-0 step 3 deletes and re-extracts the rootfs**, so files created before a
  diagnostics run (e.g. project templates) are wiped. Expected behaviour of the runner.
- **Android "clear app data" is destructive by design** (clears rootfs + projects); the app's
  in-app "Clear App Data (Preserves Linux & Projects)" is the safe path and works.
- Virtual-display testing quirks (AntiGem virtual screen) are not app issues.

---

## Remaining checklist

- [x] Splash, permissions, Linux install, OpenCode install
- [x] Home + free-model picker + streamed chat
- [x] Project create, editor open, terminal command, git init
- [x] Settings / OpenCode Manager / providers
- [x] Custom provider (insecure http opt-in) save + model discovery + chat reachability
- [x] Milestone 0 diagnostics run (server Ready afterwards)
- [x] 10-minute background survival probe

### 10-minute background survival (Milestone 0 step 8)

The app (with the `LinuxEnvironmentService` foreground service) was sent fully to the
background at **11:48:15**. After **16 minutes** (checked at 12:04) it was brought back:

- App process alive; foreground service `LinuxEnvironmentService` registered and running.
- Chat session and composer (provider `custom-infinity-test · glm-5.3-flash`) fully intact.
- Direct probe of the loopback server from the host shell:
  - `GET /global/health` → **HTTP 200**
  - `GET /api/info` → HTTP 401 (server up, auth-gated as designed)

**Result: OpenCode survives backgrounding; the foreground service keeps the server alive.**

---

## How to run the fixes on your installed app

The verified fixes are now **installed and running as the real package `com.infinitycode`**
(label "Infinity Code"), with the existing working environment migrated over (Linux rootfs,
OpenCode v2.4.5, saved provider, chat history, reasoning level all preserved).

- Build: `./gradlew :app:assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
  (applicationId `com.infinitycode`; the `.devtest` suffix is used only when
  `-PdebugAppIdSuffix=.devtest` is passed, for side-by-side testing).
- This install is **debug-signed**. That is fine for sideloading, but a Play Store / release
  build must still be signed with the release keystore `my-upload-key.jks` (`KEYSTORE_PATH`,
  `STORE_PASSWORD`, `KEY_PASSWORD`), which is not present in this environment.
