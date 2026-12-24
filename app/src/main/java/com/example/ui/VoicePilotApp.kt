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
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.accessibility.AccessibilityBridge
import com.example.ai.FirebaseInitStatus
import com.example.ai.FirebaseInitializer
import com.example.auth.AuthScreen
import com.example.auth.authStateFlow
import com.example.auth.signOutFromApp
import com.example.data.PilotFirestoreRepository
import com.example.ui.components.GuidedSetupScreen
import com.example.ui.components.HolographicPouchScreen
import com.example.ui.components.HomeStageScreen
import com.example.ui.components.MascotWelcomeScreen
import com.example.ui.components.SafetyConfirmationDialog
import com.example.ui.components.isAccessibilityEnabledInSettings
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

@Composable
fun VoicePilotApp() {
    val context = LocalContext.current
    val firebaseStatus = remember(context) {
        val status = FirebaseInitializer.initializeIfPossible(context)
        val hasFirestoreDatabaseId = runCatching {
            context.getString(R.string.firestore_database_id).isNotBlank()
        }.getOrDefault(false)
        if (status is FirebaseInitStatus.Ready && !hasFirestoreDatabaseId) {
            FirebaseInitStatus.Failed("Firestore database ID is not configured.")
        } else {
            status
        }
    }
    if (firebaseStatus !is FirebaseInitStatus.Ready) {
        FirebaseConfigurationUnavailable()
        return
    }

    val auth = remember { Firebase.auth }
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val user = currentUser

    if (user == null) {
        AuthScreen(
            onAuthSuccess = { /* AuthStateListener updates currentUser reactively */ },
        )
    } else {
        val uid = user.uid
        key(uid) {
            AuthenticatedVoicePilotApp(
                currentUserId = uid,
                userDisplayName = user.displayName,
                userEmail = user.email,
            )
        }
    }
}

@Composable
private fun FirebaseConfigurationUnavailable() {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.firebase_config_error_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.firebase_config_error_body),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
private fun AuthenticatedVoicePilotApp(
    currentUserId: String,
    userDisplayName: String?,
    userEmail: String?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: VoiceAssistantViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val db = PilotFirestoreRepository.createFirestore(app)
                VoiceAssistantViewModel(
                    application = app,
                    firestoreRepository = PilotFirestoreRepository(db),
                    currentUserId = currentUserId,
                    userDisplayName = userDisplayName,
                )
            }
        },
    )

    val appStage by viewModel.appStage.collectAsStateWithLifecycle()
    val sessionStatus by viewModel.sessionStatus.collectAsStateWithLifecycle()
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
    val firestoreError by viewModel.firestoreError.collectAsStateWithLifecycle()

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

    // Track foreground vs background so the small floating mascot overlay stays visible over other apps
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
        // Proceed into Connecting... -> active voice (with screen share active if granted)
        viewModel.startVoiceSession()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    fun requestScreenShareAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val mpm = context.getSystemService(MediaProjectionManager::class.java)
            mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            requestScreenShareAndStart()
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
                fadeIn(tween(340)) togetherWith fadeOut(tween(240))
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
                    userDisplayName = userDisplayName,
                    userEmail = userEmail,
                    firestoreSyncError = firestoreError,
                    onStartTapped = {
                        if (hasMicPermission) {
                            requestScreenShareAndStart()
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onStopTapped = { viewModel.stopSession() },
                    onToggleMute = viewModel::toggleMute,
                    onGoToHomeScreen = viewModel::goToHomeScreen,
                    onDismissError = viewModel::dismissError,
                    onDismissFirestoreError = viewModel::dismissFirestoreError,
                    onSelectVoice = viewModel::selectVoice,
                    onOpenMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onOpenOverlaySettings = viewModel::openOverlaySettings,
                    onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                    onReplayIntro = viewModel::replayIntro,
                    onSignOut = {
                        signOutFromApp(
                            credentialManager = credentialManager,
                            scope = scope,
                            onBeforeSignOut = { viewModel.prepareForSignOut() },
                        )
                    },
                )
            }
        }
    }
}
