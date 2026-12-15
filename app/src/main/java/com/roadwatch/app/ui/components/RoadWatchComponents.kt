package com.roadwatch.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Battery-validated Liquid Glass surface for live camera HUD elements:
 * Uses layered translucent specular gradients + hairline luminous top-edge rim
 * (0% GPU offscreen blur overhead during extended dashcam recording!).
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    tintColor: Color = Color(0x9E04070D),
    accentBorderColor: Color? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val sheenBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0x2BFFFFFF),
                Color(0x0DFFFFFF),
                Color(0x04FFFFFF)
            )
        )
    }
    val borderBrush = remember(accentBorderColor) {
        if (accentBorderColor != null) {
            Brush.linearGradient(
                colors = listOf(
                    accentBorderColor.copy(alpha = 0.85f),
                    accentBorderColor.copy(alpha = 0.28f)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0x66FFFFFF),
                    Color(0x22FFFFFF),
                    Color(0x14FFFFFF)
                )
            )
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(tintColor)
            .background(sheenBrush)
            .border(width = 1.dp, brush = borderBrush, shape = shape),
        content = content
    )
}

/**
 * Smooth spring press-scale modifier so every tap across the app feels crisp and tactile.
 */
fun Modifier.bouncyPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.92f
): Modifier = composed {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "bouncyPressScale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Smooth spring-animated circular glass or tonal icon button.
 */
@Composable
fun BouncyGlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    containerColor: Color = Color(0x9E0B1018),
    contentColor: Color = Color.White,
    accentBorder: Color? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    LiquidGlassSurface(
        modifier = modifier
            .size(size)
            .bouncyPress(interactionSource, pressedScale = 0.88f)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        shape = CircleShape,
        tintColor = containerColor,
        accentBorderColor = accentBorder
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = contentColor,
            modifier = Modifier
                .size(iconSize)
                .align(Alignment.Center)
        )
    }
}

/**
 * Dedicated Light/Dark Mode toggle button with smooth morphing icon animation
 * (Sun <-> Moon with gentle rotation, scale, and fade).
 */
@Composable
fun AnimatedThemeToggleButton(
    isDark: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    useGlassStyle: Boolean = false
) {
    val interactionSource = remember { MutableInteractionSource() }
    val rotation by animateFloatAsState(
        targetValue = if (isDark) 0f else 180f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "themeIconRotation"
    )
    val colors = MaterialTheme.colorScheme
    val bgColor = if (useGlassStyle) Color(0x9E0B1018) else colors.surfaceVariant
    val iconTint = if (isDark) Color(0xFF00E676) else Color(0xFF1D63ED)

    Box(
        modifier = modifier
            .size(40.dp)
            .bouncyPress(interactionSource, pressedScale = 0.88f)
            .clip(CircleShape)
            .background(bgColor)
            .border(
                width = 1.dp,
                color = if (useGlassStyle) Color(0x44FFFFFF) else colors.outline,
                shape = CircleShape
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onToggle
            ),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = isDark,
            transitionSpec = {
                (fadeIn(tween(220)) + scaleIn(initialScale = 0.72f, animationSpec = tween(220))) togetherWith
                    (fadeOut(tween(180)) + scaleOut(targetScale = 0.72f, animationSpec = tween(180)))
            },
            label = "themeIconMorph"
        ) { dark ->
            Icon(
                imageVector = if (dark) Icons.Default.DarkMode else Icons.Default.LightMode,
                contentDescription = if (dark) "Switch to Light Mode" else "Switch to Dark Mode",
                tint = iconTint,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = rotation }
            )
        }
    }
}
