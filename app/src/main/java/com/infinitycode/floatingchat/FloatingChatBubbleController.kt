package com.infinitycode.floatingchat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.infinitycode.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FloatingChatBubbleUiState(
    val isEnabled: Boolean = false,
    val isBubbleVisible: Boolean = false,
    val isExpanded: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val permissionDenied: Boolean = false,
    val permissionDeniedExplanation: String? = null,
    val dismissedByUser: Boolean = false,
    val isDarkTheme: Boolean = true,
    val bubbleX: Int = 24,
    val bubbleY: Int = 240,
) {
    /** Hides the Settings toggle when overlay permission was explicitly denied. */
    val shouldShowToggle: Boolean
        get() = !permissionDenied || hasOverlayPermission
}

/**
 * Event-driven, battery-friendly controller for the chat-heads style Floating Chat Bubble.
 *
 * Design & Battery Guarantees:
 * - State is strictly in-memory: never persisted across force-stop or process death.
 * - Zero background polling or timer loops: visibility reacts strictly to `ActivityLifecycleCallbacks`,
 *   active chat state changes in [FloatingChatBridge], and user gestures.
 * - Uses `WindowManager` `TYPE_APPLICATION_OVERLAY` (API 26+) / `TYPE_PHONE` (API 24-25) when
 *   `Settings.canDrawOverlays` is granted.
 * - Automatically hides when returning to the app, when the chat ends, or when dismissed via
 *   screen-edge / "Remove" target drag.
 */
object FloatingChatBubbleController {

    const val EXTRA_EXPAND_FROM_BUBBLE = "extra_expand_from_floating_bubble"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(FloatingChatBubbleUiState())
    val uiState: StateFlow<FloatingChatBubbleUiState> = _uiState.asStateFlow()

    private var lifecycleObserverJob: Job? = null
    private var snapshotRenderJob: Job? = null
    private var overlayHost: OverlayHostContract? = null

    /** Test seam for Robolectric permission simulation. */
    @Volatile
    internal var permissionCheckOverride: ((Context) -> Boolean)? = null

    /** Test seam to intercept WindowManager attachment in Robolectric JVM tests. */
    @Volatile
    internal var overlayHostFactoryOverride: ((Context) -> OverlayHostContract)? = null

    internal interface OverlayHostContract {
        fun showBubble(posX: Int, posY: Int, expanded: Boolean, snapshot: FloatingChatSnapshot): Boolean
        fun update(expanded: Boolean, snapshot: FloatingChatSnapshot, posX: Int, posY: Int)
        fun setDarkTheme(isDark: Boolean) {}
        fun hide()
    }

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

    fun bind(context: Context) {
        val appContext = context.applicationContext
        if (lifecycleObserverJob != null) return

        lifecycleObserverJob = scope.launch {
            combine(
                _uiState.map { Triple(it.isEnabled, it.dismissedByUser, it.isExpanded) }.distinctUntilChanged(),
                FloatingChatBridge.isAppInForeground,
                FloatingChatBridge.snapshot.map { it.hasActiveChat }.distinctUntilChanged(),
            ) { (enabled, dismissed, _), inForeground, hasActiveChat ->
                Triple(enabled, dismissed, inForeground to hasActiveChat)
            }.collect { (enabled, dismissed, appState) ->
                val (inForeground, hasActiveChat) = appState
                if (inForeground && dismissed) {
                    // Reset per-background dismissal once user returns to the app.
                    _uiState.update { it.copy(dismissedByUser = false) }
                }
                if (!hasActiveChat) {
                    // Chat ended / cleared: bubble must never linger.
                    hideOverlayInternal()
                    if (_uiState.value.isExpanded) {
                        _uiState.update { it.copy(isExpanded = false) }
                    }
                    return@collect
                }
                val shouldShow = enabled && !inForeground && !dismissed && hasActiveChat
                if (shouldShow) {
                    showOverlayInternal(appContext)
                } else {
                    hideOverlayInternal()
                }
            }
        }

        // Only push updated message/streaming UI into the overlay when the overlay is actually visible.
        snapshotRenderJob = scope.launch {
            combine(
                _uiState.map { Triple(it.isBubbleVisible, it.isExpanded, it.bubbleX to it.bubbleY) }.distinctUntilChanged(),
                FloatingChatBridge.snapshot,
            ) { (visible, expanded, pos), snapshot ->
                Triple(visible, expanded to pos, snapshot)
            }.collect { (visible, expandedAndPos, snapshot) ->
                if (!visible) return@collect
                val (expanded, pos) = expandedAndPos
                overlayHost?.update(
                    expanded = expanded,
                    snapshot = snapshot,
                    posX = pos.first,
                    posY = pos.second,
                )
            }
        }
    }

    fun refreshPermissionState(context: Context): Boolean {
        val granted = hasOverlayPermission(context)
        _uiState.update { state ->
            state.copy(
                hasOverlayPermission = granted,
                permissionDenied = if (granted) false else state.permissionDenied,
                permissionDeniedExplanation = if (granted) null else state.permissionDeniedExplanation,
                isEnabled = if (!granted) false else state.isEnabled,
            )
        }
        if (!granted) {
            hideOverlayInternal()
        }
        return granted
    }

    fun enable(context: Context): Boolean {
        val appContext = context.applicationContext
        bind(appContext)
        if (!hasOverlayPermission(appContext)) {
            recordPermissionDenied()
            return false
        }
        _uiState.update {
            it.copy(
                isEnabled = true,
                hasOverlayPermission = true,
                permissionDenied = false,
                permissionDeniedExplanation = null,
                dismissedByUser = false,
            )
        }
        return true
    }

    fun disable() {
        hideOverlayInternal()
        _uiState.update {
            it.copy(
                isEnabled = false,
                isBubbleVisible = false,
                isExpanded = false,
                dismissedByUser = false,
            )
        }
    }

    fun recordPermissionDenied() {
        hideOverlayInternal()
        _uiState.update {
            it.copy(
                isEnabled = false,
                isBubbleVisible = false,
                isExpanded = false,
                hasOverlayPermission = false,
                permissionDenied = true,
                permissionDeniedExplanation = "Overlay permission (\"Display over other apps\") was denied, so the Floating chat bubble toggle is hidden. Grant it in Android Settings if you want to enable floating chat heads later.",
            )
        }
    }

    fun setExpanded(expanded: Boolean) {
        val st = _uiState.value
        if (!st.isBubbleVisible && expanded) return
        _uiState.update { it.copy(isExpanded = expanded) }
        if (st.isBubbleVisible) {
            overlayHost?.update(
                expanded = expanded,
                snapshot = FloatingChatBridge.snapshot.value,
                posX = st.bubbleX,
                posY = st.bubbleY,
            )
        }
    }

    fun updateBubblePosition(x: Int, y: Int) {
        _uiState.update { it.copy(bubbleX = x, bubbleY = y) }
    }

    fun setDarkTheme(isDark: Boolean) {
        if (_uiState.value.isDarkTheme == isDark) return
        _uiState.update { it.copy(isDarkTheme = isDark) }
        overlayHost?.setDarkTheme(isDark)
    }

    /** Dismisses the floating bubble when dragged to a screen edge, dropped on Remove, or closed. */
    fun dismissBubble() {
        hideOverlayInternal()
        _uiState.update {
            it.copy(
                isBubbleVisible = false,
                isExpanded = false,
                dismissedByUser = true,
            )
        }
    }

    /** Expands back into the full MainActivity and hides the floating overlay. */
    fun expandToFullApp(context: Context) {
        val appContext = context.applicationContext
        hideOverlayInternal()
        _uiState.update { it.copy(isBubbleVisible = false, isExpanded = false) }
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(EXTRA_EXPAND_FROM_BUBBLE, true)
        }
        runCatching { appContext.startActivity(intent) }
    }

    /** Called when user removes the app from recents or process shuts down. */
    fun onForceStoppedOrTaskRemoved() {
        hideOverlayInternal()
        _uiState.update {
            it.copy(
                isEnabled = false,
                isBubbleVisible = false,
                isExpanded = false,
                dismissedByUser = false,
            )
        }
    }

    private fun showOverlayInternal(appContext: Context) {
        if (!hasOverlayPermission(appContext)) {
            recordPermissionDenied()
            return
        }
        val st = _uiState.value
        if (st.isBubbleVisible && overlayHost != null) return

        val host: OverlayHostContract = overlayHostFactoryOverride?.invoke(appContext)
            ?: FloatingChatBubbleOverlay(
                context = appContext,
                initialDarkTheme = st.isDarkTheme,
                onBubblePositionChanged = { x, y -> updateBubblePosition(x, y) },
                onToggleExpanded = { expand -> setExpanded(expand) },
                onExpandToFullApp = { expandToFullApp(appContext) },
                onDismissBubble = { dismissBubble() },
                onSendMessage = { prompt -> FloatingChatBridge.sendMessage(prompt) },
                onStopStreaming = { FloatingChatBridge.stopStreaming() },
            )
        val shown = host.showBubble(
            posX = st.bubbleX,
            posY = st.bubbleY,
            expanded = st.isExpanded,
            snapshot = FloatingChatBridge.snapshot.value,
        )
        if (shown) {
            overlayHost = host
            _uiState.update { it.copy(isBubbleVisible = true, hasOverlayPermission = true) }
        } else {
            host.hide()
            overlayHost = null
            recordPermissionDenied()
        }
    }

    private fun hideOverlayInternal() {
        overlayHost?.hide()
        overlayHost = null
        if (_uiState.value.isBubbleVisible) {
            _uiState.update { it.copy(isBubbleVisible = false, isExpanded = false) }
        }
    }

    internal fun resetForTest() {
        lifecycleObserverJob?.cancel()
        lifecycleObserverJob = null
        snapshotRenderJob?.cancel()
        snapshotRenderJob = null
        hideOverlayInternal()
        permissionCheckOverride = null
        overlayHostFactoryOverride = null
        _uiState.value = FloatingChatBubbleUiState()
    }
}
