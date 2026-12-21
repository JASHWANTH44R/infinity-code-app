# Infinity Code v1.0.17 — GitHub Release Notes

> ⚠️ Historical notes for v1.0.17 (marked 2026-12-21); current version is 1.0.40. ARMv7 wording below corrected to match README/code.

> **Architecture note:** use the **arm64-v8a APK** for supported Linux/PRoot/OpenCode operation. The armeabi-v7a APK is included for install/compatibility testing only; Linux setup is blocked by ARM64 preflight and OpenCode has no 32-bit ARM runtime.

## Highlights
- **Unprivileged Linux + OpenCode on Android**: Runs **Ubuntu 24.04.5 LTS (ARM64)** (or Experimental Alpine Linux) under PRoot with pinned **OpenCode `v2.4.5`** bound strictly to `127.0.0.1:4096` with Keystore-encrypted HTTP Basic Auth.
- **Instant Free-Model Chat**: OpenCode auto-starts via a resilient foreground service with automatic daemon adoption and a 3-attempt watchdog, and discovers metadata-verified Free models automatically so you can chat on first launch without an API key.
- **Full Mobile Coding Workspace**:
  - **Home Chat & History**: Real OpenCode v2 SSE streaming, Stop/Regenerate, Markdown code highlighting, and Room FTS4 full-text search.
  - **Projects & Dual-Tab File Manager**: Blank/template creation, SAF import/export, strict workspace-root confinement, and an explicit Android <-> Linux streaming bridge.
  - **Code Editor (Rosemoe Sora Editor)**: Multi-tab editing, syntax highlighting, search/replace, themes, AI diff Apply/Reject (`Explain`, `Fix`, `Refactor`, `Tests`), large-file protection, and unsaved-edit safety.
  - **PTY Multi-Tab Terminal**: VT100/xterm-256color emulator with kernel PTY (`vim`, `nano`, `python3`, `Ctrl+C`, rotation resize, sticky modifier keys).
  - **Git, Providers, MCP & Plugins**: 7 provider presets with Keystore AES-256-GCM encryption, ephemeral `GIT_ASKPASS` PAT auth, MCP stdio/HTTP servers with per-tool consent, and SHA-256-verified user-manifest plugins.

## Requirements
- **Architecture**: Physical **ARM64 (`arm64-v8a`)** Android device for supported operation. An `armeabi-v7a` APK is also attached; Linux setup works, OpenCode is unsupported on 32-bit ARM. (Corrected 2026-12-21.)
- **OS**: Android 10–15 recommended (`minSdk 24`, `targetSdk 36`).
- **Storage**: At least **2.0 GB free** internal storage for Ubuntu 24.04 LTS + OpenCode + user packages.
- **RAM**: **4 GB+** recommended.

## Verification Before Installing
Always verify the APK checksum against the attached `.sha256` file before sideloading:
```bash
sha256sum -c InfinityCode-v1.0.17-arm64-v8a-release.apk.sha256
sha256sum -c InfinityCode-v1.0.17-armeabi-v7a-unsupported-release.apk.sha256
```

## Known Limitations
- **Android 12–15 Phantom Process Killer**: Heavy builds inside PRoot can hit Android's 32-process limit unless **Disable child process restrictions** is enabled in Developer Options.
- **OEM Battery Killers (Xiaomi, Samsung, OnePlus/OPPO, Huawei)**: Set Infinity Code to **Unrestricted** battery usage so long-running background sessions are not terminated.
- **Alpine Linux is Experimental**: Official OpenCode binaries require glibc (`Ubuntu 24.04 LTS`); Alpine (`musl`) may fail to run `opencode`.
- **Editor is Syntax Highlighting Only**: No built-in LSP server is bundled.
- **No Cloud Auto-Backup**: `android:allowBackup="false"` intentionally excludes Linux rootfs and hardware-bound Keystore credentials from cloud backups and device transfers. Export projects via **Projects -> Export** or **Git -> Push**.

See [`TROUBLESHOOTING.md`](TROUBLESHOOTING.md) for common fixes and [`CHANGELOG.md`](CHANGELOG.md) for the complete list of changes.
