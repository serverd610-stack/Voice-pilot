package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CyanElectric
import com.example.ui.theme.IndigoGlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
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
    val infinite = rememberInfiniteTransition(label = "mascot_motion")
    val floatPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "float_phase",
    )
    val orbitAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orbit_angle",
    )
    val haloBreath by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "halo_breath",
    )

    val dropOffsetY = remember(dropAndBounce) { Animatable(if (dropAndBounce) -340f else 0f) }
    val squashX = remember(dropAndBounce) { Animatable(1f) }
    val squashY = remember(dropAndBounce) { Animatable(1f) }
    var targetBlink by remember { mutableFloatStateOf(1f) }

    val smoothBlink by animateFloatAsState(
        targetValue = targetBlink,
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = 700f,
        ),
        label = "mascot_blink",
    )

    val smoothAudio by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = spring(
            dampingRatio = 0.6f,
            stiffness = 380f,
        ),
        label = "mascot_audio",
    )

    val targetHaloColor = when (mood) {
        MascotMood.MUTED -> AmberWarn.copy(alpha = 0.42f)
        MascotMood.SPEAKING -> CyanElectric.copy(alpha = 0.56f)
        MascotMood.WORKING -> IndigoGlow.copy(alpha = 0.54f)
        MascotMood.CONNECTING -> IndigoGlow.copy(alpha = 0.48f)
        MascotMood.LISTENING -> CyanElectric.copy(alpha = 0.42f)
        MascotMood.IDLE -> CyanElectric.copy(alpha = 0.28f)
    }
    val haloColor by animateColorAsState(
        targetValue = targetHaloColor,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "mascot_halo_color",
    )

    val ringIntensity by animateFloatAsState(
        targetValue = when (mood) {
            MascotMood.CONNECTING, MascotMood.WORKING -> 1f
            MascotMood.SPEAKING -> 0.85f
            MascotMood.LISTENING -> 0.55f
            MascotMood.MUTED -> 0.35f
            MascotMood.IDLE -> 0f
        },
        animationSpec = tween(durationMillis = 320),
        label = "mascot_ring_intensity",
    )

    val targetEyeHeightFactor = when (mood) {
        MascotMood.MUTED -> 0.075f
        MascotMood.SPEAKING -> 0.22f
        MascotMood.CONNECTING -> 0.195f
        MascotMood.WORKING -> 0.17f
        MascotMood.LISTENING -> 0.20f
        MascotMood.IDLE -> 0.185f
    }
    val eyeHeightFactor by animateFloatAsState(
        targetValue = targetEyeHeightFactor,
        animationSpec = spring(
            dampingRatio = 0.68f,
            stiffness = 420f,
        ),
        label = "mascot_eye_height",
    )

    val eyeLookTarget = when (mood) {
        MascotMood.WORKING -> sin(floatPhase * 2f) * 0.048f
        MascotMood.CONNECTING -> sin(floatPhase * 1.6f) * 0.038f
        MascotMood.LISTENING -> sin(floatPhase) * 0.015f
        else -> 0f
    }
    val eyeLookOffsetRatio by animateFloatAsState(
        targetValue = eyeLookTarget,
        animationSpec = spring(stiffness = 320f, dampingRatio = 0.8f),
        label = "mascot_eye_look",
    )

    val targetTiltDeg = when (mood) {
        MascotMood.LISTENING -> sin(floatPhase) * 3.2f
        MascotMood.SPEAKING -> sin(floatPhase * 2f) * 4.2f
        MascotMood.WORKING -> sin(floatPhase * 1.5f) * 5.0f
        MascotMood.CONNECTING -> sin(floatPhase * 1.8f) * 3.8f
        MascotMood.MUTED -> -2.5f
        MascotMood.IDLE -> sin(floatPhase) * 1.4f
    }
    val smoothTiltDeg by animateFloatAsState(
        targetValue = targetTiltDeg,
        animationSpec = spring(stiffness = 220f, dampingRatio = 0.78f),
        label = "mascot_tilt",
    )

    val eyeColor = Color(0xFF0A0F1C)
    val rimColor = MaterialTheme.colorScheme.primary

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
                squashX.animateTo(1.13f, tween(85))
                squashX.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
            }
            launch {
                squashY.animateTo(0.87f, tween(85))
                squashY.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
            }
            onLandingComplete()
        } else {
            onLandingComplete()
        }
    }

    // Smooth natural eye blinking loop
    LaunchedEffect(Unit) {
        while (true) {
            delay(2800L + ((System.currentTimeMillis() % 1100L)))
            targetBlink = 0.08f
            delay(130L)
            targetBlink = 1f
            // Occasional double blink
            if (System.currentTimeMillis() % 4L == 0L) {
                delay(160L)
                targetBlink = 0.08f
                delay(115L)
                targetBlink = 1f
            }
        }
    }

    val bobDp = sin(floatPhase) * (if (mood == MascotMood.SPEAKING) 6.5f else 5.0f)
    val moodBreath = 1f + haloBreath * (if (mood == MascotMood.LISTENING || mood == MascotMood.SPEAKING) 0.03f else 0.015f)
    val voiceBounce = moodBreath + smoothAudio * 0.095f

    Canvas(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                translationY = dropOffsetY.value.dp.toPx() + bobDp.dp.toPx()
                rotationZ = smoothTiltDeg
                scaleX = squashX.value * voiceBounce
                scaleY = squashY.value * voiceBounce
            },
    ) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f

        // Layered breathing radial halo behind the white mascot
        val haloRadius = w * (0.48f + haloBreath * 0.06f + smoothAudio * 0.09f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    haloColor.copy(alpha = (haloColor.alpha + smoothAudio * 0.25f).coerceAtMost(0.85f)),
                    haloColor.copy(alpha = haloColor.alpha * 0.3f),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = Offset(cx, cy),
        )

        // Luminous sweeping orbit arc during Connecting / Working moods
        if (ringIntensity > 0.02f && (mood == MascotMood.CONNECTING || mood == MascotMood.WORKING)) {
            val arcRadius = w * 0.48f
            val arcSize = Size(arcRadius * 2f, arcRadius * 2f)
            val arcTopLeft = Offset(cx - arcRadius, cy - arcRadius)
            drawArc(
                color = haloColor.copy(alpha = 0.85f * ringIntensity),
                startAngle = orbitAngle,
                sweepAngle = if (mood == MascotMood.WORKING) 120f else 85f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
            )
            // Orbiting sparkle dot
            val dotRad = Math.toRadians((orbitAngle + if (mood == MascotMood.WORKING) 120f else 85f).toDouble())
            val dotX = cx + (arcRadius * cos(dotRad)).toFloat()
            val dotY = cy + (arcRadius * sin(dotRad)).toFloat()
            drawCircle(
                color = Color.White.copy(alpha = 0.9f * ringIntensity),
                radius = 2.4.dp.toPx(),
                center = Offset(dotX, dotY),
            )
        }

        // Rounded white body shape (cute pill-squircle silhouette)
        val bodyW = w * 0.78f
        val bodyH = h * 0.66f
        val left = cx - bodyW / 2f
        val top = cy - bodyH / 2f
        val cornerRadius = bodyH * 0.46f

        // Soft glowing rim outline reacting to mood and voice amplitude
        if (ringIntensity > 0.05f) {
            drawRoundRect(
                color = (if (mood == MascotMood.MUTED) AmberWarn else rimColor).copy(
                    alpha = (0.28f + smoothAudio * 0.45f) * ringIntensity,
                ),
                topLeft = Offset(left - 1.5.dp.toPx(), top - 1.5.dp.toPx()),
                size = Size(bodyW + 3.dp.toPx(), bodyH + 3.dp.toPx()),
                cornerRadius = CornerRadius(cornerRadius + 1.5.dp.toPx(), cornerRadius + 1.5.dp.toPx()),
                style = Stroke(width = 2.dp.toPx()),
            )
        }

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
                    Color.White.copy(alpha = 0.8f),
                    Color.Transparent,
                ),
                startY = top + bodyH * 0.05f,
                endY = top + bodyH * 0.42f,
            ),
            topLeft = Offset(left + bodyW * 0.14f, top + bodyH * 0.06f),
            size = Size(bodyW * 0.72f, bodyH * 0.28f),
            cornerRadius = CornerRadius(bodyH * 0.22f, bodyH * 0.22f),
        )

        // Subtle rosy-blue luminous cheek dots when Speaking or Listening
        if (mood == MascotMood.SPEAKING || (mood == MascotMood.LISTENING && smoothAudio > 0.12f)) {
            val cheekAlpha = if (mood == MascotMood.SPEAKING) {
                (0.22f + smoothAudio * 0.35f).coerceAtMost(0.55f)
            } else {
                (smoothAudio * 0.32f).coerceAtMost(0.32f)
            }
            val cheekOffsetX = bodyW * 0.30f
            val cheekY = cy + bodyH * 0.10f
            val cheekR = bodyW * 0.065f
            listOf(-cheekOffsetX, cheekOffsetX).forEach { ox ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(CyanElectric.copy(alpha = cheekAlpha), Color.Transparent),
                        center = Offset(cx + ox, cheekY),
                        radius = cheekR * 1.6f,
                    ),
                    radius = cheekR * 1.6f,
                    center = Offset(cx + ox, cheekY),
                )
            }
        }

        // Two expressive dark eyes with smooth animated height, gaze, and blinking
        val eyeSpacing = bodyW * 0.21f
        val eyeW = bodyW * 0.125f
        val baseEyeH = bodyH * eyeHeightFactor
        val currentEyeH = (baseEyeH * smoothBlink).coerceAtLeast(bodyH * 0.025f)
        val eyeLookOffsetX = bodyW * eyeLookOffsetRatio
        val eyeCenterY = cy - bodyH * 0.02f

        listOf(-eyeSpacing, eyeSpacing).forEach { offsetX ->
            val ex = cx + offsetX + eyeLookOffsetX
            drawRoundRect(
                color = eyeColor,
                topLeft = Offset(ex - eyeW / 2f, eyeCenterY - currentEyeH / 2f),
                size = Size(eyeW, currentEyeH),
                cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f),
            )
            if (smoothBlink > 0.55f && mood != MascotMood.MUTED) {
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
