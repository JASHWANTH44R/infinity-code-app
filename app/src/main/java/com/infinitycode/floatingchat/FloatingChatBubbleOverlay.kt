package com.infinitycode.floatingchat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.infinitycode.R
import com.infinitycode.data.db.MessageRole
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Pure Android `WindowManager` overlay host for the chat-heads style Floating Chat Bubble:
 * - Collapsed state: small draggable circular app-icon bubble (`FLAG_NOT_FOCUSABLE`).
 * - Drag state: bottom-center `"Remove"` drop target + edge dismissal detection.
 * - Expanded state: compact floating chat window with active conversation, streaming output,
 *   working composer (`EditText` + Send/Stop), minimize, close, and "Expand" to full app.
 */
internal class FloatingChatBubbleOverlay(
    private val context: Context,
    initialDarkTheme: Boolean = true,
    private val onBubblePositionChanged: (Int, Int) -> Unit,
    private val onToggleExpanded: (Boolean) -> Unit,
    private val onExpandToFullApp: () -> Unit,
    private val onDismissBubble: () -> Unit,
    private val onSendMessage: (String) -> Boolean,
    private val onStopStreaming: () -> Boolean,
) : FloatingChatBubbleController.OverlayHostContract {

    private var isDarkTheme: Boolean = initialDarkTheme

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var bubbleView: FrameLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleStatusDot: View? = null

    private var removeTargetView: LinearLayout? = null
    private var removeTargetParams: WindowManager.LayoutParams? = null
    private var removeTargetBadge: TextView? = null
    private var removeTargetLabel: TextView? = null

    private var compactWindowView: LinearLayout? = null
    private var compactParams: WindowManager.LayoutParams? = null
    private var titleText: TextView? = null
    private var subtitleText: TextView? = null
    private var compactDivider: View? = null
    private var expandButtonView: TextView? = null
    private var minimizeButtonView: TextView? = null
    private var dismissButtonView: TextView? = null
    private var messagesScrollView: ScrollView? = null
    private var messagesContainer: LinearLayout? = null
    private var composerInput: EditText? = null
    private var sendOrStopButton: TextView? = null

    private var isBubbleAttached = false
    private var isRemoveAttached = false
    private var isCompactAttached = false
    private var lastSnapshot: FloatingChatSnapshot = FloatingChatSnapshot()

    override fun setDarkTheme(isDark: Boolean) {
        if (isDarkTheme == isDark) return
        isDarkTheme = isDark
        applyBubbleTheme()
        applyCompactTheme()
        if (isCompactAttached) {
            renderCompactSnapshot(lastSnapshot)
        }
        if (isBubbleAttached) {
            renderBubbleSnapshot(lastSnapshot)
        }
    }

    override fun showBubble(
        posX: Int,
        posY: Int,
        expanded: Boolean,
        snapshot: FloatingChatSnapshot,
    ): Boolean {
        lastSnapshot = snapshot
        return if (expanded) {
            attachCompactWindow(posX, posY, snapshot)
        } else {
            attachBubble(posX, posY, snapshot)
        }
    }

    override fun update(
        expanded: Boolean,
        snapshot: FloatingChatSnapshot,
        posX: Int,
        posY: Int,
    ) {
        lastSnapshot = snapshot
        if (expanded) {
            if (!isCompactAttached) {
                detachBubbleOnly()
                detachRemoveTarget()
                attachCompactWindow(posX, posY, snapshot)
            } else {
                renderCompactSnapshot(snapshot)
            }
        } else {
            if (!isBubbleAttached) {
                detachCompactOnly()
                attachBubble(posX, posY, snapshot)
            } else {
                renderBubbleSnapshot(snapshot)
                val params = bubbleParams
                val view = bubbleView
                if (params != null && view != null && (params.x != posX || params.y != posY)) {
                    params.x = posX
                    params.y = posY
                    runCatching { windowManager?.updateViewLayout(view, params) }
                }
            }
        }
    }

    override fun hide() {
        detachRemoveTarget()
        detachBubbleOnly()
        detachCompactOnly()
    }

    private fun windowTypeFlag(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun attachBubble(posX: Int, posY: Int, snapshot: FloatingChatSnapshot): Boolean {
        val wm = windowManager ?: return false
        if (isBubbleAttached) {
            renderBubbleSnapshot(snapshot)
            return true
        }
        val sizePx = dp(BUBBLE_SIZE_DP)
        val metrics = context.resources.displayMetrics
        val maxX = (metrics.widthPixels - sizePx - dp(8)).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - sizePx - dp(24)).coerceAtLeast(0)

        val view = buildBubbleView()
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            windowTypeFlag(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX.coerceIn(dp(8), maxX)
            y = posY.coerceIn(dp(24), maxY)
        }

        return try {
            wm.addView(view, params)
            bubbleView = view
            bubbleParams = params
            isBubbleAttached = true
            renderBubbleSnapshot(snapshot)
            true
        } catch (_: Throwable) {
            bubbleView = null
            bubbleParams = null
            isBubbleAttached = false
            false
        }
    }

    private fun attachRemoveTarget() {
        val wm = windowManager ?: return
        if (isRemoveAttached) return
        val view = buildRemoveTargetView()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowTypeFlag(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }
        runCatching {
            wm.addView(view, params)
            removeTargetView = view
            removeTargetParams = params
            isRemoveAttached = true
        }
    }

    private fun updateRemoveTargetHighlight(active: Boolean) {
        val badge = removeTargetBadge ?: return
        val label = removeTargetLabel ?: return
        val container = removeTargetView ?: return
        badge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (active) Color.parseColor("#E53935") else Color.parseColor("#CC1A1E26"))
            setStroke(dp(2), if (active) Color.WHITE else Color.parseColor("#88FFFFFF"))
        }
        label.text = if (active) "Release to remove" else "Remove"
        val scale = if (active) 1.12f else 1f
        container.scaleX = scale
        container.scaleY = scale
    }

    private fun detachRemoveTarget() {
        val view = removeTargetView
        if (isRemoveAttached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        isRemoveAttached = false
        removeTargetView = null
        removeTargetParams = null
        removeTargetBadge = null
        removeTargetLabel = null
    }

    private fun attachCompactWindow(posX: Int, posY: Int, snapshot: FloatingChatSnapshot): Boolean {
        val wm = windowManager ?: return false
        if (isCompactAttached) {
            renderCompactSnapshot(snapshot)
            return true
        }
        val metrics = context.resources.displayMetrics
        val widthPx = min(dp(320), (metrics.widthPixels * 0.90f).toInt().coerceAtLeast(dp(240)))
        val maxX = (metrics.widthPixels - widthPx - dp(12)).coerceAtLeast(dp(12))
        val maxY = (metrics.heightPixels - dp(280)).coerceAtLeast(dp(40))

        val view = buildCompactWindowView()
        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowTypeFlag(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((metrics.widthPixels - widthPx) / 2).coerceIn(dp(12), maxX)
            y = posY.coerceIn(dp(48), maxY)
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        return try {
            wm.addView(view, params)
            compactWindowView = view
            compactParams = params
            isCompactAttached = true
            renderCompactSnapshot(snapshot)
            true
        } catch (_: Throwable) {
            compactWindowView = null
            compactParams = null
            isCompactAttached = false
            false
        }
    }

    private fun detachBubbleOnly() {
        val view = bubbleView
        if (isBubbleAttached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        isBubbleAttached = false
        bubbleView = null
        bubbleParams = null
        bubbleStatusDot = null
    }

    private fun detachCompactOnly() {
        val view = compactWindowView
        if (isCompactAttached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        isCompactAttached = false
        compactWindowView = null
        compactParams = null
        titleText = null
        subtitleText = null
        compactDivider = null
        expandButtonView = null
        minimizeButtonView = null
        dismissButtonView = null
        messagesScrollView = null
        messagesContainer = null
        composerInput = null
        sendOrStopButton = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBubbleView(): FrameLayout {
        val sizePx = dp(BUBBLE_SIZE_DP)
        val container = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
            elevation = dp(10).toFloat()
            contentDescription = "Infinity Code floating chat bubble"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (isDarkTheme) "#111827" else "#FFFFFF"))
                setStroke(dp(2), Color.parseColor(if (isDarkTheme) "#60A5FA" else "#2563EB"))
            }
        }

        val iconView = ImageView(context).apply {
            val iconMargin = dp(4)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                setMargins(iconMargin, iconMargin, iconMargin, iconMargin)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            val appIcon = runCatching { context.packageManager.getApplicationIcon(context.applicationInfo) }.getOrNull()
                ?: ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round)
                ?: ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
            setImageDrawable(appIcon)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        container.addView(iconView)

        val dot = View(context).apply {
            val dotSize = dp(12)
            layoutParams = FrameLayout.LayoutParams(dotSize, dotSize, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(2), dp(2))
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#22C55E"))
                setStroke(dp(2), Color.parseColor("#111827"))
            }
        }
        container.addView(dot)
        bubbleStatusDot = dot

        attachBubbleDragListener(container)
        return container
    }

    private fun buildRemoveTargetView(): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val badge = TextView(context).apply {
            val sz = dp(52)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            text = "×"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1A1E26"))
                setStroke(dp(2), Color.parseColor("#88FFFFFF"))
            }
            elevation = dp(8).toFloat()
        }
        val label = TextView(context).apply {
            text = "Remove"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#AA000000"))
            }
        }
        root.addView(badge)
        root.addView(label)
        removeTargetBadge = badge
        removeTargetLabel = label
        return root
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBubbleDragListener(target: View) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragged = false

        target.setOnTouchListener { _, event ->
            val params = bubbleParams ?: return@setOnTouchListener false
            val view = bubbleView ?: return@setOnTouchListener false
            val metrics = context.resources.displayMetrics
            val screenW = metrics.widthPixels
            val screenH = metrics.heightPixels
            val sizePx = dp(BUBBLE_SIZE_DP)
            val edgeAllowancePx = dp(20)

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
                        attachRemoveTarget()
                    }
                    if (dragged) {
                        val nextX = (initialX + dx).coerceIn(-edgeAllowancePx, (screenW - sizePx + edgeAllowancePx).coerceAtLeast(0))
                        val nextY = (initialY + dy).coerceIn(0, (screenH - sizePx + edgeAllowancePx).coerceAtLeast(0))
                        params.x = nextX
                        params.y = nextY
                        runCatching { windowManager?.updateViewLayout(view, params) }

                        val shouldDismiss = isEdgeOrRemoveDismiss(
                            bubbleX = nextX,
                            bubbleY = nextY,
                            bubbleSizePx = sizePx,
                            rawTouchX = event.rawX,
                            screenWidth = screenW,
                            screenHeight = screenH,
                            density = density,
                        )
                        updateRemoveTargetHighlight(shouldDismiss)
                    }
                    true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    val shouldDismiss = dragged && isEdgeOrRemoveDismiss(
                        bubbleX = params.x,
                        bubbleY = params.y,
                        bubbleSizePx = sizePx,
                        rawTouchX = event.rawX,
                        screenWidth = screenW,
                        screenHeight = screenH,
                        density = density,
                    )
                    detachRemoveTarget()
                    if (shouldDismiss) {
                        onDismissBubble()
                    } else if (dragged) {
                        val clampedX = params.x.coerceIn(dp(8), (screenW - sizePx - dp(8)).coerceAtLeast(dp(8)))
                        val clampedY = params.y.coerceIn(dp(24), (screenH - sizePx - dp(24)).coerceAtLeast(dp(24)))
                        params.x = clampedX
                        params.y = clampedY
                        runCatching { windowManager?.updateViewLayout(view, params) }
                        onBubblePositionChanged(clampedX, clampedY)
                    } else {
                        onToggleExpanded(true)
                    }
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCompactWindowView(): LinearLayout {
        val card = object : LinearLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    onToggleExpanded(false)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#F5111622"))
                setStroke(dp(1), Color.parseColor("#4460A5FA"))
            }
            elevation = dp(12).toFloat()
        }

        // Header bar (draggable)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val appBadge = ImageView(context).apply {
            val sz = dp(26)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(8) }
            val appIcon = runCatching { context.packageManager.getApplicationIcon(context.applicationInfo) }.getOrNull()
                ?: ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round)
            setImageDrawable(appIcon)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(context).apply {
            text = "Infinity Code"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val subtitle = TextView(context).apply {
            text = "Ready"
            textSize = 10.5f
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(title)
        titleCol.addView(subtitle)

        val expandButton = TextView(context).apply {
            text = "Expand"
            contentDescription = "Expand to full app"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#93C5FD"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#263B82F6"))
            }
            setOnClickListener { onExpandToFullApp() }
        }
        val minimizeBtn = buildHeaderCircleButton("–", "Minimize to bubble") {
            onToggleExpanded(false)
        }
        val dismissBtn = buildHeaderCircleButton("×", "Dismiss floating chat") {
            onDismissBubble()
        }

        header.addView(appBadge)
        header.addView(titleCol)
        header.addView(expandButton)
        header.addView(minimizeBtn)
        header.addView(dismissBtn)
        attachCompactHeaderDrag(header)

        val divider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1),
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(6)
            }
            setBackgroundColor(Color.parseColor("#26FFFFFF"))
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(210),
            )
            isVerticalScrollBarEnabled = true
        }
        val msgList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(0, dp(2), 0, dp(6))
        }
        scroll.addView(msgList)

        val composerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val input = EditText(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            hint = "Reply in chat…"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 13f
            minHeight = dp(40)
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#1E293B"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND && !lastSnapshot.isStreaming) {
                    val prompt = text?.toString()?.trim().orEmpty()
                    if (prompt.isNotEmpty() && onSendMessage(prompt)) {
                        setText("")
                    }
                    true
                } else {
                    false
                }
            }
        }
        val actionBtn = TextView(context).apply {
            val sz = dp(38)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginStart = dp(8) }
            text = "↑"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            contentDescription = "Send message"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#3B82F6"))
            }
            setOnClickListener {
                if (lastSnapshot.isStreaming) {
                    onStopStreaming()
                } else {
                    val prompt = input.text?.toString()?.trim().orEmpty()
                    if (prompt.isNotEmpty() && onSendMessage(prompt)) {
                        input.setText("")
                    }
                }
            }
        }
        composerRow.addView(input)
        composerRow.addView(actionBtn)

        card.addView(header)
        card.addView(divider)
        card.addView(scroll)
        card.addView(composerRow)

        titleText = title
        subtitleText = subtitle
        compactDivider = divider
        expandButtonView = expandButton
        minimizeButtonView = minimizeBtn
        dismissButtonView = dismissBtn
        messagesScrollView = scroll
        messagesContainer = msgList
        composerInput = input
        sendOrStopButton = actionBtn
        applyCompactTheme()
        return card
    }

    private fun applyBubbleTheme() {
        bubbleView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (isDarkTheme) "#111827" else "#FFFFFF"))
            setStroke(dp(2), Color.parseColor(if (isDarkTheme) "#60A5FA" else "#2563EB"))
        }
    }

    private fun applyCompactTheme() {
        compactWindowView?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(Color.parseColor(if (isDarkTheme) "#F5111622" else "#FAFAF9F6"))
            setStroke(dp(1), Color.parseColor(if (isDarkTheme) "#4460A5FA" else "#FFE4E2DA"))
        }
        titleText?.setTextColor(if (isDarkTheme) Color.WHITE else Color.parseColor("#18181B"))
        subtitleText?.setTextColor(Color.parseColor(if (isDarkTheme) "#94A3B8" else "#5C6470"))
        compactDivider?.setBackgroundColor(Color.parseColor(if (isDarkTheme) "#26FFFFFF" else "#1F18181B"))
        expandButtonView?.apply {
            setTextColor(Color.parseColor(if (isDarkTheme) "#93C5FD" else "#1D4ED8"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor(if (isDarkTheme) "#263B82F6" else "#FFE8F0FE"))
            }
        }
        val circleFg = Color.parseColor(if (isDarkTheme) "#E2E8F0" else "#18181B")
        val circleBg = Color.parseColor(if (isDarkTheme) "#24FFFFFF" else "#1418181B")
        listOfNotNull(minimizeButtonView, dismissButtonView).forEach { btn ->
            btn.setTextColor(circleFg)
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(circleBg)
            }
        }
        composerInput?.apply {
            setHintTextColor(Color.parseColor(if (isDarkTheme) "#64748B" else "#64748B"))
            setTextColor(if (isDarkTheme) Color.WHITE else Color.parseColor("#18181B"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor(if (isDarkTheme) "#1E293B" else "#FFFFFFFF"))
                setStroke(dp(1), Color.parseColor(if (isDarkTheme) "#33FFFFFF" else "#FFE4E2DA"))
            }
        }
    }

    private fun buildHeaderCircleButton(
        symbol: String,
        contentDesc: String,
        onClick: () -> Unit,
    ): TextView {
        return TextView(context).apply {
            val sz = dp(28)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginStart = dp(6) }
            text = symbol
            contentDescription = contentDesc
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#24FFFFFF"))
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachCompactHeaderDrag(header: View) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragged = false

        header.setOnTouchListener { _, event ->
            val params = compactParams ?: return@setOnTouchListener false
            val view = compactWindowView ?: return@setOnTouchListener false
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
                        val maxX = (metrics.widthPixels - view.width.coerceAtLeast(dp(200))).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - view.height.coerceAtLeast(dp(180))).coerceAtLeast(0)
                        params.x = (initialX + dx).coerceIn(0, maxX)
                        params.y = (initialY + dy).coerceIn(0, maxY)
                        runCatching { windowManager?.updateViewLayout(view, params) }
                    }
                    true
                }
                else -> dragged
            }
        }
    }

    private fun renderBubbleSnapshot(snapshot: FloatingChatSnapshot) {
        val colorHex = when {
            snapshot.isStreaming -> "#F59E0B"
            snapshot.isServerAlive -> "#22C55E"
            else -> "#94A3B8"
        }
        bubbleStatusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(colorHex))
            setStroke(dp(2), Color.parseColor(if (isDarkTheme) "#111827" else "#FFFFFF"))
        }
    }

    private fun renderCompactSnapshot(snapshot: FloatingChatSnapshot) {
        titleText?.text = snapshot.title.ifBlank { "Infinity Code" }
        val statusParts = buildList {
            when {
                snapshot.isStreaming -> add(snapshot.streamingStatus.ifBlank { "Streaming…" })
                snapshot.isServerAlive -> add("Ready")
                else -> add("Server stopped")
            }
            if (snapshot.activeModelLabel.isNotBlank()) {
                add(snapshot.activeModelLabel)
            }
        }
        subtitleText?.text = statusParts.joinToString(" · ")

        val btn = sendOrStopButton
        if (btn != null) {
            if (snapshot.isStreaming) {
                btn.text = "■"
                btn.contentDescription = "Stop streaming"
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#EF4444"))
                }
            } else {
                btn.text = "↑"
                btn.contentDescription = "Send message"
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#3B82F6"))
                }
            }
        }

        val list = messagesContainer ?: return
        list.removeAllViews()
        val recent = snapshot.messages.takeLast(14)
        for (msg in recent) {
            val isUser = msg.messageRole == MessageRole.USER
            list.addView(buildMessageBubbleRow(text = msg.content, isUser = isUser, isError = msg.isError))
        }
        if (snapshot.isStreaming) {
            val liveText = snapshot.streamingText.ifBlank {
                snapshot.streamingStatus.ifBlank { "Thinking…" }
            }
            list.addView(buildMessageBubbleRow(text = liveText, isUser = false, isError = false))
        }
        snapshot.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
            list.addView(buildMessageBubbleRow(text = err, isUser = false, isError = true))
        }

        val scroll = messagesScrollView
        scroll?.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun buildMessageBubbleRow(
        text: String,
        isUser: Boolean,
        isError: Boolean,
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(6)
            }
        }
        val bubble = TextView(context).apply {
            this.text = text.ifBlank { "…" }
            textSize = 12f
            setTextColor(
                when {
                    isError -> Color.parseColor(if (isDarkTheme) "#FCA5A5" else "#B91C1C")
                    isUser -> Color.WHITE
                    else -> Color.parseColor(if (isDarkTheme) "#F1F5F9" else "#18181B")
                }
            )
            setPadding(dp(10), dp(7), dp(10), dp(7))
            maxWidth = dp(245)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(
                    when {
                        isError -> Color.parseColor(if (isDarkTheme) "#33EF4444" else "#FFFEE2E2")
                        isUser -> Color.parseColor("#2563EB")
                        else -> Color.parseColor(if (isDarkTheme) "#1E293B" else "#FFF3F2EC")
                    }
                )
            }
        }
        row.addView(bubble)
        return row
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    internal companion object {
        const val BUBBLE_SIZE_DP = 56

        /**
         * Pure geometric check for dismissal when dragging the floating bubble onto either
         * the bottom-center `"Remove"` target or past the left/right/bottom screen edge.
         */
        fun isEdgeOrRemoveDismiss(
            bubbleX: Int,
            bubbleY: Int,
            bubbleSizePx: Int,
            rawTouchX: Float,
            screenWidth: Int,
            screenHeight: Int,
            density: Float,
        ): Boolean {
            if (screenWidth <= 0 || screenHeight <= 0) return false
            val edgePullPx = (10f * density).toInt()
            val pointerEdgePx = 12f * density
            val pulledPastLeftEdge = bubbleX <= -edgePullPx || rawTouchX <= pointerEdgePx
            val pulledPastRightEdge =
                bubbleX + bubbleSizePx >= screenWidth + edgePullPx || rawTouchX >= screenWidth - pointerEdgePx
            val pulledPastBottomEdge = bubbleY + bubbleSizePx >= screenHeight + edgePullPx

            val bubbleCenterX = bubbleX + bubbleSizePx / 2f
            val bubbleCenterY = bubbleY + bubbleSizePx / 2f
            val removeTargetCenterX = screenWidth / 2f
            // Bottom margin 36dp + 52dp badge + ~20dp label -> badge center sits ~82dp above bottom
            val removeTargetCenterY = screenHeight - 82f * density
            val hitRadius = 56f * density
            val inRemoveTarget =
                hypot((bubbleCenterX - removeTargetCenterX).toDouble(), (bubbleCenterY - removeTargetCenterY).toDouble()) <= hitRadius

            return pulledPastLeftEdge || pulledPastRightEdge || pulledPastBottomEdge || inRemoveTarget
        }
    }
}
