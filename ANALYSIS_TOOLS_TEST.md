# Android Analysis Tools (static APK/binary analysis) — Test Report

Feature: **Android Analysis Tools** — installs JADX + apktool + binutils inside the Linux
environment and exposes **read-only static analysis** tools to the connected agent over the
local loopback MCP server. The tools never execute, install, modify or repackage the analyzed app.
A one-time acknowledgement ("Only analyze apps and files you own or are authorized to analyze.")
is required before first use.

- **Device:** realme RMX3081 (Realme 8), Android **13 (API 33)**, arm64-v8a
- **Environment:** Alpine Linux 3.25 (PRoot), OpenCode v2.4.5
- **Package:** `com.infinitycode`
- **Pinned tools:** JADX `1.5.1`, apktool `2.9.3`, binutils (objdump/readelf); Java (JRE) via the
  guest package manager. Checksums pinned and verified (see THIRD_PARTY_NOTICES.md).

## Exposed MCP tools

| Tool | Backing tool | Output |
| --- | --- | --- |
| `analysis_decompile_java` | JADX | Java/Kotlin source tree under `/root/workspace/.infinity-analysis/<name>/jadx` |
| `analysis_read_manifest` | apktool | Decoded manifest/resources + parsed permissions & components (JSON report) |
| `analysis_inspect_native_lib` | objdump/readelf | Architecture, file type, sections, dynamic symbols |

All inputs are resolved with `WorkspacePathGuard.resolveInside()` against the Linux workspace root,
so `../`, absolute paths, and escaping symlinks are rejected. No tool touches installed packages or
imports an APK from the device by itself.

## Results

| Test | Result |
| --- | --- |
| Acknowledgement notice shown before first use | *(see below)* |
| Content-Type/param handling and malformed input | *(see below)* |
| Tools install with checksum verification | *(see below)* |
| `analysis_read_manifest` on a real APK | *(see below)* |
| `analysis_decompile_java` on a real APK | *(see below)* |
| `analysis_inspect_native_lib` on a real `.so` | *(see below)* |
| Path escape (`../`, absolute) rejected | *(see below)* |
| Analyzed APK is never executed/modified | by design (read-only commands only; SHA-256 of input re-checked) |

> This report is filled in from the real device run below.
