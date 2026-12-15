package com.infinitycode.announcements

import com.infinitycode.BuildConfig
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.AnnouncementDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coordinates fetching public announcements from Firestore REST, caching the last good result in
 * Room (`cached_announcements`), evaluating time windows and `minVersion`, remembering dismissed
 * notice IDs in DataStore, and enforcing the fail-open guarantee:
 * - Never blocks the user when offline, when the server is down/returns an error, or when data is invalid.
 */
class AnnouncementRepository(
    private val announcementDao: AnnouncementDao,
    private val prefsRepo: InstallPreferencesRepository,
    private val client: FirestoreAnnouncementClient = FirestoreAnnouncementClient(),
    private val appVersionName: String = BuildConfig.VERSION_NAME,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /** Periodic background refresh interval: every 4 hours while the app is open. */
        const val REFRESH_INTERVAL_MS: Long = 4L * 60L * 60L * 1000L
    }

    private val refreshMutex = Mutex()
    private var latestNotices: List<AnnouncementNotice> = emptyList()
    private var lastFetchSucceeded: Boolean = false
    private var isUsingOfflineCache: Boolean = false
    private var lastRefreshedAtMs: Long = 0L
    private var lastHttpStatus: Int? = null
    private var lastErrorSummary: String? = null
    private var isOnline: Boolean = true
    private var bannersEnabled: Boolean = true
    private var dismissedIds: Set<String> = emptySet()

    private val _uiState = MutableStateFlow(AnnouncementUiState())
    val uiState: StateFlow<AnnouncementUiState> = _uiState.asStateFlow()

    fun bindPreferences(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            loadFromRoomCacheInternal()
            recomputeUiState()
        }
        scope.launch {
            prefsRepo.stateFlow.collect { state ->
                bannersEnabled = state.announcementBannersEnabled
                dismissedIds = state.dismissedAnnouncementIds
                recomputeUiState()
            }
        }
    }

    suspend fun loadCachedNotices(): List<AnnouncementNotice> = withContext(Dispatchers.IO) {
        loadFromRoomCacheInternal()
    }

    private suspend fun loadFromRoomCacheInternal(): List<AnnouncementNotice> {
        val entities = runCatching { announcementDao.getAll() }.getOrDefault(emptyList())
        val notices = entities.mapNotNull { AnnouncementNotice.fromCachedEntity(it) }
        if (latestNotices.isEmpty() && notices.isNotEmpty()) {
            latestNotices = notices
            isUsingOfflineCache = true
        }
        return notices
    }

    fun setOnlineState(online: Boolean) {
        if (isOnline != online) {
            isOnline = online
            recomputeUiState()
        }
    }

    /**
     * Evaluates time windows at the current clock reading so an active blocking maintenance screen
     * automatically clears the instant `now >= endsAtMs`.
     */
    fun tickTimeWindowCheck() {
        recomputeUiState()
    }

    suspend fun dismissBannerNotice(noticeId: String) {
        prefsRepo.dismissAnnouncement(noticeId)
        dismissedIds = dismissedIds + noticeId.trim()
        recomputeUiState()
    }

    suspend fun setAnnouncementBannersEnabled(enabled: Boolean) {
        prefsRepo.setAnnouncementBannersEnabled(enabled)
        bannersEnabled = enabled
        recomputeUiState()
    }

    suspend fun refreshAnnouncements(force: Boolean = false): FirestoreAnnouncementFetchResult =
        refreshMutex.withLock {
            val now = clock()
            if (!force && lastRefreshedAtMs > 0L && (now - lastRefreshedAtMs) < REFRESH_INTERVAL_MS && lastFetchSucceeded) {
                recomputeUiState()
                return FirestoreAnnouncementFetchResult(
                    isSuccess = true,
                    notices = latestNotices,
                    httpCode = lastHttpStatus,
                )
            }

            _uiState.update { it.copy(isRefreshing = true) }

            if (!isOnline) {
                val cached = withContext(Dispatchers.IO) {
                    runCatching { announcementDao.getAll() }
                        .getOrDefault(emptyList())
                        .mapNotNull { AnnouncementNotice.fromCachedEntity(it) }
                }
                latestNotices = cached
                lastFetchSucceeded = false
                isUsingOfflineCache = true
                lastErrorSummary = "Offline — using cached announcements"
                recomputeUiState(isRefreshing = false)
                return FirestoreAnnouncementFetchResult(
                    isSuccess = false,
                    notices = cached,
                    errorSummary = lastErrorSummary,
                )
            }

            val result = client.fetchActiveAnnouncements()
            val fetchedAt = clock()
            if (result.isSuccess) {
                latestNotices = result.notices
                lastFetchSucceeded = true
                isUsingOfflineCache = false
                lastRefreshedAtMs = fetchedAt
                lastHttpStatus = result.httpCode
                lastErrorSummary = null
                withContext(Dispatchers.IO) {
                    runCatching {
                        announcementDao.replaceAll(result.notices.map { it.toCachedEntity(fetchedAt) })
                    }
                }
            } else {
                // Fail open: never block on error, and fall back to last good Room cache.
                val cached = withContext(Dispatchers.IO) {
                    runCatching { announcementDao.getAll() }
                        .getOrDefault(emptyList())
                        .mapNotNull { AnnouncementNotice.fromCachedEntity(it) }
                }
                latestNotices = cached
                lastFetchSucceeded = false
                isUsingOfflineCache = true
                lastHttpStatus = result.httpCode
                lastErrorSummary = result.errorSummary
            }

            recomputeUiState(isRefreshing = false)
            return result
        }

    fun recomputeUiState(isRefreshing: Boolean = _uiState.value.isRefreshing) {
        val now = clock()
        val applicable = latestNotices.filter { notice ->
            notice.isApplicableNow(nowMs = now, appVersionName = appVersionName)
        }

        // CRITICAL RULE: "Offline or error: never block."
        // A blocking maintenance notice ONLY blocks when the device is online AND the latest server
        // fetch succeeded AND the current time is inside [startsAtMs, endsAtMs).
        val blockingMaintenance = if (isOnline && lastFetchSucceeded) {
            applicable.firstOrNull { it.type == AnnouncementType.MAINTENANCE && it.blocking }
        } else {
            null
        }

        val banners = if (!bannersEnabled) {
            emptyList()
        } else {
            applicable.filter { notice ->
                val isDismissed = notice.id in dismissedIds
                val isCurrentlyBlockingScreen = blockingMaintenance?.id == notice.id
                val isDismissibleType = notice.type == AnnouncementType.UPDATE || notice.type == AnnouncementType.INFO
                (!isDismissibleType || !isDismissed) && !isCurrentlyBlockingScreen
            }
        }

        _uiState.value = AnnouncementUiState(
            bannerNotices = banners,
            blockingMaintenanceNotice = blockingMaintenance,
            isRefreshing = isRefreshing,
            isUsingOfflineCache = isUsingOfflineCache,
            lastFetchSucceeded = lastFetchSucceeded,
            lastRefreshedAtMs = lastRefreshedAtMs,
            lastHttpStatus = lastHttpStatus,
            lastErrorSummary = lastErrorSummary,
        )
    }
}
