# Raw Internal ID in “Waiting for…” Status — Test Report (v1.0.38)

Date: 2026-12-20
Device: **Realme RMX3081** (arm64-v8a), **Android 13 (API 33)**
App under test: **Infinity Code 1.0.38** (`com.infinitycode`, versionCode **38**), production-signed release APK
Fix commit: `ff64ccd` (“Hide raw IDs from chat waiting status and sanitize reasoning variants”)
Version bump commit: `e8a964e`
CI run: `50571448359` (`CI — Build & Test`, green)
Debug APK: `/sdcard/Download/InfinityCode-v1.0.38-debug.apk` (GitHub Actions artifact `InfinityCode-debug-apk`, sha256 `840aab5742424a7075db20dbf468052768874f27abd0c9978e63c9603b895ec2`)
Release APK: `InfinityCode-v1.0.38-arm64-v8a-release.apk` (sha256 `78c92ddbd818b9b226291ec3e90da4c757aef1af6008aa692c79093ee0ef997d`)

## Summary

| Area | Result | Evidence / Notes |
| --- | --- | --- |
| Root cause: waiting status leaked model id | **PASS (fixed)** | `ChatViewModel` set `streamingStatus = "Waiting for ${target.modelId}…"`. For admin-provided Infinity Models the internal `adminModels.id` UUID was rendered (e.g. `fd3af24c-cb17-4910-aa3…`). Replaced with `ChatStatusLabels.WAITING_FOR_RESPONSE` → **“Waiting for a response…”** |
| Device: waiting/status never shows raw ID | **PASS** | On v1.0.38 with the same admin model `qwen4-uncensored` selected: captured `Waiting for a response… 0:02` and `Connecting to OpenCode…` while streaming. Full UI tree contained **no UUID** (regex `8-4-4-4-12` hex check = false) and no `Waiting for <id>`. Screenshot: `docs/screenshots/waiting_clean_light_after.png` |
| Before screenshot | Captured | User-supplied device capture 2026-12-20 07:39 on v1.0.37: `docs/screenshots/waiting_raw_id_before.jpg` (+ annotated `waiting_raw_id_before_annotated.jpg`) |
| Stop button during waiting state | **PASS (device)** | Tapped bubble **Stop** while status was waiting; turn cancelled immediately, waiting bubble/status dismissed, composer returned to idle send arrow, no stuck spinner (`waiting_clean_stopped_after.png`) |
| Small chip beside Agent chip | **PASS (confirmed real value, not a leak)** | The chip is the **Project tag** control (`Icons.Rounded.Tag` + tag text), not a placeholder/ID. Tapping it opens **Project Tag** dialog with **Project name = `ok`** (`waiting_project_tag_chip_after.png`); Model picker footer also shows `Tag: #ok`. The value `ok` is the chat's real persisted project tag. |
| Large font (150%) | **PASS (device)** | `font_scale=1.5`: waiting status `Waiting for a response… 0:02`, timer, Stop button, Agent chip, project tag chip and model chip all readable/unclipped (`waiting_clean_largefont_after.png`) |
| Dark theme | **PASS (device)** | Settings → Theme → Dark: `Waiting for a response… 0:01`, Stop button, chips all render with proper contrast and no raw ID (`waiting_clean_dark_after.png`) |
| Light theme | **PASS (device)** | Default/light theme verified with same clean status (`waiting_clean_light_after.png`) |
| Other raw IDs in chat UI audit | **PASS** | Removed session IDs from missing-session error messages; removed `Waiting for ${provider.modelId}…` / `(${provider.modelId})` from Editor AI status/output; reasoning variant labels sanitized so malformed/placeholder values (e.g. `# ok`) are rejected and never rendered as a thinking-level chip; model/variant ids remain only in the optional secondary “Active model” dialog and debug/logging paths |
| Reasoning/variant chip sanitization | **PASS (unit + Robolectric)** | `ReasoningVariantLabels` rejects `# ok` (label falls back to `Default`), accepts `low`/`medium`/`high`/`xhigh`; composer test asserts `Thinking: Default` and no `# ok` text |
| Android JVM/Robolectric tests | **PASS** | CI run `50571448359`: **591 tests, 0 failures, 0 errors, 0 skipped** (includes new `ChatStatusDisplayTest` and `StallWatchdogPolicy` cases) |
| Debug APK build | **PASS** | CI run `50571448359` `Build debug APK` green; artifact downloaded and copied to `/sdcard/Download/InfinityCode-v1.0.38-debug.apk` |
| Signed release APK | **PASS** | GitHub Release **v1.0.38** published with arm64-v8a and armeabi-v7a APKs + SHA-256 checksums; installed arm64 build on device (versionCode 38) |

## Screenshots

- Before (raw ID): `docs/screenshots/waiting_raw_id_before.jpg`, `docs/screenshots/waiting_raw_id_before_annotated.jpg`
- After — clean waiting status, light: `docs/screenshots/waiting_clean_light_after.png`
- After — Stop during waiting: `docs/screenshots/waiting_clean_stopped_after.png`
- After — 150% font: `docs/screenshots/waiting_clean_largefont_after.png`
- After — dark theme: `docs/screenshots/waiting_clean_dark_after.png`
- After — project tag chip value (`ok`): `docs/screenshots/waiting_project_tag_chip_after.png`

## Device restoration

After testing, system `font_scale` was restored to `1.0`, system UI night mode restored to `no`, and the app theme restored to **Light** on the test device.
