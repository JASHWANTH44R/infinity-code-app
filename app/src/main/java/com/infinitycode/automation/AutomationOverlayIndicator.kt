package com.infinitycode.automation

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent, impossible-to-miss visual indicator shown ONLY while automation is actively
 * executing actions (NOT merely when the Accessibility Service is enabled).
 *
 * Uses [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] directly from the bound
 * [AccessibilityService], requiring ZERO extra `SYSTEM_ALERT_WINDOW` permission.
 * Disappears within [AUTO_HIDE_DELAY_MS] (750 ms, strictly under 1 second) after the last action.
 */
class AutomationOverlayIndicator(
    private val service: AccessibilityService,
) {
    companion object {
        const val AUTO_HIDE_DELAY_MS: Long = 750L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var overlayRoot: FrameLayout? = null
    private var bannerTextView: TextView? = null
    private var activeActionCount: Int = 0

    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    private val hideRunnable = Runnable {
        if (activeActionCount <= 0) {
            removeOverlayOnMainThread()
        }
    }

    fun onActionStarted(label: String) {
        mainHandler.post {
            activeActionCount++
            mainHandler.removeCallbacks(hideRunnable)
            ensureOverlayAttachedOnMainThread(label)
        }
    }

    fun onActionFinished() {
        mainHandler.post {
            activeActionCount = (activeActionCount - 1).coerceAtLeast(0)
            if (activeActionCount == 0) {
                mainHandler.removeCallbacks(hideRunnable)
                mainHandler.postDelayed(hideRunnable, AUTO_HIDE_DELAY_MS)
            }
        }
    }

    fun hideImmediately() {
        mainHandler.post {
            activeActionCount = 0
            mainHandler.removeCallbacks(hideRunnable)
            removeOverlayOnMainThread()
        }
    }

    private fun ensureOverlayAttachedOnMainThread(actionLabel: String) {
        val wm = windowManager ?: return
        val existing = overlayRoot
        if (existing != null) {
            bannerTextView?.text = "Infinity Automation Active · $actionLabel"
            _isVisible.value = true
            return
        }

        runCatching {
            val dp = service.resources.displayMetrics.density
            val borderWidthPx = (4f * dp).toInt().coerceAtLeast(4)

            val root = FrameLayout(service).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(Color.TRANSPARENT)
                    setStroke(borderWidthPx, Color.parseColor("#FF5722"))
                }
            }

            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * dp
                setColor(Color.parseColor("#E6D84315"))
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), Color.WHITE)
            }

            val banner = TextView(service).apply {
                text = "Infinity Automation Active · $actionLabel"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = pillBg
                setPadding(
                    (14f * dp).toInt(),
                    (6f * dp).toInt(),
                    (14f * dp).toInt(),
                    (6f * dp).toInt(),
                )
            }

            val bannerParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply {
                topMargin = (36f * dp).toInt()
            }
            root.addView(banner, bannerParams)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            )

            wm.addView(root, params)
            overlayRoot = root
            bannerTextView = banner
            _isVisible.value = true
        }
    }

    private fun removeOverlayOnMainThread() {
        val wm = windowManager ?: return
        val root = overlayRoot ?: run {
            _isVisible.value = false
            return
        }
        runCatching { wm.removeViewImmediate(root) }
        overlayRoot = null
        bannerTextView = null
        _isVisible.value = false
    }
}
