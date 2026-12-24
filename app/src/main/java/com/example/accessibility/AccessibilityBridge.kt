package com.example.accessibility

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class AccessibilityActionOutcome(
    val success: Boolean,
    val blocked: Boolean = false,
    val message: String,
)

enum class OverlayStatusMode(val label: String) {
    IDLE("Ready"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    WORKING("Working"),
    SPEAKING("Speaking"),
    MUTED("Muted"),
    BANKING_BLOCKED("Banking Blocked"),
    STOPPED("Stopped"),
    ERROR("Error"),
}

data class TapTargetPoint(
    val id: String = UUID.randomUUID().toString(),
    val xPx: Float,
    val yPx: Float,
    val label: String,
)

interface AccessibilityServiceDelegate {
    fun currentForegroundPackage(): String?
    suspend fun inspectTapTarget(targetLabel: String, xNorm: Double?, yNorm: Double?): String?
    suspend fun performTap(targetLabel: String, xNorm: Double?, yNorm: Double?): AccessibilityActionOutcome
    suspend fun performScroll(direction: String, amount: String?): AccessibilityActionOutcome
    suspend fun performTypeText(targetField: String, text: String): AccessibilityActionOutcome
    suspend fun performBack(): AccessibilityActionOutcome
    fun updateSessionOverlay(armed: Boolean, bankingBlocked: Boolean)
    suspend fun requestOverlayConfirmation(
        categoryLabel: String,
        summary: String,
        detail: String,
    ): Boolean?
    fun dismissOverlayConfirmation()
}

/**
 * Coordinates between VoiceAssistantViewModel / AssistantActionExecutor,
 * FloatingMascotOverlay (persistent holographic arrow), and VoicePilotAccessibilityService.
 * Device control stays strictly OFF unless the service is enabled in Android Settings
 * AND a voice session is active.
 */
object AccessibilityBridge {

    private var delegate: AccessibilityServiceDelegate? = null
    private var stopSessionCallback: (() -> Unit)? = null
    private var toggleSessionCallback: (() -> Unit)? = null

    private val _isServiceEnabled = MutableStateFlow(false)
    val isServiceEnabled: StateFlow<Boolean> = _isServiceEnabled.asStateFlow()

    private val _isSessionArmed = MutableStateFlow(false)
    val isSessionArmed: StateFlow<Boolean> = _isSessionArmed.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(true)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _overlayPermissionRevision = MutableStateFlow(0)
    val overlayPermissionRevision: StateFlow<Int> = _overlayPermissionRevision.asStateFlow()

    private val _foregroundPackage = MutableStateFlow<String?>(null)
    val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

    private val _isBankingForeground = MutableStateFlow(false)
    val isBankingForeground: StateFlow<Boolean> = _isBankingForeground.asStateFlow()

    private val _overlayStatusMode = MutableStateFlow(OverlayStatusMode.IDLE)
    val overlayStatusMode: StateFlow<OverlayStatusMode> = _overlayStatusMode.asStateFlow()

    private val _overlayAudioLevel = MutableStateFlow(0f)
    val overlayAudioLevel: StateFlow<Float> = _overlayAudioLevel.asStateFlow()

    private val _tapTargetEvent = MutableStateFlow<TapTargetPoint?>(null)
    val tapTargetEvent: StateFlow<TapTargetPoint?> = _tapTargetEvent.asStateFlow()

    private val _isTapExecuting = MutableStateFlow(false)
    val isTapExecuting: StateFlow<Boolean> = _isTapExecuting.asStateFlow()

    fun attachService(service: AccessibilityServiceDelegate) {
        delegate = service
        _isServiceEnabled.value = true
        service.updateSessionOverlay(_isSessionArmed.value, _isBankingForeground.value)
    }

    fun detachService(service: AccessibilityServiceDelegate) {
        if (delegate === service) {
            delegate = null
        }
        _isServiceEnabled.value = false
        _foregroundPackage.value = null
        _isBankingForeground.value = false
    }

    fun registerToggleCallback(onToggle: (() -> Unit)?) {
        toggleSessionCallback = onToggle
    }

    fun notifyOverlayPermissionChanged() {
        _overlayPermissionRevision.value = _overlayPermissionRevision.value + 1
    }

    fun updateOverlayAudioLevel(level: Float) {
        _overlayAudioLevel.value = level.coerceIn(0f, 1f)
    }

    fun setSessionArmed(armed: Boolean, onStopRequested: (() -> Unit)? = null) {
        _isSessionArmed.value = armed
        stopSessionCallback = if (armed) onStopRequested else null
        if (!armed) {
            _overlayAudioLevel.value = 0f
            _tapTargetEvent.value = null
            _isTapExecuting.value = false
            if (_overlayStatusMode.value != OverlayStatusMode.ERROR &&
                _overlayStatusMode.value != OverlayStatusMode.STOPPED
            ) {
                _overlayStatusMode.value = OverlayStatusMode.IDLE
            }
        }
        delegate?.updateSessionOverlay(armed, _isBankingForeground.value)
        if (!armed) {
            delegate?.dismissOverlayConfirmation()
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        _isAppInForeground.value = inForeground
        delegate?.updateSessionOverlay(_isSessionArmed.value, _isBankingForeground.value)
    }

    fun updateOverlayStatus(mode: OverlayStatusMode) {
        if (_isBankingForeground.value && _isSessionArmed.value && mode != OverlayStatusMode.WORKING) {
            _overlayStatusMode.value = OverlayStatusMode.BANKING_BLOCKED
        } else {
            _overlayStatusMode.value = mode
        }
    }

    fun notifyTapPoint(xPx: Float, yPx: Float, label: String, executing: Boolean) {
        _isTapExecuting.value = executing
        _tapTargetEvent.value = TapTargetPoint(xPx = xPx, yPx = yPx, label = label)
    }

    fun clearTapExecuting() {
        _isTapExecuting.value = false
    }

    fun triggerToggleFromOverlay() {
        val cb = toggleSessionCallback
        if (cb != null) {
            cb.invoke()
        } else if (_isSessionArmed.value) {
            triggerStopFromOverlay()
        }
    }

    fun triggerStopFromOverlay() {
        val cb = stopSessionCallback
        setSessionArmed(false, null)
        _overlayStatusMode.value = OverlayStatusMode.STOPPED
        cb?.invoke()
    }

    fun updateForegroundPackage(packageName: String?, bankingBlocked: Boolean) {
        _foregroundPackage.value = packageName
        _isBankingForeground.value = bankingBlocked
        if (bankingBlocked && _isSessionArmed.value) {
            _overlayStatusMode.value = OverlayStatusMode.BANKING_BLOCKED
        } else if (!bankingBlocked && _overlayStatusMode.value == OverlayStatusMode.BANKING_BLOCKED) {
            _overlayStatusMode.value = if (_isSessionArmed.value) {
                OverlayStatusMode.LISTENING
            } else {
                OverlayStatusMode.IDLE
            }
        }
        delegate?.updateSessionOverlay(_isSessionArmed.value, bankingBlocked)
    }

    fun isExternalControlActive(ownPackageName: String): Boolean {
        val activeDelegate = delegate ?: return false
        if (!_isServiceEnabled.value || !_isSessionArmed.value) return false
        val fg = activeDelegate.currentForegroundPackage()
        return fg != null && fg != ownPackageName
    }

    fun currentForegroundPackage(): String? = delegate?.currentForegroundPackage() ?: _foregroundPackage.value

    suspend fun inspectTapTarget(targetLabel: String, xNorm: Double?, yNorm: Double?): String? {
        return delegate?.inspectTapTarget(targetLabel, xNorm, yNorm)
    }

    suspend fun performTap(
        targetLabel: String,
        xNorm: Double?,
        yNorm: Double?,
    ): AccessibilityActionOutcome {
        val active = delegate
            ?: return AccessibilityActionOutcome(false, message = "Accessibility service is not enabled in Settings.")
        if (!_isSessionArmed.value) {
            return AccessibilityActionOutcome(false, message = "Accessibility control is stopped because no voice session is active.")
        }
        return active.performTap(targetLabel, xNorm, yNorm)
    }

    suspend fun performScroll(direction: String, amount: String?): AccessibilityActionOutcome {
        val active = delegate
            ?: return AccessibilityActionOutcome(false, message = "Accessibility service is not enabled in Settings.")
        if (!_isSessionArmed.value) {
            return AccessibilityActionOutcome(false, message = "Accessibility control is stopped because no voice session is active.")
        }
        return active.performScroll(direction, amount)
    }

    suspend fun performTypeText(targetField: String, text: String): AccessibilityActionOutcome {
        val active = delegate
            ?: return AccessibilityActionOutcome(false, message = "Accessibility service is not enabled in Settings.")
        if (!_isSessionArmed.value) {
            return AccessibilityActionOutcome(false, message = "Accessibility control is stopped because no voice session is active.")
        }
        return active.performTypeText(targetField, text)
    }

    suspend fun performBack(): AccessibilityActionOutcome {
        val active = delegate
            ?: return AccessibilityActionOutcome(false, message = "Accessibility service is not enabled in Settings.")
        if (!_isSessionArmed.value) {
            return AccessibilityActionOutcome(false, message = "Accessibility control is stopped because no voice session is active.")
        }
        return active.performBack()
    }

    suspend fun requestOverlayConfirmation(
        categoryLabel: String,
        summary: String,
        detail: String,
    ): Boolean? {
        val active = delegate ?: return null
        return active.requestOverlayConfirmation(categoryLabel, summary, detail)
    }
}
