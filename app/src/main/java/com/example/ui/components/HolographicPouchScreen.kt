package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun HolographicPouchScreen(
    onPouchOpened: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val infinite = rememberInfiniteTransition(label = "pouch_float")
    val floatPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pouch_phase",
    )
    val shimmerShift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer_shift",
    )
    val dotPulse by infinite.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dot_pulse",
    )

    val tearProgress = remember { Animatable(0f) }
    val flyUpOffsetY = remember { Animatable(0f) }
    val pouchAlpha = remember { Animatable(1f) }
    var isTorn by remember { mutableStateOf(false) }

    val pouchWidthDp = 252.dp
    val pouchHeightDp = 330.dp
    val trackLengthPx = with(density) { (pouchWidthDp - 36.dp).toPx() }
    var rawDragPx by remember { mutableFloatStateOf(0f) }

    fun completeOpen() {
        if (isTorn) return
        isTorn = true
        scope.launch {
            tearProgress.animateTo(1f, tween(160))
            delay(140L)
            launch {
                flyUpOffsetY.animateTo(
                    targetValue = -1500f,
                    animationSpec = tween(durationMillis = 560, easing = FastOutLinearInEasing),
                )
            }
            launch {
                delay(240L)
                pouchAlpha.animateTo(0f, tween(300))
            }
            delay(560L)
            onPouchOpened()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val tiltY = sin(floatPhase) * 9f
            val tiltX = cos(floatPhase * 0.8f) * 6f
            val hoverY = sin(floatPhase) * 10f

            Box(
                modifier = Modifier
                    .size(width = pouchWidthDp, height = pouchHeightDp)
                    .graphicsLayer {
                        translationY = hoverY.dp.toPx() + flyUpOffsetY.value.dp.toPx()
                        rotationY = tiltY
                        rotationX = tiltX
                        alpha = pouchAlpha.value
                        cameraDistance = 14f * density.density
                    }
                    .testTag("holographic_pouch"),
                contentAlignment = Alignment.TopStart,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val tearY = h * 0.19f
                    val progress = tearProgress.value
                    val tearX = w * 0.08f + (w * 0.84f) * progress

                    // Ambient foil glow
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0x3338BDF8),
                                Color(0x18818CF8),
                                Color.Transparent,
                            ),
                            center = Offset(w / 2f, h * 0.54f),
                            radius = w * 0.78f,
                        ),
                        radius = w * 0.78f,
                        center = Offset(w / 2f, h * 0.54f),
                    )

                    // Holographic metallic gradient shifts subtly with tilt/shimmer
                    val shiftOffset = shimmerShift * w * 1.4f
                    val foilBrush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF94A3B8),
                            Color(0xFFE2E8F0),
                            Color(0xFF7DD3FC),
                            Color(0xFFC4B5FD),
                            Color(0xFFF8FAFC),
                            Color(0xFF38BDF8),
                            Color(0xFFCBD5E1),
                        ),
                        start = Offset(-w * 0.4f + shiftOffset, 0f),
                        end = Offset(w * 0.9f + shiftOffset, h),
                    )

                    // Lower main foil pouch body
                    val bodyTop = tearY + 2.dp.toPx()
                    drawRoundRect(
                        brush = foilBrush,
                        topLeft = Offset(0f, bodyTop),
                        size = Size(w, h - bodyTop),
                        cornerRadius = CornerRadius(22.dp.toPx(), 22.dp.toPx()),
                    )

                    // Specular diagonal foil sheen across main body
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.04f),
                                Color.White.copy(alpha = 0.36f),
                                Color.Transparent,
                            ),
                            start = Offset(0f, bodyTop),
                            end = Offset(w * (0.4f + 0.5f * shimmerShift), h),
                        ),
                        topLeft = Offset(0f, bodyTop),
                        size = Size(w, h - bodyTop),
                        cornerRadius = CornerRadius(22.dp.toPx(), 22.dp.toPx()),
                    )

                    // Foil seal border
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.55f),
                        topLeft = Offset(1.dp.toPx(), bodyTop),
                        size = Size(w - 2.dp.toPx(), h - bodyTop - 1.dp.toPx()),
                        cornerRadius = CornerRadius(22.dp.toPx(), 22.dp.toPx()),
                        style = Stroke(width = 1.6.dp.toPx()),
                    )

                    // Subtle embossed inner frame & emblem mark on the pouch
                    drawRoundRect(
                        color = Color(0x400F172A),
                        topLeft = Offset(16.dp.toPx(), bodyTop + 18.dp.toPx()),
                        size = Size(w - 32.dp.toPx(), h - bodyTop - 36.dp.toPx()),
                        cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    // Minimal Pilot silhouette watermark embossed in foil center
                    val embossCx = w / 2f
                    val embossCy = bodyTop + (h - bodyTop) * 0.46f
                    drawRoundRect(
                        color = Color(0x280F172A),
                        topLeft = Offset(embossCx - 34.dp.toPx(), embossCy - 24.dp.toPx()),
                        size = Size(68.dp.toPx(), 48.dp.toPx()),
                        cornerRadius = CornerRadius(24.dp.toPx(), 24.dp.toPx()),
                    )
                    drawCircle(
                        color = Color(0x55FFFFFF),
                        radius = 4.dp.toPx(),
                        center = Offset(embossCx - 12.dp.toPx(), embossCy - 2.dp.toPx()),
                    )
                    drawCircle(
                        color = Color(0x55FFFFFF),
                        radius = 4.dp.toPx(),
                        center = Offset(embossCx + 12.dp.toPx(), embossCy - 2.dp.toPx()),
                    )

                    // Top tear-off flap (tilts & lifts up as torn)
                    val flapLift = progress * 22.dp.toPx()
                    val flapTilt = -progress * 0.16f
                    val flapPath = Path().apply {
                        moveTo(0f, tearY - flapLift)
                        lineTo(w, tearY - flapLift * (1f + flapTilt))
                        lineTo(w, 18.dp.toPx() - flapLift * 1.15f)
                        lineTo(0f, 18.dp.toPx() - flapLift)
                        close()
                    }
                    drawRoundRect(
                        brush = foilBrush,
                        topLeft = Offset(0f, -flapLift),
                        size = Size(w, tearY - 2.dp.toPx()),
                        cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx()),
                    )
                    // Crimp ridges on top foil strip
                    val crimpSteps = 28
                    for (i in 1 until crimpSteps) {
                        val rx = (w / crimpSteps) * i
                        drawLine(
                            color = Color(0x220F172A),
                            start = Offset(rx, 4.dp.toPx() - flapLift),
                            end = Offset(rx, tearY * 0.45f - flapLift),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }

                    // Untorn perforated seam remaining
                    if (progress < 0.98f) {
                        drawLine(
                            color = Color(0xAA0F172A),
                            start = Offset(tearX, tearY),
                            end = Offset(w - 8.dp.toPx(), tearY),
                            strokeWidth = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                        )
                    }

                    // Torn slit glow
                    if (progress > 0.02f) {
                        drawLine(
                            color = Color(0xFF38BDF8),
                            start = Offset(8.dp.toPx(), tearY),
                            end = Offset(tearX, tearY),
                            strokeWidth = 3.dp.toPx(),
                        )
                    }
                }

                // Draggable glowing blue dot at the tear seam (minimum 48dp touch target)
                val dotStartX = with(density) { 10.dp.toPx() }
                val dotY = with(density) { (pouchHeightDp * 0.19f).toPx() }
                val handleSizePx = with(density) { 52.dp.toPx() }
                val currentDotX = (dotStartX + trackLengthPx * tearProgress.value - handleSizePx / 2f).roundToInt()
                val currentDotY = (dotY - handleSizePx / 2f).roundToInt()

                Box(
                    modifier = Modifier
                        .offset { IntOffset(currentDotX, currentDotY) }
                        .size(52.dp)
                        .testTag("pouch_blue_dot")
                        .pointerInput(isTorn) {
                            if (isTorn) return@pointerInput
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    rawDragPx = tearProgress.value * trackLengthPx
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    rawDragPx = (rawDragPx + dragAmount).coerceIn(0f, trackLengthPx)
                                    val next = (rawDragPx / trackLengthPx).coerceIn(0f, 1f)
                                    scope.launch { tearProgress.snapTo(next) }
                                    if (next >= 0.72f) {
                                        completeOpen()
                                    }
                                },
                                onDragEnd = {
                                    if (!isTorn) {
                                        if (tearProgress.value >= 0.52f) {
                                            completeOpen()
                                        } else {
                                            scope.launch {
                                                tearProgress.animateTo(0f, spring())
                                            }
                                        }
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(44.dp)) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0x8838BDF8),
                                    Color.Transparent,
                                ),
                                center = c,
                                radius = (size.minDimension / 2f) * dotPulse,
                            ),
                            radius = (size.minDimension / 2f) * dotPulse,
                            center = c,
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color(0xFF93C5FD), Color(0xFF2563EB)),
                                center = c,
                                radius = 12.dp.toPx(),
                            ),
                            radius = 12.dp.toPx(),
                            center = c,
                        )
                        drawCircle(
                            color = Color.White,
                            radius = 3.5.dp.toPx(),
                            center = Offset(c.x - 3.dp.toPx(), c.y - 3.dp.toPx()),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = stringResource(R.string.pouch_drag_hint),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.4.sp,
                ),
                color = Color(0xFF93C5FD).copy(alpha = pouchAlpha.value),
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
}
