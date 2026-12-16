# Third-Party Open-Source Notices

Infinity Code bundles and integrates the following third-party open-source components.
Software downloaded optionally at runtime by the user (Ubuntu, Debian, Alpine, OpenCode) is listed separately below.

> **Infinity Code license**: `GPL-3.0-or-later`; see the repository's `LICENSE`.

---

## 1. Bundled Native Binaries (in `app/src/main/jniLibs/<abi>/`)

### PRoot
- **License**: GNU General Public License v2.0 or later (`GPL-2.0-or-later`)
- **Version**: `5.1.107.104` (arm64-v8a); `5.1.107.105` (armeabi-v7a Termux package)
- **Upstream & Build Source**:
  - Upstream PRoot: https://github.com/proot-me/proot
  - Termux PRoot fork: https://github.com/termux/proot
  - Termux package build recipe: https://github.com/termux/termux-packages/tree/master/packages/proot
- **Bundled Binaries & Origin**: `libproot.so`, `libproot-loader.so`, `libproot-loader32.so` (`arm64-v8a` and `armeabi-v7a` in split release APKs; `x86_64` in debug only), extracted from official Termux `proot` `.deb` packages published at `https://packages.termux.dev/apt/termux-main/`. The armeabi-v7a binaries are from `proot_5.1.107.105_arm.deb`; its statically linked `loader` is installed under both loader names because the ARM package supplies one loader executable. For Android JNI packaging, ARMv7 `libproot.so` has its `DT_NEEDED` entry rewritten from `libtalloc.so.2` to `libtalloc.so` with `patchelf`; the `libtalloc.so` binary retains its upstream SONAME.
- **Integration Boundary**: Executed strictly as an independent OS child process via `ProcessBuilder` / `execve()` from `applicationInfo.nativeLibraryDir`; **not** statically or dynamically linked into the Android JVM / Kotlin app code.

### talloc (`libtalloc`)
- **License**: GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`)
- **Version**: `2.5.0`
- **Upstream & Build Source**:
  - Upstream Samba talloc: https://talloc.samba.org/ / https://git.samba.org/?p=samba.git;a=tree;f=lib/talloc
  - Termux package build recipe: https://github.com/termux/termux-packages/tree/master/packages/libtalloc
- **Bundled Binary & Origin**: `libtalloc.so` (`arm64-v8a` and `armeabi-v7a` in split release APKs; `x86_64` in debug only), extracted from official Termux `libtalloc` `.deb` packages published at `https://packages.termux.dev/apt/termux-main/`.
- **Integration Boundary**: Dynamically loaded by the standalone `libproot.so` executable via `LD_LIBRARY_PATH`; not linked into the Android app JVM process.

### libandroid-shmem
- **License**: Apache License 2.0 (`Apache-2.0`)
- **Version**: `0.7`
- **Upstream & Build Source**:
  - Source: https://github.com/termux/libandroid-shmem
  - Termux package build recipe: https://github.com/termux/termux-packages/tree/master/packages/libandroid-shmem
- **Bundled Binary & Origin**: `libandroid-shmem.so` (`arm64-v8a` and `armeabi-v7a` in split release APKs; `x86_64` in debug only), extracted from official Termux `libandroid-shmem` `.deb` packages published at `https://packages.termux.dev/apt/termux-main/`.

**32-bit ARM support:** the armeabi-v7a APK runs the full PRoot Linux environment (Ubuntu armhf, Debian armhf or Alpine armv7) with terminal, editor, files and package management. The pinned OpenCode runtime has no 32-bit ARM Linux binary, so the AI agent/server is not available on armv7; the app explains this and skips the OpenCode install instead of failing setup.

### XZ for Java (`org.tukaani:xz`)
- **License**: Public Domain (0BSD-style)
- **Version**: `1.10`
- **Upstream**: https://tukaani.org/xz/java.html · https://github.com/tukaani-project/xz-java
- **Integration Boundary**: Decompresses `.tar.xz` rootfs archives (Debian) in-process; no native code.

## Rootfs Archives Downloaded at Runtime

- **Ubuntu 24.04.5 Base**: `arm64` and `armhf` archives from `https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/`, verified against the upstream `SHA256SUMS`.
- **Debian 13 Trixie (PRoot-Distro build)**: `aarch64` and `arm` archives from `https://github.com/termux/proot-distro/releases/tag/v4.29.0`, verified against the immutable SHA-256 values published in the Termux PRoot-Distro Debian plug-in.
- **Alpine Linux 3.25 minirootfs**: `aarch64` and `armv7` archives from `https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/`, verified against the upstream `.sha256` files.

---

## 2. Bundled Maven / JVM Libraries

### Termux terminal-emulator (Maven) & AntiGem terminal-view (vendored)
Terminal emulation for the AntiGem-derived terminal.

- **terminal-emulator**: published Maven artifact (`com.github.termux.termux-app:terminal-emulator:v0.118.3`
  from JitPack), Apache License 2.0 (`Apache-2.0`) per the `termux/termux-app` `LICENSE.md` exception for the
  Terminal Emulator library. Pinned SHA-256 verified in `app/build.gradle.kts`.
- **terminal-view**: **vendored from AntiGem** (`app/src/main/java/com/termux/view/`: `TerminalView.java`,
  `TerminalRenderer.java`, `TerminalViewClient.java`, `GestureAndScaleRecognizer.java`,
  `support/PopupWindowCompatGingerbread.java`, `textselection/*`), adapted to bind to Infinity Code's PRoot PTY
  via `TermuxSessionBridge` instead of a JNI `TerminalSession`. License: GNU GPLv3 (AntiGem), compatible with
  Infinity Code's `GPL-3.0-or-later`.
- **Process layer**: Infinity Code does **not** use Termux's process spawning or its native JNI; the PTY is still
  created inside the PRoot guest by Infinity Code's own supervisor.

### AntiGem (terminal & editor)
The terminal sessions drawer, extra-keys editor and IDE editor chrome are re-implemented for Infinity Code from the
AntiGem standalone UX. AntiGem's vendored Termux `TerminalView` sources (see above) and its universal editor
language analyzer (`editor/antigem/UniversalCodeLanguage.kt`) are adapted directly and used under AntiGem's license.

- **License**: GNU General Public License v3.0 (`GPL-3.0`), compatible with Infinity Code's `GPL-3.0-or-later`.
- **Source**: AntiGem standalone (`antigem-standalone.zip`, provided by the project owner).

### Rosemoe Sora Editor (`editor` only)
- **License**: GNU Lesser General Public License v2.1 (`LGPL-2.1`)
- **Version**: `0.24.7` (`io.github.rosemoe:editor-bom:0.24.7`, `io.github.rosemoe:editor:0.24.7`)
- **Source**: https://github.com/Rosemoe/sora-editor
- **Binary Origin**: Maven Central (`https://repo1.maven.org/maven2/io/github/rosemoe/editor/0.24.7/`).
- **Note**: The former `language-textmate` dependency and bundled TextMate assets were removed when the editor
  switched to AntiGem's universal language analyzer; syntax colors now come from Sora's built-in schemes,
  adjusted for readability on the editor background.
- **Important LGPL-2.1 Notice**: Sora Editor (`editor`) is linked directly into the APK DEX bytecode. Any distribution of Infinity Code must comply with LGPL-2.1 (e.g., publishing Infinity Code under an LGPL-2.1-compatible open-source license such as `MIT`, `Apache-2.0` for app code alongside LGPL-2.1 source/build instructions so users can rebuild/relink the APK with a modified Sora Editor, or `GPL-3.0`). Note that `ACSIDE` (`AndroidCSIDE/ACSIDE`) was audited and has no license file; **zero code from ACSIDE is used**.

### OkHttp & Okio
- **License**: Apache License 2.0 (`Apache-2.0`)
- **Version**: `4.12.0` (`com.squareup.okhttp3:okhttp:4.12.0`)
- **Source**: https://github.com/square/okhttp

### AndroidX Jetpack Libraries
- **License**: Apache License 2.0 (`Apache-2.0`)
- **Components & Versions**:
  - Jetpack Compose BOM `2025.05.00` (`ui`, `material3`, `material-icons-core`, `material-icons-extended`)
  - AndroidX Activity Compose `1.10.1`
  - AndroidX Core KTX `1.18.0`
  - AndroidX DataStore Preferences `1.1.7`
  - AndroidX DocumentFile `1.1.0`
  - AndroidX Lifecycle `2.9.0`
  - AndroidX Navigation Compose `2.9.0`
  - AndroidX Room `2.7.1`
- **Source**: https://cs.android.com/androidx/platform/frameworks/support

### Kotlin Standard Library & Kotlinx Coroutines
- **License**: Apache License 2.0 (`Apache-2.0`)
- **Versions**: Kotlin `2.4.21`, Kotlinx Coroutines `1.10.2`
- **Source**: https://github.com/JetBrains/kotlin and https://github.com/Kotlin/kotlinx.coroutines

---

## 3. Runtime-Downloaded Software (Not Bundled in APK)

Users explicitly trigger downloading these third-party packages after installing Infinity Code:

### Ubuntu Base 24.04.5 LTS
- **License**: Ubuntu Licensing Policy & multiple free/open-source licenses (GPL, LGPL, MIT, BSD, Apache-2.0, etc.)
- **Source & Origin**: Official Canonical images downloaded over HTTPS from `https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/` with live `SHA256SUMS` verification.
- **Website**: https://ubuntu.com/legal/intellectual-property-policy

### Alpine Linux Minirootfs (Experimental)
- **License**: MIT License (build scripts) and multiple free/open-source licenses (musl libc is MIT)
- **Source & Origin**: Official Alpine images downloaded over HTTPS from `https://dl-cdn.alpinelinux.org/alpine/` with live `.sha256` verification.
- **Website**: https://alpinelinux.org/

### REA — Reverse Engineer Anything (analysis engine) — read-only by default
Optional engine the user installs from the REA page. Both REA and Craft Anything are offered only
for apps, games and files the user owns or is authorised to test. They must never be used to bypass
DRM, logins, licences, paywalls or anti-cheat, or to attack other people's systems. REA's own setup
command is never run; the MCP server is started explicitly and its npm package is integrity-pinned.

- **License**: MIT License (`MIT`)
- **Pinned Version**: `rea-agents 7.1.0` (npm)
- **Source**: https://github.com/morluto/rea
- **Integrity**: npm `dist.integrity` `sha512-hUVnKHWF5V2E6S8qFzNsCb80Zy4agVynuv1+4ZzHV0Wt8vVZx2M3OESjrOKORLi5fPYysCnWhAoz4mh+obBkFg==` / shasum `03a394ee5552626a66df6e00bcaf3fb16e99b688` (from `https://registry.npmjs.org/rea-agents/7.1.0`).
- **MCP command**: `rea mcp` (verified from the package `mcp.json` and start script).
- **Skill**: `.agents/skills/reverse-engineer-anything` pinned at commit `a0c65f23dec85c1091c374f54ffb051d892b02a2` with a SHA-256 per file.
  - **Skill License**: MIT License (`MIT`, same repository).
  - **Skill Source URL**: https://github.com/morluto/rea/tree/a0c65f23dec85c1091c374f54ffb051d892b02a2/.agents/skills/reverse-engineer-anything
  - **Installed As**: OpenCode skill `reverse-engineer-anything` (`SKILL.md` plus 8 files under `references/`).
  - **Verification**: every file is downloaded from the exact commit, its SHA-256 is checked, and a mismatch deletes the download and leaves the previous version untouched.

### Node.js — runtime for the REA MCP server
Optional runtime downloaded and verified by the REA installer (Ubuntu/glibc on arm64 only; direct
Node tarballs are not used on Alpine/musl).

- **License**: MIT License (`MIT`) plus the licenses of its bundled third-party components (V8, OpenSSL, etc.), as listed in the Node.js distribution's `LICENSE`.
- **Pinned Version**: `v26.15.0` LTS (satisfies `rea-agents 7.1.0` engines `^22.23.4 || ^24.22.1 || >=26.12.1`).
- **Source**: https://github.com/nodejs/node
- **Download**: `https://nodejs.org/dist/v26.15.0/node-v26.15.0-linux-arm64.tar.xz`
- **SHA-256**: `9e5b85bcf94d014fa1790a3215f9d72974ad5832fa9f9b9459fa01d415fd30af` (from the official `SHASUMS256.txt`).

### Craft Anything — clean-room evidence engine (optional)
Optional engine the user installs from the REA page. It is a clean-room inspection and
reconstruction engine: it does **not** bypass DRM, logins or anti-cheat. Its `setup` command is
never run. Only the MCP tool server is exposed, and its AI "rebuild" feature (which needs Claude
Code on a computer) is not built or exposed.

- **License**: MIT OR Apache-2.0
- **Pinned Version**: `v0.7.0`
- **Source**: https://github.com/storytold/craft-anything
- **Asset**: `craft-anything-0.7.0-linux-aarch64.tar.gz` (glibc; not available on musl/Alpine), verified against the release's signed `SHA256SUMS.txt`: `6578e92a0749ddef28a97eac93f7a52d73e8599932b34c9c0a0b0c91a3d0c6a9`.
- **Source Tag Commit**: `147ae6fec8af767c5e90dc190794c2610431d52e` (`v0.7.0`).
- **Skill**: Infinity Code authors and installs the `craft-anything` OpenCode skill itself (no third-party skill files are copied); it documents the installed MCP server and the person's saved toolset choice.

### OpenCode
- **License**: MIT License (`MIT`)
- **Pinned Version**: `2.4.5`
- **Source**: https://github.com/anomalyco/opencode
- **Download & Checksum Origin**: `https://opencode.ai/files/bin/2.4.5/` verified against pinned SHA-256 digests published in `https://github.com/anomalyco/homebrew-tap` (`opencode-v2.rb`).

### Optional Android Analysis Tools — static, read-only
Installed only when the user runs the setup, into the existing Linux environment. Used strictly for
static analysis of files inside the workspace; never to execute, install, modify or repackage an app.

- **JADX — Dex to Java decompiler**
  - **License**: Apache License 2.0
  - **Pinned Version**: `1.5.1`
  - **Source**: https://github.com/skylot/jadx
  - **Download**: `https://github.com/skylot/jadx/releases/download/v1.5.1/jadx-1.5.1.zip`
  - **SHA-256**: `12fd966431903b8e15c36e5007f19343475be7d8f2a55f082e7a929eeabc937e`
- **apktool**
  - **License**: Apache License 2.0
  - **Pinned Version**: `2.9.3`
  - **Source**: https://github.com/iBotPeaches/Apktool
  - **Download**: `https://github.com/iBotPeaches/Apktool/releases/download/v2.9.3/apktool_2.9.3.jar`
  - **SHA-256**: `7956eb04194300ce0d0a84ad18771eebc94b89fb8d1ddcce8ea4c056818646f4`
- **binutils (objdump, readelf, nm)** — GNU General Public License v3.0; installed from the Linux
  distribution's official package repository (GPL sources are provided by that distribution).
- **Java runtime (OpenJDK headless)** — GPL-2.0-with-Classpath-exception; installed from the Linux
  distribution's official package repository.


---

## Google Sign-In & Cloud Sync (mandatory since the Firebase build)

- **Firebase Authentication / Firestore / Cloud Storage / Cloud Messaging** (`com.google.firebase:*`, via Firebase BOM 35.1.0)
  - **License**: Google service SDKs; use subject to the Firebase/Google Cloud terms for the `infinitycode-30a61` project configured by `app/google-services.json`.
  - **Use**: mandatory Google sign-in (Credential Manager ID token exchange), per-user settings/project sync (`users/{uid}/...`), and public `"announcements"` FCM topic push.
- **Android Credential Manager** (`androidx.credentials:credentials` + `credentials-play-services-auth`, 1.5.0) and **Google ID** (`com.google.android.libraries.identity.googleid:googleid`, 1.1.1)
  - **License**: Apache License 2.0 (AndroidX / Google Identity libraries).
  - **Use**: current recommended Google sign-in flow on Android (replaces the deprecated Google Sign-In SDK).

---

## 4. License Compatibility Summary (Before Choosing Infinity Code's `LICENSE`)

- **GPL-3.0**: Compatible with LGPL-2.1 (Sora Editor), LGPL-3.0 (talloc), Apache-2.0 (AndroidX/OkHttp/Kotlin), and standalone GPL-2.0-or-later PRoot binaries. **Strongest copyleft, zero relinking friction, ideal for F-Droid.**
- **Apache-2.0**: Compatible with standalone GPL-2.0-or-later PRoot process execution and LGPL-2.1/LGPL-3.0 libraries when full build instructions/source are published so users can rebuild with modified LGPL components. Note: Apache-2.0 is compatible with GPL-3.0 / LGPL-3.0, and compatible with LGPL-2.1 as a separate library (cannot be combined into a single GPL-2.0-only derivative work).
- **MIT**: Permissive and compatible with LGPL-2.1 (Sora Editor) / LGPL-3.0 (talloc) when users can rebuild/relink the open-source app, and with standalone GPL-2.0-or-later PRoot binaries (with source offer/link).
- **Proprietary (WARNING — CONFLICT RISK)**: **Not recommended without architectural changes.** Bundling **Rosemoe Sora Editor (`LGPL-2.1`)** inside a closed-source signed Android APK triggers LGPL-2.1 Section 6 relinking obligations (users must be able to replace Sora Editor and re-run the app, which is difficult for closed-source signed APKs). Additionally, distributing GPL-2.0 PRoot and LGPL-3.0 talloc binaries requires providing complete corresponding source code and build instructions.
