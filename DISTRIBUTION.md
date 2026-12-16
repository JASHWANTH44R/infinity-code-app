# Infinity Code — Distribution Plan (GitHub Releases; F-Droid channel removed)

## 1. Why Google Play Is Not the Primary Distribution Channel
Google Play's **Device and Network Abuse / Dynamic Code Loading (DCL)** policy prohibits apps from downloading and executing native code or binaries from outside Google Play updates. Because Infinity Code's core architecture downloads an official Linux userspace (`Ubuntu 24.04.5 LTS` or experimental `Alpine Linux`) and the pinned **OpenCode** native binary (`v2.4.5`) at runtime and runs them under PRoot, Google Play is **very likely to reject or suspend** the app.

Accordingly:
- Primary distribution is **GitHub Releases** (direct signed APK sideload with SHA-256 verification). Google Play remains unlikely for the DCL reason above (mandatory Google sign-in does not change that analysis).

> **Product decision (2026-12-16): mandatory Google sign-in + automatic Firebase sync.**
> Every build now requires Firebase Authentication (Google provider via Android Credential
> Manager) plus Firestore/Cloud Storage and Google Play Services. This was approved explicitly
> by the product owner after being asked, with the consequence stated plainly:
> **F-Droid is no longer a viable distribution channel.** F-Droid's inclusion rules prohibit
> proprietary Google dependencies, which sign-in/sync require, and a sign-in-less fork would
> violate the mandatory-account requirement. The former zero-Google `fdroid` flavor was
> therefore **dropped from the build** (not silently — this note is the record), and §2 below
> is retained only as a historical checklist. Channels that allow the Google dependency
> (direct APK/GitHub Releases today; Play Store only if the DCL issue is ever resolved) remain.

- **Zero Google Play-only code paths** are included (no Play Integrity, Play Billing, or Play Core). Google Play Services is used *only* for Firebase Auth/Firestore/Storage/Messaging sign-in and sync.
- Primary distribution channel is **GitHub Releases** (direct signed APK sideload with SHA-256 verification).

---

## 2. F-Droid Preparation Checklist — REMOVED (historical reference only)

> **Status: channel removed by product decision (2026-12-16).** Do not submit to F-Droid:
> mandatory Google sign-in requires proprietary Google Play Services/Firebase libraries that
> F-Droid prohibits. The items below are kept only so the reasoning stays auditable.

F-Droid builds every APK from clean source code in an isolated Debian container with strict Free/Open-Source requirements:

### A. License & Metadata Requirements
1. **Choose & Commit `LICENSE`**: Add an OSI-approved open-source `LICENSE` at the repository root (recommended: **`GPL-3.0-or-later`** or **`Apache-2.0`** / **`MIT`** — see `THIRD_PARTY_NOTICES.md` for LGPL-2.1 Rosemoe Sora Editor compatibility).
2. **Keep `THIRD_PARTY_NOTICES.md`**: Maintain exact version, license, and upstream source links for PRoot (`GPL-2.0-or-later`), talloc (`LGPL-3.0-or-later`), libandroid-shmem (`Apache-2.0`), Sora Editor (`LGPL-2.1`), OkHttp, AndroidX, and Kotlin.
3. **Fastlane Metadata** (for F-Droid listing): Add `fastlane/metadata/android/en-US/`:
   - `title.txt` (`Infinity Code`)
   - `short_description.txt` (<= 80 chars)
   - `full_description.txt`
   - `changelogs/<versionCode>.txt`
   - `images/icon.png` and phone screenshots.

### B. Zero Proprietary Blobs & Prebuilt Binary Rules
1. **AI Studio Template Plugins Removed & Package Set to `com.infinitycode`**:
   - `applicationId` and `namespace` are set to `com.infinitycode` (with source packages moved to `com/infinitycode/`).
   - *(Superseded)* `com.google.gms.google-services` is now applied in every build and `app/google-services.json` (project `infinitycode-30a61`) is committed — required for mandatory sign-in/sync. This alone disqualifies F-Droid.
   - When exporting outside AI Studio, you may also remove `metadata.json` (which is retained in the workspace only for the AI Studio platform sidebar).
2. **Prebuilt Native `.so` Binaries in `app/src/main/jniLibs/arm64-v8a/`**:
   F-Droid's scanner (`fdroid scanner`) flags prebuilt `.so` binaries in git. For official `f-droid.org` inclusion (as opposed to a custom F-Droid repo), either:
   - Build `libproot.so`, `libproot-loader.so`, `libproot-loader32.so`, `libtalloc.so`, and `libandroid-shmem.so` from upstream sources during F-Droid's `prebuild` / NDK step (referencing exact Termux/proot-me/Samba commits documented in `THIRD_PARTY_NOTICES.md`), **or**
   - Distribute via your own self-hosted / IzzyOnDroid F-Droid repository where reproducible upstream Termux artifacts are permitted with documented provenance.
3. **No Signing Block / Dependency Info Blobs**:
   - `app/build.gradle.kts` already sets `dependenciesInfo { includeInApk = false }` so Google's proprietary dependency metadata block is excluded from APKs (required by F-Droid).
   - Release builds bundle ARM64 and armeabi-v7a native libraries; the release workflow emits ABI-split APKs. The ARMv7 APK runs the full PRoot Linux environment (Ubuntu armhf / Debian armhf / Alpine armv7) but OpenCode is unavailable because no 32-bit ARM OpenCode build is published. R8 minification & resource shrinking remain enabled (`isMinifyEnabled = true`, `isShrinkResources = true`).

### C. Reproducible Builds Notes
- Pin Gradle wrapper version (`gradle/wrapper/gradle-wrapper.properties`) and all library versions in `gradle/libs.versions.toml` (no `+` or `SNAPSHOT` versions).
- Pin OpenCode runtime binary version (`2.4.5`) with explicit SHA-256 verification (`OpenCodeReleaseVerifier.kt`).
- Keep `isCrunchPngs = false` in `release` to prevent non-deterministic PNG re-encoding across build hosts.
- Build deterministically with:
  ```bash
    ./gradlew :app:assembleRelease -PabiSplits=true --no-daemon
  ```

---

## 3. GitHub Releases Distribution

`.github/workflows/release-apk.yml` automates testing, building, signing, checksumming, and publishing:
1. **Trigger**: Push a semver tag (`git tag v1.0.0 && git push origin v1.0.0`) or manually dispatch **Build & Release Android APK**.
2. **Local Release Signing** (set environment variables when building locally outside AI Studio):
   ```bash
   export KEYSTORE_PATH=/path/to/my-upload-key.jks
   export STORE_PASSWORD=...
   export KEY_PASSWORD=...
   ./gradlew :app:assembleRelease --no-daemon
   ```
   *(If `KEYSTORE_PATH` does not exist or passwords are missing, Gradle fails cleanly during release signing rather than silently producing an unsigned broken release.)*
3. **Published Artifacts**:
    - `InfinityCode-<tag>-arm64-v8a-release.apk` (supported, R8-minified, `useLegacyPackaging = true` for PRoot extraction)
    - `InfinityCode-<tag>-armeabi-v7a-release.apk` (supported for Linux: Ubuntu armhf, Debian armhf, Alpine armv7 rootfs; OpenCode unavailable — no 32-bit ARM build published)
    - A matching `.sha256` file for each APK
4. **Release Verification**:
   - Verify SHA-256 checksum before sideloading.
    - Install the ARM64 APK on a physical ARM64 Android phone (`adb install -r <arm64-apk>`) and run Milestone 0 Diagnostics (Steps 1–8) to verify PRoot extraction and execution survive R8 shrinking.
