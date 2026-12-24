package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.accessibility.OverlayStatusMode
import com.example.actions.ActionLogEntry
import com.example.actions.ActionLogStatus
import com.example.ai.GeminiLiveClient
import com.example.ui.SessionStatus
import com.example.ui.TranscriptMessage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeStageScreen(
    status: SessionStatus,
    isMuted: Boolean,
    micLevel: Float,
    speakerLevel: Float,
    isScreenSharing: Boolean,
    hasMicPermission: Boolean,
    hasOverlayPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    isBankingForeground: Boolean,
    overlayStatusMode: OverlayStatusMode,
    remainingSeconds: Int,
    selectedVoice: String,
    transcripts: List<TranscriptMessage>,
    actionLogs: List<ActionLogEntry>,
    userDisplayName: String?,
    userEmail: String?,
    firestoreSyncError: String?,
    onStartTapped: () -> Unit,
    onStopTapped: () -> Unit,
    onToggleMute: () -> Unit,
    onGoToHomeScreen: () -> Unit,
    onDismissError: () -> Unit,
    onDismissFirestoreError: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onOpenMicPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onReplayIntro: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var showSafetySheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    val isActive = status is SessionStatus.Active
    val isConnecting = status is SessionStatus.Connecting
    val isStopping = status is SessionStatus.Stopping
    val combinedLevel = maxOf(micLevel, speakerLevel).coerceIn(0f, 1f)

    val coreColor by animateColorAsState(
        targetValue = when {
            isActive || isStopping -> Color(0xFFDC2626)
            isConnecting -> Color(0xFF0284C7)
            else -> Color(0xFF2563EB)
        },
        animationSpec = tween(420),
        label = "core_color",
    )
    val auraColor by animateColorAsState(
        targetValue = when {
            isActive || isStopping -> Color(0xFFFB7185)
            else -> Color(0xFF38BDF8)
        },
        animationSpec = tween(420),
        label = "aura_color",
    )

    val infinite = rememberInfiniteTransition(label = "home_orb_pulse")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isConnecting) 1100 else 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ring_pulse",
    )
    val targetButtonScale = 1f + (if (isActive) combinedLevel * 0.08f else 0f)
    val buttonScale by animateFloatAsState(
        targetValue = targetButtonScale,
        animationSpec = spring(dampingRatio = 0.65f),
        label = "button_scale",
    )

    val mascotMood = when {
        isConnecting -> MascotMood.CONNECTING
        isActive && isMuted -> MascotMood.MUTED
        isActive && overlayStatusMode == OverlayStatusMode.WORKING -> MascotMood.WORKING
        isActive && speakerLevel > 0.14f -> MascotMood.SPEAKING
        isActive -> MascotMood.LISTENING
        else -> MascotMood.IDLE
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding(),
    ) {
        // Minimal pure-black Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                )
                if (isActive || isConnecting) {
                    val m = remainingSeconds / 60
                    val s = remainingSeconds % 60
                    Text(
                        text = buildString {
                            append("%02d:%02d".format(m, s))
                            if (isScreenSharing) append(" • Screen shared")
                            if (isMuted) append(" • Muted")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (remainingSeconds <= 60) Color(0xFFFCA5A5) else Color(0xFF94A3B8),
                        modifier = Modifier.testTag("session_timer_badge"),
                    )
                }
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("home_overflow_menu_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreHoriz,
                        contentDescription = stringResource(R.string.menu_more),
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = Color(0xFF0E1420),
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isMuted) {
                                    stringResource(R.string.action_unmute)
                                } else {
                                    stringResource(R.string.action_mute)
                                },
                                color = Color.White,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = null,
                                tint = if (isMuted) Color(0xFFFBBF24) else Color(0xFF38BDF8),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onToggleMute()
                        },
                        modifier = Modifier.testTag("menu_mute_item"),
                    )
                    DropdownMenuItem(
                        text = {
                            Text(stringResource(R.string.menu_safety), color = Color.White)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = Color(0xFF34D399),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            showSafetySheet = true
                        },
                        modifier = Modifier.testTag("menu_safety_item"),
                    )
                    DropdownMenuItem(
                        text = {
                            Text(stringResource(R.string.menu_settings), color = Color.White)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = null,
                                tint = Color(0xFF94A3B8),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            showSettingsSheet = true
                        },
                        modifier = Modifier.testTag("menu_settings_item"),
                    )
                }
            }
        }

        // Center Glowing Orb Button + Mascot
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier.size(290.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val maxR = size.minDimension / 2f

                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                auraColor.copy(alpha = 0.42f + combinedLevel * 0.2f),
                                coreColor.copy(alpha = 0.22f),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = maxR,
                        ),
                        radius = maxR,
                        center = center,
                    )

                    val ringRadius = maxR * (0.64f + 0.34f * pulse)
                    val ringAlpha = (1f - pulse) * (if (isActive || isConnecting) 0.55f else 0.30f)
                    drawCircle(
                        color = auraColor.copy(alpha = ringAlpha),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }

                val buttonSize = (212f * buttonScale).dp
                val interactionSource = remember { MutableInteractionSource() }
                Surface(
                    shape = CircleShape,
                    color = coreColor,
                    shadowElevation = 18.dp,
                    border = BorderStroke(2.dp, auraColor.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .size(buttonSize)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = ripple(color = Color.White),
                            enabled = !isStopping,
                            onClick = {
                                if (isActive || isConnecting) {
                                    onStopTapped()
                                } else {
                                    onStartTapped()
                                }
                            },
                        )
                        .testTag("main_pilot_button"),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(
                                        auraColor.copy(alpha = 0.45f),
                                        coreColor,
                                    ),
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            PilotMascot(
                                size = 96.dp,
                                mood = mascotMood,
                                audioLevel = combinedLevel,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = when {
                                    isStopping -> "Stopping…"
                                    isActive -> stringResource(R.string.action_stop)
                                    isConnecting -> stringResource(R.string.status_short_connecting)
                                    else -> stringResource(R.string.action_start)
                                },
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = if (isConnecting) 19.sp else 22.sp,
                                ),
                                color = Color.White,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            AnimatedVisibility(
                visible = isActive,
                enter = fadeIn(tween(260)),
                exit = fadeOut(tween(200)),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        color = Color(0xFF0E1420),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, Color(0xFF1E293B)),
                    ) {
                        Text(
                            text = when {
                                isBankingForeground -> "Banking App Protected"
                                isMuted -> stringResource(R.string.status_muted)
                                else -> overlayStatusMode.label
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFFE2E8F0),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                        )
                    }

                    OutlinedButton(
                        onClick = onGoToHomeScreen,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, Color(0xFF334155)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("go_home_screen_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Home,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(stringResource(R.string.go_home_hint))
                    }
                }
            }

            if (status is SessionStatus.Error) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    color = Color(0xFF2B0A10),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, Color(0xFF7F1D1D)),
                    modifier = Modifier.widthIn(max = 360.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFEE2E2),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onDismissError,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Dismiss", color = Color(0xFFFCA5A5))
                        }
                    }
                }
            }
        }

        val latestSpeech = transcripts.lastOrNull()
        AnimatedVisibility(
            visible = latestSpeech != null && (isActive || transcripts.isNotEmpty()),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            if (latestSpeech != null) {
                Text(
                    text = latestSpeech.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF94A3B8),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 420.dp),
                )
            }
        }
    }

    if (showSafetySheet) {
        ModalBottomSheet(
            onDismissRequest = { showSafetySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF0A0D14),
            contentColor = Color.White,
        ) {
            SafetySheetContent(
                isAccessibilityEnabled = isAccessibilityEnabled,
                actionLogs = actionLogs,
                firestoreSyncError = firestoreSyncError,
                onDismissFirestoreError = onDismissFirestoreError,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            )
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF0A0D14),
            contentColor = Color.White,
        ) {
            SettingsSheetContent(
                selectedVoice = selectedVoice,
                isSessionActive = isActive || isConnecting,
                hasMicPermission = hasMicPermission,
                hasOverlayPermission = hasOverlayPermission,
                isAccessibilityEnabled = isAccessibilityEnabled,
                userDisplayName = userDisplayName,
                userEmail = userEmail,
                firestoreSyncError = firestoreSyncError,
                onDismissFirestoreError = onDismissFirestoreError,
                onSelectVoice = onSelectVoice,
                onOpenMicPermission = onOpenMicPermission,
                onOpenOverlaySettings = onOpenOverlaySettings,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onReplayIntro = {
                    showSettingsSheet = false
                    onReplayIntro()
                },
                onSignOut = {
                    showSettingsSheet = false
                    onSignOut()
                },
            )
        }
    }
}

@Composable
private fun SafetySheetContent(
    isAccessibilityEnabled: Boolean,
    actionLogs: List<ActionLogEntry>,
    firestoreSyncError: String?,
    onDismissFirestoreError: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item {
            Text(
                text = "Safety & Guardrails",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
            )
        }
        if (!firestoreSyncError.isNullOrBlank()) {
            item {
                FirestoreErrorBanner(
                    message = firestoreSyncError,
                    onDismiss = onDismissFirestoreError,
                )
            }
        }
        item {
            SafetyRow(
                icon = Icons.Outlined.Lock,
                title = "Passwords Blocked",
                subtitle = "Password, PIN, and OTP fields are never read or typed.",
            )
        }
        item {
            SafetyRow(
                icon = Icons.Outlined.AccountBalance,
                title = "Banking Apps Blocked",
                subtitle = "Automation and screen-share frames automatically pause in banking apps.",
            )
        }
        item {
            SafetyRow(
                icon = Icons.Outlined.VerifiedUser,
                title = "Confirm Before Send, Delete, or Pay",
                subtitle = "Sensitive actions pause for your explicit on-screen Confirm tap.",
            )
        }
        item {
            SafetyRow(
                icon = Icons.Outlined.Timer,
                title = "10-Minute Auto-Stop",
                subtitle = "Sessions and Accessibility control stop automatically at 10:00.",
            )
        }
        item {
            OutlinedButton(
                onClick = onOpenAccessibilitySettings,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("sheet_accessibility_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccessibilityNew,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    if (isAccessibilityEnabled) "Accessibility Enabled • Manage" else "Enable Accessibility in Settings"
                )
            }
        }
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = null,
                    tint = Color(0xFF38BDF8),
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Recent Actions",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
            }
        }
        if (actionLogs.isEmpty()) {
            item {
                Text(
                    text = "No actions logged yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF64748B),
                )
            }
        } else {
            items(actionLogs.take(10), key = { it.id }) { log ->
                Surface(
                    color = Color(0xFF111827),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = log.toolName,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF38BDF8),
                            )
                            Text(
                                text = when (log.status) {
                                    ActionLogStatus.BLOCKED_POLICY -> "Blocked"
                                    ActionLogStatus.CONFIRMED -> "Confirmed"
                                    ActionLogStatus.CANCELLED -> "Cancelled"
                                    ActionLogStatus.EXECUTED -> "Executed"
                                    ActionLogStatus.FAILED -> "Failed"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (log.status == ActionLogStatus.BLOCKED_POLICY) {
                                    Color(0xFFFCA5A5)
                                } else {
                                    Color(0xFF94A3B8)
                                },
                            )
                        }
                        Text(
                            text = log.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE2E8F0),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SafetyRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    Surface(
        color = Color(0xFF111827),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color(0xFF38BDF8),
                modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsSheetContent(
    selectedVoice: String,
    isSessionActive: Boolean,
    hasMicPermission: Boolean,
    hasOverlayPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    userDisplayName: String?,
    userEmail: String?,
    firestoreSyncError: String?,
    onDismissFirestoreError: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onOpenMicPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onReplayIntro: () -> Unit,
    onSignOut: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
        )

        if (!firestoreSyncError.isNullOrBlank()) {
            FirestoreErrorBanner(
                message = firestoreSyncError,
                onDismiss = onDismissFirestoreError,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = if (isSessionActive) "Voice (stop session to switch)" else "Gemini Live Voice",
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFF94A3B8),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GeminiLiveClient.AVAILABLE_VOICES.forEach { voice ->
                    FilterChip(
                        selected = selectedVoice == voice,
                        onClick = { if (!isSessionActive) onSelectVoice(voice) },
                        enabled = !isSessionActive,
                        label = { Text(voice) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Permissions",
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFF94A3B8),
            )
            PermissionStatusRow(
                icon = Icons.Outlined.Mic,
                label = "Microphone",
                granted = hasMicPermission,
                onClick = onOpenMicPermission,
            )
            PermissionStatusRow(
                icon = Icons.Outlined.Layers,
                label = "Display over other apps",
                granted = hasOverlayPermission,
                onClick = onOpenOverlaySettings,
            )
            PermissionStatusRow(
                icon = Icons.Outlined.AccessibilityNew,
                label = "Accessibility Control",
                granted = isAccessibilityEnabled,
                onClick = onOpenAccessibilitySettings,
            )
        }

        Surface(
            color = Color(0xFF111827),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_account),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF94A3B8),
                    )
                    Text(
                        text = userDisplayName?.takeIf { it.isNotBlank() }
                            ?: userEmail?.takeIf { it.isNotBlank() }
                            ?: "Google Account",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = onSignOut,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("sign_out_button"),
                ) {
                    Text(
                        text = stringResource(R.string.action_sign_out),
                        color = Color(0xFFFCA5A5),
                    )
                }
            }
        }

        Button(
            onClick = onReplayIntro,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF1E293B),
                contentColor = Color.White,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("replay_intro_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Replay,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text("Replay Unboxing Intro")
        }
    }
}

@Composable
private fun FirestoreErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        color = Color(0xFF2B0A10),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF7F1D1D)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFFEE2E2),
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.action_dismiss),
                    color = Color(0xFFFCA5A5),
                )
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    icon: ImageVector,
    label: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = Color(0xFF111827),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color(0xFF38BDF8),
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
            }
            Text(
                text = if (granted) "On" else "Enable",
                style = MaterialTheme.typography.labelLarge,
                color = if (granted) Color(0xFF34D399) else Color(0xFF60A5FA),
            )
        }
    }
}
