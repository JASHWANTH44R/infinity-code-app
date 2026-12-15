package com.infinitycode.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.MemoryUsageSnapshot
import com.infinitycode.service.ProcessExitSummary
import com.infinitycode.service.StartupDiagnosticsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class FloatingDiagnosticsUiState(
    val isEnabled: Boolean = false,
    val isCollapsed: Boolean = false,
    val posX: Int = 24,
    val posY: Int = 180,
    val hasOverlayPermission: Boolean = false,
    val permissionDeniedMessage: String? = null,
    val lastMemorySample: MemoryUsageSnapshot? = null,
)

data class FloatingDiagnosticsSnapshot(
    val health: RuntimeHealthState,
    val startupElapsedSec: Long?,
    val memory: MemoryUsageSnapshot?,
    val http: HttpTrackerSnapshot,
    val lastExit: ProcessExitSummary?,
    val isCollapsed: Boolean,
)

/**
 * Process-local, in-memory controller for the toggleable Floating Diagnostics Overlay.
 *
 * Design guarantees:
 * - State is strictly in-memory (NEVER persisted across process death or device reboot).
 * - Never auto-starts on boot or app launch; user must explicitly toggle it on per session.
 * - Checks `Settings.canDrawOverlays` before attaching and gracefully stays disabled without
 *   crashing if permission is denied or revoked.
 * - Polls memory & live durations ONLY while visible; stops immediately when dismissed.
 */
object FloatingDiagnosticsController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(FloatingDiagnosticsUiState())
    val uiState: StateFlow<FloatingDiagnosticsUiState> = _uiState.asStateFlow()

    private var overlayViewHost: FloatingDiagnosticsOverlay? = null
    private var updateJob: Job? = null
    private var memoryPollJob: Job? = null

    /** Test seam so Robolectric/unit tests can simulate granted or denied overlay permission. */
    @Volatile
    internal var permissionCheckOverride: ((Context) -> Boolean)? = null

    /** Test seam so Robolectric/unit tests can intercept WindowManager attachment if needed. */
    @Volatile
    internal var overlayAttachOverride: ((Context, FloatingDiagnosticsUiState) -> Boolean)? = null

    fun hasOverlayPermission(context: Context): Boolean {
        permissionCheckOverride?.let { return it(context) }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        } else {
            true
        }
    }

    fun buildOverlayPermissionIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun refreshPermissionState(context: Context): Boolean {
        val granted = hasOverlayPermission(context)
        _uiState.update { state ->
            state.copy(
                hasOverlayPermission = granted,
                permissionDeniedMessage = if (granted) null else state.permissionDeniedMessage,
            )
        }
        if (!granted && _uiState.value.isEnabled) {
            dismiss()
        }
        return granted
    }

    fun recordPermissionDenied() {
        _uiState.update {
            it.copy(
                isEnabled = false,
                hasOverlayPermission = false,
                permissionDeniedMessage = "Overlay permission was not granted. The floating diagnostics overlay stays off; you can still view full diagnostics on this screen.",
            )
        }
    }

    fun clearPermissionMessage() {
        _uiState.update { it.copy(permissionDeniedMessage = null) }
    }

    /**
     * Attempts to enable and attach the floating overlay. Returns `true` if attached cleanly,
     * or `false` (without throwing) if permission is missing or WindowManager rejects attachment.
     */
    fun enable(context: Context): Boolean {
        val appContext = context.applicationContext
        val granted = hasOverlayPermission(appContext)
        if (!granted) {
            recordPermissionDenied()
            return false
        }

        val currentState = _uiState.value
        val attachOverride = overlayAttachOverride
        if (attachOverride != null) {
            val ok = runCatching { attachOverride(appContext, currentState) }.getOrDefault(false)
            if (ok) {
                _uiState.update {
                    it.copy(
                        isEnabled = true,
                        hasOverlayPermission = true,
                        permissionDeniedMessage = null,
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isEnabled = false,
                        permissionDeniedMessage = "Could not attach floating diagnostics overlay.",
                    )
                }
            }
            return ok
        }

        val host = overlayViewHost ?: FloatingDiagnosticsOverlay(
            context = appContext,
            onPositionChanged = { x, y -> updatePosition(x, y) },
            onToggleCollapsed = { toggleCollapsed() },
            onDismissRequested = { dismiss() },
        ).also { overlayViewHost = it }

        val attached = host.attach(
            posX = currentState.posX,
            posY = currentState.posY,
            collapsed = currentState.isCollapsed,
        )
        if (!attached) {
            overlayViewHost = null
            _uiState.update {
                it.copy(
                    isEnabled = false,
                    hasOverlayPermission = hasOverlayPermission(appContext),
                    permissionDeniedMessage = "Android blocked the floating overlay window. Verify \"Display over other apps\" is enabled for Infinity Code.",
                )
            }
            return false
        }

        _uiState.update {
            it.copy(
                isEnabled = true,
                hasOverlayPermission = true,
                permissionDeniedMessage = null,
            )
        }
        startLiveLoops(appContext)
        return true
    }

    fun dismiss() {
        updateJob?.cancel()
        updateJob = null
        memoryPollJob?.cancel()
        memoryPollJob = null
        overlayViewHost?.detach()
        overlayViewHost = null
        _uiState.update { it.copy(isEnabled = false) }
    }

    fun setCollapsed(collapsed: Boolean) {
        _uiState.update { it.copy(isCollapsed = collapsed) }
        val state = _uiState.value
        overlayViewHost?.setCollapsed(collapsed, state.posX, state.posY)
        renderCurrentSnapshot()
    }

    fun toggleCollapsed() {
        setCollapsed(!_uiState.value.isCollapsed)
    }

    fun updatePosition(x: Int, y: Int) {
        _uiState.update { it.copy(posX = x, posY = y) }
    }

    fun buildLiveSnapshot(nowMs: Long = System.currentTimeMillis()): FloatingDiagnosticsSnapshot {
        val health = EnvironmentCoordinator.runtimeHealthFlow.value
        val telemetry = StartupDiagnosticsStore.state.value
        val ui = _uiState.value
        val elapsedSec = if (
            (health.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
                health.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING) &&
            health.startupStartedAtMs > 0L
        ) {
            ((nowMs - health.startupStartedAtMs).coerceAtLeast(0L)) / 1000L
        } else {
            null
        }
        val mem = ui.lastMemorySample ?: telemetry.lastMemorySnapshot
        val exitInfo = telemetry.lastExitInfo?.takeIf {
            it.isAnr || it.isCrash || it.isLowMemoryKill || it.reasonCode > 0
        }
        return FloatingDiagnosticsSnapshot(
            health = health,
            startupElapsedSec = elapsedSec,
            memory = mem,
            http = OpenCodeHttpTracker.state.value,
            lastExit = exitInfo,
            isCollapsed = ui.isCollapsed,
        )
    }

    private fun startLiveLoops(appContext: Context) {
        updateJob?.cancel()
        memoryPollJob?.cancel()

        // Ensure we have last exit info loaded once if not yet recorded.
        if (StartupDiagnosticsStore.state.value.lastExitInfo == null) {
            scope.launch(Dispatchers.IO) {
                runCatching { StartupDiagnosticsStore.recordLastProcessExitInfo(appContext) }
            }
        }

        // Poll live process memory on IO dispatcher every 2.5 seconds ONLY while overlay is visible.
        memoryPollJob = scope.launch(Dispatchers.IO) {
            while (isActive && _uiState.value.isEnabled) {
                val sample = runCatching {
                    StartupDiagnosticsStore.capturePostStartupMemory(appContext)
                }.getOrNull()
                if (sample != null) {
                    _uiState.update { it.copy(lastMemorySample = sample) }
                }
                delay(2_500L)
            }
        }

        // Refresh rendered overlay text every 1 second ONLY while overlay is visible.
        updateJob = scope.launch(Dispatchers.Main.immediate) {
            while (isActive && _uiState.value.isEnabled) {
                if (!hasOverlayPermission(appContext)) {
                    dismiss()
                    break
                }
                renderCurrentSnapshot()
                delay(1_000L)
            }
        }
    }

    private fun renderCurrentSnapshot() {
        val host = overlayViewHost ?: return
        if (!_uiState.value.isEnabled) return
        host.render(buildLiveSnapshot())
    }

    /** Clears all in-memory session state (used in tests and simulates process restart). */
    fun resetForTest() {
        dismiss()
        permissionCheckOverride = null
        overlayAttachOverride = null
        _uiState.value = FloatingDiagnosticsUiState()
    }
}
