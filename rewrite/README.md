# Infinity Code — Blood & Rattle Rewrite

This directory holds a **non-destructive, side-by-side rewrite** of Infinity Code's pure security, verification, parsing, install state-machine, and VT100/terminal core logic in **Blood** (`v0.0.28`) and **Rattle** (`anthropics/rattle`), while keeping the existing **Kotlin / Jetpack Compose Android app** (`app/`) completely intact.

## Why the whole Android app is not rewritten 1:1

The existing app contains **102,636 lines across 305 `.kt`/`.java` files** under `app/src` and relies on Android platform APIs that neither Blood nor Rattle provides:

| Layer | Stays in Kotlin/Android (`app/`) | Ported to **Blood** (`rewrite/blood/`) | Specified in **Rattle** (`rewrite/rattle/`) |
| --- | --- | --- | --- |
| UI & Lifecycle | Jetpack Compose, `MainActivity`, `LinuxEnvironmentService` (`specialUse` FGS), WorkManager, `FileProvider` | — | — |
| Secrets & Storage | Android Keystore (`KeystoreSecretStore.kt`), SAF (`OpenDocumentTree`), Room `@Fts4`, DataStore | — | — |
| Editor / PRoot / AARs | Rosemoe Sora Editor (`0.24.7`), Termux Canvas bridge, `jniLibs` (`arm64-v8a` / `armeabi-v7a`) | — | — |
| Workspace Path Guard | Symlink `realpath` / `StatFs` wrapper | `path_guard.blood` (compiled & tested) | `path_guard/` (AnTT draft) |
| Log Secret Redaction | Runtime `CopyOnWriteArraySet` registry | `log_redactor.blood` (compiled & tested) | — |
| Provider URL Policy | OkHttp integration | `url_validator.blood` (uses `std.url.parse`, compiled & tested) | — |
| Tar Rootfs Security | Streaming gzip/xz + `Os.symlink`/`Os.chmod` | `tar_guard.blood` (path, symlink, octal/base-256, PAX parsers; compiled & tested) | `tar_guard/` (AnTT draft) |
| OpenCode Release Verifier | OkHttp downloader + file deletion | `release_verifier.blood` (pinned v2.4.5, GitHub JSON via `std.json`, SHA-256 via `std.crypto.sha256`; compiled & tested) | `release_verifier/` (AnTT draft) |
| Terminal Core | PTY fd & Canvas renderer | `terminal_core.blood` (`Utf8StreamDecoder`, `TerminalInputEncoder`; compiled & tested) | `terminal_encoder/` (AnTT draft) |
| VT100 / xterm-256color Buffer | Canvas draw loop & IME bridge | `vt_buffer.blood` (`VtScreen`, SGR 16/256/24-bit RGB, CSI, scroll regions, alt screen, OSC `0`/`2`/`9999`; compiled & tested) | — |
| Install State Machine | Room DAO + filesystem I/O | `install_state.blood` (`DeviceArch`, `LinuxDistro`, `compute_resume_plan`, `compute_persisted_reset`, `resolve_installed_distro`; compiled & tested) | — |
| Included Model Errors | UI wiring | `model_errors.blood` (compiled & tested) | — |
| CLI Host Bridge | — | `main.blood` (`infinity_core` native binary, 20 subcommands) | — |

> **Pre-alpha / research warnings:**
> - **Blood (`0.0.28`)** is early pre-alpha with no backward compatibility before 1.0, and explicitly marks `std.crypto` / TLS unaudited (**do not use in production**).
> - **Rattle** is an unmaintained research preview restricted to **`x86_64-linux`** (no Android `arm64-v8a` or `armeabi-v7a` target upstream).

## Verification Status

| Target | Status | Details |
| --- | --- | --- |
| `rewrite/blood` (`blood 0.0.28`, `x86_64-linux`) | **Compiled, tested, lint-clean & executed** | `blood check` → `ok: check`; `blood test` → **23/23 passed** (19 unit tests + 4 `std.Tape` property tests); `blood lint` → **`ok: 0 lint findings`**; `blood build` → native 639 KB `infinity_core` binary verified via CLI subcommands |
| `rewrite/blood` (`--target aarch64-unknown-linux-gnu`) | **Blocked only by missing cross-linker** | Blood compiled all modules for ARM64 and stopped at `/usr/bin/ld: unrecognised emulation mode: aarch64linux` (install `lld` or an `aarch64` sysroot/linker) |
| `rewrite/blood` (`--target aarch64-linux-android`) | **Supported by Blood 0.0.28; needs NDK** | Compiler reported: `no complete Android NDK found (need clang, ld.lld, sysroot/usr/include, and API 28 crtbegin_so.o); install the Android NDK (API 28+) and set ANDROID_NDK_HOME or ANDROID_HOME` |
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
./infinity_core check-url "http://192.168.1.5:8080/v1/"
./infinity_core check-path "/root/ws" "../../etc/passwd"
./infinity_core redact "Authorization: Bearer secret123 sk-proj-1234567890abcdef"
./infinity_core resolve-opencode arm64 glibc
./infinity_core install-info debian-13 arm64-v8a
./infinity_core vt-render 20 4 $'\x1b[32mHi\x1b[0m\r\nOK'
./infinity_core encode-key up --app
./infinity_core encode-text c --ctrl --alt
./infinity_core encode-paste $'a\r\nb' --bracketed
```

## Notes for Android Integration

- **Blood `0.0.28`** supports `--target aarch64-linux-android` (Android NDK API 28+) and `--emit cdylib --emit-header PATH`, enabling a real ARM64 native C-ABI library callable from Kotlin via JNI (32-bit `armeabi-v7a` would remain on Kotlin).
- **Rattle** currently targets `x86_64-linux` only and should be treated as a formal-specification reference until upstream or a verified fork adds `aarch64-linux-android`.
