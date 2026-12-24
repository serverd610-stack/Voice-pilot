package com.example.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.accessibility.AccessibilityBridge
import com.example.accessibility.OverlayStatusMode
import com.example.actions.ActionLogEntry
import com.example.actions.AssistantActionExecutor
import com.example.actions.WorkspaceDriver
import com.example.actions.WorkspaceNote
import com.example.actions.WorkspaceUiState
import com.example.ai.FirebaseConfigurationException
import com.example.ai.GeminiLiveClient
import com.example.audio.LiveAudioEngine
import com.example.data.FirestoreUiState
import com.example.data.PersistedActionLog
import com.example.data.PilotFirestoreRepository
import com.example.data.UserSettings
import com.example.overlay.FloatingMascotOverlayController
import com.example.safety.PendingSafetyConfirmation
import com.example.safety.PolicyCheckResult
import com.example.screen.ScreenShareBus
import com.example.screen.ScreenShareService
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerToolCall
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "VoiceAssistantVM"
private const val SESSION_MAX_SECONDS = 600 // 10-minute auto-stop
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

data class TranscriptMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: SpeakerRole,
    val text: String,
    val isStreaming: Boolean = false,
)

sealed interface SessionStatus {
    data object Idle : SessionStatus
    data object Connecting : SessionStatus
    data object Active : SessionStatus
    data object Stopping : SessionStatus
    data class Error(val message: String) : SessionStatus
}

@OptIn(PublicPreviewAPI::class)
class VoiceAssistantViewModel(
    application: Application,
    private val firestoreRepository: PilotFirestoreRepository,
    private val currentUserId: String,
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

    private val _firestoreError = MutableStateFlow<String?>(null)
    val firestoreError: StateFlow<String?> = _firestoreError.asStateFlow()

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

    val userSettingsState: StateFlow<FirestoreUiState<UserSettings?>> =
        firestoreRepository.observeUserSettings(currentUserId)
            .map<UserSettings?, FirestoreUiState<UserSettings?>> { FirestoreUiState.Success(it) }
            .catch { error ->
                val firestoreException = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreException == null && error is CancellationException) throw error
                val rootError = firestoreException ?: error
                Log.w(TAG, "Error observing user settings", rootError)
                emit(FirestoreUiState.Error(rootError.message ?: "Failed to sync settings"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = FirestoreUiState.Loading,
            )

    private val persistedActionLogsState: StateFlow<FirestoreUiState<List<PersistedActionLog>>> =
        firestoreRepository.observeActionLogs(currentUserId)
            .map<List<PersistedActionLog>, FirestoreUiState<List<PersistedActionLog>>> {
                FirestoreUiState.Success(it)
            }
            .catch { error ->
                val firestoreException = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreException == null && error is CancellationException) throw error
                val rootError = firestoreException ?: error
                Log.w(TAG, "Error observing action logs", rootError)
                emit(FirestoreUiState.Error(rootError.message ?: "Failed to sync action logs"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = FirestoreUiState.Loading,
            )

    init {
        floatingMascotOverlay.startObserving(
            shouldManageWindow = { Settings.canDrawOverlays(appContext) },
        )

        viewModelScope.launch {
            userSettingsState.collect { state ->
                when (state) {
                    is FirestoreUiState.Success -> {
                        val settings = state.data
                        if (settings != null) {
                            if (settings.preferredVoice in GeminiLiveClient.AVAILABLE_VOICES &&
                                _sessionStatus.value is SessionStatus.Idle
                            ) {
                                _selectedVoice.value = settings.preferredVoice
                            }
                            if (settings.onboardingCompleted && !hasManuallyReplayedIntro) {
                                prefs.edit().putBoolean(onboardingPrefKey, true).apply()
                                _appStage.value = AppStage.HOME
                            }
                        } else {
                            persistUserSettings()
                        }
                    }
                    is FirestoreUiState.Error -> {
                        _firestoreError.value = state.message
                    }
                    FirestoreUiState.Loading -> Unit
                }
            }
        }

        viewModelScope.launch {
            persistedActionLogsState.collect { state ->
                if (state is FirestoreUiState.Error) {
                    _firestoreError.value = state.message
                }
            }
        }
    }

    private var confirmationDeferred: CompletableDeferred<Boolean>? = null
    private var liveSession: LiveSession? = null
    private var receiveJob: Job? = null
    private var timerJob: Job? = null
    private var screenStreamJob: Job? = null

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
        onLogRecorded = { entry ->
            viewModelScope.launch {
                val result = firestoreRepository.recordActionLog(currentUserId, entry)
                result.exceptionOrNull()?.let { err ->
                    _firestoreError.value = err.localizedMessage ?: "Failed to sync action log."
                }
            }
        },
    )

    val actionLogs: StateFlow<List<ActionLogEntry>> =
        combine(actionExecutor.actionLogs, persistedActionLogsState) { localLogs, cloudState ->
            val cloudLogs = (cloudState as? FirestoreUiState.Success)?.data
                ?.map { it.toActionLogEntry() }
                .orEmpty()
            (localLogs + cloudLogs)
                .distinctBy { it.id }
                .take(40)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList(),
        )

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
        persistUserSettings(onboardingCompletedOverride = true)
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
        persistUserSettings(voiceOverride = voiceName)
    }

    fun dismissError() {
        if (_sessionStatus.value is SessionStatus.Error) {
            _sessionStatus.value = SessionStatus.Idle
        }
    }

    fun dismissFirestoreError() {
        _firestoreError.value = null
    }

    suspend fun prepareForSignOut() {
        cleanupSessionResources()
        if (isScreenSharing.value) {
            runCatching { stopScreenShareService() }
        }
    }

    private fun persistUserSettings(
        voiceOverride: String? = null,
        onboardingCompletedOverride: Boolean? = null,
    ) {
        val voiceToSave = voiceOverride ?: _selectedVoice.value
        val onboardingDone = onboardingCompletedOverride
            ?: prefs.getBoolean(onboardingPrefKey, prefs.getBoolean(KEY_ONBOARDING_DONE, false))
        viewModelScope.launch {
            val result = firestoreRepository.saveUserSettings(
                userId = currentUserId,
                displayName = userDisplayName,
                preferredVoice = voiceToSave,
                onboardingCompleted = onboardingDone,
            )
            result.exceptionOrNull()?.let { err ->
                _firestoreError.value = err.localizedMessage ?: "Failed to save settings to cloud."
            }
        }
    }

    fun toggleMute() {
        val nextMuted = !audioEngine.isMuted.value
        audioEngine.setMuted(nextMuted)
        AccessibilityBridge.updateOverlayStatus(
            if (nextMuted) OverlayStatusMode.MUTED else OverlayStatusMode.LISTENING
        )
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
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            appContext.startForegroundService(intent)
        } else {
            appContext.startService(intent)
        }
    }

    fun stopScreenShareService() {
        appContext.startService(ScreenShareService.stopIntent(appContext))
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

    fun startVoiceSession() {
        val current = _sessionStatus.value
        if (current is SessionStatus.Connecting || current is SessionStatus.Active) return

        viewModelScope.launch {
            _sessionStatus.value = SessionStatus.Connecting
            _remainingSeconds.value = SESSION_MAX_SECONDS
            audioEngine.setMuted(false)

            try {
                val session = geminiLiveClient.connect(_selectedVoice.value)
                liveSession = session
                _sessionStatus.value = SessionStatus.Active
                AccessibilityBridge.setSessionArmed(true) {
                    stopSession("Session stopped from on-screen Stop button.")
                }
                appendSystemMessage("Connected to Gemini 3.8 Live (${_selectedVoice.value}). Auto-stop in 10:00.")

                // 1. Start bidirectional microphone capture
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
                    onCaptureError = { err ->
                        viewModelScope.launch {
                            stopSession(err.localizedMessage ?: "Microphone capture interrupted.")
                        }
                    }
                )

                // 2. Start receiving Gemini Live audio, transcripts, and tool calls
                startReceiving(session)

                // 3. Forward 1 FPS screen-share frames when active
                startScreenFrameForwarding()

                // 4. Enforce strict 10-minute auto-stop timer
                startAutoStopTimer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseConfigurationException) {
                Log.e(TAG, "Firebase is not configured for Gemini Live session", e)
                cleanupSessionResources()
                _sessionStatus.value = SessionStatus.Error(
                    e.message ?: "Firebase configuration is missing. Verify google-services.json."
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Gemini Live session", e)
                cleanupSessionResources()
                _sessionStatus.value = SessionStatus.Error(
                    e.localizedMessage ?: "Could not connect to Gemini Live API."
                )
            }
        }
    }

    fun stopSession(errorBanner: String? = null) {
        if (_sessionStatus.value is SessionStatus.Idle && liveSession == null) return
        viewModelScope.launch {
            _sessionStatus.value = SessionStatus.Stopping
            cleanupSessionResources()
            if (isScreenSharing.value) {
                stopScreenShareService()
            }
            if (!errorBanner.isNullOrBlank()) {
                appendSystemMessage(errorBanner)
            } else {
                appendSystemMessage("Voice session ended.")
            }
            _sessionStatus.value = SessionStatus.Idle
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
                session.send(trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send text prompt", e)
                _sessionStatus.value = SessionStatus.Error(
                    e.localizedMessage ?: "Failed to send message."
                )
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
            try {
                session.receive().collect { message ->
                    when (message) {
                        is LiveServerContent -> {
                            if (message.interrupted) {
                                audioEngine.clearPlayback()
                                finalizeStreamingBubble(SpeakerRole.ASSISTANT)
                                AccessibilityBridge.updateOverlayStatus(
                                    if (isMuted.value) OverlayStatusMode.MUTED else OverlayStatusMode.LISTENING
                                )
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
                                }
                            }

                            message.content?.parts
                                ?.filterIsInstance<InlineDataPart>()
                                ?.forEach { part ->
                                    if (part.mimeType.startsWith("audio/pcm")) {
                                        AccessibilityBridge.updateOverlayStatus(OverlayStatusMode.SPEAKING)
                                        audioEngine.playPcmChunk(part.inlineData)
                                    }
                                }

                            if (message.turnComplete) {
                                audioEngine.decaySpeakerLevel()
                                finalizeStreamingBubble(SpeakerRole.USER)
                                finalizeStreamingBubble(SpeakerRole.ASSISTANT)
                                AccessibilityBridge.updateOverlayStatus(
                                    if (isMuted.value) OverlayStatusMode.MUTED else OverlayStatusMode.LISTENING
                                )
                            }
                        }

                        is LiveServerToolCall -> {
                            val responses = message.functionCalls.map { call ->
                                actionExecutor.execute(call)
                            }
                            if (responses.isNotEmpty() && !session.isClosed()) {
                                session.sendFunctionResponse(responses)
                            }
                        }

                        is LiveServerGoAway -> {
                            appendSystemMessage("Session nearing server limit (${message.timeLeft} remaining).")
                        }

                        else -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "LiveSession receive loop error", e)
                if (_sessionStatus.value is SessionStatus.Active) {
                    cleanupSessionResources()
                    _sessionStatus.value = SessionStatus.Error(
                        e.localizedMessage ?: "Live voice connection lost."
                    )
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

        val session = liveSession
        liveSession = null
        if (session != null) {
            runCatching { session.stopReceiving() }
            runCatching { session.close() }
        }
        _remainingSeconds.value = SESSION_MAX_SECONDS
    }

    override fun onCleared() {
        floatingMascotOverlay.stopObserving()
        AccessibilityBridge.setSessionArmed(false, null)
        confirmationDeferred?.complete(false)
        audioEngine.release()
        if (isScreenSharing.value) {
            runCatching { stopScreenShareService() }
        }
        super.onCleared()
    }
}
