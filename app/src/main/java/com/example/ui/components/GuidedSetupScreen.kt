package com.example.ui.components

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.R
import com.example.accessibility.AccessibilityBridge
import com.example.accessibility.VoicePilotAccessibilityService
import kotlinx.coroutines.delay

enum class SetupStep(val index: Int) {
    MICROPHONE(0),
    DISPLAY_OVER_APPS(1),
    ACCESSIBILITY(2),
}

@Composable
fun GuidedSetupScreen(
    isAccessibilityEnabled: Boolean,
    onSetupComplete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    var hasMic by remember { mutableStateOf(hasMicPermission(context)) }
    var hasOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasAccessibility by remember {
        mutableStateOf(isAccessibilityEnabled || isAccessibilityEnabledInSettings(context))
    }

    var currentStepIndex by remember {
        mutableIntStateOf(
            when {
                !hasMic -> SetupStep.MICROPHONE.index
                !hasOverlay -> SetupStep.DISPLAY_OVER_APPS.index
                !hasAccessibility -> SetupStep.ACCESSIBILITY.index
                else -> SetupStep.MICROPHONE.index
            }
        )
    }
    var openedSettingsFromStep by remember { mutableStateOf<SetupStep?>(null) }
    var micAttempts by remember { mutableIntStateOf(0) }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMic = granted
        if (granted) {
            currentStepIndex = SetupStep.DISPLAY_OVER_APPS.index
        } else {
            micAttempts++
        }
    }

    // If all 3 are already granted before starting, complete smoothly
    LaunchedEffect(Unit) {
        if (hasMic && hasOverlay && hasAccessibility) {
            delay(250L)
            onSetupComplete()
        }
    }

    // Automatically re-check and continue when returning from Android Settings screens
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasMic = hasMicPermission(context)
        hasOverlay = Settings.canDrawOverlays(context)
        hasAccessibility = AccessibilityBridge.isServiceEnabled.value || isAccessibilityEnabledInSettings(context)

        when (openedSettingsFromStep) {
            SetupStep.MICROPHONE -> {
                if (hasMic) {
                    openedSettingsFromStep = null
                    currentStepIndex = SetupStep.DISPLAY_OVER_APPS.index
                }
            }
            SetupStep.DISPLAY_OVER_APPS -> {
                if (hasOverlay) {
                    openedSettingsFromStep = null
                    currentStepIndex = SetupStep.ACCESSIBILITY.index
                }
            }
            SetupStep.ACCESSIBILITY -> {
                if (hasAccessibility) {
                    openedSettingsFromStep = null
                    onSetupComplete()
                }
            }
            null -> Unit
        }
    }

    // Also observe reactive AccessibilityBridge connection event
    LaunchedEffect(isAccessibilityEnabled, currentStepIndex) {
        if (isAccessibilityEnabled) {
            hasAccessibility = true
            if (currentStepIndex == SetupStep.ACCESSIBILITY.index) {
                delay(280L)
                onSetupComplete()
            }
        }
    }

    val currentStep = SetupStep.entries.first { it.index == currentStepIndex }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top step progress pills
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SetupStep.entries.forEach { step ->
                        val active = step.index == currentStepIndex
                        val completed = step.index < currentStepIndex
                        val pillWidth by animateDpAsState(
                            targetValue = if (active) 34.dp else 12.dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                            label = "setup_pill_width_${step.name}",
                        )
                        val pillColor by animateColorAsState(
                            targetValue = when {
                                active -> Color(0xFF38BDF8)
                                completed -> Color(0xFF34D399)
                                else -> Color(0xFF1E293B)
                            },
                            animationSpec = tween(280),
                            label = "setup_pill_color_${step.name}",
                        )
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .width(pillWidth)
                                .clip(CircleShape)
                                .background(pillColor),
                        )
                    }
                }
                Text(
                    text = "Step ${currentStepIndex + 1} of 3",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFF94A3B8),
                )
            }

            // Active single setup card
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    (fadeIn(tween(260)) + slideInHorizontally(tween(260)) { it / 4 }) togetherWith
                        (fadeOut(tween(180)) + slideOutHorizontally(tween(180)) { -it / 4 })
                },
                label = "guided_setup_step",
                modifier = Modifier.fillMaxWidth(),
            ) { step ->
                val spec = when (step) {
                    SetupStep.MICROPHONE -> SetupStepSpec(
                        icon = Icons.Outlined.Mic,
                        title = stringResource(R.string.setup_title_mic),
                        description = stringResource(R.string.setup_desc_mic),
                        ctaText = if (hasMic) "Continue" else stringResource(R.string.setup_cta_mic),
                        granted = hasMic,
                        onPrimaryClick = {
                            if (hasMic) {
                                currentStepIndex = SetupStep.DISPLAY_OVER_APPS.index
                            } else if (micAttempts >= 2) {
                                openedSettingsFromStep = SetupStep.MICROPHONE
                                openAppDetailsSettings(context)
                            } else {
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onSkip = {
                            currentStepIndex = SetupStep.DISPLAY_OVER_APPS.index
                        },
                    )

                    SetupStep.DISPLAY_OVER_APPS -> SetupStepSpec(
                        icon = Icons.Outlined.Layers,
                        title = stringResource(R.string.setup_title_overlay),
                        description = stringResource(R.string.setup_desc_overlay),
                        ctaText = if (hasOverlay) "Continue" else stringResource(R.string.setup_cta_overlay),
                        granted = hasOverlay,
                        onPrimaryClick = {
                            if (hasOverlay) {
                                currentStepIndex = SetupStep.ACCESSIBILITY.index
                            } else {
                                openedSettingsFromStep = SetupStep.DISPLAY_OVER_APPS
                                openOverlaySettings(context)
                            }
                        },
                        onSkip = {
                            currentStepIndex = SetupStep.ACCESSIBILITY.index
                        },
                    )

                    SetupStep.ACCESSIBILITY -> SetupStepSpec(
                        icon = Icons.Outlined.AccessibilityNew,
                        title = stringResource(R.string.setup_title_accessibility),
                        description = stringResource(R.string.setup_desc_accessibility),
                        ctaText = if (hasAccessibility) "Finish" else stringResource(R.string.setup_cta_accessibility),
                        granted = hasAccessibility,
                        onPrimaryClick = {
                            if (hasAccessibility) {
                                onSetupComplete()
                            } else {
                                openedSettingsFromStep = SetupStep.ACCESSIBILITY
                                openAccessibilitySettings(context)
                            }
                        },
                        onSkip = {
                            onSetupComplete()
                        },
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    PilotMascot(
                        size = 86.dp,
                        mood = if (spec.granted) MascotMood.SPEAKING else MascotMood.IDLE,
                    )

                    Surface(
                        color = Color(0xFF0A0F1A),
                        shape = RoundedCornerShape(28.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            Color(0xFF1E293B),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            val badgeBg by animateColorAsState(
                                targetValue = if (spec.granted) Color(0xFF063B2C) else Color(0xFF0B2B4B),
                                animationSpec = tween(300),
                                label = "setup_badge_bg",
                            )
                            val badgeTint by animateColorAsState(
                                targetValue = if (spec.granted) Color(0xFF34D399) else Color(0xFF38BDF8),
                                animationSpec = tween(300),
                                label = "setup_badge_tint",
                            )
                            Surface(
                                color = badgeBg,
                                shape = CircleShape,
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    badgeTint.copy(alpha = 0.45f),
                                ),
                            ) {
                                Icon(
                                    imageVector = spec.icon,
                                    contentDescription = null,
                                    tint = badgeTint,
                                    modifier = Modifier
                                        .padding(14.dp)
                                        .size(28.dp),
                                )
                            }

                            Text(
                                text = spec.title,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )

                            Text(
                                text = spec.description,
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
                                color = Color(0xFF94A3B8),
                                textAlign = TextAlign.Center,
                            )

                            AnimatedVisibility(
                                visible = spec.granted,
                                enter = fadeIn(tween(220)) +
                                    scaleIn(initialScale = 0.85f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy)),
                            ) {
                                GlowingStatusPill(
                                    label = "Enabled",
                                    accentColor = Color(0xFF34D399),
                                    isPulsing = true,
                                    pulseDurationMs = 1500,
                                )
                            }
                        }
                    }

                    Button(
                        onClick = spec.onPrimaryClick,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2563EB),
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .testTag("setup_primary_button_${step.name.lowercase()}"),
                    ) {
                        Text(
                            text = spec.ctaText,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    TextButton(
                        onClick = spec.onSkip,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("setup_skip_button_${step.name.lowercase()}"),
                    ) {
                        Text(
                            text = stringResource(R.string.setup_skip_step),
                            color = Color(0xFF64748B),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

private data class SetupStepSpec(
    val icon: ImageVector,
    val title: String,
    val description: String,
    val ctaText: String,
    val granted: Boolean,
    val onPrimaryClick: () -> Unit,
    val onSkip: () -> Unit,
)

private fun hasMicPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
}

private fun openOverlaySettings(context: Context) {
    val specific = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(specific)
    }.onFailure {
        val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
    }
}

private fun openAccessibilitySettings(context: Context) {
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

private fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

fun isAccessibilityEnabledInSettings(context: Context): Boolean {
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    val expected = ComponentName(context, VoicePilotAccessibilityService::class.java)
    val shortName = expected.flattenToShortString()
    val fullName = expected.flattenToString()
    return enabledServices.split(':').any { entry ->
        entry.equals(shortName, ignoreCase = true) || entry.equals(fullName, ignoreCase = true)
    }
}
