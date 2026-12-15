# Privacy Policy — Infinity Code

## Summary
The app fetches public announcements; with push enabled it receives messages from Firebase; no account, no analytics, no personal data is sent.

## Core Principles
1. **No Accounts or Login**: Infinity Code never asks you to sign in or create an account.
2. **No Analytics or Telemetry**: Infinity Code includes no analytics SDKs, crash-reporting beacons, or advertising identifiers.
3. **Loopback-Only AI Engine**: OpenCode runs locally inside an unprivileged Linux environment (PRoot) bound strictly to `127.0.0.1:4096` with Android Keystore-encrypted HTTP Basic Auth.
4. **Encrypted Local Credentials**: Any AI provider API keys, MCP server secrets, or Git Personal Access Tokens you configure are encrypted at rest with Android Keystore (`AES/GCM/NoPadding`) and are never transmitted to Infinity Code servers.

## Update & Maintenance Announcements
- **In-App Announcements (Firestore REST API — All Builds)**:
  - On app launch, every 4 hours, on returning online, and on announcement notification tap, Infinity Code fetches active public announcements via an unauthenticated HTTP `POST` to:
    `https://firestore.googleapis.com/v1/projects/infinitycode-30a61/databases/(default)/documents:runQuery`
  - The request queries `collectionId: "announcements"` where `active == true`, ordered by `createdAt` descending, `limit: 5`.
  - The request sends **no API key, no OAuth/Firebase Auth token, no cookie, and no device or user identifier** (`User-Agent: InfinityCode-PublicNotices`).
  - The response is cached locally in Room so banners continue to work offline, and dismissed notice IDs are stored strictly on-device in Jetpack DataStore.
  - If the server is unreachable, returns an error, or returns malformed data, the app fails open and **never blocks** the user.
  - You can hide announcement banners at any time under **Settings -> Announcement banners** (this does not affect push opt-in).
- **Optional Push Notifications (`play` flavor only)**:
  - The default and **F-Droid (`fdroid`)** builds apply zero Google Services plugins and bundle **zero** Google Play Services or Firebase libraries.
  - Only the **`play`** flavor includes `com.google.firebase:firebase-messaging` (`PUSH_FCM_SUPPORTED = true`).
  - When enabled under **Settings -> Push notifications** (after granting `POST_NOTIFICATIONS` on Android 13+, or automatically pre-13), the app subscribes strictly to the public FCM topic `"announcements"` without login.
  - When FCM push is enabled, Firebase Cloud Messaging transmits only the device's Firebase registration token required for topic delivery; Infinity Code never uploads FCM tokens to any custom backend and transmits zero account, analytics, or personal data.
  - Turning **Push notifications** off unsubscribes from the `"announcements"` topic immediately.
