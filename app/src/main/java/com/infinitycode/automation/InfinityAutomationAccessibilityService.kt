package com.infinitycode.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ScreenshotCaptureResult(
    val success: Boolean,
    val base64: String? = null,
    val mimeType: String = "image/jpeg",
    val width: Int = 0,
    val height: Int = 0,
    val error: String? = null,
)

data class DriverActionResult(
    val success: Boolean,
    val message: String,
)

/**
 * Abstraction over [InfinityAutomationAccessibilityService] so unit/Robolectric tests can verify
 * every policy gate, element-ID staleness check, revocation path, and log entry deterministically.
 */
interface AutomationDriver {
    val isConnected: Boolean
    val supportsScreenshot: Boolean
    fun getForegroundPackage(): String?
    fun captureUiTree(): UiTreeSnapshot
    suspend fun captureScreenshot(
        format: String = "jpeg",
        maxWidth: Int = 1080,
        quality: Int = 75,
        cropBounds: RectCoords? = null,
    ): ScreenshotCaptureResult

    suspend fun performTap(x: Int, y: Int, nodeId: String? = null): DriverActionResult
    suspend fun performTypeText(text: String, nodeId: String? = null, x: Int? = null, y: Int? = null): DriverActionResult
    suspend fun performScroll(direction: String, nodeId: String? = null, x: Int? = null, y: Int? = null): DriverActionResult
    suspend fun performSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long): DriverActionResult
    fun launchApp(packageName: String): DriverActionResult
    fun performPressKey(key: String): DriverActionResult
    fun onActionIndicatorStart(label: String)
    fun onActionIndicatorEnd()
    fun hideIndicatorImmediately()
    fun launchConfirmationUi(request: ConfirmationRequest)
}

/**
 * System-bound Android AccessibilityService for `infinity_automation_mcp`.
 *
 * Declared with `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"` so ONLY
 * the Android OS can bind it after explicit user opt-in in Android Accessibility Settings.
 */
class InfinityAutomationAccessibilityService : AccessibilityService(), AutomationDriver {

    companion object {
        private val treeGenCounter = AtomicLong(0L)

        @Volatile
        private var activeInstance: InfinityAutomationAccessibilityService? = null

        private val _connectedFlow = MutableStateFlow(false)
        val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

        private val _foregroundPackageFlow = MutableStateFlow<String?>(null)
        val foregroundPackageFlow: StateFlow<String?> = _foregroundPackageFlow.asStateFlow()

        fun currentInstance(): InfinityAutomationAccessibilityService? = activeInstance

        /**
         * Polls Android's [Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES] to check whether the user
         * has enabled [InfinityAutomationAccessibilityService].
         */
        fun isServiceEnabledInSettings(context: Context): Boolean {
            val enabledValue = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            if (enabledValue.isBlank()) return false
            val expectedComponent = ComponentName(context, InfinityAutomationAccessibilityService::class.java)
            val expectedFlat = expectedComponent.flattenToString()
            val expectedShort = expectedComponent.flattenToShortString()
            return enabledValue.split(':').any { entry ->
                val trimmed = entry.trim()
                trimmed.equals(expectedFlat, ignoreCase = true) ||
                    trimmed.equals(expectedShort, ignoreCase = true)
            }
        }
    }

    private var overlayIndicator: AutomationOverlayIndicator? = null
    private val latestNodeBoundsById = LinkedHashMap<String, RectCoords>()
    @Volatile
    private var latestTreeGenerationId: Long = 0L

    override val isConnected: Boolean
        get() = activeInstance === this && _connectedFlow.value

    override val supportsScreenshot: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        overlayIndicator = AutomationOverlayIndicator(this)
        _connectedFlow.value = true
        updateForegroundPackageFromRoot()
        AutomationRuntimeBridge.attachDriver(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (pkg != null) {
                _foregroundPackageFlow.value = pkg
            }
        }
    }

    override fun onInterrupt() {
        handleServiceRevoked("Accessibility service interrupted by system.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        handleServiceRevoked("Accessibility service disabled by user.")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handleServiceRevoked("Accessibility service destroyed.")
        super.onDestroy()
    }

    private fun handleServiceRevoked(reason: String) {
        overlayIndicator?.hideImmediately()
        overlayIndicator = null
        latestNodeBoundsById.clear()
        latestTreeGenerationId = 0L
        _connectedFlow.value = false
        if (activeInstance === this) {
            activeInstance = null
        }
        AutomationRuntimeBridge.onAccessibilityServiceRevoked(reason)
    }

    private fun updateForegroundPackageFromRoot(): String? {
        val fromRoot = runCatching {
            rootInActiveWindow?.packageName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
        if (fromRoot != null) {
            _foregroundPackageFlow.value = fromRoot
            return fromRoot
        }
        return _foregroundPackageFlow.value
    }

    override fun getForegroundPackage(): String? = updateForegroundPackageFromRoot()

    override fun captureUiTree(): UiTreeSnapshot {
        val genId = treeGenCounter.incrementAndGet()
        val now = System.currentTimeMillis()
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val fgPkg = root?.packageName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: _foregroundPackageFlow.value
        if (fgPkg != null) {
            _foregroundPackageFlow.value = fgPkg
        }

        val collected = mutableListOf<UiTreeNode>()
        val boundsMap = LinkedHashMap<String, RectCoords>()
        var nextIndex = 1

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || collected.size >= 250) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val bounds = RectCoords(rect.left, rect.top, rect.right, rect.bottom)
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString().orEmpty()
            } else {
                ""
            }
            val viewId = node.viewIdResourceName.orEmpty()
            val cls = node.className?.toString().orEmpty()
            val pkg = node.packageName?.toString().orEmpty()
            val isRelevant = node.isClickable ||
                node.isEditable ||
                node.isScrollable ||
                node.isPassword ||
                text.isNotBlank() ||
                desc.isNotBlank() ||
                hint.isNotBlank()

            if (isRelevant && bounds.width > 0 && bounds.height > 0) {
                val shortId = "e$nextIndex"
                nextIndex++
                boundsMap[shortId] = bounds
                collected.add(
                    UiTreeNode(
                        id = shortId,
                        text = text,
                        contentDescription = desc,
                        hintText = hint,
                        className = cls,
                        viewIdResourceName = viewId,
                        packageName = pkg,
                        bounds = bounds,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        isPassword = node.isPassword,
                        inputType = node.inputType,
                        checked = node.isChecked,
                        enabled = node.isEnabled,
                        focused = node.isFocused,
                    )
                )
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull()
                if (child != null) {
                    traverse(child, depth + 1)
                }
            }
        }

        if (root != null) {
            traverse(root, 0)
        }

        synchronized(latestNodeBoundsById) {
            latestNodeBoundsById.clear()
            latestNodeBoundsById.putAll(boundsMap)
            latestTreeGenerationId = genId
        }

        return UiTreeSnapshot(
            generationId = genId,
            capturedAtMs = now,
            foregroundPackage = fgPkg,
            nodes = collected,
        )
    }

    override suspend fun captureScreenshot(
        format: String,
        maxWidth: Int,
        quality: Int,
        cropBounds: RectCoords?,
    ): ScreenshotCaptureResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenshotCaptureResult(
                success = false,
                error = "Screenshots via AccessibilityService require Android 11 (API 30) or higher.",
            )
        }

        val cappedMaxWidth = maxWidth.coerceIn(320, 1280)
        val cappedQuality = quality.coerceIn(30, 85)
        val isPng = format.equals("png", ignoreCase = true)

        val deferred = CompletableDeferred<ScreenshotCaptureResult>()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hwBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        val wrapped = runCatching {
                            Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                        }.getOrNull()
                        hwBuffer.close()
                        if (wrapped == null) {
                            deferred.complete(
                                ScreenshotCaptureResult(success = false, error = "Failed to decode screenshot buffer.")
                            )
                            return
                        }
                        val swBitmap = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                        wrapped.recycle()
                        if (swBitmap == null) {
                            deferred.complete(
                                ScreenshotCaptureResult(success = false, error = "Failed to convert screenshot bitmap.")
                            )
                            return
                        }
                        try {
                            val working = if (cropBounds != null && cropBounds.width > 0 && cropBounds.height > 0) {
                                val pad = 48
                                val left = (cropBounds.left - pad).coerceIn(0, swBitmap.width - 1)
                                val top = (cropBounds.top - pad).coerceIn(0, swBitmap.height - 1)
                                val right = (cropBounds.right + pad).coerceIn(left + 1, swBitmap.width)
                                val bottom = (cropBounds.bottom + pad).coerceIn(top + 1, swBitmap.height)
                                Bitmap.createBitmap(swBitmap, left, top, right - left, bottom - top)
                            } else {
                                swBitmap
                            }

                            val scaled = if (working.width > cappedMaxWidth) {
                                val ratio = cappedMaxWidth.toFloat() / working.width.toFloat()
                                val targetH = (working.height * ratio).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(working, cappedMaxWidth, targetH, true)
                            } else {
                                working
                            }

                            val out = ByteArrayOutputStream()
                            val compressFormat = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                            scaled.compress(compressFormat, cappedQuality, out)
                            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                            val w = scaled.width
                            val h = scaled.height
                            if (scaled !== working) scaled.recycle()
                            if (working !== swBitmap) working.recycle()
                            swBitmap.recycle()

                            deferred.complete(
                                ScreenshotCaptureResult(
                                    success = true,
                                    base64 = b64,
                                    mimeType = if (isPng) "image/png" else "image/jpeg",
                                    width = w,
                                    height = h,
                                )
                            )
                        } catch (t: Throwable) {
                            runCatching { swBitmap.recycle() }
                            deferred.complete(
                                ScreenshotCaptureResult(
                                    success = false,
                                    error = t.message ?: "Screenshot processing failed.",
                                )
                            )
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        deferred.complete(
                            ScreenshotCaptureResult(
                                success = false,
                                error = "takeScreenshot failed with Android errorCode=$errorCode (e.g. FLAG_SECURE or rate limit).",
                            )
                        )
                    }
                },
            )
        } catch (t: Throwable) {
            deferred.complete(
                ScreenshotCaptureResult(
                    success = false,
                    error = t.message ?: "Failed to request screenshot.",
                )
            )
        }

        return withTimeoutOrNull(5_000L) { deferred.await() }
            ?: ScreenshotCaptureResult(success = false, error = "Screenshot capture timed out.")
    }

    override suspend fun performTap(x: Int, y: Int, nodeId: String?): DriverActionResult {
        val clampedX = x.coerceAtLeast(0).toFloat()
        val clampedY = y.coerceAtLeast(0).toFloat()
        val path = Path().apply { moveTo(clampedX, clampedY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        return if (ok) {
            DriverActionResult(true, "Tapped (${x}, ${y})${nodeId?.let { " [$it]" } ?: ""}.")
        } else {
            DriverActionResult(false, "Tap gesture at (${x}, ${y}) was cancelled or failed.")
        }
    }

    override suspend fun performTypeText(
        text: String,
        nodeId: String?,
        x: Int?,
        y: Int?,
    ): DriverActionResult = withContext(Dispatchers.Main) {
        if (x != null && y != null) {
            performTap(x, y, nodeId)
        }
        val targetNode = findLiveEditableNode(x, y)
            ?: return@withContext DriverActionResult(
                false,
                "No editable or focused text field found on screen.",
            )
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val ok = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            DriverActionResult(true, "Entered text into target field (${text.length} chars).")
        } else {
            DriverActionResult(false, "Target view rejected ACTION_SET_TEXT.")
        }
    }

    private fun findLiveEditableNode(x: Int?, y: Int?): AccessibilityNodeInfo? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused

        if (x != null && y != null) {
            val match = findDeepestEditableAt(root, x, y)
            if (match != null) return match
        }
        return findFirstEditable(root, 0)
    }

    private fun findDeepestEditableAt(node: AccessibilityNodeInfo, x: Int, y: Int, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.contains(x, y)) return null
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val deeper = findDeepestEditableAt(c, x, y, depth + 1)
            if (deeper != null) return deeper
        }
        return if (node.isEditable) node else null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val found = findFirstEditable(c, depth + 1)
            if (found != null) return found
        }
        return null
    }

    override suspend fun performScroll(
        direction: String,
        nodeId: String?,
        x: Int?,
        y: Int?,
    ): DriverActionResult {
        val dm = resources.displayMetrics
        val cx = (x ?: (dm.widthPixels / 2)).coerceIn(40, (dm.widthPixels - 40).coerceAtLeast(41))
        val cy = (y ?: (dm.heightPixels / 2)).coerceIn(80, (dm.heightPixels - 80).coerceAtLeast(81))
        val dy = (dm.heightPixels * 0.30f).toInt().coerceAtLeast(150)
        val dx = (dm.widthPixels * 0.35f).toInt().coerceAtLeast(120)

        return when (direction.lowercase()) {
            "down" -> performSwipe(cx, (cy + dy / 2).coerceAtMost(dm.heightPixels - 20), cx, (cy - dy / 2).coerceAtLeast(20), 320L)
            "up" -> performSwipe(cx, (cy - dy / 2).coerceAtLeast(20), cx, (cy + dy / 2).coerceAtMost(dm.heightPixels - 20), 320L)
            "right" -> performSwipe((cx + dx / 2).coerceAtMost(dm.widthPixels - 20), cy, (cx - dx / 2).coerceAtLeast(20), cy, 300L)
            "left" -> performSwipe((cx - dx / 2).coerceAtLeast(20), cy, (cx + dx / 2).coerceAtMost(dm.widthPixels - 20), cy, 300L)
            else -> DriverActionResult(false, "Invalid scroll direction '$direction'. Use up, down, left, or right.")
        }
    }

    override suspend fun performSwipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long,
    ): DriverActionResult {
        val clampedDuration = durationMs.coerceIn(100L, 2_000L)
        val path = Path().apply {
            moveTo(startX.coerceAtLeast(0).toFloat(), startY.coerceAtLeast(0).toFloat())
            lineTo(endX.coerceAtLeast(0).toFloat(), endY.coerceAtLeast(0).toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        return if (ok) {
            DriverActionResult(true, "Swiped ($startX,$startY) -> ($endX,$endY) in ${clampedDuration}ms.")
        } else {
            DriverActionResult(false, "Swipe gesture was cancelled or failed.")
        }
    }

    override fun launchApp(packageName: String): DriverActionResult {
        val cleaned = packageName.trim()
        if (cleaned.isEmpty()) {
            return DriverActionResult(false, "package_name is required.")
        }
        val launchIntent = runCatching {
            packageManager.getLaunchIntentForPackage(cleaned)
        }.getOrNull() ?: return DriverActionResult(false, "No launchable app found for package '$cleaned'.")

        return runCatching {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            DriverActionResult(true, "Launched app '$cleaned'.")
        }.getOrElse { t ->
            DriverActionResult(false, "Failed to launch '$cleaned': ${t.message ?: t.javaClass.simpleName}")
        }
    }

    override fun performPressKey(key: String): DriverActionResult {
        val action = when (key.trim().lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return DriverActionResult(
                false,
                "Unsupported key '$key'. Allowed keys: back, home, recents, notifications, quick_settings.",
            )
        }
        val ok = performGlobalAction(action)
        return if (ok) {
            DriverActionResult(true, "Performed global key action '$key'.")
        } else {
            DriverActionResult(false, "Global key action '$key' returned false.")
        }
    }

    override fun onActionIndicatorStart(label: String) {
        overlayIndicator?.onActionStarted(label)
    }

    override fun onActionIndicatorEnd() {
        overlayIndicator?.onActionFinished()
    }

    override fun hideIndicatorImmediately() {
        overlayIndicator?.hideImmediately()
    }

    override fun launchConfirmationUi(request: ConfirmationRequest) {
        val intent = Intent(this, AutomationConfirmationActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AutomationConfirmationActivity.EXTRA_REQUEST_ID, request.requestId)
        }
        runCatching { startActivity(intent) }
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean {
        val result = CompletableDeferred<Boolean>()
        val dispatched = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        result.complete(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        result.complete(false)
                    }
                },
                null,
            )
        }.getOrDefault(false)
        if (!dispatched) return false
        return withTimeoutOrNull(4_000L) { result.await() } ?: false
    }
}
