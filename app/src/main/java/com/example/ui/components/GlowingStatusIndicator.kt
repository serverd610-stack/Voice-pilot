package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Breathing glowing LED indicator dot used in status pills and live indicators.
 */
@Composable
fun GlowingStatusDot(
    color: Color,
    isPulsing: Boolean,
    modifier: Modifier = Modifier,
    dotSize: Dp = 18.dp,
    pulseDurationMs: Int = 1200,
) {
    val infinite = rememberInfiniteTransition(label = "glow_status_dot")
    val pulse by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = pulseDurationMs, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dot_pulse",
    )
    val smoothColor by animateColorAsState(
        targetValue = color,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "dot_color",
    )

    val effectivePulse = if (isPulsing) pulse else 0.45f

    Canvas(modifier = modifier.size(dotSize)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val haloRadius = (size.minDimension / 2f) * (0.78f + 0.22f * effectivePulse)
        val coreRadius = size.minDimension * 0.22f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    smoothColor.copy(alpha = 0.72f * effectivePulse),
                    smoothColor.copy(alpha = 0.18f * effectivePulse),
                    Color.Transparent,
                ),
                center = center,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = center,
        )
        drawCircle(
            color = smoothColor,
            radius = coreRadius,
            center = center,
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.65f),
            radius = coreRadius * 0.38f,
            center = Offset(center.x - coreRadius * 0.2f, center.y - coreRadius * 0.2f),
        )
    }
}

/**
 * Animated pill with a glowing LED indicator and smooth crossfade/slide text transitions.
 */
@Composable
fun GlowingStatusPill(
    label: String,
    accentColor: Color,
    isPulsing: Boolean,
    modifier: Modifier = Modifier,
    pulseDurationMs: Int = 1200,
) {
    val borderColor by animateColorAsState(
        targetValue = accentColor.copy(alpha = 0.48f),
        animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
        label = "pill_border_color",
    )
    val bgColor by animateColorAsState(
        targetValue = accentColor.copy(alpha = 0.11f),
        animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
        label = "pill_bg_color",
    )

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GlowingStatusDot(
                color = accentColor,
                isPulsing = isPulsing,
                dotSize = 16.dp,
                pulseDurationMs = pulseDurationMs,
            )
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 2 }) togetherWith
                        (fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 })
                },
                label = "status_pill_label",
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFE2E8F0),
                )
            }
        }
    }
}
