package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.accessibility.AccessibilityBridge
import com.example.ui.components.GuidedSetupScreen
import com.example.ui.components.HolographicPouchScreen
import com.example.ui.components.HomeStageScreen
import com.example.ui.components.MascotWelcomeScreen
import com.example.ui.components.SafetyConfirmationDialog
import com.example.ui.components.isAccessibilityEnabledInSettings

@Composable
fun VoicePilotApp() {
    val context = LocalContext.current

    val viewModel: VoiceAssistantViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                VoiceAssistantViewModel(
                    application = app,
                    currentUserId = "local_user",
                    userDisplayName = "Pilot User",
                )
            }
        },
    )

    val appStage by viewModel.appStage.collectAsStateWithLifecycle()
    val sessionStatus by viewModel.sessionStatus.collectAsStateWithLifecycle()
    val voiceTurnState by viewModel.voiceTurnState.collectAsStateWithLifecycle()
    val selectedVoice by viewModel.selectedVoice.collectAsStateWithLifecycle()
    val remainingSeconds by viewModel.remainingSeconds.collectAsStateWithLifecycle()
    val isMuted by viewModel.isMuted.collectAsStateWithLifecycle()
    val micLevel by viewModel.micLevel.collectAsStateWithLifecycle()
    val speakerLevel by viewModel.speakerLevel.collectAsStateWithLifecycle()
    val isScreenSharing by viewModel.isScreenSharing.collectAsStateWithLifecycle()
    val isAccessibilityEnabled by viewModel.isAccessibilityEnabled.collectAsStateWithLifecycle()
    val isBankingForeground by viewModel.isBankingForeground.collectAsStateWithLifecycle()
    val overlayStatusMode by viewModel.overlayStatusMode.collectAsStateWithLifecycle()
    val transcripts by viewModel.transcripts.collectAsStateWithLifecycle()
    val actionLogs by viewModel.actionLogs.collectAsStateWithLifecycle()
    val pendingConfirmation by viewModel.pendingConfirmation.collectAsStateWithLifecycle()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasOverlayPermission by remember {
        mutableStateOf(Settings.canDrawOverlays(context))
    }
    var hasAccessibilitySetting by remember {
        mutableStateOf(isAccessibilityEnabledInSettings(context))
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        AccessibilityBridge.setAppInForeground(true)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        AccessibilityBridge.setAppInForeground(true)
        hasMicPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        hasOverlayPermission = Settings.canDrawOverlays(context)
        hasAccessibilitySetting = isAccessibilityEnabled || isAccessibilityEnabledInSettings(context)
        AccessibilityBridge.notifyOverlayPermissionChanged()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        AccessibilityBridge.setAppInForeground(false)
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.startScreenShareService(result.resultCode, data)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.startVoiceSession()
    }

    fun startVoiceWithNotificationCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startVoiceSession()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            startVoiceWithNotificationCheck()
        } else {
            viewModel.reportPermissionError(
                "Microphone permission was denied. Enable Microphone in Settings to talk to Skydive2.0."
            )
        }
    }

    BackHandler(enabled = appStage == AppStage.MASCOT_INTRO || appStage == AppStage.GUIDED_SETUP) {
        viewModel.stepBackOnboarding()
    }

    pendingConfirmation?.let { confirmation ->
        SafetyConfirmationDialog(
            confirmation = confirmation,
            onApprove = { viewModel.resolveSafetyConfirmation(true) },
            onCancel = { viewModel.resolveSafetyConfirmation(false) },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AnimatedContent(
            targetState = appStage,
            transitionSpec = {
                (fadeIn(tween(340, easing = FastOutSlowInEasing)) +
                    scaleIn(initialScale = 0.96f, animationSpec = tween(340, easing = FastOutSlowInEasing))) togetherWith
                    (fadeOut(tween(220, easing = FastOutSlowInEasing)) +
                        scaleOut(targetScale = 1.03f, animationSpec = tween(220, easing = FastOutSlowInEasing)))
            },
            label = "app_stage_transition",
        ) { stage ->
            when (stage) {
                AppStage.POUCH -> HolographicPouchScreen(
                    onPouchOpened = viewModel::onPouchOpened,
                )

                AppStage.MASCOT_INTRO -> MascotWelcomeScreen(
                    onNext = viewModel::onMascotIntroNext,
                )

                AppStage.GUIDED_SETUP -> GuidedSetupScreen(
                    isAccessibilityEnabled = isAccessibilityEnabled,
                    onSetupComplete = viewModel::onGuidedSetupComplete,
                )

                AppStage.HOME -> HomeStageScreen(
                    status = sessionStatus,
                    voiceTurnState = voiceTurnState,
                    isMuted = isMuted,
                    micLevel = micLevel,
                    speakerLevel = speakerLevel,
                    isScreenSharing = isScreenSharing,
                    hasMicPermission = hasMicPermission,
                    hasOverlayPermission = hasOverlayPermission,
                    isAccessibilityEnabled = isAccessibilityEnabled || hasAccessibilitySetting,
                    isBankingForeground = isBankingForeground,
                    overlayStatusMode = overlayStatusMode,
                    remainingSeconds = remainingSeconds,
                    selectedVoice = selectedVoice,
                    transcripts = transcripts,
                    actionLogs = actionLogs,
                    userDisplayName = "Pilot User",
                    userEmail = null,
                    firestoreSyncError = null,
                    onStartTapped = {
                        if (hasMicPermission) {
                            startVoiceWithNotificationCheck()
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onStopTapped = { viewModel.stopSession() },
                    onToggleMute = viewModel::toggleMute,
                    onRequestScreenShare = {
                        val mpm = context.getSystemService(MediaProjectionManager::class.java)
                        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                    },
                    onStopScreenShare = viewModel::stopScreenShareService,
                    onGoToHomeScreen = viewModel::goToHomeScreen,
                    onDismissError = viewModel::dismissError,
                    onDismissFirestoreError = {},
                    onSelectVoice = viewModel::selectVoice,
                    onOpenMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onOpenOverlaySettings = viewModel::openOverlaySettings,
                    onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                    onReplayIntro = viewModel::replayIntro,
                    onSignOut = {},
                )
            }
        }
    }
}
