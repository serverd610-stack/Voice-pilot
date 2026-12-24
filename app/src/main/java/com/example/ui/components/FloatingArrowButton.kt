package com.example.ui.components

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Distinct holographic visual states for the Skydive2.0 Arrow voice button.
 */
enum class VoiceArrowVisualState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR,
    STOPPED,
}

/**
 * Futuristic cyan/blue holographic arrow-shaped voice control replacing the old
 * mascot listening circle. Responds smoothly to voice activity and session states.
 */
@Composable
fun FloatingArrowButton(
    visualState: VoiceArrowVisualState,
    audioLevel: Float,
    contentDescription: String,
    enabled: Boolean = true,
    size: Dp = 276.dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clampedLevel = audioLevel.coerceIn(0f, 1f)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val primaryColor by animateColorAsState(
        targetValue = when (visualState) {
            VoiceArrowVisualState.IDLE -> Color(0xFF0EA5E9)
            VoiceArrowVisualState.LISTENING -> Color(0xFF00E5FF)
            VoiceArrowVisualState.THINKING -> Color(0xFF38BDF8)
            VoiceArrowVisualState.SPEAKING -> Color(0xFF22D3EE)
            VoiceArrowVisualState.ERROR -> Color(0xFFEF4444)
            VoiceArrowVisualState.STOPPED -> Color(0xFF475569)
        },
        animationSpec = tween(320),
        label = "arrow_primary_color",
    )

    val secondaryColor by animateColorAsState(
        targetValue = when (visualState) {
            VoiceArrowVisualState.IDLE -> Color(0xFF2563EB)
            VoiceArrowVisualState.LISTENING -> Color(0xFF0284C7)
            VoiceArrowVisualState.THINKING -> Color(0xFF6366F1)
            VoiceArrowVisualState.SPEAKING -> Color(0xFF0EA5E9)
            VoiceArrowVisualState.ERROR -> Color(0xFF991B1B)
            VoiceArrowVisualState.STOPPED -> Color(0xFF1E293B)
        },
        animationSpec = tween(320),
        label = "arrow_secondary_color",
    )

    val coreHighlight by animateColorAsState(
        targetValue = when (visualState) {
            VoiceArrowVisualState.ERROR -> Color(0xFFFCA5A5)
            VoiceArrowVisualState.STOPPED -> Color(0xFF94A3B8)
            else -> Color(0xFFE0F7FF)
        },
        animationSpec = tween(320),
        label = "arrow_core_highlight",
    )

    val infinite = rememberInfiniteTransition(label = "arrow_holo_transition")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (visualState) {
                    VoiceArrowVisualState.LISTENING -> 1450
                    VoiceArrowVisualState.THINKING -> 1100
                    VoiceArrowVisualState.SPEAKING -> 950
                    VoiceArrowVisualState.ERROR -> 1600
                    else -> 2800
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "arrow_pulse",
    )

    val rotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (visualState) {
                    VoiceArrowVisualState.THINKING -> 1800
                    VoiceArrowVisualState.SPEAKING -> 4200
                    VoiceArrowVisualState.LISTENING -> 6500
                    else -> 12000
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "arrow_ring_rotation",
    )

    val hoverBreath by infinite.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (visualState == VoiceArrowVisualState.IDLE) 2400 else 1500,
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "arrow_hover_breath",
    )

    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 500f),
        label = "arrow_press_scale",
    )

    val reactiveScale by animateFloatAsState(
        targetValue = when (visualState) {
            VoiceArrowVisualState.SPEAKING -> 1f + clampedLevel * 0.11f
            VoiceArrowVisualState.LISTENING -> 1f + clampedLevel * 0.06f
            VoiceArrowVisualState.THINKING -> 1.02f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 360f),
        label = "arrow_reactive_scale",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .semantics {
                this.contentDescription = contentDescription
            }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = false, color = primaryColor),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .testTag("main_pilot_button"),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val combined = pressScale * reactiveScale
                    scaleX = combined
                    scaleY = combined
                },
        ) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val maxR = this.size.minDimension / 2f

            // 1. Deep holographic radial aura
            val auraStrength = when (visualState) {
                VoiceArrowVisualState.LISTENING -> 0.50f + clampedLevel * 0.28f
                VoiceArrowVisualState.SPEAKING -> 0.54f + clampedLevel * 0.30f
                VoiceArrowVisualState.THINKING -> 0.46f
                VoiceArrowVisualState.ERROR -> 0.44f
                VoiceArrowVisualState.STOPPED -> 0.16f
                VoiceArrowVisualState.IDLE -> 0.32f
            }
            val auraRadius = maxR * (0.94f + hoverBreath * 0.04f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = auraStrength.coerceAtMost(0.85f)),
                        secondaryColor.copy(alpha = auraStrength * 0.45f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = auraRadius,
                ),
                radius = auraRadius,
                center = center,
            )

            // 2. Dual shockwave rings (strong while LISTENING / SPEAKING / ERROR)
            val showStrongPulse = visualState == VoiceArrowVisualState.LISTENING ||
                visualState == VoiceArrowVisualState.SPEAKING ||
                visualState == VoiceArrowVisualState.THINKING ||
                visualState == VoiceArrowVisualState.ERROR
            listOf(pulse, (pulse + 0.5f) % 1f).forEach { phase ->
                val ringR = maxR * (0.50f + 0.46f * phase)
                val baseAlpha = when {
                    visualState == VoiceArrowVisualState.STOPPED -> 0.08f
                    showStrongPulse -> 0.62f
                    else -> 0.24f
                }
                drawCircle(
                    color = primaryColor.copy(alpha = (1f - phase) * baseAlpha),
                    radius = ringR,
                    center = center,
                    style = Stroke(width = (if (showStrongPulse) 2.2f else 1.4f).dp.toPx()),
                )
            }

            // 3. Rotating holographic segmented ring
            val ringRadius = maxR * 0.66f
            val ringStrokeWidth = (if (visualState == VoiceArrowVisualState.THINKING) 3.2f else 1.8f).dp.toPx()
            rotate(degrees = if (visualState == VoiceArrowVisualState.STOPPED) 0f else rotation, pivot = center) {
                val arcSize = Size(ringRadius * 2f, ringRadius * 2f)
                val arcTopLeft = Offset(center.x - ringRadius, center.y - ringRadius)
                if (visualState == VoiceArrowVisualState.THINKING) {
                    drawArc(
                        color = primaryColor.copy(alpha = 0.95f),
                        startAngle = 0f,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = ringStrokeWidth, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = secondaryColor.copy(alpha = 0.85f),
                        startAngle = 150f,
                        sweepAngle = 80f,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = ringStrokeWidth, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = coreHighlight.copy(alpha = 0.7f),
                        startAngle = 270f,
                        sweepAngle = 45f,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = ringStrokeWidth, cap = StrokeCap.Round),
                    )
                } else {
                    drawCircle(
                        color = primaryColor.copy(
                            alpha = when (visualState) {
                                VoiceArrowVisualState.STOPPED -> 0.25f
                                VoiceArrowVisualState.IDLE -> 0.42f
                                else -> 0.65f
                            }
                        ),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(
                            width = ringStrokeWidth,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(22f, 14f), 0f),
                        ),
                    )
                }
            }

            // 4. Audio-reactive radial equalizer spikes while SPEAKING or active LISTENING
            if (visualState == VoiceArrowVisualState.SPEAKING ||
                (visualState == VoiceArrowVisualState.LISTENING && clampedLevel > 0.04f)
            ) {
                val barCount = 24
                val baseR = maxR * 0.70f
                val maxBarLen = maxR * (0.08f + clampedLevel * 0.18f)
                for (i in 0 until barCount) {
                    val angleDeg = i * (360f / barCount) + (rotation * 0.2f)
                    val angleRad = Math.toRadians(angleDeg.toDouble())
                    val wave = (0.45f + 0.55f * sin(angleRad * 4.0 + pulse * Math.PI * 2.0).toFloat()).coerceIn(0.2f, 1f)
                    val barLen = maxBarLen * wave
                    val start = Offset(
                        center.x + cos(angleRad).toFloat() * baseR,
                        center.y + sin(angleRad).toFloat() * baseR,
                    )
                    val end = Offset(
                        center.x + cos(angleRad).toFloat() * (baseR + barLen),
                        center.y + sin(angleRad).toFloat() * (baseR + barLen),
                    )
                    drawLine(
                        color = if (visualState == VoiceArrowVisualState.SPEAKING) {
                            coreHighlight.copy(alpha = 0.78f)
                        } else {
                            primaryColor.copy(alpha = 0.62f)
                        },
                        start = start,
                        end = end,
                        strokeWidth = 2.4.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }

            // 5. Sleek dark glass holographic disc backing
            val discRadius = maxR * 0.56f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF0A1628).copy(alpha = 0.94f),
                        Color(0xFF040812).copy(alpha = 0.97f),
                    ),
                    center = center,
                    radius = discRadius,
                ),
                radius = discRadius,
                center = center,
            )
            drawCircle(
                color = primaryColor.copy(alpha = if (visualState == VoiceArrowVisualState.STOPPED) 0.35f else 0.78f),
                radius = discRadius,
                center = center,
                style = Stroke(width = 1.8.dp.toPx()),
            )

            // 6. Futuristic holographic ARROW silhouette (pointing upward / forward)
            val bobOffsetY = if (visualState == VoiceArrowVisualState.STOPPED) 0f else hoverBreath * 3.dp.toPx()
            val arrowCenter = Offset(center.x, center.y + bobOffsetY)
            val arrowH = discRadius * 1.18f
            val arrowW = discRadius * 0.98f

            val outerArrow = Path().apply {
                moveTo(arrowCenter.x, arrowCenter.y - arrowH * 0.56f) // Tip
                lineTo(arrowCenter.x + arrowW * 0.52f, arrowCenter.y + arrowH * 0.42f) // Right wing
                lineTo(arrowCenter.x, arrowCenter.y + arrowH * 0.14f) // Center notch
                lineTo(arrowCenter.x - arrowW * 0.52f, arrowCenter.y + arrowH * 0.42f) // Left wing
                close()
            }

            // Outer glowing halo stroke behind arrow
            drawPath(
                path = outerArrow,
                color = primaryColor.copy(alpha = if (visualState == VoiceArrowVisualState.STOPPED) 0.12f else 0.36f),
                style = Stroke(
                    width = 9.dp.toPx(),
                    join = StrokeJoin.Round,
                    cap = StrokeCap.Round,
                ),
            )

            // Arrow metallic holographic gradient fill
            drawPath(
                path = outerArrow,
                brush = Brush.linearGradient(
                    colors = listOf(
                        coreHighlight,
                        primaryColor,
                        secondaryColor,
                    ),
                    start = Offset(arrowCenter.x, arrowCenter.y - arrowH * 0.56f),
                    end = Offset(arrowCenter.x, arrowCenter.y + arrowH * 0.44f),
                ),
            )

            // Crisp rim highlight
            drawPath(
                path = outerArrow,
                color = coreHighlight.copy(alpha = if (visualState == VoiceArrowVisualState.STOPPED) 0.45f else 0.95f),
                style = Stroke(
                    width = 1.6.dp.toPx(),
                    join = StrokeJoin.Round,
                    cap = StrokeCap.Round,
                ),
            )

            // Inner glowing chevron energy core
            val innerArrow = Path().apply {
                moveTo(arrowCenter.x, arrowCenter.y - arrowH * 0.28f)
                lineTo(arrowCenter.x + arrowW * 0.22f, arrowCenter.y + arrowH * 0.10f)
                lineTo(arrowCenter.x, arrowCenter.y - arrowH * 0.02f)
                lineTo(arrowCenter.x - arrowW * 0.22f, arrowCenter.y + arrowH * 0.10f)
                close()
            }
            drawPath(
                path = innerArrow,
                color = Color(0xFF04101F).copy(alpha = 0.55f),
            )

            // Center energy beacon dot (red/alert in ERROR, dim in STOPPED, electric cyan otherwise)
            drawCircle(
                color = when (visualState) {
                    VoiceArrowVisualState.ERROR -> Color(0xFFFCA5A5)
                    VoiceArrowVisualState.STOPPED -> Color(0xFF64748B)
                    else -> Color.White.copy(alpha = 0.85f + clampedLevel * 0.15f)
                },
                radius = (3.5f + clampedLevel * 2.5f).dp.toPx(),
                center = Offset(arrowCenter.x, arrowCenter.y - arrowH * 0.08f),
            )
        }
    }
}
