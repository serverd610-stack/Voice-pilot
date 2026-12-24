package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.hardware.display.DisplayManager
import android.provider.Settings
import com.example.overlay.FloatingMascotOverlayController
import com.example.safety.BankingAppBlocker
import com.example.safety.SafetyPolicyGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private const val TAG = "VoicePilotA11y"

class VoicePilotAccessibilityService : AccessibilityService(), AccessibilityServiceDelegate {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null

    private var fallbackMascotOverlay: FloatingMascotOverlayController? = null
    private var confirmOverlayView: View? = null
    private var confirmDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var lastEventPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WindowManager::class.java)
        fallbackMascotOverlay = FloatingMascotOverlayController(
            context = this,
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        ).apply {
            startObserving(shouldManageWindow = { !Settings.canDrawOverlays(this@VoicePilotAccessibilityService) })
        }
        AccessibilityBridge.attachService(this)
        Log.d(TAG, "VoicePilotAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = rootInActiveWindow?.packageName?.toString()
            ?: event?.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            lastEventPackage = pkg
            val banking = BankingAppBlocker.isBankingPackage(pkg)
            AccessibilityBridge.updateForegroundPackage(pkg, banking)
        }
    }

    override fun onInterrupt() {
        AccessibilityBridge.triggerStopFromOverlay()
        removeAllOverlays()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        removeAllOverlays()
        AccessibilityBridge.detachService(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        removeAllOverlays()
        AccessibilityBridge.detachService(this)
        super.onDestroy()
    }

    override fun currentForegroundPackage(): String? {
        return rootInActiveWindow?.packageName?.toString() ?: lastEventPackage
    }

    override suspend fun inspectTapTarget(
        targetLabel: String,
        xNorm: Double?,
        yNorm: Double?,
    ): String? = withContext(Dispatchers.Main.immediate) {
        val root = rootInActiveWindow ?: return@withContext null
        val matched = if (targetLabel.isNotBlank()) {
            findNodeByLabel(root, targetLabel)
        } else if (xNorm != null && yNorm != null) {
            val (px, py) = normalizedToScreen(xNorm, yNorm)
            findNodeAtPoint(root, px, py)
        } else {
            null
        }
        matched?.let { describeNode(it) }
    }

    override suspend fun performTap(
        targetLabel: String,
        xNorm: Double?,
        yNorm: Double?,
    ): AccessibilityActionOutcome = withContext(Dispatchers.Main.immediate) {
        val pkg = currentForegroundPackage()
        if (BankingAppBlocker.isBankingPackage(pkg)) {
            return@withContext AccessibilityActionOutcome(
                success = false,
                blocked = true,
                message = BankingAppBlocker.blockedReason(pkg.orEmpty()),
            )
        }

        val root = rootInActiveWindow
        if (root != null && targetLabel.isNotBlank()) {
            val node = findNodeByLabel(root, targetLabel)
            if (node != null) {
                if (isPasswordNode(node)) {
                    return@withContext AccessibilityActionOutcome(
                        success = false,
                        blocked = true,
                        message = "Blocked: cannot tap or interact with password fields.",
                    )
                }
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) {
                    AccessibilityBridge.notifyTapPoint(
                        xPx = bounds.centerX().toFloat(),
                        yPx = bounds.centerY().toFloat(),
                        label = targetLabel,
                        executing = true,
                    )
                    delay(340L)
                }
                try {
                    val clickable = findClickableAncestor(node)
                    if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@withContext AccessibilityActionOutcome(
                            success = true,
                            message = "Tapped '${describeNode(clickable).ifBlank { targetLabel }}' in ${pkg ?: "active app"}",
                        )
                    }
                    if (!bounds.isEmpty) {
                        val dispatched = dispatchTapGesture(bounds.centerX().toFloat(), bounds.centerY().toFloat())
                        return@withContext if (dispatched) {
                            AccessibilityActionOutcome(
                                success = true,
                                message = "Tapped '$targetLabel' at (${bounds.centerX()}, ${bounds.centerY()})",
                            )
                        } else {
                            AccessibilityActionOutcome(false, message = "Tap gesture failed for '$targetLabel'.")
                        }
                    }
                } finally {
                    AccessibilityBridge.clearTapExecuting()
                }
            }
        }

        if (xNorm != null && yNorm != null) {
            val (px, py) = normalizedToScreen(xNorm, yNorm)
            if (root != null) {
                val nodeAtPoint = findNodeAtPoint(root, px, py)
                if (nodeAtPoint != null && isPasswordNode(nodeAtPoint)) {
                    return@withContext AccessibilityActionOutcome(
                        success = false,
                        blocked = true,
                        message = "Blocked: target coordinates point to a password field.",
                    )
                }
            }
            AccessibilityBridge.notifyTapPoint(
                xPx = px.toFloat(),
                yPx = py.toFloat(),
                label = targetLabel,
                executing = true,
            )
            delay(340L)
            val dispatched = try {
                dispatchTapGesture(px.toFloat(), py.toFloat())
            } finally {
                AccessibilityBridge.clearTapExecuting()
            }
            return@withContext if (dispatched) {
                AccessibilityActionOutcome(
                    success = true,
                    message = "Tapped coordinates ($px, $py) in ${pkg ?: "active app"}",
                )
            } else {
                AccessibilityActionOutcome(false, message = "Tap gesture failed at ($px, $py).")
            }
        }

        AccessibilityActionOutcome(
            success = false,
            message = "Could not find UI element '$targetLabel' on screen.",
        )
    }

    override suspend fun performScroll(
        direction: String,
        amount: String?,
    ): AccessibilityActionOutcome = withContext(Dispatchers.Main.immediate) {
        val pkg = currentForegroundPackage()
        if (BankingAppBlocker.isBankingPackage(pkg)) {
            return@withContext AccessibilityActionOutcome(
                success = false,
                blocked = true,
                message = BankingAppBlocker.blockedReason(pkg.orEmpty()),
            )
        }

        val (width, height) = resolveScreenSize()
        val cx = width / 2f
        val spanFraction = when {
            direction.equals("top", ignoreCase = true) || direction.equals("bottom", ignoreCase = true) -> 0.65f
            amount.equals("large", ignoreCase = true) -> 0.55f
            amount.equals("small", ignoreCase = true) -> 0.25f
            else -> 0.40f
        }
        val halfSpan = (height * spanFraction) / 2f
        val midY = height * 0.5f

        val (startY, endY) = when (direction.lowercase()) {
            "up", "top" -> (midY - halfSpan) to (midY + halfSpan) // finger moves down -> content scrolls up
            else -> (midY + halfSpan) to (midY - halfSpan) // finger moves up -> content scrolls down
        }

        val path = Path().apply {
            moveTo(cx, startY.coerceIn(40f, height - 40f))
            lineTo(cx, endY.coerceIn(40f, height - 40f))
        }
        val ok = dispatchPathGesture(path, durationMs = 340L)
        if (ok) {
            AccessibilityActionOutcome(
                success = true,
                message = "Scrolled $direction in ${pkg ?: "active app"}",
            )
        } else {
            AccessibilityActionOutcome(false, message = "Scroll gesture failed.")
        }
    }

    override suspend fun performTypeText(
        targetField: String,
        text: String,
    ): AccessibilityActionOutcome = withContext(Dispatchers.Main.immediate) {
        val pkg = currentForegroundPackage()
        if (BankingAppBlocker.isBankingPackage(pkg)) {
            return@withContext AccessibilityActionOutcome(
                success = false,
                blocked = true,
                message = BankingAppBlocker.blockedReason(pkg.orEmpty()),
            )
        }

        val root = rootInActiveWindow
            ?: return@withContext AccessibilityActionOutcome(false, message = "No active window to type into.")

        val targetNode = findEditableTarget(root, targetField)
            ?: return@withContext AccessibilityActionOutcome(
                success = false,
                message = "No editable text field found on screen.",
            )

        if (isPasswordNode(targetNode)) {
            return@withContext AccessibilityActionOutcome(
                success = false,
                blocked = true,
                message = "Blocked: cannot type into password or PIN fields.",
            )
        }

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typed = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (typed) {
            AccessibilityActionOutcome(
                success = true,
                message = "Typed text into ${describeNode(targetNode).ifBlank { targetField }}",
            )
        } else {
            AccessibilityActionOutcome(false, message = "Active field rejected automated text entry.")
        }
    }

    override suspend fun performBack(): AccessibilityActionOutcome = withContext(Dispatchers.Main.immediate) {
        val ok = performGlobalAction(GLOBAL_ACTION_BACK)
        if (ok) {
            AccessibilityActionOutcome(success = true, message = "Navigated back.")
        } else {
            AccessibilityActionOutcome(false, message = "Global back action failed.")
        }
    }

    override fun updateSessionOverlay(armed: Boolean, bankingBlocked: Boolean) {
        mainHandler.post {
            if (!armed) {
                fallbackMascotOverlay?.hide()
                dismissConfirmOverlayInternal(approved = false)
            }
        }
    }

    override suspend fun requestOverlayConfirmation(
        categoryLabel: String,
        summary: String,
        detail: String,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        dismissConfirmOverlayInternal(approved = false)
        val deferred = CompletableDeferred<Boolean>()
        confirmDeferred = deferred
        showConfirmOverlay(categoryLabel, summary, detail, deferred)
        try {
            deferred.await()
        } finally {
            removeConfirmOverlay()
            if (confirmDeferred === deferred) {
                confirmDeferred = null
            }
        }
    }

    override fun dismissOverlayConfirmation() {
        mainHandler.post {
            dismissConfirmOverlayInternal(approved = false)
        }
    }

    private fun showConfirmOverlay(
        categoryLabel: String,
        summary: String,
        detail: String,
        deferred: CompletableDeferred<Boolean>,
    ) {
        val wm = windowManager ?: run {
            deferred.complete(false)
            return
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5111827"))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(2), Color.parseColor("#38BDF8"))
            }
        }

        val badge = TextView(this).apply {
            text = "CONFIRM ${categoryLabel.uppercase()}"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
        }
        val title = TextView(this).apply {
            text = summary
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(6))
        }
        val body = TextView(this).apply {
            text = detail
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            setPadding(0, 0, 0, dp(16))
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val cancelBtn = Button(this).apply {
            text = "Cancel"
            setTextColor(Color.parseColor("#E2E8F0"))
            minHeight = dp(48)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#1E293B"))
            setOnClickListener {
                deferred.complete(false)
                removeConfirmOverlay()
            }
        }

        val approveBtn = Button(this).apply {
            text = "Confirm"
            setTextColor(Color.parseColor("#002438"))
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(48)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
            setOnClickListener {
                deferred.complete(true)
                removeConfirmOverlay()
            }
        }

        val approveLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginStart = dp(10)
        }
        buttonRow.addView(cancelBtn)
        buttonRow.addView(approveBtn, approveLp)

        card.addView(badge)
        card.addView(title)
        card.addView(body)
        card.addView(buttonRow)

        val params = WindowManager.LayoutParams(
            dp(340),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            dimAmount = 0.65f
        }

        runCatching {
            wm.addView(card, params)
            confirmOverlayView = card
        }.onFailure {
            Log.e(TAG, "Failed showing confirmation overlay", it)
            deferred.complete(false)
        }
    }

    private fun dismissConfirmOverlayInternal(approved: Boolean) {
        confirmDeferred?.complete(approved)
        confirmDeferred = null
        removeConfirmOverlay()
    }

    private fun removeConfirmOverlay() {
        val view = confirmOverlayView ?: return
        confirmOverlayView = null
        runCatching { windowManager?.removeViewImmediate(view) }
    }

    private fun removeAllOverlays() {
        fallbackMascotOverlay?.stopObserving()
        fallbackMascotOverlay = null
        mainHandler.post {
            dismissConfirmOverlayInternal(approved = false)
        }
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchPathGesture(path, durationMs = 65L)
    }

    private suspend fun dispatchPathGesture(path: Path, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build()
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                mainHandler,
            )
            if (!accepted && cont.isActive) {
                cont.resume(false)
            }
        }

    private fun findNodeByLabel(root: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        val query = label.trim().lowercase()
        if (query.isEmpty()) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var partialMatch: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim()?.lowercase().orEmpty()
                } else {
                    ""
                }
                if (text == query || desc == query || hint == query) {
                    return node
                }
                if (partialMatch == null &&
                    (text.contains(query) || desc.contains(query) || hint.contains(query))
                ) {
                    partialMatch = node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return partialMatch
    }

    private fun findNodeAtPoint(root: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var smallestMatch: AccessibilityNodeInfo? = null
        var smallestArea = Long.MAX_VALUE
        val rect = Rect()

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
                if (rect.contains(x, y)) {
                    val area = rect.width().toLong() * rect.height().toLong()
                    if (area in 1 until smallestArea) {
                        smallestArea = area
                        smallestMatch = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return smallestMatch
    }

    private fun findEditableTarget(root: AccessibilityNodeInfo, targetField: String): AccessibilityNodeInfo? {
        val query = targetField.trim().lowercase()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var firstEditable: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEditable) {
                if (firstEditable == null) firstEditable = node
                if (query.isNotEmpty()) {
                    val combined = describeNode(node).lowercase()
                    if (combined.contains(query)) {
                        return node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }

        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        return firstEditable
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var curr: AccessibilityNodeInfo? = node
        var depth = 0
        while (curr != null && depth < 6) {
            if (curr.isClickable) return curr
            curr = curr.parent
            depth++
        }
        return null
    }

    private fun isPasswordNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val inputType = node.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                )
        ) {
            return true
        }
        if (cls == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }

        val descriptor = describeNode(node)
        return SafetyPolicyGate.isPasswordDescriptor(descriptor)
    }

    private fun describeNode(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        }
        node.viewIdResourceName?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        return parts.joinToString(" • ")
    }

    private fun normalizedToScreen(xNorm: Double, yNorm: Double): Pair<Int, Int> {
        val (w, h) = resolveScreenSize()
        val px = (xNorm.coerceIn(0.0, 1.0) * w).roundToInt().coerceIn(1, w - 1)
        val py = (yNorm.coerceIn(0.0, 1.0) * h).roundToInt().coerceIn(1, h - 1)
        return px to py
    }

    private fun resolveScreenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val displayManager = getSystemService(DisplayManager::class.java)
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (defaultDisplay != null) {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(metrics)
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                return metrics.widthPixels to metrics.heightPixels
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(720) to dm.heightPixels.coerceAtLeast(1280)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()
}
