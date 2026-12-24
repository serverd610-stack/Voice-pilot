package com.example.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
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
import android.view.animation.OvershootInterpolator
import android.widget.Button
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

private const val TAG = "FloatingMascotOverlay"

/**
 * Displays the floating Pilot mascot, live status bubble (Listening / Working / Speaking / Muted),
 * and visible Stop button over the Home screen and other apps whenever a session is active and
 * VoicePilot is in the background. Also smoothly glides the mascot toward tap coordinates.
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

    private var containerView: LinearLayout? = null
    private var mascotView: FloatingMascotHeadView? = null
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
            ) { armed, inForeground, statusMode, tapExecuting ->
                QuadState(armed, inForeground, statusMode, tapExecuting)
            }.collectLatest { state ->
                if (!shouldManageWindow()) {
                    hide()
                    return@collectLatest
                }
                val shouldShow = state.armed && !state.inForeground
                if (shouldShow) {
                    ensureShowing()
                    applyStatus(state.statusMode, state.tapExecuting)
                } else {
                    hide()
                }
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
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB060911"))
                cornerRadius = dp(30).toFloat()
                setStroke(dp(1), Color.parseColor("#5938BDF8"))
            }
            elevation = dp(10).toFloat()
        }

        val mascot = FloatingMascotHeadView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        }

        val statusBubble = TextView(context).apply {
            text = "Listening"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(16).toFloat()
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
            layoutParams = lp
        }

        val stopButton = Button(context).apply {
            text = "Stop"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            minWidth = dp(56)
            minHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EF4444"))
                cornerRadius = dp(24).toFloat()
            }
            contentDescription = "Stop VoicePilot voice and screen control"
            setOnClickListener {
                AccessibilityBridge.triggerStopFromOverlay()
            }
        }

        root.addView(mascot)
        root.addView(statusBubble)
        root.addView(stopButton)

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
            x = (screenW - dp(250)).coerceAtLeast(dp(12))
            y = (screenH * 0.14f).roundToInt()
        }

        attachDragListener(root, params, wm)

        runCatching {
            wm.addView(root, params)
            containerView = root
            mascotView = mascot
            statusView = statusBubble
            layoutParams = params
            mascot.startAnimations()
        }.onFailure { err ->
            Log.w(TAG, "Could not add floating mascot overlay ($windowType)", err)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        root: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
    ) {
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
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (abs(dx) > 8f || abs(dy) > 8f) {
                        dragging = true
                    }
                    if (dragging) {
                        val (w, h) = resolveScreenSize()
                        params.x = (initialX + dx.roundToInt()).coerceIn(0, (w - root.width).coerceAtLeast(0))
                        params.y = (initialY + dy.roundToInt()).coerceIn(48, (h - root.height - 48).coerceAtLeast(48))
                        runCatching { wm.updateViewLayout(root, params) }
                    }
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging
                else -> false
            }
        }
    }

    private fun applyStatus(mode: OverlayStatusMode, tapExecuting: Boolean) {
        val statusTextView = statusView ?: return
        val mascot = mascotView ?: return
        val params = layoutParams ?: return
        val root = containerView ?: return
        val wm = windowManager ?: return

        statusTextView.text = mode.label
        val pillBg = statusTextView.background as? GradientDrawable
        when (mode) {
            OverlayStatusMode.WORKING -> {
                pillBg?.setColor(Color.parseColor("#1E3A8A"))
                statusTextView.setTextColor(Color.parseColor("#BAE6FD"))
                mascot.setVisualMode(working = true, banking = false, muted = false)
            }
            OverlayStatusMode.SPEAKING -> {
                pillBg?.setColor(Color.parseColor("#0C4A6E"))
                statusTextView.setTextColor(Color.parseColor("#7DD3FC"))
                mascot.setVisualMode(working = false, banking = false, muted = false)
            }
            OverlayStatusMode.MUTED -> {
                pillBg?.setColor(Color.parseColor("#451A03"))
                statusTextView.setTextColor(Color.parseColor("#FDE68A"))
                mascot.setVisualMode(working = false, banking = false, muted = true)
            }
            OverlayStatusMode.BANKING_BLOCKED -> {
                pillBg?.setColor(Color.parseColor("#7C2D12"))
                statusTextView.setTextColor(Color.parseColor("#FEF08A"))
                mascot.setVisualMode(working = false, banking = true, muted = false)
            }
            OverlayStatusMode.LISTENING -> {
                pillBg?.setColor(Color.parseColor("#172033"))
                statusTextView.setTextColor(Color.WHITE)
                mascot.setVisualMode(working = false, banking = false, muted = false)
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
        val viewW = root.width.takeIf { it > 0 } ?: (220 * density).roundToInt()
        val viewH = root.height.takeIf { it > 0 } ?: (56 * density).roundToInt()

        // Position mascot near the tapped target (above it if room, otherwise below)
        val mascotOffsetInPill = (26 * density).roundToInt()
        val targetX = (tap.xPx.roundToInt() - mascotOffsetInPill)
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

        mascotView?.lookToward(
            dx = (tap.xPx - (targetX + mascotOffsetInPill)).coerceIn(-12f, 12f),
            dy = (tap.yPx - (targetY + viewH / 2f)).coerceIn(-12f, 12f),
        )
        mascotView?.triggerTapPulse()

        glideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380L
            interpolator = OvershootInterpolator(0.75f)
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
            mascotView?.stopAnimations()
            val view = containerView ?: return@post
            containerView = null
            mascotView = null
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

    private data class QuadState(
        val armed: Boolean,
        val inForeground: Boolean,
        val statusMode: OverlayStatusMode,
        val tapExecuting: Boolean,
    )
}

/**
 * Custom Canvas view drawing Pilot: rounded white friendly shape with two blinking eyes
 * plus ambient glow ring and tap-ripple pulse.
 */
private class FloatingMascotHeadView(context: Context) : View(context) {

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0A0F1C") }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val bodyRect = RectF()
    private var phase = 0f
    private var blinkFactor = 1f
    private var pulseProgress = 1f
    private var eyeShiftX = 0f
    private var eyeShiftY = 0f

    private var isWorking = false
    private var isBanking = false
    private var isMuted = false

    private val loopAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            phase = it.animatedValue as Float
            // Periodic natural blink near phase 5.6..6.1
            blinkFactor = if (phase > 5.75f && phase < 6.1f) {
                val mid = (phase - 5.925f) / 0.175f
                abs(mid).coerceIn(0.12f, 1f)
            } else {
                1f
            }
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

    fun setVisualMode(working: Boolean, banking: Boolean, muted: Boolean) {
        isWorking = working
        isBanking = banking
        isMuted = muted
        invalidate()
    }

    fun lookToward(dx: Float, dy: Float) {
        eyeShiftX = dx.coerceIn(-3f, 3f)
        eyeShiftY = dy.coerceIn(-3f, 3f)
        invalidate()
    }

    fun triggerTapPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520L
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
        val bobY = sin(phase.toDouble()).toFloat() * (height * 0.045f)

        val glowColor = when {
            isBanking -> Color.parseColor("#66FBBF24")
            isMuted -> Color.parseColor("#55F59E0B")
            isWorking -> Color.parseColor("#9938BDF8")
            else -> Color.parseColor("#772563EB")
        }
        glowPaint.color = glowColor
        canvas.drawCircle(cx, cy + bobY, width * 0.44f, glowPaint)

        if (pulseProgress < 0.99f) {
            val alpha = ((1f - pulseProgress) * 230).roundToInt().coerceIn(0, 255)
            pulsePaint.color = Color.argb(alpha, 56, 189, 248)
            canvas.drawCircle(cx, cy + bobY, width * (0.34f + 0.14f * pulseProgress), pulsePaint)
        }

        val w = width * 0.64f
        val h = height * 0.56f
        bodyRect.set(
            cx - w / 2f,
            cy + bobY - h / 2f,
            cx + w / 2f,
            cy + bobY + h / 2f,
        )
        val corner = h * 0.46f
        canvas.drawRoundRect(bodyRect, corner, corner, bodyPaint)

        // Two expressive eyes
        val eyeSpacing = w * 0.22f
        val eyeRadiusX = w * 0.095f
        val eyeRadiusY = (h * 0.15f) * (if (isMuted) 0.42f else blinkFactor)
        val eyeCenterY = cy + bobY - h * 0.03f + eyeShiftY

        canvas.drawOval(
            cx - eyeSpacing - eyeRadiusX + eyeShiftX,
            eyeCenterY - eyeRadiusY,
            cx - eyeSpacing + eyeRadiusX + eyeShiftX,
            eyeCenterY + eyeRadiusY,
            eyePaint,
        )
        canvas.drawOval(
            cx + eyeSpacing - eyeRadiusX + eyeShiftX,
            eyeCenterY - eyeRadiusY,
            cx + eyeSpacing + eyeRadiusX + eyeShiftX,
            eyeCenterY + eyeRadiusY,
            eyePaint,
        )

        if (blinkFactor > 0.6f && !isMuted) {
            val sp = eyeRadiusX * 0.36f
            canvas.drawCircle(cx - eyeSpacing - sp * 0.5f + eyeShiftX, eyeCenterY - eyeRadiusY * 0.35f, sp, sparklePaint)
            canvas.drawCircle(cx + eyeSpacing - sp * 0.5f + eyeShiftX, eyeCenterY - eyeRadiusY * 0.35f, sp, sparklePaint)
        }
    }
}
