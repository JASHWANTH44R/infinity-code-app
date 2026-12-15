package com.infinitycode.diagnostics

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.infinitycode.model.OpenCodeLifecyclePhase
import kotlin.math.abs

/**
 * Lightweight, non-blocking `WindowManager` overlay view for live Infinity Code diagnostics.
 *
 * - Uses `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` with `WRAP_CONTENT` so touches outside
 *   the floating pill/card pass directly through to underlying screens and apps.
 * - Draggable across the screen; reports `(x, y)` back to [FloatingDiagnosticsController].
 * - Collapsible to a small colored status dot (tap dot to expand).
 * - Dismissible via the close (`×`) button.
 */
internal class FloatingDiagnosticsOverlay(
    private val context: Context,
    private val onPositionChanged: (Int, Int) -> Unit,
    private val onToggleCollapsed: () -> Unit,
    private val onDismissRequested: () -> Unit,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var rootContainer: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var expandedCard: LinearLayout? = null
    private var collapsedDot: FrameLayout? = null

    private var statusDotView: View? = null
    private var collapsedInnerDot: View? = null
    private var titleText: TextView? = null
    private var memoryText: TextView? = null
    private var exitText: TextView? = null
    private var httpText: TextView? = null

    private var isAttached = false

    fun attach(posX: Int, posY: Int, collapsed: Boolean): Boolean {
        val wm = windowManager ?: return false
        if (isAttached) {
            setCollapsed(collapsed, posX, posY)
            return true
        }

        val container = buildRootView()
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX
            y = posY
        }

        return try {
            wm.addView(container, params)
            rootContainer = container
            layoutParams = params
            isAttached = true
            setCollapsed(collapsed, posX, posY)
            true
        } catch (_: Throwable) {
            rootContainer = null
            layoutParams = null
            isAttached = false
            false
        }
    }

    fun setCollapsed(collapsed: Boolean, posX: Int, posY: Int) {
        expandedCard?.visibility = if (collapsed) View.GONE else View.VISIBLE
        collapsedDot?.visibility = if (collapsed) View.VISIBLE else View.GONE
        val params = layoutParams ?: return
        val container = rootContainer ?: return
        params.x = posX
        params.y = posY
        if (isAttached) {
            runCatching { windowManager?.updateViewLayout(container, params) }
        }
    }

    fun render(snapshot: FloatingDiagnosticsSnapshot) {
        val phaseColor = phaseColor(snapshot.health.lifecyclePhase)
        statusDotView?.background = circleDrawable(phaseColor)
        collapsedInnerDot?.background = circleDrawable(phaseColor)

        val statusSuffix = when (snapshot.health.lifecyclePhase) {
            OpenCodeLifecyclePhase.STARTING,
            OpenCodeLifecyclePhase.RECOVERING,
            -> snapshot.startupElapsedSec?.let { " · ${it}s" }.orEmpty()
            OpenCodeLifecyclePhase.READY -> " · :${snapshot.health.port}"
            OpenCodeLifecyclePhase.FAILED -> " · err"
            OpenCodeLifecyclePhase.STOPPED -> ""
        }
        titleText?.text = "OpenCode: ${snapshot.health.lifecyclePhase.label}$statusSuffix"

        val mem = snapshot.memory
        memoryText?.text = if (mem != null) {
            "Mem: PSS ${mem.appTotalPssMb}MB · Heap ${mem.javaHeapUsedMb}/${mem.javaHeapMaxMb}MB · Free ${mem.availSystemMb}MB"
        } else {
            "Mem: sampling…"
        }

        val exit = snapshot.lastExit
        if (exit != null) {
            exitText?.visibility = View.VISIBLE
            exitText?.text = "Last exit: ${exit.reasonLabel}"
            exitText?.setTextColor(
                if (exit.isAnr || exit.isCrash || exit.isLowMemoryKill) {
                    Color.parseColor("#FF8A80")
                } else {
                    Color.parseColor("#CFD8DC")
                }
            )
        } else {
            exitText?.visibility = View.GONE
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        val lines = buildList {
            snapshot.http.inFlight.take(2).forEach { call ->
                val ms = call.liveDurationMs(nowElapsed)
                add("→ ${call.method} ${call.path} · ${ms}ms…")
            }
            snapshot.http.recent.take(3).forEach { call ->
                val statusPart = call.statusCode?.toString() ?: (call.errorKind ?: "err")
                val ms = call.durationMs ?: 0L
                add("${call.method} ${call.path} · $statusPart · ${ms}ms")
            }
        }
        httpText?.text = if (lines.isEmpty()) {
            "HTTP: idle (no OpenCode calls)"
        } else {
            lines.joinToString("\n")
        }
    }

    fun detach() {
        val container = rootContainer
        if (isAttached && container != null) {
            runCatching { windowManager?.removeViewImmediate(container) }
        }
        isAttached = false
        rootContainer = null
        layoutParams = null
        expandedCard = null
        collapsedDot = null
        statusDotView = null
        collapsedInnerDot = null
        titleText = null
        memoryText = null
        exitText = null
        httpText = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRootView(): FrameLayout {
        val container = FrameLayout(context)

        // 1. Collapsed circular status dot (38dp) — draggable & tap-to-expand
        val dotOuter = FrameLayout(context).apply {
            val sizePx = dp(38)
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6161B22"))
                setStroke(dp(1), Color.parseColor("#55FFFFFF"))
            }
            elevation = dp(6).toFloat()
            contentDescription = "Expand floating diagnostics overlay"
            visibility = View.GONE
        }
        val innerDot = View(context).apply {
            val dotSize = dp(14)
            layoutParams = FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER)
            background = circleDrawable(Color.parseColor("#9E9E9E"))
        }
        dotOuter.addView(innerDot)
        attachDragListener(dotOuter, onTap = { onToggleCollapsed() })
        collapsedDot = dotOuter
        collapsedInnerDot = innerDot

        // 2. Expanded compact diagnostics card (<= 248dp wide)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                dp(246),
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#E8161B22"))
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
            elevation = dp(8).toFloat()
        }

        // Header row (draggable)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val headerDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(6)
            }
            background = circleDrawable(Color.parseColor("#9E9E9E"))
        }
        val headerTitle = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = "OpenCode: Stopped"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val collapseBtn = buildSmallControlButton("–", "Collapse diagnostics overlay") {
            onToggleCollapsed()
        }
        val closeBtn = buildSmallControlButton("×", "Dismiss diagnostics overlay") {
            onDismissRequested()
        }
        header.addView(headerDot)
        header.addView(headerTitle)
        header.addView(collapseBtn)
        header.addView(closeBtn)
        attachDragListener(header, onTap = null)

        val memLine = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
            text = "Mem: sampling…"
            setTextColor(Color.parseColor("#B0BEC5"))
            textSize = 10f
            typeface = Typeface.MONOSPACE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }

        val exitLine = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) }
            textSize = 10f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }

        val divider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1),
            ).apply {
                topMargin = dp(5)
                bottomMargin = dp(4)
            }
            setBackgroundColor(Color.parseColor("#2AFFFFFF"))
        }

        val httpLines = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            text = "HTTP: idle (no OpenCode calls)"
            setTextColor(Color.parseColor("#CFD8DC"))
            textSize = 9.8f
            typeface = Typeface.MONOSPACE
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
        }

        card.addView(header)
        card.addView(memLine)
        card.addView(exitLine)
        card.addView(divider)
        card.addView(httpLines)
        // Allow dragging from card body too (buttons still intercept their own clicks)
        attachDragListener(card, onTap = null)

        expandedCard = card
        statusDotView = headerDot
        titleText = headerTitle
        memoryText = memLine
        exitText = exitLine
        httpText = httpLines

        container.addView(card)
        container.addView(dotOuter)
        return container
    }

    private fun buildSmallControlButton(
        symbol: String,
        contentDesc: String,
        onClick: () -> Unit,
    ): TextView {
        return TextView(context).apply {
            text = symbol
            contentDescription = contentDesc
            setTextColor(Color.parseColor("#ECEFF1"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val size = dp(26)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = dp(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#24FFFFFF"))
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(target: View, onTap: (() -> Unit)?) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragged = false

        target.setOnTouchListener { _, event ->
            val params = layoutParams ?: return@setOnTouchListener false
            val container = rootContainer ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragged = true
                    }
                    if (dragged) {
                        val metrics = context.resources.displayMetrics
                        val maxX = (metrics.widthPixels - container.width.coerceAtLeast(dp(40))).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - container.height.coerceAtLeast(dp(40))).coerceAtLeast(0)
                        params.x = (initialX + dx).coerceIn(0, maxX)
                        params.y = (initialY + dy).coerceIn(0, maxY)
                        runCatching { windowManager?.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    if (dragged) {
                        onPositionChanged(params.x, params.y)
                    } else {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun phaseColor(phase: OpenCodeLifecyclePhase): Int = when (phase) {
        OpenCodeLifecyclePhase.READY -> Color.parseColor("#4CAF50")
        OpenCodeLifecyclePhase.STARTING,
        OpenCodeLifecyclePhase.RECOVERING,
        -> Color.parseColor("#FFB300")
        OpenCodeLifecyclePhase.FAILED -> Color.parseColor("#EF5350")
        OpenCodeLifecyclePhase.STOPPED -> Color.parseColor("#9E9E9E")
    }

    private fun circleDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()
}
