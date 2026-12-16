# Privacy Policy — Infinity Code

## Summary
Infinity Code **requires a Google account**. You must sign in with Google before first use; there is no way to skip sign-in. After sign-in, your app settings and project files **sync automatically** to your Google account (Firebase Firestore + Cloud Storage, project `infinitycode-30a61`) so they follow you across devices. **Your API keys, Linux environment and chat history are never uploaded** — they stay on your device. Public announcements are fetched separately by every build.

## Core Principles
1. **Mandatory Google Sign-In**: Infinity Code uses Android Credential Manager + Firebase Authentication (Google provider) at first launch and checks for a valid session on every later launch. Without a valid signed-in session the app stays on the sign-in screen. Signing out (Settings -> Account) returns you to that screen immediately. The app remains fully usable offline once signed in; sign-in is checked at launch, not continuously.
2. **Automatic Cloud Sync (per-user, private to your account)**:
   - **Settings/preferences** (theme, editor/terminal font sizes, haptics/notification/announcement toggles, response timeout, default provider/model picker selection) sync automatically on change to `users/{uid}/settings` in Firestore (last-write-wins; the last-synced time is shown in Settings -> Account).
   - **Project files** (the contents of your workspace project folders) and **project metadata** (name/slug/language) sync automatically to Cloud Storage `users/{uid}/projects/{projectId}/files/...` and Firestore `users/{uid}/projects/{projectId}` (+ per-file metadata used for conflict detection), on save, at sign-in, when back online, and on demand via **Sync now**. Each project shows a status: Synced / Syncing / Not synced / Error.
   - **Conflicts are never silently overwritten.** If the same file changed on this device and in your account since the last sync, the app shows both versions (dates/sizes) and lets you choose which to keep.
   - Security rules restrict every read/write to your own `users/{uid}/...` subtree (`firestore.rules` / `storage.rules` in the repository); no other user can access your synced data.
   - **Delete my account data** (Settings -> Account) permanently deletes everything under your uid from Firestore and Cloud Storage after confirmation, then signs you out.
3. **Never Uploaded**: AI provider API keys and other secrets (stored only on-device, encrypted with Android Keystore AES/GCM), the Linux rootfs and OpenCode installation (reprovisioned per device by the install flow), chat history/messages, the OpenCode server password, and workspace folder grants. None of these ever leave the device.
4. **No Analytics or Advertising**: Infinity Code includes no analytics SDKs, crash-reporting beacons, or advertising identifiers. Firebase is used only for authentication, the sync described above, and optional announcement push (below).
5. **Loopback-Only AI Engine**: OpenCode runs locally inside an unprivileged Linux environment (PRoot) bound strictly to `127.0.0.1:4096` with Android Keystore-encrypted HTTP Basic Auth. Model traffic goes from that local server directly to the AI provider you configured.
6. **Encrypted Local Credentials**: Any AI provider API keys, MCP server secrets, or Git Personal Access Tokens you configure are encrypted at rest with Android Keystore (`AES/GCM/NoPadding`) and are never transmitted to Infinity Code servers or to Firebase.

## Update & Maintenance Announcements
- **In-App Announcements (Firestore REST API — All Builds)**:
  - On app launch, every 4 hours, on returning online, and on announcement notification tap, Infinity Code fetches active public announcements via an unauthenticated HTTP `POST` to:
    `https://firestore.googleapis.com/v1/projects/infinitycode-30a61/databases/(default)/documents:runQuery`
  - The request queries `collectionId: "announcements"` where `active == true`, ordered by `createdAt` descending, `limit: 5`.
  - The request sends **no API key, no OAuth/Firebase Auth token, no cookie, and no device or user identifier** (`User-Agent: InfinityCode-PublicNotices`). This is separate from your signed-in account sync above.
  - The response is cached locally in Room so banners continue to work offline, and dismissed notice IDs are stored strictly on-device in Jetpack DataStore.
  - If the server is unreachable, returns an error, or returns malformed data, the app fails open and **never blocks** the user.
  - You can hide announcement banners at any time under **Settings -> Announcement banners** (this does not affect push opt-in).
- **Push Notifications (Firebase Cloud Messaging — All Builds)**:
  - Every build now includes `com.google.firebase:firebase-messaging` (`PUSH_FCM_SUPPORTED = true`) because Google sign-in/sync are mandatory in all builds. (The former zero-Google `fdroid` flavor was dropped by product decision; see `DISTRIBUTION.md`.)
  - When enabled under **Settings -> Push notifications** (after granting `POST_NOTIFICATIONS` on Android 13+, or automatically pre-13), the app subscribes strictly to the public FCM topic `"announcements"` without login.
  - When FCM push is enabled, Firebase Cloud Messaging transmits only the device's Firebase registration token required for topic delivery; Infinity Code never uploads FCM tokens to any custom backend.
  - Turning **Push notifications** off unsubscribes from the `"announcements"` topic immediately.

## Your Data, Your Account
- Synced data lives in the Firebase project above under your Google account uid. You can review the exact storage layout in `firestore.rules` and `storage.rules`.
- Signing out stops sync and returns you to the sign-in screen; synced cloud data remains tied to your account until you use **Delete my account data** or delete it from Firebase directly.
- Uninstalling the app removes local data (including the Linux rootfs and on-device project copies inside it) but does not by itself delete cloud-synced settings/project files.
