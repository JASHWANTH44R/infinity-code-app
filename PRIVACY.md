# Privacy Policy — Infinity Code

## Summary
The app fetches public announcements; with push enabled it receives messages from Firebase; no login account, no analytics, and no personal data are sent. Admin-provided models (labeled “Included with your account”) are proxied through Infinity Code's own Supabase backend using an anonymous, device-generated session, and no personal provider key is involved for those models.

## Core Principles
1. **No Login or Personal Account**: Infinity Code never asks you to sign in, enter an email, or create a personal account. To use admin-provided models, the app creates a **Supabase anonymous session** in the background (a random anonymous user id and session token; no name, email, phone, or profile).
2. **No Analytics or Telemetry**: Infinity Code includes no analytics SDKs, crash-reporting beacons, or advertising identifiers.
3. **Loopback-Only AI Engine**: OpenCode runs locally inside an unprivileged Linux environment (PRoot) bound strictly to `127.0.0.1:4096` with Android Keystore-encrypted HTTP Basic Auth.
4. **Encrypted Local Credentials**: Any AI provider API keys, MCP server secrets, or Git Personal Access Tokens you configure are encrypted at rest with Android Keystore (`AES/GCM/NoPadding`) and are never transmitted to Infinity Code servers.

## Admin-Provided Models (“Included with your account”)
- **Proxied through Infinity Code's backend**: When you chat with an admin-provided model, the request is sent from OpenCode to Infinity Code's Supabase Edge Function (`/functions/v1/chat-proxy`) over HTTPS and forwarded to the configured AI provider. Real provider API keys are stored only in the server-side Supabase secret table; they are never sent to the device, the app, the admin panel, or any log.
- **Anonymous authentication**: The request is authenticated with the app's anonymous Supabase session token (auto-created and refreshed transparently, tied to the app installation). It sends the model id, your conversation/prompt content and optional attachments needed to complete the request, and usage metadata needed for billing against your daily quota. No personal provider key is involved for these models.
- **Daily quota usage**: To enforce each model's daily token quota, the backend stores the anonymous user id, UTC date, model id, and tokens used. The app can read only its own usage rows; other users cannot read them. The quota is per anonymous session/install and resets daily (UTC).
- **Model catalog and realtime**: The app reads the public model list (display name, enabled flag, daily quota) from Supabase with Row Level Security restricted to authenticated sessions, subscribes to changes via Supabase Realtime, and caches the last-known list on-device for brief connectivity drops. The app checks the model's enabled state and quota on the server on every request.
- **Local session storage**: The anonymous session token, refresh token, expiry, anonymous user id, and the cached public model list are stored in app-private storage. They are excluded from Android cloud backup and device transfer (see `AndroidManifest.xml` backup rules), along with all other app data.
- **BYOK and OpenCode free models**: Your own provider keys and OpenCode's built-in free models do not use Infinity Code's Supabase backend and remain unaffected if it is unavailable.
- **Availability**: If the backend is unreachable, admin-provided models show “Temporarily unavailable” and retry automatically; your own providers continue to work.
- **Real provider keys in the admin panel**: The admin panel validates a key with one real provider test call before saving it, stores it server-side only, and never displays it again. The panel only shows a “Key: set / not set” indicator.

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
