# Infinity Code — Blood & Rattle Rewrite

This directory holds a **non-destructive, side-by-side rewrite** of Infinity Code's pure security, verification, parsing, diffing, install state-machine, and VT100/terminal core logic in **Blood** (`v0.0.28`) and **Rattle** (`anthropics/rattle`), while keeping the existing **Kotlin / Jetpack Compose Android app** (`app/`) completely intact.

## Why the whole Android app is not rewritten 1:1

The existing app relies on Android platform APIs that neither Blood nor Rattle provides:

| Layer | Stays in Kotlin/Android (`app/`) | Ported to **Blood** (`rewrite/blood/`) | Specified in **Rattle** (`rewrite/rattle/`) |
| --- | --- | --- | --- |
| UI & Lifecycle | Jetpack Compose, `MainActivity`, `LinuxEnvironmentService` (`specialUse` FGS), WorkManager, `FileProvider` | — | — |
| Secrets & Storage | Android Keystore (`KeystoreSecretStore.kt`), SAF (`OpenDocumentTree`), Room `@Fts4`, DataStore | — | — |
| Editor / PRoot / AARs | Rosemoe Sora Editor (`0.24.7`), Termux Canvas bridge, `jniLibs` (`arm64-v8a` / `armeabi-v7a`) | — | — |
| Workspace Path Guard | Symlink `realpath` / `StatFs` wrapper | `path_guard.blood` (compiled & tested) | `path_guard/` (AnTT draft) |
| Log Secret Redaction | Runtime `CopyOnWriteArraySet` registry | `log_redactor.blood` (compiled & tested) | — |
| Provider URL Policy | OkHttp integration | `url_validator.blood` (`std.url.parse`, compiled & tested) | — |
| Tar Rootfs Security | Streaming gzip/xz + `Os.symlink`/`Os.chmod` | `tar_guard.blood` (path, symlink, octal/base-256, PAX parsers; compiled & tested) | `tar_guard/` (AnTT draft) |
| OpenCode Release Verifier | OkHttp downloader + file deletion | `release_verifier.blood` (pinned v2.4.5, GitHub JSON via `std.json`, SHA-256 via `std.crypto.sha256`; compiled & tested) | `release_verifier/` (AnTT draft) |
| Terminal Core | PTY fd & Canvas renderer | `terminal_core.blood` (`Utf8StreamDecoder`, `TerminalInputEncoder`; compiled & tested) | `terminal_encoder/` (AnTT draft) |
| VT100 / xterm-256color Buffer | Canvas draw loop & IME bridge | `vt_buffer.blood` (`VtScreen`, SGR 16/256/24-bit RGB, CSI, scroll regions, alt screen, OSC `0`/`2`/`9999`; compiled & tested) | — |
| Install State Machine | Room DAO + filesystem I/O | `install_state.blood` (`DeviceArch`, `LinuxDistro`, `compute_resume_plan`, `compute_persisted_reset`, `resolve_installed_distro`; compiled & tested) | — |
| Included Model Errors | UI wiring | `model_errors.blood` (compiled & tested) | — |
| Blood Browser Spec | OkHttp downloader + PRoot runner | `browser_policy.blood` (compatibility incl. `asimddp`, SHA-256, URL validator, POSIX `sh_quote`, command & MCP builders; compiled & tested) | — |
| Local Dev Server Detector | WebView preview banner | `local_dev_server.blood` (loopback URL & listening-port parser, `0.0.0.0` → `127.0.0.1`; compiled & tested) | — |
| App Release Policy | Firestore client + downloader | `app_release.blood` (metadata validation, mandatory & beta update decisions; compiled & tested) | — |
| MCP Config Logic | Repository / config file sync | `mcp_logic.blood` (name validation, quote-aware command split/join, status mapping, JSON serialization; compiled & tested) | — |
| Line Diff & Code Extraction | Editor review UI | `line_diff.blood` (prefix/suffix trim + LCS DP + fallback, unified renderer, fenced block extractor; compiled & tested) | — |
| REA Safety Rules | Installer & wake-lock runner | `rea_safety.blood` (safe names/paths, hash verdict, Craft doctor parser; compiled & tested) | — |
| C ABI / Android FFI | Optional JNI wrapper | `ffi_exports.blood` (7 `@export` C symbols declared in `package.blood`) | — |
| CLI Host Bridge | — | `main.blood` (`infinity_core` native binary, 29 subcommands) | — |

> **Pre-alpha / research warnings:**
> - **Blood (`0.0.28`)** is early pre-alpha with no backward compatibility before 1.0, and explicitly marks `std.crypto` / TLS unaudited (**do not use in production**).
> - **Rattle** is an unmaintained research preview restricted to **`x86_64-linux`** (no Android `arm64-v8a` or `armeabi-v7a` target upstream).
> - Note on Blood `0.0.28`: `blood build` skips files named `*_spec.blood` even though `blood check` / `blood test` load them, so `BloodBrowserSpec.kt` is ported as `browser_policy.blood`.

## Verification Status

| Target | Status | Details |
| --- | --- | --- |
| `rewrite/blood` (`blood 0.0.28`, `x86_64-linux`) | **Compiled, tested, lint-clean & executed** | `blood check` → `ok: check`; `blood test` → **30/30 passed** (26 unit tests + 4 `std.Tape` property tests); `blood lint` → **`ok: 0 lint findings`**; `blood build` → native 699 KB `infinity_core` binary verified via `selftest` (`14/14 core modules + FFI`) and CLI subcommands |
| `rewrite/blood` (`--target aarch64-linux-android --emit cdylib`) | **Cross-compiled & verified with NDK r28c** | Built stripped 347 KB `ELF 64-bit LSB shared object, ARM aarch64` (`libinfinity_core.so`, `NEEDED: libc.so, libdl.so`, `SONAME: libinfinity_core.so`) + `infinity_core.h` with all 7 `@export` symbols and 5 `blood_*` runtime entrypoints |
| `rewrite/rattle` (`anthropics/rattle`) | **Draft — uncompiled / unverified** | 4 crates (`path_guard`, `release_verifier`, `terminal_encoder`, `tar_guard`) following official `.rt` / `.antt` / `BUILD.bazel` syntax; no official prebuilt compiler exists and upstream bootstrap takes 4–6h on 32 GiB RAM |

## Running the Blood Core (`rewrite/blood`)

With `blood 0.0.28` on `PATH`:

```sh
cd rewrite/blood
blood check
blood test
blood lint
blood build -o infinity_core
./infinity_core selftest
./infinity_core browser-compat arm64-v8a ubuntu-24.04 "Features : fp asimd asimddp"
./infinity_core browser-cmd markdown "https://example.com/a'b" --no-js
./infinity_core detect-server $'vite v6\n  ➜  Local:   http://0.0.0.0:5173/app'
./infinity_core check-release 45 1.0.45 https://example.com/a.apk 5647447 67cf2fee8446be5992413df2c75ba1ba0ead866a77819f55c657b1cb0da66b3a 44
./infinity_core mcp-json blood-browser local "/usr/local/bin/blood-browser mcp" "MODE=quiet"
./infinity_core diff $'a\nb\nc' $'a\nB\nc\nd'
./infinity_core extract-code $'hi\n```kt\nval x = 1\n```\n'
./infinity_core check-rea-path references/guide.md
./infinity_core craft-doctor $'craft doctor: ok\nready'
```

## Android ARM64 NDK Cross-Build

With Android NDK r28+ installed (`ANDROID_NDK_HOME` or `$ANDROID_HOME/ndk/<version>`):

```sh
cd rewrite/blood
./build-android.sh
```

This outputs (gitignored):
- `rewrite/blood/build/android/arm64-v8a/libinfinity_core.so` (stripped ARM64 shared library, `NEEDED: libc.so, libdl.so`)
- `rewrite/blood/build/android/infinity_core.h` (C11 header with pointer aliasing contract)

Exported C ABI symbols:
- `infinity_core_abi_version()`
- `infinity_core_is_valid_sha256(ptr, len)`
- `infinity_core_is_valid_mcp_name(ptr, len)`
- `infinity_core_is_loopback_http(ptr, len)`
- `infinity_core_has_arm_dot_product(ptr, len)`
- `infinity_core_is_xz_magic(ptr, len)`
- `infinity_core_is_safe_rea_path(ptr, len)`
- Blood runtime entrypoints: `blood_thread_enter`, `blood_thread_leave`, `blood_last_trap_code`, `blood_last_trap_msg`, `blood_cdylib_last_trap`

Notes:
- **32-bit `armeabi-v7a`** remains on Kotlin (Blood's Android target here is `aarch64-linux-android`).
- `libinfinity_core.so` is **not** wired into `app/src/main/jniLibs/` automatically yet, keeping the production APK unchanged until a JNI bridge is added.
- **Rattle** currently targets `x86_64-linux` only and should be treated as a formal-specification reference until upstream adds `aarch64-linux-android`.
