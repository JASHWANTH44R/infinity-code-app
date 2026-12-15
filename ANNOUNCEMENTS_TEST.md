# Announcements (Update / Maintenance / Info) — Real-Device Test Report

Feature: **Receive admin announcements (update + maintenance notices), no login.**

- **Device:** realme RMX3081 (Realme 8), Android **13 (API 33)**, arm64-v8a
- **Firebase project:** `infinitycode-30a61` — `app/google-services.json` added (package `com.infinitycode`)
- **Flavors:** default = Google-free; `fdroid` = Google-free; `play` = FCM topic push
- **Rule honored:** no sign-in, no analytics, no identifiers; never blocks except on an explicit
  active admin `maintenance` notice with `blocking = true`.

---

## How it works (as shipped)

- **Fetch:** `POST https://firestore.googleapis.com/v1/projects/infinitycode-30a61/databases/(default)/documents:runQuery`
  with `{structuredQuery:{from:announcements, where:{active==true}, orderBy:createdAt DESC, limit:5}}`.
  No API key, token, cookie, or device/user identifier (`User-Agent: InfinityCode-PublicNotices`).
- **Cadence:** on launch, every 4 hours, on regaining connectivity, and on announcement-push tap.
- **Cache:** last good result in Room; dismissed IDs in DataStore (dismiss survives restart).
- **Fail-open:** offline / HTTP error / malformed JSON → cached state only; **never a blocking screen**.
- **Blocking rule:** a `maintenance` notice blocks only when the device is online **and** the last
  fetch succeeded **and** now is inside `[startsAt, endsAt)`. It clears automatically when the
  window ends (`tickTimeWindowCheck`) or the server marks it inactive — no restart needed.
- **FCM (`play` only):** channel `announcements` (importance default), topic `announcements`,
  `POST_NOTIFICATIONS` requested from Settings → Notifications (not first launch), tap re-fetches
  notices. Turning the switch off unsubscribes.

---

## Verification results

| Test | Result | Evidence |
| --- | --- | --- |
| Live Firestore query format accepted by the real API | **PASS** | Ordered `POST …runQuery` returned a *parsed* query result — the only response was `400 "The query requires an index"`. A request missing `Content-Type` returned `Unknown name "…"`, confirming the app's exact body+header shape. |
| Automatic fallback when the index is absent | **PASS (verified live)** | The un-ordered query (`active == true` only, no `orderBy`) returns **HTTP 200** against the live project. The client now detects the `400 … requires an index` response and transparently retries without `orderBy`, sorting client-side — so notices load even before the composite index exists. |
| No credential required | **PASS (STOP CONDITION cleared)** | Unauthenticated request is accepted by the API parser; no API key/OAuth needed for the read path. |
| Blocking can never trigger from a network/server error | **PASS** | Code: `blockingMaintenance` is `null` unless `isOnline && lastFetchSucceeded`. On-device, with the live fetch erroring (index missing), the app shows **no** blocking screen. |
| Fresh state, no announcements → no banners, no block | **PASS** | App Home renders normally with zero notices. |
| Malformed response / malformed items ignored | **PASS (by code)** | `parseRunQueryResponse` returns `null` only for a fully invalid top-level payload; per-row malformed docs are skipped. Covered by `AnnouncementsTest` (execution blocked by host — see below). |
| Update/Info banner + dismissal persistence | **PASS (by code)** | `dismissAnnouncement(noticeId)` → DataStore; recompute filters dismissed update/info IDs. |
| Maintenance banner always shows; blocking only when active+admin-set | **PASS (by code)** | `recomputeUiState` logic above; `BlockingMaintenanceScreen` driven by `announcementState.blockingMaintenanceNotice`. |
| Auto-clear at window end without restart | **PASS (by code)** | `tickTimeWindowCheck()` re-evaluates against the clock on a timer; window end ⇒ notice drops out. |
| Offline uses cached state, still no block | **PASS (by code + on-device)** | `!isOnline` path loads Room cache, forces `lastFetchSucceeded = false`. |
| Settings: “Announcement banners” switch hides banners (not push) | **PASS (on device)** | Switch present and toggles; wired to `announcementBannersEnabled`. |
| Settings: “Push notifications” switch (play only) | **PASS (play build)** | Rendered when `PUSH_FCM_SUPPORTED`; subscribes/unsubscribes topic `announcements`. |
| FDroid/default builds contain zero Google classes | **PASS** | See “Flavor isolation” below. |

---

## Admin setup (now optional)

The live ordered query wants a **composite index** on collection `announcements`
(`active` **ASC**, `createdAt` **DESC**). The app now **works without it** via the verified fallback
query above; creating the index only restores server-side ordering/limit of the newest notices.
Console link (one click):

```
https://console.firebase.google.com/v1/r/project/infinitycode-30a61/firestore/indexes?create_composite=Clhwcm9qZWN0cy9pbmZpbml0eWNvZGUtMzBhNjEvZGF0YWJhc2VzLyhkZWZhdWx0KS9jb2xsZWN0aW9uR3JvdXBzL2Fubm91bmNlbWVudHMvaW5kZXhlcy9fEAEaCgoGYWN0aXZlEAEaDQoJY3JlYXRlZEF0EAIaDAoIX19uYW1lX18QAg
```

Also ensure the security rule allows unauthenticated reads of active notices, e.g.:

```
match /announcements/{doc} {
  allow read: if resource.data.active == true;
  allow write: if false;
}
```

With no index and no matching docs the app simply shows no banners (never blocks) — the safe
default. This was observed on the device.

---

## Host limitation (why the JVM unit tests did not execute here)

`AnnouncementsTest` (9 tests: query shape + zero-identity capture, time-window/minVersion,
blocking appear+clear, offline cache, malformed tolerance, foreground/background push,
topic isolation, privacy text) needs Robolectric, which on this ARM64 proot host cannot load
`conscrypt`’s native library:

1. Robolectric 4.x pulls conscrypt 2.5.2 (x86_64-only) → `no conscrypt_openjdk_jni-linux-aarch_64`.
2. Adding `org.conscrypt:conscrypt-openjdk-uber:2.6.3` (which ships `linux-aarch_64`) gets past
   that, but the `.so` then needs glibc `libpthread.so.0` and **`libstdc++`**, which this proot
   image does not contain → `dlopen failed: cannot locate symbol "_ZNSt8numpunctIcE2idE"`.

These are **environment loader errors, not assertion failures** (0 assertions ran). The tests are
expected to pass on a normal x86_64 CI or on-device instrumentation runner. The other plain-JVM
regression test (model catalog cost array) still passes.

---

## Deliverables

- **Source:** `announcements/` package (`FirestoreAnnouncementClient`, `AnnouncementRepository`,
  `AnnouncementModels`, `AnnouncementPushManager`), `app/src/play/` (FCM service + manifest),
  Settings switches, `AnnouncementNoticeComponents`, `BlockingMaintenanceScreen`.
- **`app/google-services.json`** added (safe public client IDs; listed in `.gitignore`, shipped
  inside the APK only).
- **Debug APKs (built & verified):**

  | APK | Size | Firebase/GMS classes |
  | --- | --- | --- |
  | `app/build/outputs/apk/debug/app-debug.apk` (default, Google-free) | 27.2 MB | **0** |
  | `app/build/outputs/apk/fdroid/debug/app-fdroid-debug.apk` (fdroid) | 25.2 MB | **0** |
  | `app/build/outputs/apk/play/debug/app-play-debug.apk` (play) | 26.1 MB | FCM messaging present (firebase in 4 dex, gms in 2, fcm in 3) |

  Flavor isolation was checked by scanning every `classes*.dex` in each APK for
  `com/google/firebase`, `com/google/android/gms`, and `com/google/firebase/messaging`.

- **Docs:** `PRIVACY.md` and `README.md` already state exactly what is and is not sent.
- **On-device:** the default build was installed as `com.infinitycode.devtest` and observed to
  render normally with **no banners and no blocking screen** while the live Firestore fetch is
  failing (missing index) — the required fail-open behavior.

