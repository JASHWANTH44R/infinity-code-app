# Infinity Code — Milestone 0 Feasibility Report

## Executive Summary
- **Project**: Infinity Code (`com.infinitycode`, `targetSdk = 36`, `minSdk = 24`)
- **Hardware Status (Honest Disclosure)**: No physical ARM64 Android phone or ADB-attached device is available in this cloud Linux build container. **No real-device results have been fabricated.** Run the exact manual protocol below on real ARM64 hardware and record actual outputs in the blank table before finalizing Go/No-Go.
- **Current Recommendation**: **PENDING REAL-DEVICE VERIFICATION** *(Tentative architectural assessment: **GO WITH CHANGES** — F-Droid / Direct Sideload required because Google Play's Device & System Integrity policy prohibits downloading runtime Linux/OpenCode executables outside Play updates; change to `GO`, `GO WITH CHANGES`, or `NO-GO` once Steps 1–8 + 10-minute background test are recorded on real phones).*

---

## Verified Build-Time Architecture (Updated in Fix Pack 1)

### 1. PRoot Executable on Android 10+ (W^X & SELinux)
- **Root Cause**: On Android 10+ (`targetSdk >= 29`), SELinux blocks `execve()` from writable `app_data_file` paths (`/data/data/.../files/`).
- **Packaging**: Bundled Termux PRoot `5.1.107.104`, `libtalloc 2.5.0`, and `libandroid-shmem 0.7` (`arm64-v8a` and `x86_64`) into `app/src/main/jniLibs/<abi>/` (`libproot.so`, `libproot-loader.so`, `libproot-loader32.so`, `libtalloc.so`, `libandroid-shmem.so`) with `packaging.jniLibs.useLegacyPackaging = true` and `android:extractNativeLibs="true"`.

### 2. Ubuntu Base 24.04.5 ARM64 + Checksum + Safe Extraction
- **URL**: `https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz`
- **Upstream Checksum**: Verified live against Ubuntu's official `SHA256SUMS` before extraction.
- **Extractor**: `SafeTarGzExtractor` blocks `..` traversal, absolute escapes, and escaping symlinks.

### 3. Pinned OpenCode Download Integrity & Loopback Server
- **Pinned Version**: OpenCode `2.4.5` (`https://opencode.ai/files/bin/2.4.5/opencode-linux-arm64.tar.gz` with verified official SHA-256 from `anomalyco/homebrew-tap` `opencode-v2.rb`: `d9728b00903624972871c9c19d5c66a1851f8499d532c93666acf5a465454a5e`).
- **Verification**: Archive SHA-256 is verified before extraction; corrupt or mismatched archives are deleted immediately and abort the install. No silent `curl | bash` fallback (only an explicit, user-confirmed unverified option with warning).
- **Server Auth**: Binds strictly to `127.0.0.1:4096` with HTTP Basic Auth (`OPENCODE_SERVER_USERNAME=opencode`, `OPENCODE_SERVER_PASSWORD` stored encrypted via Android Keystore AES-256-GCM in DataStore, never logged).

### 4. Foreground Service Background Survival
- `LinuxEnvironmentService` declares `android:foregroundServiceType="specialUse"` with `FOREGROUND_SERVICE_SPECIAL_USE` permission, `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE` manifest explanation, `ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE` on API 34+, standard `startForeground()` on API < 34, and `onTimeout(startId, fgsType)` graceful shutdown handling on API 35+.

---

## Exact Manual Real-Device Verification Protocol (Steps 1–8 + 10-Minute Background Test)

Execute on at least one real **ARM64 (`arm64-v8a`)** phone (recommended: Android 12, 13, 14, and 15+):

1. **Install Debug APK**:
   - Build locally or pull `app/build/outputs/apk/debug/app-debug.apk` and install on the physical ARM64 phone (`adb install -r app-debug.apk` or sideload).
   - Ensure the phone has **>= 1.5 GB free internal storage** and active internet (Wi-Fi/cellular).
2. **Open Milestone 0 Diagnostics**:
   - Launch **Infinity Code**.
   - On Android 13+, grant **Notifications** permission when prompted so the foreground service notification stays visible.
   - Open **Milestone 0 Diagnostics** (from Permissions screen -> *Run Milestone 0 Feasibility Diagnostics*, or Settings / Left Drawer -> *Milestone 0 Diagnostics*).
3. **Run Steps 1 to 8**:
   - Tap **Run All Steps (1–8)** and observe live stdout/stderr:
     - **Step 1 (PRoot Native Binaries)**: Confirm `arm64-v8a` ABI and executable `libproot.so` + `libproot-loader.so` in `nativeLibraryDir`.
     - **Step 2 (Ubuntu 24.04.5 ARM64 Download)**: Confirm real byte progress and completion.
     - **Step 3 (SHA-256 & Safe Extraction)**: Confirm Ubuntu `SHA256SUMS` match and safe rootfs extraction.
     - **Step 4 (PRoot Boot & Smoke Test)**: Confirm real `uname -m` (`aarch64`) and `PRETTY_NAME="Ubuntu 24.04.5 LTS"`.
     - **Step 5 (DNS & apt update)**: Confirm `/etc/resolv.conf` and `apt-get update` exit `0`.
     - **Step 6 (Pinned OpenCode Install & SHA-256)**: Confirm pinned download, SHA-256 match, extraction, and real `opencode --version` output.
     - **Step 7 (Loopback Server & Health)**: Confirm `opencode serve --hostname 127.0.0.1 --port 4096` with Basic Auth returns HTTP `200` on `/api/info` (v2) or `/global/health` (v1).
     - **Step 8 (Foreground Service Alive Check)**: Confirm persistent notification appears and server process + loopback probe are healthy.
4. **Execute the 10-Minute Background Survival Test**:
   - With Step 8 passing and the persistent notification visible, press **Home** to put Infinity Code in the background.
   - Lock the screen (do NOT swipe the app away from Recents) and wait **at least 10 full minutes** on battery (or note if plugged in).
   - Unlock the phone, reopen Infinity Code -> Milestone 0 Diagnostics, and tap **Probe 127.0.0.1 Now**.
   - Record whether HTTP `200` succeeded immediately (same server uptime >= 10m, no restart required) or if the OS/OEM killed PRoot/OpenCode.
5. **Capture OpenCode Model Catalog Response (for Item 2 verification)**:
   - Open **OpenCode Manager** -> **Raw Catalog Response** -> tap **Probe Catalog Now**, inspect HTTP status, Content-Type, top-level JSON keys, and redacted 2 KB body, and tap **Copy Raw Response**.
6. **Export Report**:
   - Tap **Copy Report** in Milestone 0 Diagnostics and paste the exact device, Android version, pass/fail, and verbatim errors into the table below.

---

## Real-Device Test Result Table (Blank — Fill With Real Hardware Results Only)

| Device Model | Android Version / API | Battery Mode | Step 1 PRoot | Step 2 Download | Step 3 SHA-256 & Extract | Step 4 Boot (`uname -m` / `os-release`) | Step 5 DNS & `apt update` | Step 6 Pinned OpenCode & `--version` | Step 7 Loopback Health | Step 8 FGS + 10-Min Background Test | Exact Errors / Notes |
|---|---|---|---|---|---|---|---|---|---|---|---|
| | | | | | | | | | | | |
| | | | | | | | | | | | |
| | | | | | | | | | | | |

### Final Decision Gate (Update After Filling Table Above)
- **GO**: All Steps 1–8 and the 10-minute background test pass on target ARM64 devices without blocking issues.
- **GO WITH CHANGES**: Core runtime works, with documented constraints (e.g., F-Droid/sideload distribution due to Play DCL policy, OEM battery optimization exemption guidance).
- **NO-GO**: Unrecoverable failure in PRoot execution, OpenCode binary launch, loopback connectivity, or background survival on target Android versions.

---

## Alpine Linux (Experimental / musl) — Real-Device Feasibility

- **Status**: **EXPERIMENTAL — UNVERIFIED ON REAL HARDWARE**.
- **Why Alpine Remains Experimental**: Alpine uses `musl` libc instead of `glibc`. The pinned OpenCode `v2.4.5` release publishes verified official SHA-256 digests for `glibc` (`opencode-linux-arm64.tar.gz`) in `anomalyco/homebrew-tap`; `musl` OpenCode builds have **not** passed Steps 1–8 on a real ARM64 Android phone yet.
- **Safety Gate Implemented**:
  - `ChooseLinuxScreen` displays an explicit **Experimental Warning** when Alpine is selected.
  - The OpenCode installer explicitly verifies `opencode --version` after installation on Alpine and fails with a clear Alpine/musl diagnostic error (recommending Ubuntu 24.04 LTS) if the musl binary cannot execute.
- **Promotion Rule**: Keep Alpine labeled **Experimental** until ALL 8 Milestone 0 steps (including `opencode --version`, `127.0.0.1:4096` health, and 10-minute background test) are recorded as **PASS** below on a real ARM64 phone.

| Device Model | Android Version / API | Alpine Minirootfs Version | Step 1–4 PRoot + `ash` Boot | Step 5 DNS & `apk update` | Step 6 OpenCode musl Binary (`--version`) | Step 7 Loopback Health | Step 8 FGS + 10-Min Background | Exact Errors / Notes |
|---|---|---|---|---|---|---|---|---|
| | | | | | | | | |
| | | | | | | | | |

---

## Fix Pack Final-1 Audit & Verification Notes

### Item 1 — Startup Freeze (ANR) & Slow Start
- **Root causes fixed**:
  - Startup wait extended to 180s with 1s/2s/3s backoff while process stays alive; watchdog and manual Retry/Repair are guarded via `OpenCodeManagerEngine.canManualRestartOrRepair` so a starting server is never killed or restarted mid-startup.
  - Process logs moved out of shared `sessionState` into a batched `EnvironmentCoordinator.logsFlow` (250ms batching, 600-line cap) collected only by log-viewing screens.
  - Single-flight idempotent auto-start enforced in `InfinityViewModel.autoStartOpenCodeIfInstalled` via `tryAcquireProcessAutoStart()`; duplicate auto-start hooks removed from Splash / InstallComplete; cold-start `refreshPreflight` deferred until Permissions, Choose Linux, or Diagnostics opens.
  - Startup timeline milestones (`launch`, `serviceStart`, `prootReady`, `processSpawned`, `firstStdout`, `firstHttpResponse`, `healthy`), `ApplicationExitInfo` (Android 11+), and debug `StrictMode` (in `InfinityApplication`) recorded and surfaced in Settings > Diagnostics with Copy button.
- **Measurement status**: Real-device timeline numbers must be captured on physical ARM64 hardware (no Android emulator or ADB-connected phone exists in this cloud build container).

### Item 2 — Room Install State Machine & Crash/Reboot Resume
- Persisted `install_stage_records` table (`job_id`, `pipeline`, `distro_id`, `stage`, `status`, `attempt`, `last_error`, `bytes_done`, `updated_at`) in Room (`InfinityDatabase` + `InstallStageDao`).
- `InstallStateMachine` marks stages `RUNNING` before work starts and `DONE` only after work + completion marker finish; `SafeTarGzExtractor.extractAtomically` extracts to a sibling temp directory, writes `.infinity_stage_extract.done`, and atomically renames into place.
- Single-flight job deduplication prevents duplicate jobs on rapid Start taps; launch reconciliation marks interrupted `RUNNING` stages resumable and detects DB-vs-disk mismatches to offer Repair. No boot receivers are used.

### Item 3 — Model Catalog `usableNow` vs `isFree`
- Added explicit `usableNow` flag across `OpenCodeCatalogModel`, `CachedCatalogModelEntity` (Room schema v7 / `MIGRATION_6_7`), and `ModelCatalogRepository.isUsableNow`.
- `isFree` remains strictly a pure pricing fact; `usableNow` is true only when the provider is connected (saved key / server-connected) or is OpenCode's built-in provider (`opencode`).
- `HomeModelPickerDialog` splits models into **Ready to use** and **Needs setup** (both retaining real price badges), routes taps on **Needs setup** models directly to `ProviderSetupScreen` pre-populated for that provider, and `ModelSettingsScreen` exposes **All / Ready to use / Free** filter chips with accurate counts.
- First-run default selection (`pickFirstRunFreeDefault`) selects exclusively from `usableNow` models and never auto-selects an unconnected zero-cost third-party provider.

### Item 4 — OpenCode Version & Checksum Verification (STOP CONDITION EVIDENCE)
- **Verified pin retained (`2.4.5`)**:
  - Source 1 (`anomalyco/homebrew-tap` `Formula/opencode-v2.rb` @ `2.4.5`) and Source 2 (`anomalyco/opencode` release references) independently confirm:
    - `https://opencode.ai/files/bin/2.4.5/opencode-linux-arm64.tar.gz` -> `d9728b00903624972871c9c19d5c66a1851f8499d532c93666acf5a465454a5e`
    - `https://opencode.ai/files/bin/2.4.5/opencode-linux-x64-baseline.tar.gz` -> `51a439e5522d4dd05c2ac8e97cf3cfddeffdc3d4116f644acb901741d940fdff`
- **Why `2.4.6` was NOT pinned**:
  - `2.4.6` (and `2.5.0`) exist upstream, and macOS Darwin SHA-256s plus the `ghcr.io/anomalyco/opencode:2.4.6` container digest (`d5863713d6f656a7901a7778ad3a955f206075e0c4a46494db8ba302d2571478`) are publicly indexed, **but Linux tarball SHA-256 checksums for `opencode-linux-arm64.tar.gz` and `opencode-linux-x64-baseline.tar.gz` @ `2.4.6` could not be independently dual-verified from two sources in this environment**.
  - Per stop-condition policy, `2.4.5` remains pinned in `OpenCodeReleaseVerifier` until `2.4.6` (or latest) Linux tarballs are hashed and dual-verified against a second independent source.

### Item 5 — Build, Package Name & License Conflict Audit (STOP CONDITION EVIDENCE)
- **Package & Build**: `applicationId` and `namespace` are already `com.infinitycode`; Secrets Gradle plugin and Google Services plugin are already removed; R8 minification (`isMinifyEnabled = true`) and resource shrinking (`isShrinkResources = true`) with keep rules (`app/proguard-rules.pro`) are enabled. `metadata.json` is retained because Google AI Studio requires it for project identity and server capabilities.
- **License Linkage Audit (STOP CONDITION — FLAGGED FOR OWNER DECISION)**:
  - **PRoot (`GPL-2.0-or-later`) & `libtalloc` (`LGPL-3.0-or-later`)**: Invoked strictly as an isolated OS child process (`ProcessBuilder` / `execve()` from `nativeLibraryDir`), NOT statically or dynamically linked into the app's JVM/Kotlin process. Compatible with proprietary app code provided corresponding source/build recipes are offered (`THIRD_PARTY_NOTICES.md`).
  - **Rosemoe Sora Editor (`io.github.rosemoe:editor:0.24.7`, `language-textmate:0.24.7` — `LGPL-2.1`)**: Unmodified upstream Maven artifacts, but **linked directly into the APK's DEX bytecode and processed by R8 inside a closed signed APK**. Under **LGPL-2.1 Section 6**, distributing a proprietary Android APK that bundles LGPL-2.1 code into merged DEX without providing relinkable app build artifacts (`.class`/`.jar` + permission to reverse-engineer for debugging modified Sora Editor) conflicts with LGPL-2.1. **Halted before changing `LICENSE` to Proprietary** so the project owner can choose how to resolve this conflict.


