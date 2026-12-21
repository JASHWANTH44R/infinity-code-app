# Infinity ICS — Infinity Code Studio

Phase 1 Android mobile IDE for **Web / React / React Native** projects, built on the
existing Infinity Code engine (Kotlin + Jetpack Compose Material 3, Rosemoe Sora Editor,
Termux terminal, PRoot Linux + OpenCode AI agent).

- **App name:** Infinity ICS (Infinity Code Studio)
- **applicationId:** `com.infinityics.app` (installs beside Infinity Code `com.infinitycode`;
  the Kotlin namespace stays `com.infinitycode` so the existing engine code, Room database
  and services keep working unchanged)
- **Version:** 1.0.0 (versionCode 1)
- **Min SDK:** 24 · **Target SDK:** 36 · **Compile SDK:** 37

## Product scope (Phase 1)

- Create / import / edit web and React Native projects on the phone.
- Real Sora code editor, file explorer, project search, live web preview (WebView).
- AI Assistant modes (Chat / Code / Explain / Fix / Generate) wired to the existing
  OpenCode-backed AI chat.
- Real terminal and Linux environment (PRoot) from the Infinity Code engine.
- **APK builds run remotely** — self-hosted Linux build worker or Expo EAS. On-device
  Android SDK/Gradle compilation is *not* claimed: official React Native tooling targets
  macOS/Windows/Linux hosts, not Android. The UI never fakes build progress, logs, SDK
  versions, or APK artifacts; with no provider configured it says so plainly.
- No native Java/Kotlin Android project template in Phase 1 (a React Native project's
  generated `android/` folder can still be inspected).

## Architecture

```
app/src/main/java/com/infinitycode/
  ics/ui/          Infinity ICS shell: onboarding, setup, dashboard, projects,
                   new/import/config, dark workspace hub (rail), preview, search,
                   AI modes, build + settings screens (light lavender M3 shell)
  ui/screens/      Existing engine screens (Sora editor, file manager, Git, Linux
                   environment, OpenCode hub, model settings, diagnostics, ...)
  editor/          Sora Editor integration
  terminal/        Termux terminal sessions
  engine/          PRoot runner, OpenCode client, device preflight
  data/            Room database, project repository, preferences
  viewmodel/       Chat / Editor / Projects / Terminal / Git / Settings view models
  security/        Android Keystore-backed secret storage
```

The ICS shell is the start destination (`Routes.ICS` in `MainActivity.kt`) and navigates
into the existing engine screens for editing, files, Git, terminal/Linux and AI chat, so
nothing from the working engine was thrown away.

## Building

### Standard (Android Studio / CI)

Requirements: JDK 21, Android SDK platform 37 + build-tools 37.0.0.

```bash
./gradlew assembleDebug        # debug APK (standard AGP debug signing, no committed keystore)
./gradlew testDebugUnitTest    # unit tests
```

A GitHub Actions workflow (`.github/workflows/android.yml`) runs unit tests and builds the
debug APK on every push/PR. Release signing is intentionally not configured in this repo:
supply your own keystore via `KEYSTORE_PATH` / `STORE_PASSWORD` / `KEY_ALIAS` /
`KEY_PASSWORD` environment variables (see `app/build.gradle.kts`).

### Manual pipeline (no Gradle)

`tools/manual-build/` contains a script that assembles a signed debug APK with
aapt2 + kotlinc + d8 + apksigner directly, for environments where Gradle cannot run.
See `tools/manual-build/README.md`.

## Configuration

- **AI chat backend:** public Supabase URL + publishable key are build-time defaults in
  `app/build.gradle.kts` (safe to ship; provider keys live server-side). Override with
  `-PsupabaseUrl=... -PsupabasePublishableKey=...` or env vars.
- **Build provider:** chosen in the app's setup/settings (self-hosted Linux worker /
  Expo EAS / decide later). Until a provider is actually configured and reachable, build
  actions report "not configured" instead of simulating a build.

## Known limitations (Phase 1)

See `BUILD-REPORT.md` in the delivery folder for the verified, screen-by-screen status.
In short: remote APK build execution, ZIP/Git import, and full React Native template
scaffolding are the main unfinished pieces; editor, explorer, search, web preview, AI
chat, terminal/Linux, and project management are real engine functionality.

## Licenses

GPL-3.0-or-later (see `LICENSE`), inherited from Infinity Code. Third-party notices,
including Rosemoe Sora Editor (LGPL-2.1) and Termux components (Apache-2.0 / GPL), are in
`THIRD_PARTY_NOTICES.md` and in the app's Open-Source Licenses screen.
