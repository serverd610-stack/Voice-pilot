package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.accessibility.AccessibilityBridge
import com.example.accessibility.OverlayStatusMode
import com.example.actions.ActionLogEntry
import com.example.actions.AssistantActionExecutor
import com.example.actions.WorkspaceDriver
import com.example.actions.WorkspaceNote
import com.example.actions.WorkspaceUiState
import com.example.ai.GeminiConfigurationException
import com.example.ai.GeminiConnectionException
import com.example.ai.GeminiLiveClient
import com.example.ai.InlineData
import com.example.ai.InlineDataPart
import com.example.ai.LiveServerContent
import com.example.ai.LiveServerError
import com.example.ai.LiveServerGoAway
import com.example.ai.LiveServerToolCall
import com.example.ai.LiveSession
import com.example.audio.LiveAudioEngine
import com.example.audio.VoiceAssistantService
import com.example.overlay.FloatingMascotOverlayController
import com.example.safety.PendingSafetyConfirmation
import com.example.safety.PolicyCheckResult
import com.example.screen.ScreenShareBus
import com.example.screen.ScreenShareService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "VoiceAssistantVM"
private const val SESSION_MAX_SECONDS = 600 // 10-minute auto-stop
private const val MAX_RECONNECT_ATTEMPTS = 3
private const val PREFS_NAME = "voicepilot_prefs"
private const val KEY_ONBOARDING_DONE = "onboarding_done"

enum class AppStage {
    POUCH,
    MASCOT_INTRO,
    GUIDED_SETUP,
    HOME,
}

enum class AppTab {
    VOICE,
    WORKSPACE,
    SAFETY,
}

enum class SpeakerRole {
    USER,
    ASSISTANT,
    SYSTEM,
}

enum class VoiceTurnState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR,
    STOPPED,
}

data class TranscriptMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: SpeakerRole,
    val text: String,
    val isStreaming: Boolean = false,
)

sealed interface SessionStatus {
    data object Idle : SessionStatus
    data class Connecting(val label: String = "Connecting…") : SessionStatus
    data object Active : SessionStatus
    data object Stopping : SessionStatus
    data class Stopped(val reason: String? = null) : SessionStatus
    data class Error(val message: String) : SessionStatus
}

class VoiceAssistantViewModel(
    application: Application,
    private val currentUserId: String = "local_user",
    private val userDisplayName: String? = null,
) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val onboardingPrefKey = "${KEY_ONBOARDING_DONE}_$currentUserId"
    private val geminiLiveClient = GeminiLiveClient(appContext)
    private val audioEngine = LiveAudioEngine(appContext)
    private val floatingMascotOverlay = FloatingMascotOverlayController(
        context = appContext,
        windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
    )

    private var hasManuallyReplayedIntro = false

    private val _appStage = MutableStateFlow(
        if (prefs.getBoolean(onboardingPrefKey, prefs.getBoolean(KEY_ONBOARDING_DONE, false))) {
            AppStage.HOME
        } else {
            AppStage.POUCH
        }
    )
    val appStage: StateFlow<AppStage> = _appStage.asStateFlow()

    private val _selectedTab = MutableStateFlow(AppTab.VOICE)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _sessionStatus = MutableStateFlow<SessionStatus>(SessionStatus.Idle)
    val sessionStatus: StateFlow<SessionStatus> = _sessionStatus.asStateFlow()

    private val _voiceTurnState = MutableStateFlow(VoiceTurnState.IDLE)
    val voiceTurnState: StateFlow<VoiceTurnState> = _voiceTurnState.asStateFlow()

    private val _selectedVoice = MutableStateFlow(GeminiLiveClient.AVAILABLE_VOICES.first())
    val selectedVoice: StateFlow<String> = _selectedVoice.asStateFlow()

    private val _remainingSeconds = MutableStateFlow(SESSION_MAX_SECONDS)
    val remainingSeconds: StateFlow<Int> = _remainingSeconds.asStateFlow()

    private val _transcripts = MutableStateFlow<List<TranscriptMessage>>(emptyList())
    val transcripts: StateFlow<List<TranscriptMessage>> = _transcripts.asStateFlow()

    private val _workspaceState = MutableStateFlow(WorkspaceUiState())
    val workspaceState: StateFlow<WorkspaceUiState> = _workspaceState.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingSafetyConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingSafetyConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _showScreenConsentDialog = MutableStateFlow(false)
    val showScreenConsentDialog: StateFlow<Boolean> = _showScreenConsentDialog.asStateFlow()

    val isMuted: StateFlow<Boolean> = audioEngine.isMuted
    val micLevel: StateFlow<Float> = audioEngine.micLevel
    val speakerLevel: StateFlow<Float> = audioEngine.speakerLevel
    val isScreenSharing: StateFlow<Boolean> = ScreenShareBus.isSharing
    val latestScreenPreview: StateFlow<ByteArray?> = ScreenShareBus.latestPreviewJpeg
    val screenShareError: StateFlow<String?> = ScreenShareBus.errorMessage
    val isAccessibilityEnabled: StateFlow<Boolean> = AccessibilityBridge.isServiceEnabled
    val isAccessibilityArmed: StateFlow<Boolean> = AccessibilityBridge.isSessionArmed
    val isBankingForeground: StateFlow<Boolean> = AccessibilityBridge.isBankingForeground
    val overlayStatusMode: StateFlow<OverlayStatusMode> = AccessibilityBridge.overlayStatusMode

    private var confirmationDeferred: CompletableDeferred<Boolean>? = null
    private var liveSession: LiveSession? = null
    private var receiveJob: Job? = null
    private var timerJob: Job? = null
    private var screenStreamJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    @Volatile
    private var userRequestedStop = false
    private var sawUserSpeechThisTurn = false

    init {
        floatingMascotOverlay.startObserving(
            shouldManageWindow = { Settings.canDrawOverlays(appContext) },
        )
        AccessibilityBridge.registerToggleCallback {
            toggleVoiceFromOverlay()
        }
        val savedVoice = prefs.getString("selected_voice", null)
        if (savedVoice in GeminiLiveClient.AVAILABLE_VOICES) {
            _selectedVoice.value = savedVoice!!
        }

        // Mirror audio energy into the persistent floating holographic arrow
        viewModelScope.launch {
            combine(audioEngine.micLevel, audioEngine.speakerLevel) { mic, spk ->
                maxOf(mic, spk)
            }.collect { level ->
                AccessibilityBridge.updateOverlayAudioLevel(level)
            }
        }

        // Transition LISTENING -> THINKING once the user finishes speaking a phrase
        viewModelScope.launch {
            audioEngine.isUserSpeaking.collect { speaking ->
                if (_sessionStatus.value !is SessionStatus.Active) return@collect
                if (audioEngine.isMuted.value) return@collect
                if (speaking) {
                    sawUserSpeechThisTurn = true
                    if (!audioEngine.isAudioPlaying.value && _voiceTurnState.value != VoiceTurnState.LISTENING) {
                        setTurnState(VoiceTurnState.LISTENING)
                    }
                } else if (sawUserSpeechThisTurn && !audioEngine.isAudioPlaying.value) {
                    sawUserSpeechThisTurn = false
                    setTurnState(VoiceTurnState.THINKING)
                }
            }
        }

        // Surface foreground microphone service failures explicitly
        viewModelScope.launch {
            VoiceAssistantService.lastError.collect { err ->
                if (!err.isNullOrBlank() &&
                    (_sessionStatus.value is SessionStatus.Active || _sessionStatus.value is SessionStatus.Connecting)
                ) {
                    VoiceAssistantService.clearError()
                    failSession(err)
                }
            }
        }
    }

    private val workspaceDriver = object : WorkspaceDriver {
        override fun onTap(targetLabel: String, xNorm: Double?, yNorm: Double?): String {
            val labelLower = targetLabel.lowercase()
            return when {
                labelLower.contains("send") -> {
                    val state = _workspaceState.value
                    val summary = "Sent to ${state.composerRecipient}: \"${state.composerMessage}\""
                    _workspaceState.update {
                        it.copy(
                            lastSentSummary = summary,
                            lastActionBanner = summary,
                        )
                    }
                    _selectedTab.value = AppTab.WORKSPACE
                    summary
                }
                labelLower.contains("delete") || labelLower.contains("remove") -> {
                    val current = _workspaceState.value
                    val victim = current.notes.firstOrNull { it.id == current.selectedNoteId }
                        ?: current.notes.lastOrNull()
                    if (victim != null) {
                        val remaining = current.notes.filterNot { it.id == victim.id }
                        _workspaceState.update {
                            it.copy(
                                notes = remaining,
                                selectedNoteId = remaining.firstOrNull()?.id,
                                lastActionBanner = "Deleted note '${victim.title}'",
                            )
                        }
                        _selectedTab.value = AppTab.WORKSPACE
                        "Deleted note '${victim.title}'"
                    } else {
                        "No notes available to delete."
                    }
                }
                labelLower.contains("pay") || labelLower.contains("invoice") || labelLower.contains("checkout") -> {
                    val amount = _workspaceState.value.pendingInvoiceAmount
                    _workspaceState.update {
                        it.copy(
                            invoicePaid = true,
                            lastActionBanner = "Paid invoice of $amount",
                        )
                    }
                    _selectedTab.value = AppTab.WORKSPACE
                    "Paid invoice of $amount"
                }
                labelLower.contains("workspace") -> {
                    _selectedTab.value = AppTab.WORKSPACE
                    "Switched to Workspace tab"
                }
                labelLower.contains("safety") || labelLower.contains("log") -> {
                    _selectedTab.value = AppTab.SAFETY
                    "Switched to Safety & Logs tab"
                }
                labelLower.contains("voice") -> {
                    _selectedTab.value = AppTab.VOICE
                    "Switched to Voice tab"
                }
                labelLower.contains("add note") || labelLower.contains("new note") -> {
                    val note = WorkspaceNote(
                        title = "Voice Note #${_workspaceState.value.notes.size + 1}",
                        body = "Created hands-free by VoicePilot",
                    )
                    _workspaceState.update {
                        it.copy(
                            notes = listOf(note) + it.notes,
                            selectedNoteId = note.id,
                            lastActionBanner = "Created new note '${note.title}'",
                        )
                    }
                    _selectedTab.value = AppTab.WORKSPACE
                    "Created '${note.title}'"
                }
                else -> {
                    val matchedNote = _workspaceState.value.notes.firstOrNull {
                        it.title.lowercase().contains(labelLower) || labelLower.contains(it.title.lowercase())
                    }
                    if (matchedNote != null) {
                        _workspaceState.update {
                            it.copy(
                                selectedNoteId = matchedNote.id,
                                lastActionBanner = "Selected '${matchedNote.title}'",
                            )
                        }
                        _selectedTab.value = AppTab.WORKSPACE
                        "Selected note '${matchedNote.title}'"
                    } else {
                        val coordInfo = if (xNorm != null && yNorm != null) {
                            " at (${"%.2f".format(xNorm)}, ${"%.2f".format(yNorm)})"
                        } else {
                            ""
                        }
                        val msg = "Tapped '${targetLabel.ifBlank { "Workspace item" }}'$coordInfo"
                        _workspaceState.update { it.copy(lastActionBanner = msg) }
                        msg
                    }
                }
            }
        }

        override fun onScroll(direction: String, amount: String?): String {
            val step = when (amount?.lowercase()) {
                "large" -> 2
                "small" -> 1
                else -> 1
            }
            val notes = _workspaceState.value.notes
            val maxIndex = (notes.size - 1).coerceAtLeast(0)
            val newIndex = when (direction.lowercase()) {
                "up" -> (_workspaceState.value.scrollIndex - step).coerceAtLeast(0)
                "top" -> 0
                "bottom" -> maxIndex
                else -> (_workspaceState.value.scrollIndex + step).coerceAtMost(maxIndex)
            }
            _workspaceState.update {
                it.copy(
                    scrollIndex = newIndex,
                    selectedNoteId = notes.getOrNull(newIndex)?.id ?: it.selectedNoteId,
                    lastActionBanner = "Scrolled $direction in Workspace",
                )
            }
            _selectedTab.value = AppTab.WORKSPACE
            return "Scrolled $direction in Workspace (item ${newIndex + 1} of ${notes.size})"
        }

        override fun onTypeText(targetField: String, text: String): String {
            val field = targetField.lowercase()
            _selectedTab.value = AppTab.WORKSPACE
            return when {
                field.contains("recipient") || field.contains("to") -> {
                    _workspaceState.update {
                        it.copy(
                            composerRecipient = text,
                            lastActionBanner = "Updated recipient to '$text'",
                        )
                    }
                    "Typed recipient '$text'"
                }
                field.contains("message") || field.contains("email") || field.contains("draft") -> {
                    _workspaceState.update {
                        it.copy(
                            composerMessage = text,
                            lastActionBanner = "Updated message draft",
                        )
                    }
                    "Typed message draft: \"$text\""
                }
                field.contains("search") -> {
                    _workspaceState.update {
                        it.copy(
                            searchQuery = text,
                            lastActionBanner = "Searched '$text'",
                        )
                    }
                    "Entered search query '$text'"
                }
                else -> {
                    val newNote = WorkspaceNote(title = "Dictated Note", body = text)
                    _workspaceState.update {
                        it.copy(
                            notes = listOf(newNote) + it.notes,
                            selectedNoteId = newNote.id,
                            lastActionBanner = "Added dictated note",
                        )
                    }
                    "Added note: \"$text\""
                }
            }
        }

        override fun onBack(): String {
            if (_showScreenConsentDialog.value) {
                _showScreenConsentDialog.value = false
                return "Dismissed screen share consent dialog"
            }
            return if (_selectedTab.value != AppTab.VOICE) {
                _selectedTab.value = AppTab.VOICE
                "Returned to Voice cockpit"
            } else {
                "Already on Voice cockpit"
            }
        }
    }

    private val actionExecutor = AssistantActionExecutor(
        context = appContext,
        workspaceDriver = workspaceDriver,
        requestUserConfirmation = { check, toolName ->
            awaitUserConfirmation(check, toolName)
        },
        onLogRecorded = { _ -> },
    )

    val actionLogs: StateFlow<List<ActionLogEntry>> = actionExecutor.actionLogs

    fun onPouchOpened() {
        _appStage.value = AppStage.MASCOT_INTRO
    }

    fun onMascotIntroNext() {
        _appStage.value = AppStage.GUIDED_SETUP
    }

    fun onGuidedSetupComplete() {
        hasManuallyReplayedIntro = false
        prefs.edit()
            .putBoolean(KEY_ONBOARDING_DONE, true)
            .putBoolean(onboardingPrefKey, true)
            .apply()
        _appStage.value = AppStage.HOME
    }

    fun stepBackOnboarding() {
        when (_appStage.value) {
            AppStage.MASCOT_INTRO -> _appStage.value = AppStage.POUCH
            AppStage.GUIDED_SETUP -> _appStage.value = AppStage.MASCOT_INTRO
            else -> Unit
        }
    }

    fun replayIntro() {
        hasManuallyReplayedIntro = true
        _appStage.value = AppStage.POUCH
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
    }

    fun selectVoice(voiceName: String) {
        _selectedVoice.value = voiceName
        prefs.edit().putString("selected_voice", voiceName).apply()
    }

    fun dismissError() {
        if (_sessionStatus.value is SessionStatus.Error) {
            _sessionStatus.value = SessionStatus.Idle
            setTurnState(VoiceTurnState.IDLE)
        }
    }

    fun reportPermissionError(message: String) {
        _sessionStatus.value = SessionStatus.Error(message)
        setTurnState(VoiceTurnState.ERROR)
        appendSystemMessage(message)
    }

    suspend fun prepareForSignOut() {
        cleanupSessionResources()
        if (isScreenSharing.value) {
            runCatching { stopScreenShareService() }
        }
    }

    fun toggleMute() {
        val nextMuted = !audioEngine.isMuted.value
        audioEngine.setMuted(nextMuted)
        if (nextMuted) {
            AccessibilityBridge.updateOverlayStatus(OverlayStatusMode.MUTED)
            updateVoiceServiceNotification("Muted")
        } else if (_sessionStatus.value is SessionStatus.Active) {
            setTurnState(VoiceTurnState.LISTENING)
        }
    }

    fun requestScreenShareConsent() {
        _showScreenConsentDialog.value = true
    }

    fun dismissScreenShareConsent() {
        _showScreenConsentDialog.value = false
    }

    fun startScreenShareService(resultCode: Int, data: Intent) {
        _showScreenConsentDialog.value = false
        val intent = ScreenShareService.startIntent(appContext, resultCode, data)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.startForegroundService(intent)
        } else {
            appContext.startService(intent)
        }
    }

    fun stopScreenShareService() {
        runCatching {
            appContext.startService(ScreenShareService.stopIntent(appContext))
        }
    }

    fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            appContext.startActivity(intent)
        }.onFailure {
            val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(fallback)
        }
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    fun goToHomeScreen() {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    private fun toggleVoiceFromOverlay() {
        val current = _sessionStatus.value
        if (current is SessionStatus.Active || current is SessionStatus.Connecting) {
            stopSession("Stopped from floating arrow.")
        } else {
            startVoiceSession()
        }
    }

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startVoiceSession() {
        val current = _sessionStatus.value
        if (current is SessionStatus.Connecting || current is SessionStatus.Active) return

        if (!hasRecordAudioPermission()) {
            reportPermissionError("Microphone permission is required for real-time voice conversation.")
            return
        }

        userRequestedStop = false
        reconnectAttempt = 0
        sawUserSpeechThisTurn = false
        reconnectJob?.cancel()
        reconnectJob = null

        viewModelScope.launch {
            _sessionStatus.value = SessionStatus.Connecting("Connecting…")
            setTurnState(VoiceTurnState.THINKING)
            _remainingSeconds.value = SESSION_MAX_SECONDS
            audioEngine.setMuted(false)

            // 1. Start microphone foreground service first so capture remains valid across apps
            startVoiceForegroundService("Connecting…")

            try {
                val session = geminiLiveClient.connect(_selectedVoice.value)
                liveSession = session

                // 2. Start bidirectional microphone capture and speaker output
                audioEngine.start(
                    scope = viewModelScope,
                    onAudioChunk = { pcmBytes ->
                        val activeSession = liveSession
                        if (activeSession != null && !activeSession.isClosed()) {
                            activeSession.sendAudioRealtime(
                                InlineData(pcmBytes, "audio/pcm;rate=16000")
                            )
                        }
                    },
                    onUserSpeechDuringPlayback = {
                        viewModelScope.launch {
                            finalizeStreamingBubble(SpeakerRole.ASSISTANT)
                            if (!audioEngine.isMuted.value) {
                                setTurnState(VoiceTurnState.LISTENING)
                            }
                        }
                    },
                    onCaptureError = { err ->
                        viewModelScope.launch {
                            if (!userRequestedStop) {
                                failSession(err.localizedMessage ?: "Microphone capture failed unexpectedly.")
                            }
                        }
                    },
                )

                _sessionStatus.value = SessionStatus.Active
                AccessibilityBridge.setSessionArmed(true) {
                    stopSession("Session stopped from floating control.")
                }
                setTurnState(VoiceTurnState.LISTENING)
                appendSystemMessage("Connected to Gemini ${GeminiLiveClient.MODEL_NAME} (${_selectedVoice.value}). Listening continuously.")

                // 3. Receive Gemini Live audio, transcripts, tool calls, and errors
                startReceiving(session)

                // 4. Forward 1 FPS screen-share frames when active
                startScreenFrameForwarding()

                // 5. Enforce 10-minute safety auto-stop timer
                startAutoStopTimer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeminiConfigurationException) {
                Log.e(TAG, "Gemini configuration error", e)
                failSession(e.message ?: "Missing GEMINI_API_KEY configuration.")
            } catch (e: GeminiConnectionException) {
                Log.e(TAG, "Gemini connection error", e)
                failSession(e.message ?: "Could not connect to Gemini Live API.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Gemini Live session", e)
                failSession(e.localizedMessage ?: "Could not start real-time voice session.")
            }
        }
    }

    fun stopSession(reason: String? = null) {
        if (_sessionStatus.value is SessionStatus.Idle && liveSession == null) return
        if (_sessionStatus.value is SessionStatus.Stopped && liveSession == null) return

        userRequestedStop = true
        reconnectJob?.cancel()
        reconnectJob = null

        viewModelScope.launch {
            _sessionStatus.value = SessionStatus.Stopping
            cleanupSessionResources()
            if (isScreenSharing.value) {
                stopScreenShareService()
            }
            val msg = reason?.takeIf { it.isNotBlank() } ?: "Microphone released • Voice session stopped."
            appendSystemMessage(msg)
            setTurnState(VoiceTurnState.STOPPED)
            _sessionStatus.value = SessionStatus.Stopped(msg)
        }
    }

    private fun failSession(message: String) {
        userRequestedStop = true
        reconnectJob?.cancel()
        reconnectJob = null
        viewModelScope.launch {
            cleanupSessionResources()
            if (isScreenSharing.value) {
                stopScreenShareService()
            }
            appendSystemMessage("Error: $message")
            setTurnState(VoiceTurnState.ERROR)
            _sessionStatus.value = SessionStatus.Error(message)
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (userRequestedStop) return
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            failSession("Connection lost after $MAX_RECONNECT_ATTEMPTS attempts: $reason")
            return
        }

        reconnectAttempt++
        val attempt = reconnectAttempt
        val delayMs = when (attempt) {
            1 -> 1_200L
            2 -> 2_400L
            else -> 4_000L
        }

        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            val oldSession = liveSession
            liveSession = null
            receiveJob?.cancel()
            receiveJob = null
            if (oldSession != null) {
                runCatching { oldSession.close() }
            }

            _sessionStatus.value = SessionStatus.Connecting("Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)…")
            setTurnState(VoiceTurnState.THINKING)
            updateVoiceServiceNotification("Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)…")
            appendSystemMessage("Connection interrupted. Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)…")

            delay(delayMs)
            if (userRequestedStop) return@launch

            try {
                val newSession = geminiLiveClient.connect(_selectedVoice.value)
                liveSession = newSession
                reconnectAttempt = 0
                _sessionStatus.value = SessionStatus.Active
                setTurnState(if (audioEngine.isMuted.value) VoiceTurnState.IDLE else VoiceTurnState.LISTENING)
                if (audioEngine.isMuted.value) {
                    AccessibilityBridge.updateOverlayStatus(OverlayStatusMode.MUTED)
                }
                appendSystemMessage("Reconnected to Gemini ${GeminiLiveClient.MODEL_NAME}. Listening resumed.")
                startReceiving(newSession)
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeminiConfigurationException) {
                failSession(e.message ?: "Missing GEMINI_API_KEY.")
            } catch (e: Exception) {
                Log.w(TAG, "Reconnect attempt $attempt failed", e)
                scheduleReconnect(e.localizedMessage ?: reason)
            }
        }
    }

    fun sendQuickTextPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val session = liveSession ?: return
        if (session.isClosed()) return

        viewModelScope.launch {
            try {
                appendFinalMessage(SpeakerRole.USER, trimmed)
                setTurnState(VoiceTurnState.THINKING)
                session.send(trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send text prompt", e)
                failSession(e.localizedMessage ?: "Failed to send message.")
            }
        }
    }

    fun resolveSafetyConfirmation(approved: Boolean) {
        _pendingConfirmation.value = null
        confirmationDeferred?.complete(approved)
        confirmationDeferred = null
    }

    // Direct workspace UI interactions
    fun onWorkspaceSelectNote(noteId: String) {
        _workspaceState.update { it.copy(selectedNoteId = noteId) }
    }

    fun onWorkspaceUpdateMessage(recipient: String, message: String) {
        _workspaceState.update {
            it.copy(composerRecipient = recipient, composerMessage = message)
        }
    }

    fun onWorkspaceUpdatePasswordDemo(value: String) {
        _workspaceState.update { it.copy(passwordDemoValue = value) }
    }

    fun onWorkspaceTriggerGuardedAction(toolName: String, target: String, category: String) {
        viewModelScope.launch {
            val check = com.example.safety.SafetyPolicyGate.evaluate(
                toolName = toolName,
                target = target,
                declaredCategory = category,
            )
            when (check) {
                is PolicyCheckResult.BlockedPassword -> {
                    _workspaceState.update { it.copy(lastActionBanner = check.reason) }
                }
                is PolicyCheckResult.RequiresConfirmation -> {
                    val approved = awaitUserConfirmation(check, toolName)
                    if (approved) {
                        workspaceDriver.onTap(target, null, null)
                    } else {
                        _workspaceState.update { it.copy(lastActionBanner = "Cancelled: ${check.summary}") }
                    }
                }
                PolicyCheckResult.Allowed -> workspaceDriver.onTap(target, null, null)
            }
        }
    }

    private fun startReceiving(session: LiveSession) {
        receiveJob?.cancel()
        receiveJob = viewModelScope.launch {
            var sawErrorEvent = false
            try {
                session.receive().collect { message ->
                    when (message) {
                        is LiveServerContent -> {
                            if (message.interrupted) {
                                audioEngine.clearPlayback()
                                finalizeStreamingBubble(SpeakerRole.ASSISTANT)
                                sawUserSpeechThisTurn = false
                                if (isMuted.value) {
                                    AccessibilityBridge.updateOverlayStatus(OverlayStatusMode.MUTED)
                                } else {
                                    setTurnState(VoiceTurnState.LISTENING)
                                }
                            }

                            message.inputTranscription?.text?.let { delta ->
                                if (delta.isNotEmpty()) {
                                    appendStreamingTranscript(SpeakerRole.USER, delta)
                                }
                            }

                            message.outputTranscription?.text?.let { delta ->
                                if (delta.isNotEmpty()) {
                                    finalizeStreamingBubble(SpeakerRole.USER)
                                    appendStreamingTranscript(SpeakerRole.ASSISTANT, delta)
                                    setTurnState(VoiceTurnState.SPEAKING)
                                }
                            }

                            val audioParts = message.content?.parts
                                ?.filterIsInstance<InlineDataPart>()
                                ?.filter { it.mimeType.startsWith("audio/pcm") }
                                .orEmpty()

                            if (audioParts.isNotEmpty()) {
                                finalizeStreamingBubble(SpeakerRole.USER)
                                setTurnState(VoiceTurnState.SPEAKING)
                                audioParts.forEach { part ->
                                    audioEngine.playPcmChunk(part.inlineData)
                                }
                            }

                            if (message.turnComplete) {
                                audioEngine.decaySpeakerLevel()
                                finalizeStreamingBubble(SpeakerRole.USER)
                                finalizeStreamingBubble(SpeakerRole.ASSISTANT)
                                sawUserSpeechThisTurn = false
                                // Continue listening immediately after every AI response!
                                if (isMuted.value) {
                                    AccessibilityBridge.updateOverlayStatus(OverlayStatusMode.MUTED)
                                } else {
                                    setTurnState(VoiceTurnState.LISTENING)
                                }
                            }
                        }

                        is LiveServerToolCall -> {
                            setTurnState(VoiceTurnState.THINKING)
                            val responses = message.functionCalls.map { call ->
                                actionExecutor.execute(call)
                            }
                            if (responses.isNotEmpty() && !session.isClosed()) {
                                session.sendFunctionResponse(responses)
                            }
                        }

                        is LiveServerGoAway -> {
                            appendSystemMessage("Session nearing server limit (${message.timeLeft}s remaining).")
                        }

                        is LiveServerError -> {
                            sawErrorEvent = true
                            if (message.isFatal) {
                                failSession(message.message)
                            } else if (!userRequestedStop) {
                                scheduleReconnect(message.message)
                            }
                        }

                        else -> Unit
                    }
                }

                // Channel closed unexpectedly without explicit stop or error event
                if (!sawErrorEvent && !userRequestedStop && _sessionStatus.value is SessionStatus.Active) {
                    scheduleReconnect("Gemini Live stream ended unexpectedly.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "LiveSession receive loop error", e)
                if (!userRequestedStop) {
                    scheduleReconnect(e.localizedMessage ?: "Live voice connection lost.")
                }
            }
        }
    }

    private fun startScreenFrameForwarding() {
        screenStreamJob?.cancel()
        screenStreamJob = viewModelScope.launch {
            ScreenShareBus.frames.collect { jpegBytes ->
                if (AccessibilityBridge.isBankingForeground.value) {
                    return@collect
                }
                val session = liveSession
                if (session != null && !session.isClosed() && _sessionStatus.value is SessionStatus.Active) {
                    runCatching {
                        session.sendVideoRealtime(InlineData(jpegBytes, "image/jpeg"))
                    }.onFailure { err ->
                        Log.w(TAG, "Failed sending screen frame", err)
                    }
                }
            }
        }
    }

    private fun startAutoStopTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive && _remainingSeconds.value > 0) {
                delay(1_000L)
                val next = (_remainingSeconds.value - 1).coerceAtLeast(0)
                _remainingSeconds.value = next
                if (next == 60) {
                    appendSystemMessage("1 minute remaining before automatic 10-minute session stop.")
                }
            }
            if (isActive && _remainingSeconds.value == 0) {
                stopSession("Auto-stopped after reaching the 10-minute limit.")
            }
        }
    }

    private fun setTurnState(state: VoiceTurnState) {
        _voiceTurnState.value = state
        val overlayMode = when (state) {
            VoiceTurnState.IDLE -> OverlayStatusMode.IDLE
            VoiceTurnState.LISTENING -> if (audioEngine.isMuted.value) OverlayStatusMode.MUTED else OverlayStatusMode.LISTENING
            VoiceTurnState.THINKING -> OverlayStatusMode.THINKING
            VoiceTurnState.SPEAKING -> OverlayStatusMode.SPEAKING
            VoiceTurnState.ERROR -> OverlayStatusMode.ERROR
            VoiceTurnState.STOPPED -> OverlayStatusMode.STOPPED
        }
        AccessibilityBridge.updateOverlayStatus(overlayMode)
        if (_sessionStatus.value is SessionStatus.Active) {
            updateVoiceServiceNotification(overlayMode.label)
        }
    }

    private fun startVoiceForegroundService(statusText: String) {
        runCatching {
            val intent = VoiceAssistantService.startIntent(appContext, statusText)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed starting VoiceAssistantService", err)
            failSession(err.localizedMessage ?: "Could not start microphone foreground service.")
        }
    }

    private fun updateVoiceServiceNotification(statusText: String) {
        runCatching {
            appContext.startService(VoiceAssistantService.updateIntent(appContext, statusText))
        }
    }

    private fun stopVoiceForegroundService() {
        runCatching {
            appContext.startService(VoiceAssistantService.stopIntent(appContext))
        }
    }

    private suspend fun awaitUserConfirmation(
        check: PolicyCheckResult.RequiresConfirmation,
        toolName: String,
    ): Boolean {
        confirmationDeferred?.complete(false)
        val deferred = CompletableDeferred<Boolean>()
        confirmationDeferred = deferred
        _pendingConfirmation.value = PendingSafetyConfirmation(
            id = UUID.randomUUID().toString(),
            category = check.category,
            toolName = toolName,
            summary = check.summary,
            detail = check.detail,
        )
        return try {
            deferred.await()
        } finally {
            _pendingConfirmation.value = null
            if (confirmationDeferred === deferred) {
                confirmationDeferred = null
            }
        }
    }

    private fun appendStreamingTranscript(role: SpeakerRole, delta: String) {
        _transcripts.update { list ->
            val last = list.lastOrNull()
            if (last != null && last.role == role && last.isStreaming) {
                list.dropLast(1) + last.copy(text = last.text + delta)
            } else {
                list + TranscriptMessage(role = role, text = delta, isStreaming = true)
            }
        }
    }

    private fun finalizeStreamingBubble(role: SpeakerRole) {
        _transcripts.update { list ->
            list.map { msg ->
                if (msg.role == role && msg.isStreaming) msg.copy(isStreaming = false) else msg
            }
        }
    }

    private fun appendFinalMessage(role: SpeakerRole, text: String) {
        _transcripts.update { list ->
            list + TranscriptMessage(role = role, text = text, isStreaming = false)
        }
    }

    private fun appendSystemMessage(text: String) {
        _transcripts.update { list ->
            list + TranscriptMessage(role = SpeakerRole.SYSTEM, text = text, isStreaming = false)
        }
    }

    private suspend fun cleanupSessionResources() {
        AccessibilityBridge.setSessionArmed(false, null)
        timerJob?.cancel()
        timerJob = null
        screenStreamJob?.cancel()
        screenStreamJob = null
        receiveJob?.cancel()
        receiveJob = null

        confirmationDeferred?.complete(false)
        confirmationDeferred = null
        _pendingConfirmation.value = null

        audioEngine.stop()
        audioEngine.setMuted(false)
        stopVoiceForegroundService()

        val session = liveSession
        liveSession = null
        if (session != null) {
            runCatching { session.stopReceiving() }
            runCatching { session.close() }
        }
        sawUserSpeechThisTurn = false
        _remainingSeconds.value = SESSION_MAX_SECONDS
    }

    override fun onCleared() {
        AccessibilityBridge.registerToggleCallback(null)
        floatingMascotOverlay.stopObserving()
        AccessibilityBridge.setSessionArmed(false, null)
        confirmationDeferred?.complete(false)
        reconnectJob?.cancel()
        audioEngine.release()
        stopVoiceForegroundService()
        geminiLiveClient.shutdown()
        if (isScreenSharing.value) {
            runCatching { stopScreenShareService() }
        }
        super.onCleared()
    }
}
