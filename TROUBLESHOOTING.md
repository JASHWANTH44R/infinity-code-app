# Infinity Code — Troubleshooting Guide

Use this guide when diagnosing installation, Linux/PRoot, OpenCode server, provider/model, terminal, file, Git, MCP, or background lifecycle issues on a real Android phone.

> **Before filing a bug report**: Open **Settings -> Export Redacted Logs** to generate a diagnostics dump. All provider API keys, Git PATs, Bearer/Basic auth headers, MCP env secrets, and the loopback OpenCode password are automatically scrubbed before export.

---

## 1. Linux Installation & PRoot Failures

### Preflight blocks installation ("Unsupported ABI" or "Low storage")
- **Cause**: Release builds only bundle **`arm64-v8a`** PRoot binaries, and Ubuntu 24.04 LTS requires sufficient free space for download + extraction + `apt` cache.
- **Fix**: Verify the phone is 64-bit ARM (`arm64-v8a`) and free at least **2.0 GB** on internal storage before retrying.

### Download stalls or fails mid-way
- **Cause**: Unstable mobile/Wi-Fi connection or captive portal.
- **Fix**: Infinity Code uses resumable HTTP `Range` + `If-Range` downloads and verifies SHA-256 checksums before extraction. Reconnect to stable Wi-Fi and tap **Retry**; corrupt partial files are automatically discarded and re-downloaded cleanly.

### PRoot exits immediately with `Signal 9` (Killed) on Android 12–15
- **Cause**: Android's **Phantom Process Killer** terminates child processes spawned by PRoot when an app's process tree exceeds the OS default limit (`32`).
- **Fix**:
  1. On **Android 12L / 13 / 14 / 15**: Go to **Settings -> System -> Developer options** and enable **Disable child process restrictions**.
  2. On **Android 12** (without the toggle), run via USB ADB from a computer:
     ```bash
     adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent"
     adb shell "/system/bin/device_config put activity_manager max_phantom_processes 2147483647"
     ```
  3. Set Infinity Code battery usage to **Unrestricted**.

### "OpenCode failed to execute on Experimental Alpine Linux (musl)" (`exit 127`)
- **Cause**: Official OpenCode ARM64 release binaries are built against `glibc`; Alpine Linux uses `musl`.
- **Fix**: Switch to **Ubuntu 24.04 LTS (Recommended)** under **Linux Environment -> Reinstall** (back up any projects first via **Projects -> Export** or **Git -> Push**).

---

## 2. OpenCode Server Health & Auto-Start

### Status pill stays "OpenCode starting…" or transitions to "OpenCode failed"
- **Cause**: PRoot failed to boot, port `4096` was wedged by a zombie child process, or the OpenCode binary inside `/root/.opencode/bin/opencode` was corrupted.
- **Fix**:
  1. Tap **OpenCode Manager** (from the status banner or Settings) and inspect **Live Logs**.
  2. Tap **Restart** first. If that fails, tap **Repair OpenCode** (re-verifies/reinstalls OpenCode without deleting Ubuntu or `/root/workspace`).
  3. If Linux itself fails health checks, use **Linux Environment -> Repair Linux** (preserves `/root/workspace`).

### OpenCode stops after the phone screen has been off for 1–8 hours
- **Cause**: OEM battery optimization (MIUI/HyperOS, One UI, ColorOS, EMUI) or Android 14+ foreground service timeout terminated `LinuxEnvironmentService`.
- **Fix**:
  1. Set **Battery -> Unrestricted** for Infinity Code and follow the OEM steps in `README.md`.
  2. Re-open Infinity Code: the app automatically probes `127.0.0.1:4096`, adopts any surviving daemon (no duplicate server), or cleanly restarts OpenCode.

### Verifying loopback-only security (`127.0.0.1:4096`)
- Run from ADB while OpenCode is running:
  ```bash
  adb shell ss -ltnp | grep 4096
  ```
- Expected listener address is `127.0.0.1:4096` (never `0.0.0.0:4096` or `[::]:4096`). Direct requests without HTTP Basic Auth (`Authorization: Basic ...`) must be rejected by OpenCode.

---

## 3. Models Showing as 0 & Provider Key Issues

### Model list is empty or shows an endpoint diagnostic error
- **Cause**: OpenCode was not yet healthy, the device is offline with no cached catalog, or OpenCode's provider endpoint returned an unexpected JSON shape.
- **Fix**:
  1. Ensure the status bar shows **OpenCode healthy**.
  2. Open **OpenCode Manager -> Raw catalog response** to inspect the redacted HTTP status, content type, top-level JSON keys, and first 2 KB of each probed endpoint (`/api/provider`, `/provider`, `/config/providers`).
  3. Tap **Refresh Models** once online.

### Provider "Test connection" fails (`HTTP 401`, `403`, `404`, or network error)
- **Cause**: Invalid or revoked API key, expired billing quota, wrong custom base URL, or unauthorized/retired model ID.
- **Fix**:
  - Check **Providers -> Edit** (saving the same provider type updates the existing entry rather than creating a duplicate).
  - Verify custom URLs use `https://` (plain `http://` is permitted only for `127.0.0.1` / `localhost` such as local Ollama).
  - Check **Model Settings** to validate typed model IDs against live provider metadata before saving.

---

## 4. Terminal, Editor, Files, Git, MCP & Plugins

### Terminal prints `groups: cannot find name for group ID ...` or behaves oddly with `vim`/`nano`
- **Fix**: Infinity Code sets `TERM=xterm-256color`, filters Android supplementary-group `groups:` noise during shell init, and uses a kernel PTY (`python3` `pty.openpty()`) with dynamic `TIOCSWINSZ` resize on screen rotation. If `python3` was removed from Ubuntu, reinstall it (`apt update && apt install -y python3`) so full interactive PTY (`vim`, `nano`, `Ctrl+C`) is active.

### Editor shows "External disk change detected" banner
- **Cause**: OpenCode or Git modified an open file on disk while you had unsaved buffer edits.
- **Behavior**: Infinity Code **never overwrites your unsaved edits**. Use the banner to inspect the unified diff and either **Reload from Disk** or **Keep Local Edits**.

### Large files (> 1 MB) open read-only in Editor
- **Cause**: Built-in memory protection caps initial previews of files > 1 MB to 128 KB read-only so the app does not run out of memory on mobile devices.

### File Manager "Permission denied" or "Low storage"
- **Android tab**: Re-grant the folder via **Choose Android Folder** (SAF `OpenDocumentTree`); Android revokes access if the folder was moved/deleted or permissions were reset.
- **Linux tab**: Operations are strictly confined inside the active project root (`/root/workspace/<slug>`). Symlinks or `..` segments pointing outside the workspace root are intentionally blocked by `WorkspacePathGuard`.

### Git authentication failure or merge conflict
- **Private HTTPS repo**: Store a Personal Access Token (PAT) under **Git -> Credentials** (encrypted with Android Keystore and passed only via an ephemeral `chmod 700` `GIT_ASKPASS` script deleted immediately after each command). Ensure the token has `repo` / `contents:write` scope.
- **Merge conflict**: Open the conflicted files listed in **Git -> Status** in the Editor, resolve `<<<<<<< / ======= / >>>>>>>` markers, save, stage, and commit.

### MCP server fails or times out
- **Stdio servers**: Confirm the command binary exists inside Ubuntu (`which node`, `which npx`, `which python3`) and that you accepted the untrusted command consent dialog.
- **HTTP servers**: Verify the endpoint URL is reachable from inside the device/PRoot network and uses `https://` (or `http://127.0.0.1` for local servers). Check **MCP -> Logs** for exact JSON-RPC error or timeout details.

### Plugin install rejected ("Checksum mismatch" or "Invalid manifest")
- **Cause**: Downloaded archive SHA-256 did not match the manifest's declared `sha256`, or the manifest is missing required fields.
- **Fix**: Verify the manifest author's published checksum and re-host or re-download an intact archive. Infinity Code intentionally refuses to install unverified plugin archives.

---

## 5. Clearing Data & Uninstalling

- **Settings -> Clear App Data (Keep Linux)**: Deletes chats, providers, MCP configs, plugins, Git PATs, cached models, revokes active OpenCode server credentials, and wipes `/root/.config/opencode/opencode.json` and `/root/.local/share/opencode/auth.json` while keeping your Ubuntu rootfs and `/root/workspace` projects intact.
- **Full Uninstall**: Uninstalling Infinity Code from Android Settings removes the APK, `files/linux/`, `files/opencode/`, Room databases, DataStore, and Keystore-encrypted secrets cleanly. Back up projects via **Projects -> Export** or **Git -> Push** before uninstalling.
