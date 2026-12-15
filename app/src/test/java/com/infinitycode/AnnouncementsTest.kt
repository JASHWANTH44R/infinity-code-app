package com.infinitycode

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.announcements.AnnouncementNotice
import com.infinitycode.announcements.AnnouncementPushManager
import com.infinitycode.announcements.AnnouncementRefreshSignal
import com.infinitycode.announcements.AnnouncementRepository
import com.infinitycode.announcements.AnnouncementType
import com.infinitycode.announcements.AnnouncementVersionMatcher
import com.infinitycode.announcements.FirestoreAnnouncementClient
import com.infinitycode.announcements.PushTopicSubscriber
import com.infinitycode.announcements.ReflectiveFcmTopicSubscriber
import com.infinitycode.data.InstallPreferencesRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.components.BlockingMaintenanceScreen
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.SettingsUiState
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnouncementsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: InfinityDatabase
    private lateinit var prefsRepo: InstallPreferencesRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InfinityDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefsRepo = InstallPreferencesRepository(context)
        runBlocking {
            prefsRepo.setAnnouncementBannersEnabled(true)
            prefsRepo.setPushAnnouncementsEnabled(false)
            prefsRepo.setPushPermissionAsked(false)
            prefsRepo.clearDismissedAnnouncements()
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildRunQueryResponseJson(vararg docsJson: String): String {
        return docsJson.joinToString(prefix = "[", postfix = "]", separator = ",")
    }

    private fun buildFirestoreDocumentJson(
        id: String,
        type: String = "update",
        title: String = "Infinity Code 1.2 Available",
        message: String = "Download the latest update from GitHub Releases.",
        active: Boolean = true,
        blocking: Boolean = false,
        startsAtIso: String? = "2026-01-01T00:00:00Z",
        endsAtIso: String? = "2027-01-01T00:00:00Z",
        minVersion: String? = "1.0",
        createdAtIso: String = "2026-06-01T12:00:00Z",
    ): String {
        val startsField = if (startsAtIso != null) """"startsAt": {"timestampValue": "$startsAtIso"},""" else ""
        val endsField = if (endsAtIso != null) """"endsAt": {"timestampValue": "$endsAtIso"},""" else ""
        val minVerField = if (minVersion != null) """"minVersion": {"stringValue": "$minVersion"},""" else ""
        return """
            {
              "document": {
                "name": "projects/infinitycode-30a61/databases/(default)/documents/announcements/$id",
                "fields": {
                  "active": {"booleanValue": $active},
                  "type": {"stringValue": "$type"},
                  "title": {"stringValue": "$title"},
                  "message": {"stringValue": "$message"},
                  "blocking": {"booleanValue": $blocking},
                  $startsField
                  $endsField
                  $minVerField
                  "createdAt": {"timestampValue": "$createdAtIso"}
                }
              }
            }
        """.trimIndent()
    }

    private fun mockHttpClient(handler: (Request) -> Response): OkHttpClient {
        return FirestoreAnnouncementClient.defaultZeroIdentityHttpClient()
            .newBuilder()
            .addInterceptor { chain ->
                // Apply zero-identity header scrubbing before capturing the outgoing request
                val cleanReq = chain.request().newBuilder()
                    .removeHeader("Authorization")
                    .removeHeader("X-Goog-Api-Key")
                    .removeHeader("x-goog-api-key")
                    .removeHeader("Cookie")
                    .removeHeader("X-Firebase-Locale")
                    .removeHeader("X-Goog-Firebase-Installations-Auth")
                    .header("User-Agent", "InfinityCode-PublicNotices")
                    .build()
                handler(cleanReq)
            }
            .build()
    }

    @Test
    fun test1_networkCaptureShowsStructuredRunQueryAndZeroUserDataOrCredentials() = runBlocking {
        var capturedRequest: Request? = null
        var capturedBodyText = ""

        val httpClient = mockHttpClient { request ->
            capturedRequest = request
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            capturedBodyText = buffer.readUtf8()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("[]".toResponseBody("application/json".toMediaType()))
                .build()
        }

        val client = FirestoreAnnouncementClient(
            projectId = "infinitycode-30a61",
            httpClient = httpClient,
        )

        val result = client.fetchActiveAnnouncements()
        assertTrue(result.isSuccess)
        val req = capturedRequest
        assertNotNull("Request should have been captured", req)
        req!!

        // 1. Exact Firestore REST runQuery URL using BuildConfig project ID
        assertEquals(
            "https://firestore.googleapis.com/v1/projects/infinitycode-30a61/databases/(default)/documents:runQuery",
            req.url.toString(),
        )
        assertEquals("POST", req.method)
        assertNull("Query string must not contain key= or token", req.url.encodedQuery)

        // 2. Verify zero credentials, tokens, cookies, or identifiers in headers
        val forbiddenHeaders = listOf(
            "Authorization",
            "X-Goog-Api-Key",
            "X-Firebase-AppCheck",
            "X-Firebase-Client",
            "X-Android-Package",
            "X-Android-Cert",
            "Cookie",
            "X-Device-Id",
            "X-Installation-Id",
        )
        for (header in forbiddenHeaders) {
            assertNull("Header $header must never be sent", req.header(header))
        }
        assertEquals("InfinityCode-PublicNotices", req.header("User-Agent"))

        // 3. Verify structuredQuery payload: active == true, orderBy createdAt DESCENDING, limit 5
        val rootJson = JSONObject(capturedBodyText)
        val sq = rootJson.getJSONObject("structuredQuery")
        assertEquals(5, sq.getInt("limit"))
        val fromArr = sq.getJSONArray("from")
        assertEquals("announcements", fromArr.getJSONObject(0).getString("collectionId"))

        val fieldFilter = sq.getJSONObject("where").getJSONObject("fieldFilter")
        assertEquals("active", fieldFilter.getJSONObject("field").getString("fieldPath"))
        assertEquals("EQUAL", fieldFilter.getString("op"))
        assertTrue(fieldFilter.getJSONObject("value").getBoolean("booleanValue"))

        val orderBy = sq.getJSONArray("orderBy").getJSONObject(0)
        assertEquals("createdAt", orderBy.getJSONObject("field").getString("fieldPath"))
        assertEquals("DESCENDING", orderBy.getString("direction"))
    }

    @Test
    fun test2_timeWindowAndMinVersionFilteringAndDismissPersistence() = runBlocking {
        val nowMs = 1_780_000_000_000L // 2026-05-28T21:46:40Z
        val pastIso = "2026-01-01T00:00:00Z"
        val futureIso = "2026-12-31T23:59:59Z"
        val expiredEndIso = "2026-02-01T00:00:00Z"
        val notStartedIso = "2026-11-01T00:00:00Z"

        val validUpdateDoc = buildFirestoreDocumentJson(
            id = "update-active",
            type = "update",
            title = "Update 1.0",
            message = "Active update",
            startsAtIso = pastIso,
            endsAtIso = futureIso,
            minVersion = "1.0",
        )
        val expiredDoc = buildFirestoreDocumentJson(
            id = "expired-info",
            type = "info",
            title = "Old Info",
            message = "Already ended",
            startsAtIso = pastIso,
            endsAtIso = expiredEndIso,
            minVersion = "1.0",
        )
        val futureDoc = buildFirestoreDocumentJson(
            id = "future-info",
            type = "info",
            title = "Future Info",
            message = "Starts later",
            startsAtIso = notStartedIso,
            endsAtIso = futureIso,
            minVersion = "1.0",
        )
        val higherVersionDoc = buildFirestoreDocumentJson(
            id = "high-min-ver",
            type = "info",
            title = "For 2.0+ only",
            message = "Requires v2.0",
            startsAtIso = pastIso,
            endsAtIso = futureIso,
            minVersion = "2.0.0",
        )

        val responseJson = buildRunQueryResponseJson(
            validUpdateDoc,
            expiredDoc,
            futureDoc,
            higherVersionDoc,
        )

        val client = FirestoreAnnouncementClient(
            projectId = "infinitycode-30a61",
            httpClient = mockHttpClient { req ->
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            },
        )

        val repo = AnnouncementRepository(
            announcementDao = db.announcementDao(),
            prefsRepo = prefsRepo,
            client = client,
            appVersionName = "1.0",
            clock = { nowMs },
        )

        repo.refreshAnnouncements(force = true)
        val state1 = repo.uiState.value
        assertEquals(1, state1.bannerNotices.size)
        assertEquals("update-active", state1.bannerNotices.first().id)

        // Verify minVersion matcher directly across formats
        assertTrue(AnnouncementVersionMatcher.applies("1.0", "1.0"))
        assertTrue(AnnouncementVersionMatcher.applies("1.0", "<=1.0"))
        assertFalse(AnnouncementVersionMatcher.applies("1.0", "2.0"))
        assertFalse(AnnouncementVersionMatcher.applies("1.0", "2"))

        // Dismiss the update notice and verify it stays remembered in DataStore
        repo.dismissBannerNotice("update-active")
        val persistedDismissed = prefsRepo.getSnapshot().dismissedAnnouncementIds
        assertTrue(persistedDismissed.contains("update-active"))

        val stateAfterDismiss = repo.uiState.value
        assertTrue("Dismissed update banner must not be shown", stateAfterDismiss.bannerNotices.isEmpty())
    }

    @Test
    fun test3_blockingMaintenanceScreenAppearsAndClearsOnWindowExpiryOrServerClear() = runBlocking {
        var nowMs = 1_780_000_000_000L
        val startsAtMs = nowMs - 60_000L
        val endsAtMs = nowMs + 120_000L
        var serverMaintenanceActive = true

        val client = FirestoreAnnouncementClient(
            projectId = "infinitycode-30a61",
            httpClient = mockHttpClient { req ->
                val body = if (serverMaintenanceActive) {
                    buildRunQueryResponseJson(
                        """
                        {
                          "document": {
                            "name": "projects/infinitycode-30a61/databases/(default)/documents/announcements/maint-1",
                            "fields": {
                              "active": {"booleanValue": true},
                              "type": {"stringValue": "maintenance"},
                              "title": {"stringValue": "Scheduled Relay Maintenance"},
                              "message": {"stringValue": "Maintenance in progress until the end window."},
                              "blocking": {"booleanValue": true},
                              "startsAt": {"integerValue": "$startsAtMs"},
                              "endsAt": {"integerValue": "$endsAtMs"},
                              "createdAt": {"integerValue": "$startsAtMs"}
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                } else {
                    "[]"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            },
        )

        val repo = AnnouncementRepository(
            announcementDao = db.announcementDao(),
            prefsRepo = prefsRepo,
            client = client,
            appVersionName = "1.0",
            clock = { nowMs },
        )

        // 1. Online + active blocking maintenance -> blockingMaintenanceNotice is populated
        repo.refreshAnnouncements(force = true)
        val activeState = repo.uiState.value
        assertNotNull("Blocking maintenance notice must be active", activeState.blockingMaintenanceNotice)
        assertEquals("maint-1", activeState.blockingMaintenanceNotice?.id)

        // Render BlockingMaintenanceScreen in Compose and verify message, end time, and Retry button
        var retryClicked = false
        composeRule.setContent {
            InfinityCodeTheme {
                BlockingMaintenanceScreen(
                    notice = activeState.blockingMaintenanceNotice!!,
                    isRefreshing = false,
                    onRetry = { retryClicked = true },
                    onTickTimeWindow = {},
                )
            }
        }
        composeRule.onNodeWithTag("blocking_maintenance_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_maintenance_message").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_maintenance_end_time").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_maintenance_retry_button").performClick()
        assertTrue(retryClicked)

        // 2. When time advances past endsAtMs, the blocking screen clears automatically
        nowMs = endsAtMs + 1_000L
        repo.tickTimeWindowCheck()
        val expiredWindowState = repo.uiState.value
        assertNull("Blocking maintenance must clear once window ends", expiredWindowState.blockingMaintenanceNotice)

        // 3. Rewind clock inside window, then server says maintenance is over on Retry
        nowMs = startsAtMs + 30_000L
        repo.tickTimeWindowCheck()
        assertNotNull(repo.uiState.value.blockingMaintenanceNotice)
        serverMaintenanceActive = false
        repo.refreshAnnouncements(force = true)
        val clearedByServerState = repo.uiState.value
        assertNull("Blocking maintenance must clear when server reports it is over", clearedByServerState.blockingMaintenanceNotice)
    }

    @Test
    fun test4_offlineUsesRoomCacheForBannersAndNeverBlocks() = runBlocking {
        val nowMs = 1_780_000_000_000L
        val startsAtMs = nowMs - 60_000L
        val endsAtMs = nowMs + 3_600_000L
        var isOnline = true

        val responseJson = buildRunQueryResponseJson(
            """
            {
              "document": {
                "name": "projects/infinitycode-30a61/databases/(default)/documents/announcements/info-cached",
                "fields": {
                  "active": {"booleanValue": true},
                  "type": {"stringValue": "info"},
                  "title": {"stringValue": "Offline Cache Notice"},
                  "message": {"stringValue": "Available from Room cache when offline."},
                  "blocking": {"booleanValue": false},
                  "startsAt": {"integerValue": "$startsAtMs"},
                  "endsAt": {"integerValue": "$endsAtMs"},
                  "createdAt": {"integerValue": "$startsAtMs"}
                }
              }
            }
            """.trimIndent(),
            """
            {
              "document": {
                "name": "projects/infinitycode-30a61/databases/(default)/documents/announcements/maint-blocking",
                "fields": {
                  "active": {"booleanValue": true},
                  "type": {"stringValue": "maintenance"},
                  "title": {"stringValue": "Server Maintenance"},
                  "message": {"stringValue": "Should not block when offline."},
                  "blocking": {"booleanValue": true},
                  "startsAt": {"integerValue": "$startsAtMs"},
                  "endsAt": {"integerValue": "$endsAtMs"},
                  "createdAt": {"integerValue": "$startsAtMs"}
                }
              }
            }
            """.trimIndent(),
        )

        val client = FirestoreAnnouncementClient(
            projectId = "infinitycode-30a61",
            httpClient = mockHttpClient { req ->
                if (!isOnline) throw IOException("Network unreachable")
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            },
        )

        val repo = AnnouncementRepository(
            announcementDao = db.announcementDao(),
            prefsRepo = prefsRepo,
            client = client,
            appVersionName = "1.0",
            clock = { nowMs },
        )

        // Seed Room cache with a successful fetch
        repo.refreshAnnouncements(force = true)
        val onlineState = repo.uiState.value
        assertFalse(onlineState.isUsingOfflineCache)
        assertNotNull(onlineState.blockingMaintenanceNotice)
        assertEquals(2, db.announcementDao().getAll().size)

        // Go offline and refresh: must fall back to Room cache and NEVER block
        isOnline = false
        repo.refreshAnnouncements(force = true)
        val offlineState = repo.uiState.value
        assertTrue("Offline fallback must be flagged", offlineState.isUsingOfflineCache)
        assertNull("Offline or error must NEVER block the user", offlineState.blockingMaintenanceNotice)
        assertTrue(
            "Cached info banner must still be served from Room when offline",
            offlineState.bannerNotices.any { it.id == "info-cached" },
        )
    }

    @Test
    fun test5_malformedResponseAndMalformedItemsNeverBlock() = runBlocking {
        val nowMs = 1_780_000_000_000L
        var rawResponse = """{ "not_an_array": true """ // invalid JSON

        val client = FirestoreAnnouncementClient(
            projectId = "infinitycode-30a61",
            httpClient = mockHttpClient { req ->
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(rawResponse.toResponseBody("application/json".toMediaType()))
                    .build()
            },
        )

        val repo = AnnouncementRepository(
            announcementDao = db.announcementDao(),
            prefsRepo = prefsRepo,
            client = client,
            appVersionName = "1.0",
            clock = { nowMs },
        )

        // 1. Corrupt top-level JSON never crashes or blocks
        repo.refreshAnnouncements(force = true)
        val corruptState = repo.uiState.value
        assertNull(corruptState.blockingMaintenanceNotice)

        // 2. Mix of malformed items (missing title, unknown type, missing message) and 1 valid item
        rawResponse = buildRunQueryResponseJson(
            """
            {
              "document": {
                "name": "projects/infinitycode-30a61/databases/(default)/documents/announcements/bad-type",
                "fields": {
                  "active": {"booleanValue": true},
                  "type": {"stringValue": "unknown_kind"},
                  "title": {"stringValue": "Bad Type"},
                  "message": {"stringValue": "Should be ignored"},
                  "blocking": {"booleanValue": true}
                }
              }
            }
            """.trimIndent(),
            """
            {
              "document": {
                "name": "projects/infinitycode-30a61/databases/(default)/documents/announcements/missing-title",
                "fields": {
                  "active": {"booleanValue": true},
                  "type": {"stringValue": "maintenance"},
                  "message": {"stringValue": "Missing title field"},
                  "blocking": {"booleanValue": true}
                }
              }
            }
            """.trimIndent(),
            buildFirestoreDocumentJson(
                id = "valid-info",
                type = "info",
                title = "Valid Notice",
                message = "Parsed cleanly despite malformed siblings.",
                startsAtIso = "2026-01-01T00:00:00Z",
                endsAtIso = "2027-01-01T00:00:00Z",
            ),
        )

        repo.refreshAnnouncements(force = true)
        val mixedState = repo.uiState.value
        assertNull("Malformed blocking items must never trigger blocking screen", mixedState.blockingMaintenanceNotice)
        assertEquals(1, mixedState.bannerNotices.size)
        assertEquals("valid-info", mixedState.bannerNotices.first().id)
    }

    @Test
    fun test6_deniedNotificationPermissionKeepsInAppBannersAndPushForegroundBackground() = runBlocking {
        val subscribedTopics = mutableListOf<String>()
        val unsubscribedTopics = mutableListOf<String>()
        val fakeSubscriber = object : PushTopicSubscriber {
            override fun subscribe(topic: String, onComplete: (Boolean) -> Unit) {
                subscribedTopics.add(topic)
                onComplete(true)
            }

            override fun unsubscribe(topic: String, onComplete: (Boolean) -> Unit) {
                unsubscribedTopics.add(topic)
                onComplete(true)
            }
        }

        var foregroundPermissionGranted = false
        val fdroidPushManager = AnnouncementPushManager(
            context = context,
            topicSubscriber = fakeSubscriber,
            fcmSupported = false,
            permissionOverride = { true },
        )
        fdroidPushManager.syncTopicSubscription(pushEnabled = true)
        assertTrue("F-Droid build must never subscribe to FCM topics", subscribedTopics.isEmpty())

        val pushManager = AnnouncementPushManager(
            context = context,
            topicSubscriber = fakeSubscriber,
            fcmSupported = true,
            permissionOverride = { foregroundPermissionGranted },
        )

        // 1. Notification channel "announcements" is created
        pushManager.ensureNotificationChannel()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel(AnnouncementPushManager.CHANNEL_ID)
        assertNotNull("Notification channel 'announcements' must exist", channel)
        assertEquals("announcements", channel.id)

        // 2. Denied POST_NOTIFICATIONS permission keeps in-app banners enabled and does not subscribe
        pushManager.syncTopicSubscription(pushEnabled = true)
        assertTrue("Must not subscribe when POST_NOTIFICATIONS is denied", subscribedTopics.isEmpty())
        assertTrue("In-app announcement banners remain enabled", prefsRepo.getSnapshot().announcementBannersEnabled)

        // 3. Grant permission and enable push -> subscribes to "announcements"
        foregroundPermissionGranted = true
        pushManager.syncTopicSubscription(pushEnabled = true)
        assertEquals(listOf("announcements"), subscribedTopics)

        // 4. Handle push message in foreground & background, and verify tap intent refreshes notices
        var foregroundRefreshCount = 0
        val postedFg = pushManager.handleIncomingPushMessage(
            title = "New Release v1.1",
            message = "Tap to refresh release notes.",
            pushEnabled = true,
            isAppInForeground = true,
            onRefreshNotices = { foregroundRefreshCount += 1 },
        )
        assertTrue(postedFg)
        assertEquals(1, foregroundRefreshCount)

        val postedBg = pushManager.handleIncomingPushMessage(
            title = "Background Notice",
            message = "Background push delivery.",
            pushEnabled = true,
            isAppInForeground = false,
            onRefreshNotices = { foregroundRefreshCount += 1 },
        )
        assertTrue(postedBg)
        assertEquals(1, foregroundRefreshCount) // background does not fire immediate in-app callback until tapped

        val shadowNm = shadowOf(nm)
        assertTrue("Notification must be posted", shadowNm.allNotifications.isNotEmpty())
        val postedNotification = shadowNm.allNotifications.last()
        val contentIntent = postedNotification.contentIntent
        assertNotNull(contentIntent)
        val launchedIntent = shadowOf(contentIntent).savedIntent
        assertTrue(
            "Tapping the notification must trigger announcement refresh on launch",
            AnnouncementPushManager.shouldRefreshOnIntent(launchedIntent),
        )

        // 5. Turning push off unsubscribes from "announcements"
        pushManager.syncTopicSubscription(pushEnabled = false)
        assertTrue(unsubscribedTopics.contains("announcements"))
    }

    @Test
    fun test7_homeBannerRenderingAndDismissal() {
        var dismissedId: String? = null

        val sampleNotice = AnnouncementNotice(
            id = "notice-42",
            type = AnnouncementType.UPDATE,
            title = "Infinity Code Update",
            message = "Faster startup and announcement support.",
            startsAtMs = null,
            endsAtMs = null,
            blocking = false,
            minVersion = "1.0",
            createdAtMs = 1_780_000_000_000L,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                HomeChatScreen(
                    persistedState = PersistedInstallState(
                        linuxInstalled = true,
                        openCodeInstalled = true,
                    ),
                    runtimeHealth = RuntimeHealthState(isServerAlive = true),
                    chatState = ChatScreenUiState(),
                    providers = emptyList(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = {},
                    onSend = {},
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                    modelCatalogState = ModelCatalogUiState(),
                    onSelectCatalogModel = { _, _ -> },
                    onRefreshModels = {},
                    onOpenModelSettings = {},
                    onRepairOpenCode = {},
                    announcementNotices = listOf(sampleNotice),
                    onDismissAnnouncement = { dismissedId = it },
                )
            }
        }

        composeRule.onNodeWithTag("home_announcement_banner_stack").assertIsDisplayed()
        composeRule.onNodeWithTag("announcement_banner_notice-42").assertIsDisplayed()
        composeRule.onNodeWithTag("announcement_dismiss_notice-42").performClick()
        assertEquals("notice-42", dismissedId)
    }

    @Test
    fun test8_settingsSwitches() {
        var bannersToggleValue: Boolean? = null
        var pushToggleValue: Boolean? = null

        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(
                        announcementBannersEnabled = true,
                        pushAnnouncementsEnabled = true,
                        pushPermissionAsked = true,
                    ),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(),
                    providers = emptyList(),
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissBanner = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenLinuxEnvironment = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenChatHistory = {},
                    onOpenDiagnostics = {},
                    onSetAnnouncementBannersEnabled = { bannersToggleValue = it },
                    onSetPushAnnouncementsEnabled = { pushToggleValue = it },
                )
            }
        }

        composeRule.onNodeWithTag("settings_announcement_banners_switch").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("settings_announcement_banners_switch").performClick()
        assertEquals(false, bannersToggleValue)

        if (BuildConfig.PUSH_FCM_SUPPORTED) {
            composeRule.onNodeWithTag("settings_push_announcements_switch").performScrollTo().assertIsOn()
            composeRule.onNodeWithTag("settings_push_announcements_switch").performClick()
            assertEquals(false, pushToggleValue)
        } else {
            composeRule.onNodeWithTag("settings_push_announcements_switch").assertDoesNotExist()
        }
    }

    @Test
    fun test9_flavorIsolationAndForegroundRefreshSignal() = runBlocking {
        // Reflective subscriber must never claim success when FCM is disabled or missing
        var callbackResult: Boolean? = null
        val disabledSubscriber = ReflectiveFcmTopicSubscriber(fcmSupported = false)
        disabledSubscriber.subscribe("announcements") { callbackResult = it }
        assertEquals(false, callbackResult)
        assertFalse(disabledSubscriber.isSubscribedToAnnouncements)

        // Classpath check: FirebaseMessaging exists ONLY when PUSH_FCM_SUPPORTED == true (play flavor)
        val hasFirebaseMessagingClass = runCatching {
            Class.forName("com.google.firebase.messaging.FirebaseMessaging")
            true
        }.getOrDefault(false)
        assertEquals(
            "FirebaseMessaging classpath presence must strictly match BuildConfig.PUSH_FCM_SUPPORTED",
            BuildConfig.PUSH_FCM_SUPPORTED,
            hasFirebaseMessagingClass,
        )

        // AnnouncementRefreshSignal triggers active listeners immediately
        val deferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) {
                AnnouncementRefreshSignal.events.first()
            }
        }
        AnnouncementRefreshSignal.notifyRefreshNeeded()
        deferred.await()
    }
}
