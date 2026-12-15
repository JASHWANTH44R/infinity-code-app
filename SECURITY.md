# Security Model — `infinity_automation_mcp` (Android Accessibility Automation)

This document describes the threat model, code-enforced safety guarantees, explicit exclusions, and known limitations of Infinity Code's built-in Android phone automation MCP tool set (`infinity_automation_mcp`).

---

## 1. Architecture & Trust Boundaries

1. **System-Bound Accessibility Service (`InfinityAutomationAccessibilityService`)**
   - Declared in `AndroidManifest.xml` with `android:exported="true"` and `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`, ensuring **only the Android operating system** can bind to it.
   - Capabilities in `res/xml/infinity_automation_accessibility_config.xml`: `canRetrieveWindowContent`, `canPerformGestures`, and `canTakeScreenshot` (Android 11 / API 30+).
   - **Inactive by default**: No automation tool functions until the user reads the plain-language disclosure in **Settings > Automation** and explicitly turns on *Infinity Code Automation* in Android's Accessibility Settings.

2. **Loopback-Only Authenticated MCP Server (`AutomationMcpHttpServer`)**
   - Binds strictly to `127.0.0.1` (never `0.0.0.0` or LAN/WAN interfaces).
   - Every HTTP request must supply `Authorization: Bearer <token>` matching a per-process 192-bit cryptographically random token (`SecureRandom`), verified with constant-time comparison (`MessageDigest.isEqual`).
   - The bearer token is registered with `LogRedactor.registerRuntimeSecret(...)` so it is stripped from diagnostic exports and never persisted to disk.
   - Request bodies are hard-capped at 256 KB; sockets have bounded read timeouts.
   - **Lifecycle Coupling**: Started inside `LinuxEnvironmentService.onCreate()` and stopped inside `LinuxEnvironmentService.onDestroy()` / foreground-service timeout. There is **no** standalone background daemon.

3. **Explicit Multi-Layer Opt-In (All Required)**
   Every non-status tool call in `AutomationToolExecutor` fails closed unless **all four** gates are satisfied at execution time (and re-verified after any confirmation dialog returns):
   1. `LinuxEnvironmentService` foreground service is actively running.
   2. The built-in `infinity_automation_mcp` server is both **enabled** and **user-consented** in **MCP Servers**, and the tool is not set to `DENY`.
   3. The **currently active chat** has `"Allow this chat to control my phone"` explicitly enabled (`ChatSessionEntity.automationEnabled == true`, default `false`, scoped strictly per chat — never global).
   4. `InfinityAutomationAccessibilityService` is enabled in `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` and actively bound.

---

## 2. What Is Enforced in Kotlin Code (Never Prompt-Dependent)

Prompt instructions to an LLM (e.g., *"ask before destructive actions"*) are **not** a security boundary and can be bypassed by prompt injection from on-screen content. All safety gates below are enforced deterministically in Kotlin (`AutomationPolicyEngine`, `AutomationConfirmationGate`, `AutomationConfirmationActivity`) regardless of what the model requests:

### Mandatory Blocking Confirmation Dialog
When triggered, execution suspends on `AutomationConfirmationGate` and displays `AutomationConfirmationActivity` over the foreground app:
- **Default action is always Deny**: The prominent primary button is **Deny**; pressing Back, dismissing the activity, losing the Accessibility Service, or reaching the 60-second timeout all resolve as **Deny**.
- **Dialog details**: Shows the exact tool name, foreground/target package name, code-classified risk reasons, a text preview (masked for sensitive targets), and on Android 11+ a cropped screenshot around the target coordinates/bounds.

Confirmation is required in code for all of the following:
1. **New Session & Idle Re-Confirmation**: The first automation action in a new chat/MCP session, and again after **>= 10 minutes idle** since the last action — even for read/navigation tools such as `automation_get_ui_tree` or `automation_scroll`.
2. **Passwords, PINs, OTPs & 2FA Fields**: Any `automation_tap` or `automation_type_text` targeting a node with `isPassword == true`, password `InputType` variations (`TYPE_TEXT_VARIATION_PASSWORD`, `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD`, `TYPE_TEXT_VARIATION_WEB_PASSWORD`, `TYPE_NUMBER_VARIATION_PASSWORD`), password/PIN/OTP/2FA/CVV/seed-phrase text/hint/description/viewId, or an editable/clickable field positioned near a matching label. Password text is also replaced with `"[REDACTED]"` in `automation_get_ui_tree` output.
3. **System Permission Prompts, Package Installer & Destructive Settings**: Any mutating action when the foreground or target package is Android's permission controller, package installer, or a Settings screen containing destructive controls (`Uninstall`, `Clear data`, `Clear storage`, `Factory reset`, `Device admin`, `Accessibility`, `Force stop`).
4. **Destructive & Outward Financial Actions**: Any tap/type on controls matching uninstall, clear data, factory reset, permanent account/wallet deletion, payment, money/crypto transfer, purchase, checkout, or order confirmation labels.
5. **User-Editable Protected Sensitive Apps List**: Any action targeting a package added by the user in **Settings > Automation > Protected Sensitive Apps**. This list starts **empty by default** (no real third-party banking/payment package names are hardcoded) and is persisted locally in app preferences.
6. **Conservative Fallback (Fail Closed)**:
   - Unknown or null foreground package on mutating actions (`UNKNOWN_FOREGROUND_PACKAGE`).
   - Raw `(x, y)` tap/type coordinates or focused-field typing that cannot be positively matched to a known node in the latest UI tree (`UNKNOWN_TARGET_FALLBACK`) — covering `FLAG_SECURE` screens, custom Canvas/WebView PIN pads, and stale UI states.

### Element ID Freshness
- `automation_get_ui_tree` assigns short element IDs (`e1`, `e2`, ...) tied to an incrementing `generationId`.
- Referencing an `element_id` from any earlier tree generation or without an active snapshot is rejected in code before dispatching to the driver.

### Visible On-Screen Indicator & Instant Revocation
- While an automation tool is executing, `AutomationOverlayIndicator` renders a bright border and `"Infinity Code automating..."` pill using `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY` (requires no extra `SYSTEM_ALERT_WINDOW` permission).
- The indicator automatically clears within **750 ms** (`< 1s`) after the action finishes, or **immediately** upon revocation.
- Turning off the Accessibility Service (triggering `onInterrupt`, `onUnbind`, or `onDestroy`), stopping `LinuxEnvironmentService`, disabling `infinity_automation_mcp`, or turning off the per-chat toggle immediately cancels in-flight coroutine jobs, resolves any pending confirmation dialog as **Deny**, clears the overlay, and rejects subsequent tool calls.

### Audit Log with Default Redaction
- Every automation invocation (`ALLOWED`, `DENIED`, `BLOCKED`, `ERROR`) is recorded locally in Room (`automation_logs` table) with timestamp, tool name, target package, outcome, and summary.
- Typed text is always stored in redacted form (`[REDACTED · N chars]`) in the log summary and displayed redacted by default in **Settings > Automation**, with an explicit per-entry **Show / Hide** control and a **Clear** button.

---

## 3. Explicit Hard Exclusions

The following capabilities are **intentionally excluded** from `infinity_automation_mcp` and are not implemented anywhere in `com.infinitycode.automation`:
- **No raw shell execution** (`sh`, `su`, `Runtime.exec`, `ProcessBuilder`).
- **No APK installation or uninstallation commands** (`pm install`, `pm uninstall`, `ACTION_INSTALL_PACKAGE`, `ACTION_DELETE`). App launches use `PackageManager.getLaunchIntentForPackage` only.
- **No ADB, Shizuku, or root escalation**.
- **No standalone background daemon** outside `LinuxEnvironmentService`.
- **No global auto-enable** across chats and **no pre-populated third-party sensitive app list**.

---

## 4. Known Limits & Residual Risks

1. **`FLAG_SECURE` & Protected Surfaces**: Android blocks `takeScreenshot` and/or obscures Accessibility node hierarchies on windows flagged `FLAG_SECURE` (common in banking apps and DRM media). `automation_screenshot` fails cleanly in those cases, and unresolved taps/typing fall back to mandatory confirmation.
2. **Custom Canvas / Game / Obfuscated WebView UIs**: Apps that draw buttons directly on a Canvas or omit Accessibility text/hints cannot be semantically classified by text regex. Adding those apps to **Protected Sensitive Apps** ensures every action inside them prompts for confirmation; raw coordinate taps without a matched node also trigger conservative fallback.
3. **Non-English / Unconventional Button Labels**: Text-based destructive/payment heuristics primarily cover English keywords and standard Android resource IDs. Users operating in other locales should add banking, wallet, messaging, and admin apps to **Protected Sensitive Apps**.
4. **Prompt Injection from Screen Content**: Text read from untrusted apps via `automation_get_ui_tree` or screenshots enters the AI agent's context and could attempt to hijack subsequent tool calls. Code-enforced gates (per-chat opt-in, Protected Sensitive Apps, password/system/destructive confirmation dialogs, and instant revocation) mitigate high-impact actions, but users should still review confirmation prompts carefully and keep per-chat automation OFF when not actively needed.
5. **Local Audit Log Storage**: Optional revealable `typedTextRaw` entries reside in the app's private SQLite database (`automation_logs`) until the user taps **Clear** in **Settings > Automation** or clears app data. Avoid approving typing of master passwords into automated sessions.

---

## 5. Android Accessibility & Google Play Policy Considerations

- Android Accessibility Services are heavily reviewed under Google Play's **Accessibility API policy**. Distribution on Google Play requires an approved Accessibility declaration, prominent in-app disclosure prior to launching `ACTION_ACCESSIBILITY_SETTINGS` (provided in **Settings > Automation**), and user-initiated control without deceptive or covert operation.
- For sideloaded APKs on Android 13+ (API 33+), Android's **Restricted Settings** safeguard may initially gray out the Accessibility toggle for sideloaded apps until the user enables *Allow restricted settings* in App Info.
- `InfinityAutomationAccessibilityService` does not use Accessibility to bypass Android security prompts, silently grant permissions, prevent uninstallation, or record audio/calls.
