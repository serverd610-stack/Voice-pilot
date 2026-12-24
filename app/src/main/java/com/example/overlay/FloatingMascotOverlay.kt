package com.example.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.example.accessibility.AccessibilityBridge
import com.example.accessibility.OverlayStatusMode
import com.example.accessibility.TapTargetPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TAG = "FloatingArrowOverlay"

/**
 * Persistent, draggable, cyan/blue holographic floating ARROW button displayed
 * above other apps when overlay permission is granted.
 *
 * Behavior:
 * - Visible across apps even while IDLE / STOPPED so the user can tap once to start voice
 *   conversation and tap again to stop and release the microphone.
 * - Distinct animations for IDLE, LISTENING, THINKING, SPEAKING, ERROR, STOPPED, and BANKING_BLOCKED.
 * - Smoothly glides toward Accessibility tap coordinates during device actions.
 */
class FloatingMascotOverlayController(
    private val context: Context,
    private val windowType: Int,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? = context.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var stateJob: Job? = null
    private var tapJob: Job? = null
    private var audioJob: Job? = null

    private var containerView: LinearLayout? = null
    private var arrowView: FloatingArrowOverlayView? = null
    private var statusView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var glideAnimator: ValueAnimator? = null
    private var lastHandledTapId: String? = null

    fun startObserving(shouldManageWindow: () -> Boolean = { true }) {
        if (stateJob != null) return
        stateJob = scope.launch {
            combine(
                AccessibilityBridge.isSessionArmed,
                AccessibilityBridge.isAppInForeground,
                AccessibilityBridge.overlayStatusMode,
                AccessibilityBridge.isTapExecuting,
                AccessibilityBridge.overlayPermissionRevision,
            ) { armed, inForeground, statusMode, tapExecuting, _ ->
                OverlayState(armed, inForeground, statusMode, tapExecuting)
            }.collectLatest { state ->
                if (!shouldManageWindow()) {
                    hide()
                    return@collectLatest
                }
                // Keep floating holographic arrow visible above other apps whenever outside Skydive,
                // OR whenever an error/active session needs an always-accessible floating toggle.
                val shouldShow = !state.inForeground
                if (shouldShow) {
                    ensureShowing()
                    applyStatus(state.armed, state.statusMode, state.tapExecuting)
                } else {
                    hide()
                }
            }
        }

        audioJob = scope.launch {
            AccessibilityBridge.overlayAudioLevel.collectLatest { level ->
                arrowView?.setAudioLevel(level)
            }
        }

        tapJob = scope.launch {
            AccessibilityBridge.tapTargetEvent.collectLatest { tap ->
                if (tap != null && tap.id != lastHandledTapId && containerView != null) {
                    lastHandledTapId = tap.id
                    glideToPoint(tap)
                }
            }
        }
    }

    fun stopObserving() {
        stateJob?.cancel()
        stateJob = null
        tapJob?.cancel()
        tapJob = null
        audioJob?.cancel()
        audioJob = null
        hide()
    }

    private fun ensureShowing() {
        val wm = windowManager ?: return
        if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY &&
            !Settings.canDrawOverlays(context)
        ) {
            return
        }
        if (containerView != null) return

        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D8040B16"))
                cornerRadius = dp(36).toFloat()
                setStroke(dp(1), Color.parseColor("#8800E5FF"))
            }
            elevation = dp(12).toFloat()
        }

        val arrow = FloatingArrowOverlayView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
            contentDescription = "Skydive floating voice arrow. Tap to start or stop voice."
        }

        val statusBubble = TextView(context).apply {
            text = "Listening"
            setTextColor(Color.parseColor("#E0F7FF"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(12), dp(4))
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#240EA5E9"))
                cornerRadius = dp(18).toFloat()
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(2)
                marginEnd = dp(6)
            }
            layoutParams = lp
        }

        root.addView(arrow)
        root.addView(statusBubble)

        val (screenW, screenH) = resolveScreenSize()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenW - dp(80)).coerceAtLeast(dp(12))
            y = (screenH * 0.42f).roundToInt()
        }

        attachDragAndTapListener(root, params, wm, onTap = {
            arrow.triggerTapPulse()
            AccessibilityBridge.triggerToggleFromOverlay()
        })

        runCatching {
            wm.addView(root, params)
            containerView = root
            arrowView = arrow
            statusView = statusBubble
            layoutParams = params
            arrow.startAnimations()
        }.onFailure { err ->
            Log.w(TAG, "Could not add floating arrow overlay ($windowType)", err)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndTapListener(
        root: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        onTap: () -> Unit,
    ) {
        val touchSlop = (12f * context.resources.displayMetrics.density).roundToInt()
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false

        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    glideAnimator?.cancel()
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val (w, h) = resolveScreenSize()
                        params.x = (initialX + dx.roundToInt()).coerceIn(0, (w - root.width).coerceAtLeast(0))
                        params.y = (initialY + dy.roundToInt()).coerceIn(48, (h - root.height - 48).coerceAtLeast(48))
                        runCatching { wm.updateViewLayout(root, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        onTap()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun applyStatus(armed: Boolean, mode: OverlayStatusMode, tapExecuting: Boolean) {
        val root = containerView ?: return
        val statusTextView = statusView ?: return
        val arrow = arrowView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return

        arrow.setMode(mode)

        val showLabel = armed || mode == OverlayStatusMode.ERROR
        statusTextView.visibility = if (showLabel) View.VISIBLE else View.GONE
        statusTextView.text = mode.label

        val rootBg = root.background as? GradientDrawable
        val pillBg = statusTextView.background as? GradientDrawable
        val density = context.resources.displayMetrics.density

        when (mode) {
            OverlayStatusMode.LISTENING -> {
                rootBg?.setStroke((1.5f * density).roundToInt(), Color.parseColor("#CC00E5FF"))
                pillBg?.setColor(Color.parseColor("#2A00E5FF"))
                statusTextView.setTextColor(Color.parseColor("#E0F7FF"))
            }

            OverlayStatusMode.THINKING, OverlayStatusMode.WORKING -> {
                rootBg?.setStroke((1.5f * density).roundToInt(), Color.parseColor("#CC38BDF8"))
                pillBg?.setColor(Color.parseColor("#333B82F6"))
                statusTextView.setTextColor(Color.parseColor("#BAE6FD"))
            }

            OverlayStatusMode.SPEAKING -> {
                rootBg?.setStroke((1.8f * density).roundToInt(), Color.parseColor("#EE22D3EE"))
                pillBg?.setColor(Color.parseColor("#380EA5E9"))
                statusTextView.setTextColor(Color.WHITE)
            }

            OverlayStatusMode.MUTED -> {
                rootBg?.setStroke((1.4f * density).roundToInt(), Color.parseColor("#CCFBBF24"))
                pillBg?.setColor(Color.parseColor("#33F59E0B"))
                statusTextView.setTextColor(Color.parseColor("#FDE68A"))
            }

            OverlayStatusMode.BANKING_BLOCKED -> {
                rootBg?.setStroke((1.4f * density).roundToInt(), Color.parseColor("#CCF97316"))
                pillBg?.setColor(Color.parseColor("#447C2D12"))
                statusTextView.setTextColor(Color.parseColor("#FEF08A"))
            }

            OverlayStatusMode.ERROR -> {
                rootBg?.setStroke((1.6f * density).roundToInt(), Color.parseColor("#CCEF4444"))
                pillBg?.setColor(Color.parseColor("#44991B1B"))
                statusTextView.setTextColor(Color.parseColor("#FECACA"))
            }

            OverlayStatusMode.STOPPED, OverlayStatusMode.IDLE -> {
                rootBg?.setStroke((1.2f * density).roundToInt(), Color.parseColor("#7738BDF8"))
                pillBg?.setColor(Color.parseColor("#221E293B"))
                statusTextView.setTextColor(Color.parseColor("#CBD5E1"))
            }
        }

        // Briefly allow underlying tap gestures to pass straight through while Accessibility dispatches a tap
        val desiredFlags = if (tapExecuting) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        if (params.flags != desiredFlags) {
            params.flags = desiredFlags
            runCatching { wm.updateViewLayout(root, params) }
        }
    }

    private fun glideToPoint(tap: TapTargetPoint) {
        val root = containerView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return

        glideAnimator?.cancel()
        val density = context.resources.displayMetrics.density
        val (screenW, screenH) = resolveScreenSize()
        val viewW = root.width.takeIf { it > 0 } ?: (120 * density).roundToInt()
        val viewH = root.height.takeIf { it > 0 } ?: (64 * density).roundToInt()

        val arrowOffset = (32 * density).roundToInt()
        val targetX = (tap.xPx.roundToInt() - arrowOffset)
            .coerceIn((8 * density).roundToInt(), (screenW - viewW - (8 * density).roundToInt()).coerceAtLeast(8))
        val desiredAboveY = tap.yPx.roundToInt() - viewH - (18 * density).roundToInt()
        val targetY = if (desiredAboveY > (48 * density).roundToInt()) {
            desiredAboveY
        } else {
            (tap.yPx.roundToInt() + (28 * density).roundToInt())
                .coerceIn((48 * density).roundToInt(), (screenH - viewH - (48 * density).roundToInt()).coerceAtLeast(48))
        }

        val startX = params.x
        val startY = params.y
        arrowView?.triggerTapPulse()

        glideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = OvershootInterpolator(0.7f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                params.x = (startX + (targetX - startX) * f).roundToInt()
                params.y = (startY + (targetY - startY) * f).roundToInt()
                runCatching { wm.updateViewLayout(root, params) }
            }
            start()
        }
    }

    fun hide() {
        mainHandler.post {
            glideAnimator?.cancel()
            glideAnimator = null
            arrowView?.stopAnimations()
            val view = containerView ?: return@post
            containerView = null
            arrowView = null
            statusView = null
            layoutParams = null
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    private fun resolveScreenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (defaultDisplay != null) {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(metrics)
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                return metrics.widthPixels to metrics.heightPixels
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(720) to dm.heightPixels.coerceAtLeast(1280)
    }

    private data class OverlayState(
        val armed: Boolean,
        val inForeground: Boolean,
        val statusMode: OverlayStatusMode,
        val tapExecuting: Boolean,
    )
}

/**
 * Custom Canvas view rendering the futuristic cyan/blue holographic ARROW control
 * with smooth pulsing, rotating arc (thinking), audio-reactive glow (speaking), and error state.
 */
private class FloatingArrowOverlayView(context: Context) : View(context) {

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val arrowRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val arrowPath = Path()
    private val arcRect = RectF()

    private var phase = 0f
    private var spinDeg = 0f
    private var pulseProgress = 1f
    private var audioLevel = 0f
    private var mode: OverlayStatusMode = OverlayStatusMode.IDLE

    private val loopAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val v = it.animatedValue as Float
            phase = v
            spinDeg = (spinDeg + 4.5f) % 360f
            invalidate()
        }
    }

    private var pulseAnimator: ValueAnimator? = null

    fun startAnimations() {
        if (!loopAnimator.isStarted) loopAnimator.start()
    }

    fun stopAnimations() {
        loopAnimator.cancel()
        pulseAnimator?.cancel()
    }

    fun setMode(newMode: OverlayStatusMode) {
        if (mode != newMode) {
            mode = newMode
            invalidate()
        }
    }

    fun setAudioLevel(level: Float) {
        audioLevel = level.coerceIn(0f, 1f)
        if (mode == OverlayStatusMode.SPEAKING || mode == OverlayStatusMode.LISTENING) {
            invalidate()
        }
    }

    fun triggerTapPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 480L
            addUpdateListener {
                pulseProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = minOf(width, height) / 2f
        val density = resources.displayMetrics.density

        val primaryColor = when (mode) {
            OverlayStatusMode.LISTENING -> Color.parseColor("#00E5FF")
            OverlayStatusMode.THINKING, OverlayStatusMode.WORKING -> Color.parseColor("#38BDF8")
            OverlayStatusMode.SPEAKING -> Color.parseColor("#22D3EE")
            OverlayStatusMode.MUTED -> Color.parseColor("#FBBF24")
            OverlayStatusMode.BANKING_BLOCKED -> Color.parseColor("#F97316")
            OverlayStatusMode.ERROR -> Color.parseColor("#EF4444")
            OverlayStatusMode.STOPPED -> Color.parseColor("#64748B")
            OverlayStatusMode.IDLE -> Color.parseColor("#0EA5E9")
        }

        val secondaryColor = when (mode) {
            OverlayStatusMode.ERROR -> Color.parseColor("#991B1B")
            OverlayStatusMode.STOPPED -> Color.parseColor("#1E293B")
            OverlayStatusMode.MUTED -> Color.parseColor("#92400E")
            OverlayStatusMode.BANKING_BLOCKED -> Color.parseColor("#7C2D12")
            else -> Color.parseColor("#2563EB")
        }

        // 1. Ambient holographic radial glow
        val reactiveBoost = if (mode == OverlayStatusMode.SPEAKING || mode == OverlayStatusMode.LISTENING) {
            audioLevel * 0.25f
        } else {
            0f
        }
        val glowAlpha = ((when (mode) {
            OverlayStatusMode.LISTENING, OverlayStatusMode.SPEAKING -> 0.56f
            OverlayStatusMode.THINKING, OverlayStatusMode.WORKING -> 0.50f
            OverlayStatusMode.ERROR -> 0.52f
            OverlayStatusMode.STOPPED -> 0.18f
            else -> 0.36f
        } + reactiveBoost).coerceIn(0.1f, 0.85f) * 255).roundToInt()

        glowPaint.shader = RadialGradient(
            cx,
            cy,
            maxR * 0.96f,
            Color.argb(glowAlpha, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, maxR * 0.96f, glowPaint)

        // 2. Pulsing ring while LISTENING, SPEAKING, or ERROR
        if (mode == OverlayStatusMode.LISTENING || mode == OverlayStatusMode.SPEAKING || mode == OverlayStatusMode.ERROR) {
            val ringR = maxR * (0.58f + 0.36f * phase)
            val alpha = ((1f - phase) * 190).roundToInt().coerceIn(0, 255)
            pulsePaint.color = Color.argb(alpha, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
            pulsePaint.strokeWidth = 2f * density
            canvas.drawCircle(cx, cy, ringR, pulsePaint)
        }

        // 3. Rotating holographic arc during THINKING / WORKING
        if (mode == OverlayStatusMode.THINKING || mode == OverlayStatusMode.WORKING) {
            val r = maxR * 0.78f
            arcRect.set(cx - r, cy - r, cx + r, cy + r)
            ringPaint.color = primaryColor
            ringPaint.strokeWidth = 2.6f * density
            canvas.drawArc(arcRect, spinDeg, 100f, false, ringPaint)
            canvas.drawArc(arcRect, spinDeg + 180f, 80f, false, ringPaint)
        }

        // 4. Tap ripple feedback
        if (pulseProgress < 0.99f) {
            val alpha = ((1f - pulseProgress) * 230).roundToInt().coerceIn(0, 255)
            pulsePaint.color = Color.argb(alpha, 224, 247, 255)
            pulsePaint.strokeWidth = 2.4f * density
            canvas.drawCircle(cx, cy, maxR * (0.45f + 0.45f * pulseProgress), pulsePaint)
        }

        // 5. Futuristic upward holographic arrow silhouette
        val scale = if (mode == OverlayStatusMode.SPEAKING) 1f + audioLevel * 0.14f else 1f
        val bobY = if (mode == OverlayStatusMode.STOPPED) 0f else sin(phase * Math.PI * 2.0).toFloat() * (1.8f * density)
        val arrowH = maxR * 1.18f * scale
        val arrowW = maxR * 1.00f * scale
        val tipY = cy + bobY - arrowH * 0.56f
        val bottomY = cy + bobY + arrowH * 0.44f
        val notchY = cy + bobY + arrowH * 0.14f

        arrowPath.reset()
        arrowPath.moveTo(cx, tipY)
        arrowPath.lineTo(cx + arrowW * 0.52f, bottomY)
        arrowPath.lineTo(cx, notchY)
        arrowPath.lineTo(cx - arrowW * 0.52f, bottomY)
        arrowPath.close()

        haloPaint.color = Color.argb(
            if (mode == OverlayStatusMode.STOPPED) 45 else 115,
            Color.red(primaryColor),
            Color.green(primaryColor),
            Color.blue(primaryColor),
        )
        haloPaint.strokeWidth = 4.2f * density
        canvas.drawPath(arrowPath, haloPaint)

        arrowFillPaint.shader = LinearGradient(
            cx,
            tipY,
            cx,
            bottomY,
            intArrayOf(
                if (mode == OverlayStatusMode.ERROR) Color.parseColor("#FCA5A5") else Color.parseColor("#E0F7FF"),
                primaryColor,
                secondaryColor,
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(arrowPath, arrowFillPaint)

        arrowRimPaint.color = if (mode == OverlayStatusMode.STOPPED) {
            Color.parseColor("#94A3B8")
        } else {
            Color.WHITE
        }
        arrowRimPaint.strokeWidth = 1.2f * density
        canvas.drawPath(arrowPath, arrowRimPaint)

        corePaint.color = when (mode) {
            OverlayStatusMode.ERROR -> Color.parseColor("#FEE2E2")
            OverlayStatusMode.STOPPED -> Color.parseColor("#64748B")
            else -> Color.WHITE
        }
        canvas.drawCircle(cx, cy + bobY - arrowH * 0.08f, (2.4f + audioLevel * 1.4f) * density, corePaint)
    }
}
