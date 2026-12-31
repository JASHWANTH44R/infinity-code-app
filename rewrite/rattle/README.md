# Rattle Verified Core Crates (Draft — Uncompiled)

These four crates follow the official [`anthropics/rattle`](https://github.com/anthropics/rattle) layout (`MODULE.bazel`, `BUILD.bazel`, `src/lib.rt`, `specs/Lib.antt`, `proofs/Invariants.antt`, `proofs/Lib.antt`):

| Crate | Source Ported From | Key Contracts |
| --- | --- | --- |
| `path_guard/` | `WorkspacePathGuard.kt` | `has_nul`, `is_valid_entry_name`, `is_path_within` (`#[total]`, prefix-safe confinement, NUL/separator rejection) |
| `release_verifier/` | `OpenCodeReleaseVerifier.kt` | `is_hex_digit`, `is_valid_sha256_hex`, `digest_eq` (`#[total]`; functional equivalence — Rattle does not yet prove constant-time timing immunity) |
| `terminal_encoder/` | `TerminalInputEncoder.kt` | `control_byte`, `encode_paste_bracketed` (`#[total]`, exact bracketed-paste framing + CRLF normalization) |
| `tar_guard/` | `SafeTarGzExtractor.kt` | `is_xz_magic`, `is_all_zero`, `is_unsafe_tar_path` (`#[total]`, 6-byte XZ magic check, all-zero EOF block check, `..` / NUL rejection) |

## Verification Status

**NOT compiled or machine-checked in this environment.**
- Upstream `anthropics/rattle` is an unmaintained research preview with no official prebuilt release binary; bootstrapping from source requires ~4–6 hours on x86-64 Linux with 32 GiB RAM.
- Upstream Rattle only supports **`x86_64-linux` (no glibc / musl static)**. Android ARM64 (`arm64-v8a`) and 32-bit ARM (`armeabi-v7a`) are not supported upstream (Android ARM64 is an open feature request, `anthropics/rattle#212`).
- After checking out and bootstrapping `anthropics/rattle` at `../vendor/rattle`, run:
  ```sh
  bazel build //path_guard //release_verifier //terminal_encoder //tar_guard
  ```
  and expect to refine `proofs/Lib.antt` lemmas for any open AnTT goals reported by `bazel run //PACKAGE:NAME.dev` (especially `digest_eq` bitwise-OR zero preservation, `encode_paste_bracketed` list suffix equality, and `is_unsafe_tar_path` segment boundary proofs).
