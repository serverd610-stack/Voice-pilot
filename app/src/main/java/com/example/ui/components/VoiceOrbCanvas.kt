package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.ui.SessionStatus
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun NebulaHeroBackdrop(modifier: Modifier = Modifier) {
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_voice_nebula_1798127224765)
    } else {
        null
    }
    AsyncImage(
        model = R.drawable.img_voice_nebula_1798127224765,
        contentDescription = null,
        placeholder = previewPainter,
        error = previewPainter,
        contentScale = ContentScale.Crop,
        alpha = 0.28f,
        modifier = modifier,
    )
}

@Composable
fun VoiceOrb(
    status: SessionStatus,
    micLevel: Float,
    speakerLevel: Float,
    isMuted: Boolean,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "orb_pulse")
    val idleBreath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )
    val rotationAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "rotation",
    )

    val activeAmplitude = when {
        status !is SessionStatus.Active -> 0.08f * idleBreath
        isMuted -> speakerLevel.coerceAtLeast(0.05f)
        else -> maxOf(micLevel, speakerLevel)
    }
    val smoothLevel by animateFloatAsState(
        targetValue = activeAmplitude,
        animationSpec = spring(stiffness = 380f, dampingRatio = 0.7f),
        label = "level",
    )

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val liveColor = MaterialTheme.colorScheme.tertiary
    val muteColor = MaterialTheme.colorScheme.error

    val coreColor = when {
        status is SessionStatus.Error -> muteColor
        status is SessionStatus.Active && isMuted -> muteColor
        status is SessionStatus.Active && speakerLevel > 0.08f -> secondaryColor
        status is SessionStatus.Active -> primaryColor
        status is SessionStatus.Connecting -> liveColor
        else -> primaryColor.copy(alpha = 0.7f)
    }

    Box(
        modifier = modifier.size(164.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.minDimension / 2f
            val baseRadius = maxR * 0.48f
            val dynamicRadius = baseRadius + (maxR * 0.24f * smoothLevel)

            // Outer ambient glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = 0.34f),
                        coreColor.copy(alpha = 0.08f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = maxR,
                ),
                radius = maxR,
                center = center,
            )

            // Outer reactive acoustic wave ring
            val waveCount = 28
            for (i in 0 until waveCount) {
                val deg = (i * (360f / waveCount)) + rotationAngle
                val rad = Math.toRadians(deg.toDouble())
                val ripple = 1f + 0.16f * sin(rad * 3.0 + idleBreath * Math.PI).toFloat() * (0.3f + smoothLevel * 2.2f)
                val rInner = dynamicRadius * 1.05f
                val rOuter = dynamicRadius * (1.16f + 0.22f * smoothLevel) * ripple
                val start = Offset(
                    center.x + (rInner * cos(rad)).toFloat(),
                    center.y + (rInner * sin(rad)).toFloat(),
                )
                val end = Offset(
                    center.x + (rOuter * cos(rad)).toFloat(),
                    center.y + (rOuter * sin(rad)).toFloat(),
                )
                drawLine(
                    color = if (i % 2 == 0) coreColor.copy(alpha = 0.72f) else secondaryColor.copy(alpha = 0.55f),
                    start = start,
                    end = end,
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Crisp glowing core orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.92f),
                        coreColor,
                        coreColor.copy(alpha = 0.55f),
                    ),
                    center = center - Offset(dynamicRadius * 0.22f, dynamicRadius * 0.22f),
                    radius = dynamicRadius * 1.25f,
                ),
                radius = dynamicRadius,
                center = center,
            )

            // Inner geometric precision ring
            drawCircle(
                color = Color.White.copy(alpha = 0.28f),
                radius = dynamicRadius * 0.72f,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}
