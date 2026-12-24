package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.SessionStatus
import com.example.ui.SpeakerRole
import com.example.ui.TranscriptMessage

@Composable
fun VoiceCockpitTab(
    status: SessionStatus,
    isMuted: Boolean,
    micLevel: Float,
    speakerLevel: Float,
    isScreenSharing: Boolean,
    latestScreenPreview: ByteArray?,
    isAccessibilityEnabled: Boolean,
    isAccessibilityArmed: Boolean,
    isBankingForeground: Boolean,
    transcripts: List<TranscriptMessage>,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onToggleMute: () -> Unit,
    onRequestScreenShare: () -> Unit,
    onStopScreenShare: () -> Unit,
    onSendTextPrompt: (String) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var quickInput by remember { mutableStateOf("") }

    LaunchedEffect(transcripts.size, transcripts.lastOrNull()?.text?.length) {
        if (transcripts.isNotEmpty()) {
            listState.animateScrollToItem(transcripts.lastIndex)
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        // 1. Hero Voice Orb & Status Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(MaterialTheme.shapes.large)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.large,
                )
                .background(MaterialTheme.colorScheme.surface),
        ) {
            NebulaHeroBackdrop(
                modifier = Modifier
                    .matchParentSize(),
            )

            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(50),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Password-Safe • Gemini 3.8 Live",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Mini screen share live preview badge if active
                    AnimatedVisibility(visible = isScreenSharing) {
                        ScreenShareMiniBadge(previewJpeg = latestScreenPreview)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                VoiceOrb(
                    status = status,
                    micLevel = micLevel,
                    speakerLevel = speakerLevel,
                    isMuted = isMuted,
                )

                val statusLabel = when {
                    status is SessionStatus.Connecting -> stringResource(R.string.status_connecting)
                    status is SessionStatus.Stopping -> stringResource(R.string.status_stopping)
                    status is SessionStatus.Active && isMuted -> stringResource(R.string.status_muted)
                    status is SessionStatus.Active && speakerLevel > 0.08f -> stringResource(R.string.status_speaking)
                    status is SessionStatus.Active -> stringResource(R.string.status_listening)
                    status is SessionStatus.Error -> status.message
                    else -> stringResource(R.string.status_ready)
                }

                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (status is SessionStatus.Error || (status is SessionStatus.Active && isMuted)) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    textAlign = TextAlign.Center,
                )

                if (status is SessionStatus.Error) {
                    TextButton(onClick = onDismissError) {
                        Text(stringResource(R.string.action_dismiss))
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Surface(
                    color = when {
                        isBankingForeground -> MaterialTheme.colorScheme.errorContainer
                        isAccessibilityArmed -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
                    },
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .clickable(enabled = !isAccessibilityEnabled) { onOpenAccessibilitySettings() }
                        .testTag("accessibility_status_pill"),
                ) {
                    Text(
                        text = when {
                            isBankingForeground -> "Banking App Protected • Control Paused"
                            !isAccessibilityEnabled -> "System Control Off • Tap to Enable in Settings"
                            isAccessibilityArmed -> "System Control Active • Stop Overlay Visible"
                            else -> "System Control Ready (Arms During Session)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isBankingForeground -> MaterialTheme.colorScheme.onErrorContainer
                            isAccessibilityArmed -> MaterialTheme.colorScheme.onTertiaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // Mic permission banner if missing
        if (!hasMicPermission) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.mic_permission_required),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onRequestMicPermission,
                        modifier = Modifier.testTag("grant_mic_button"),
                    ) {
                        Text(stringResource(R.string.mic_permission_grant))
                    }
                }
            }
        }

        // 2. Live Transcription Feed
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (transcripts.isEmpty()) {
                EmptyTranscriptState(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 28.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(transcripts, key = { it.id }) { msg ->
                        TranscriptBubble(message = msg)
                    }
                }
            }
        }

        // Quick text input when live session is active
        AnimatedVisibility(visible = status is SessionStatus.Active) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = quickInput,
                    onValueChange = { quickInput = it },
                    placeholder = { Text("Send a quiet text prompt…") },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (quickInput.isNotBlank()) {
                                onSendTextPrompt(quickInput)
                                quickInput = ""
                            }
                        }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_prompt_input"),
                )
                FilledTonalIconButton(
                    onClick = {
                        if (quickInput.isNotBlank()) {
                            onSendTextPrompt(quickInput)
                            quickInput = ""
                        }
                    },
                    modifier = Modifier.testTag("send_quick_prompt_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send prompt",
                    )
                }
            }
        }

        // 3. Bottom Control Dock (Mute, Start/Stop, Screen Share)
        VoiceControlDock(
            status = status,
            isMuted = isMuted,
            isScreenSharing = isScreenSharing,
            onStartVoice = {
                if (!hasMicPermission) {
                    onRequestMicPermission()
                } else {
                    onStartVoice()
                }
            },
            onStopVoice = onStopVoice,
            onToggleMute = onToggleMute,
            onRequestScreenShare = onRequestScreenShare,
            onStopScreenShare = onStopScreenShare,
        )
    }
}

@Composable
private fun ScreenShareMiniBadge(previewJpeg: ByteArray?) {
    val bitmap = remember(previewJpeg) {
        previewJpeg?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
                .getOrNull()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Shared screen preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.tertiary)
                )
            }
            Text(
                text = "Screen Live",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun EmptyTranscriptState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.GraphicEq,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
            modifier = Modifier.size(36.dp),
        )
        Text(
            text = stringResource(R.string.empty_transcript_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.empty_transcript_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TranscriptBubble(message: TranscriptMessage) {
    val isUser = message.role == SpeakerRole.USER
    val isSystem = message.role == SpeakerRole.SYSTEM

    if (isSystem) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                shape = RoundedCornerShape(50),
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp,
            ),
            modifier = Modifier.fillMaxWidth(0.84f),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (isUser) "You" else "VoicePilot",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.secondary
                    },
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}

@Composable
private fun VoiceControlDock(
    status: SessionStatus,
    isMuted: Boolean,
    isScreenSharing: Boolean,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onToggleMute: () -> Unit,
    onRequestScreenShare: () -> Unit,
    onStopScreenShare: () -> Unit,
) {
    val isActive = status is SessionStatus.Active
    val isConnecting = status is SessionStatus.Connecting

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Mute / Unmute button (48dp+ guaranteed)
            FilledTonalIconButton(
                onClick = onToggleMute,
                enabled = isActive,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (isMuted && isActive) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (isMuted && isActive) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
                modifier = Modifier
                    .size(52.dp)
                    .testTag("mute_button"),
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                    contentDescription = if (isMuted) {
                        stringResource(R.string.action_unmute)
                    } else {
                        stringResource(R.string.action_mute)
                    },
                )
            }

            // Primary Start Voice / Stop Session button
            Button(
                onClick = {
                    if (isActive || isConnecting) onStopVoice() else onStartVoice()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isActive || isConnecting) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    contentColor = if (isActive || isConnecting) {
                        MaterialTheme.colorScheme.onError
                    } else {
                        MaterialTheme.colorScheme.onPrimary
                    },
                ),
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .testTag("voice_toggle_button"),
            ) {
                if (isConnecting) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onError,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_stop))
                } else if (isActive) {
                    Icon(
                        imageVector = Icons.Default.CallEnd,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_stop))
                } else {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_start_voice))
                }
            }

            // Screen Share / Stop Sharing button (48dp+ guaranteed)
            FilledTonalButton(
                onClick = {
                    if (isScreenSharing) onStopScreenShare() else onRequestScreenShare()
                },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (isScreenSharing) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (isScreenSharing) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
                shape = RoundedCornerShape(26.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .testTag("screen_share_button"),
            ) {
                Icon(
                    imageVector = if (isScreenSharing) {
                        Icons.Default.StopScreenShare
                    } else {
                        Icons.Default.ScreenShare
                    },
                    contentDescription = if (isScreenSharing) {
                        stringResource(R.string.action_stop_sharing)
                    } else {
                        stringResource(R.string.action_share_screen)
                    },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
