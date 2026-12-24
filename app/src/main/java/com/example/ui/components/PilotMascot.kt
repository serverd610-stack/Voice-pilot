package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sin

enum class MascotMood {
    IDLE,
    CONNECTING,
    LISTENING,
    SPEAKING,
    MUTED,
    WORKING,
}

@Composable
fun PilotMascot(
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    mood: MascotMood = MascotMood.IDLE,
    audioLevel: Float = 0f,
    dropAndBounce: Boolean = false,
    onLandingComplete: () -> Unit = {},
) {
    val infinite = rememberInfiniteTransition(label = "mascot_float")
    val floatPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "float_phase",
    )

    val dropOffsetY = remember(dropAndBounce) { Animatable(if (dropAndBounce) -340f else 0f) }
    val squashX = remember(dropAndBounce) { Animatable(1f) }
    val squashY = remember(dropAndBounce) { Animatable(1f) }
    var blinkHeightScale by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(dropAndBounce) {
        if (dropAndBounce) {
            delay(80L)
            dropOffsetY.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow,
                ),
            )
            // Subtle squash & stretch impact right after drop
            launch {
                squashX.animateTo(1.12f, tween(90))
                squashX.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
            }
            launch {
                squashY.animateTo(0.88f, tween(90))
                squashY.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
            }
            onLandingComplete()
        } else {
            onLandingComplete()
        }
    }

    // Natural eye blinking loop
    LaunchedEffect(Unit) {
        while (true) {
            delay(2800L + ((System.currentTimeMillis() % 1100L)))
            blinkHeightScale = 0.08f
            delay(115L)
            blinkHeightScale = 1f
            // Occasional double blink
            if (System.currentTimeMillis() % 4L == 0L) {
                delay(150L)
                blinkHeightScale = 0.08f
                delay(100L)
                blinkHeightScale = 1f
            }
        }
    }

    val bobDp = sin(floatPhase) * 5.5f
    val voiceBounce = 1f + audioLevel.coerceIn(0f, 1f) * 0.08f

    Canvas(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                translationY = dropOffsetY.value.dp.toPx() + bobDp.dp.toPx()
                scaleX = squashX.value * voiceBounce
                scaleY = squashY.value * voiceBounce
            },
    ) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f

        // Subtle halo behind the white mascot
        val haloColor = when (mood) {
            MascotMood.MUTED -> Color(0x44FBBF24)
            MascotMood.SPEAKING, MascotMood.WORKING -> Color(0x5538BDF8)
            MascotMood.CONNECTING -> Color(0x5560A5FA)
            else -> Color(0x3838BDF8)
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(haloColor, Color.Transparent),
                center = Offset(cx, cy),
                radius = w * 0.52f,
            ),
            radius = w * 0.52f,
            center = Offset(cx, cy),
        )

        // Rounded white body shape (cute pill-squircle silhouette)
        val bodyW = w * 0.78f
        val bodyH = h * 0.66f
        val left = cx - bodyW / 2f
        val top = cy - bodyH / 2f
        val cornerRadius = bodyH * 0.46f

        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFFFFFFFF),
                    Color(0xFFF1F5F9),
                    Color(0xFFE2E8F0),
                ),
                startY = top,
                endY = top + bodyH,
            ),
            topLeft = Offset(left, top),
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
        )

        // Top gloss highlight
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.75f),
                    Color.Transparent,
                ),
                startY = top + bodyH * 0.05f,
                endY = top + bodyH * 0.42f,
            ),
            topLeft = Offset(left + bodyW * 0.14f, top + bodyH * 0.06f),
            size = Size(bodyW * 0.72f, bodyH * 0.28f),
            cornerRadius = CornerRadius(bodyH * 0.22f, bodyH * 0.22f),
        )

        // Two expressive dark eyes
        val eyeSpacing = bodyW * 0.21f
        val eyeW = bodyW * 0.125f
        val baseEyeH = when (mood) {
            MascotMood.MUTED -> bodyH * 0.075f
            MascotMood.SPEAKING -> bodyH * 0.215f
            MascotMood.CONNECTING -> bodyH * 0.195f
            else -> bodyH * 0.185f
        }
        val currentEyeH = (baseEyeH * blinkHeightScale).coerceAtLeast(bodyH * 0.025f)

        val eyeLookOffsetX = when (mood) {
            MascotMood.WORKING -> sin(floatPhase * 2f) * (bodyW * 0.04f)
            MascotMood.CONNECTING -> sin(floatPhase * 1.5f) * (bodyW * 0.03f)
            else -> 0f
        }
        val eyeCenterY = cy - bodyH * 0.02f

        val eyeColor = Color(0xFF0A0F1C)
        listOf(-eyeSpacing, eyeSpacing).forEach { offsetX ->
            val ex = cx + offsetX + eyeLookOffsetX
            drawRoundRect(
                color = eyeColor,
                topLeft = Offset(ex - eyeW / 2f, eyeCenterY - currentEyeH / 2f),
                size = Size(eyeW, currentEyeH),
                cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f),
            )
            if (blinkHeightScale > 0.6f && mood != MascotMood.MUTED) {
                val glintR = eyeW * 0.22f
                drawCircle(
                    color = Color.White,
                    radius = glintR,
                    center = Offset(ex - eyeW * 0.18f, eyeCenterY - currentEyeH * 0.22f),
                )
            }
        }
    }
}
