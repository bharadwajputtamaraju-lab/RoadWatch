package com.roadwatch.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Signature RoadWatch Launch Animation:
 * Displays our exact Light (Blue/White) or Dark (Emerald Green on True Black) lens icon,
 * animates the highway road dashes moving forward smoothly toward the viewer, pulses the REC dot,
 * and seamlessly reveals the live Dashcam screen.
 */
@Composable
fun RoadWatchAnimatedLaunchOverlay(
    isDark: Boolean,
    onFinished: () -> Unit
) {
    var visible by remember { mutableStateOf(true) }
    var entered by remember { mutableStateOf(false) }

    val entryScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.84f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "launchIconScale"
    )

    val infinite = rememberInfiniteTransition(label = "roadMotion")
    // Continuous smooth forward-moving road dash phase (0f -> 1f)
    val roadPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "roadPhase"
    )
    // Gentle REC indicator pulse
    val recAlpha by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "recPulse"
    )

    LaunchedEffect(Unit) {
        entered = true
        delay(1_150L)
        visible = false
        delay(320L)
        onFinished()
    }

    val bgColor = if (isDark) Color(0xFF000000) else Color(0xFFF4F8FF)
    val outerHousingColor = if (isDark) Color(0xFF161D28) else Color(0xFF1D63ED)
    val ringColor = if (isDark) Color(0xFF00E676) else Color(0xFFFFFFFF)
    val coreColor = if (isDark) Color(0xFF000000) else Color(0xFF0F2D6B)
    val roadFillColor = if (isDark) Color(0xFF00E676) else Color(0xFFFFFFFF)
    val dashColor = if (isDark) Color(0xFF000000) else Color(0xFF1D63ED)
    val titleColor = if (isDark) Color(0xFFF5F8FC) else Color(0xFF0F172A)
    val subtitleColor = if (isDark) Color(0xFF00E676) else Color(0xFF1D63ED)

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(tween(300)) + scaleOut(targetScale = 1.08f, animationSpec = tween(300))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgColor),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.graphicsLayer {
                    scaleX = entryScale
                    scaleY = entryScale
                }
            ) {
                Canvas(modifier = Modifier.size(136.dp)) {
                    val w = size.width
                    val h = size.height
                    val center = Offset(w / 2f, h / 2f)

                    // 1. Outer lens housing
                    drawCircle(color = outerHousingColor, radius = w * 0.44f, center = center)
                    // 2. Optical accent ring
                    drawCircle(color = ringColor, radius = w * 0.35f, center = center)
                    // 3. Aperture core
                    val coreRadius = w * 0.28f
                    drawCircle(color = coreColor, radius = coreRadius, center = center)

                    // 4. Perspective highway road clipped cleanly inside the aperture circle
                    val apertureClip = Path().apply {
                        addOval(
                            androidx.compose.ui.geometry.Rect(
                                center = center,
                                radius = coreRadius
                            )
                        )
                    }
                    clipPath(apertureClip) {
                        val horizonY = center.y - coreRadius * 0.12f
                        val bottomY = center.y + coreRadius * 1.05f
                        val topHalfW = coreRadius * 0.14f
                        val bottomHalfW = coreRadius * 0.56f

                        val roadPath = Path().apply {
                            moveTo(center.x - topHalfW, horizonY)
                            lineTo(center.x + topHalfW, horizonY)
                            lineTo(center.x + bottomHalfW, bottomY)
                            lineTo(center.x - bottomHalfW, bottomY)
                            close()
                        }
                        drawPath(path = roadPath, color = roadFillColor)

                        // Animated perspective road dashes moving downward toward viewer!
                        val totalSpan = bottomY - horizonY
                        val dashSlots = 3
                        for (i in 0 until dashSlots) {
                            val rawT = ((i.toFloat() / dashSlots) + roadPhase) % 1f
                            // Quadratic perspective easing so dashes accelerate & widen as they approach!
                            val tStart = rawT * rawT
                            val tEnd = ((rawT + 0.19f).coerceAtMost(1.05f)).let { it * it }

                            val y0 = horizonY + totalSpan * tStart
                            val y1 = horizonY + totalSpan * tEnd
                            val halfW0 = coreRadius * (0.032f + 0.065f * tStart)
                            val halfW1 = coreRadius * (0.032f + 0.065f * tEnd)

                            val dashPath = Path().apply {
                                moveTo(center.x - halfW0, y0)
                                lineTo(center.x + halfW0, y0)
                                lineTo(center.x + halfW1, y1)
                                lineTo(center.x - halfW1, y1)
                                close()
                            }
                            drawPath(path = dashPath, color = dashColor)
                        }
                    }

                    // 5. Specular lens glint
                    drawCircle(
                        color = Color.White.copy(alpha = if (isDark) 0.38f else 0.55f),
                        radius = w * 0.045f,
                        center = Offset(center.x - coreRadius * 0.48f, center.y - coreRadius * 0.42f)
                    )

                    // 6. Pulsing REC indicator dot
                    drawCircle(
                        color = Color(0xFFFF3B30).copy(alpha = recAlpha),
                        radius = w * 0.062f,
                        center = Offset(center.x + w * 0.30f, center.y - h * 0.30f)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = "RoadWatch",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    letterSpacing = 0.6.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isDark) "NIGHT GUARD ACTIVE" else "DAYLIGHT GUARD ACTIVE",
                    style = MaterialTheme.typography.labelMedium,
                    color = subtitleColor,
                    letterSpacing = 1.4.sp
                )
            }
        }
    }
}
