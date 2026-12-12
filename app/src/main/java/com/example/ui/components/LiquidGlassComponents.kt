package com.example.ui.components

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.RadioMode
import com.example.ui.theme.ElectricSapphire
import com.example.ui.theme.GlassWhite
import com.example.ui.theme.LiquidCyan
import com.example.ui.theme.LocalGlassAccent
import com.example.ui.theme.LocalGlassOpacity
import com.example.ui.theme.LuminousEmerald
import com.example.ui.theme.MintGlow
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.ObsidianMid
import com.example.ui.theme.RoseGlow
import com.example.ui.theme.RubyCrimson
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated spatial aurora background that smoothly shifts mood based on radio state.
 */
@Composable
fun LiquidAuroraBackground(
    mode: RadioMode,
    isTransmitting: Boolean,
    isReceiving: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "aurora_motion")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora_phase"
    )

    val themePalette = LocalGlassAccent.current
    val primaryGlow by animateColorAsState(
        targetValue = when {
            mode == RadioMode.ALWAYS_OFF -> RubyCrimson.copy(alpha = 0.28f)
            isTransmitting -> LuminousEmerald.copy(alpha = 0.34f)
            isReceiving -> themePalette.primary.copy(alpha = 0.32f)
            else -> themePalette.secondary.copy(alpha = 0.26f)
        },
        animationSpec = tween(550),
        label = "primary_glow"
    )

    val secondaryGlow by animateColorAsState(
        targetValue = when {
            mode == RadioMode.ALWAYS_OFF -> RoseGlow.copy(alpha = 0.16f)
            isTransmitting -> themePalette.primary.copy(alpha = 0.26f)
            else -> themePalette.primary.copy(alpha = 0.18f)
        },
        animationSpec = tween(550),
        label = "secondary_glow"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(ObsidianDeep, ObsidianMid, ObsidianDeep)
            )
        )

        val orb1X = size.width * (0.28f + 0.14f * cos(phase))
        val orb1Y = size.height * (0.22f + 0.08f * sin(phase))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primaryGlow, Color.Transparent),
                center = Offset(orb1X, orb1Y),
                radius = size.minDimension * 0.85f
            ),
            radius = size.minDimension * 0.85f,
            center = Offset(orb1X, orb1Y)
        )

        val orb2X = size.width * (0.76f + 0.12f * sin(phase * 0.8f))
        val orb2Y = size.height * (0.72f + 0.08f * cos(phase * 0.8f))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(secondaryGlow, Color.Transparent),
                center = Offset(orb2X, orb2Y),
                radius = size.minDimension * 0.78f
            ),
            radius = size.minDimension * 0.78f,
            center = Offset(orb2X, orb2Y)
        )
    }
}

/**
 * Reusable iOS 26 Liquid Glass container with frosted translucency and specular rim lighting.
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    accentColor: Color = GlassWhite,
    tintAlpha: Float = 0.09f,
    borderAlpha: Float = 0.28f,
    content: @Composable () -> Unit
) {
    val opacityScale = LocalGlassOpacity.current.coerceIn(0.25f, 1.0f)
    val scaledTint = (tintAlpha * (0.45f + opacityScale * 0.9f)).coerceIn(0.03f, 0.55f)
    val scaledBorder = (borderAlpha * (0.5f + opacityScale * 0.75f)).coerceIn(0.12f, 0.95f)
    val bgBrush = Brush.linearGradient(
        colors = listOf(
            accentColor.copy(alpha = (scaledTint + 0.05f).coerceAtMost(0.65f)),
            GlassWhite.copy(alpha = (scaledTint * 0.55f).coerceAtMost(0.45f)),
            accentColor.copy(alpha = (scaledTint * 0.35f).coerceAtMost(0.40f))
        )
    )
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            GlassWhite.copy(alpha = (scaledBorder + 0.16f).coerceAtMost(0.95f)),
            accentColor.copy(alpha = scaledBorder),
            GlassWhite.copy(alpha = 0.05f * opacityScale),
            accentColor.copy(alpha = scaledBorder * 0.75f)
        )
    )

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgBrush)
            .border(width = 1.1.dp, brush = rimBrush, shape = shape)
    ) {
        content()
    }
}

/**
 * Luxurious 3D Glass Icon Badge with specular top sheen and radial inner luminescence.
 */
@Composable
fun LuxuryGlassIconBadge(
    icon: ImageVector,
    contentDescription: String?,
    accentColor: Color,
    isActive: Boolean,
    size: Dp = 46.dp,
    iconSize: Dp = 22.dp,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val animatedTint by animateColorAsState(
        targetValue = if (isActive) accentColor else TextSecondary,
        animationSpec = tween(250),
        label = "badge_tint"
    )
    val opacityScale = LocalGlassOpacity.current.coerceIn(0.25f, 1.0f)
    val shape = RoundedCornerShape(16.dp)
    val baseModifier = modifier
        .size(size)
        .clip(shape)
        .background(
            Brush.linearGradient(
                colors = if (isActive) {
                    listOf(
                        accentColor.copy(alpha = (0.34f * (0.5f + opacityScale * 0.65f)).coerceAtMost(0.65f)),
                        accentColor.copy(alpha = (0.12f * (0.5f + opacityScale * 0.65f)).coerceAtMost(0.35f))
                    )
                } else {
                    listOf(
                        GlassWhite.copy(alpha = 0.15f * opacityScale),
                        GlassWhite.copy(alpha = 0.04f * opacityScale)
                    )
                }
            )
        )
        .border(
            width = 1.dp,
            brush = Brush.linearGradient(
                colors = listOf(
                    GlassWhite.copy(alpha = (if (isActive) 0.6f else 0.32f) * (0.55f + opacityScale * 0.55f).coerceAtMost(1f)),
                    accentColor.copy(alpha = (if (isActive) 0.45f else 0.08f) * opacityScale)
                )
            ),
            shape = shape
        )
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }

    Box(modifier = baseModifier, contentAlignment = Alignment.Center) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = animatedTint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Centerpiece Giant Liquid Glass Push-To-Talk Orb with 120Hz reactive audio rings.
 */
@Composable
fun LiquidGlassPttOrb(
    mode: RadioMode,
    isTransmitting: Boolean,
    isReceiving: Boolean,
    micLevel: Float,
    enabled: Boolean,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    modifier: Modifier = Modifier,
    outerSize: Dp = 228.dp,
    orbSize: Dp = 180.dp
) {
    val isPressedVisual = isTransmitting
    val scale by animateFloatAsState(
        targetValue = when {
            !enabled -> 0.96f
            isPressedVisual -> 0.94f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "ptt_scale"
    )

    val smoothLevel by animateFloatAsState(
        targetValue = micLevel,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessHigh
        ),
        label = "mic_level"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "ptt_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ptt_ring_pulse"
    )

    val themePalette = LocalGlassAccent.current
    val coreColor by animateColorAsState(
        targetValue = when {
            mode == RadioMode.ALWAYS_OFF -> RubyCrimson
            isTransmitting -> LuminousEmerald
            isReceiving -> themePalette.primary
            else -> themePalette.secondary
        },
        animationSpec = tween(300),
        label = "orb_core_color"
    )

    val secondaryColor by animateColorAsState(
        targetValue = when {
            mode == RadioMode.ALWAYS_OFF -> RoseGlow
            isTransmitting -> MintGlow
            else -> themePalette.primary
        },
        animationSpec = tween(300),
        label = "orb_secondary_color"
    )

    Box(
        modifier = modifier.size(outerSize),
        contentAlignment = Alignment.Center
    ) {
        // 120Hz reactive liquid rings
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.39f

            if (isTransmitting || isReceiving) {
                for (i in 0..2) {
                    val p = (pulse + i * 0.33f) % 1f
                    val radius = baseRadius + p * (size.minDimension * 0.14f) + (smoothLevel * 22f)
                    val alpha = (1f - p) * (0.45f + smoothLevel * 0.35f)
                    drawCircle(
                        color = coreColor.copy(alpha = alpha.coerceIn(0f, 0.85f)),
                        radius = radius,
                        center = center,
                        style = Stroke(width = (3.5f - p * 2f).dp.toPx())
                    )
                }
            } else {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            coreColor.copy(alpha = 0.22f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = baseRadius * 1.28f
                    ),
                    radius = baseRadius * 1.28f,
                    center = center
                )
            }
        }

        // Main Liquid Glass Orb
        Box(
            modifier = Modifier
                .size(orbSize)
                .scale(scale)
                .shadow(
                    elevation = if (isTransmitting) 26.dp else 14.dp,
                    shape = CircleShape,
                    ambientColor = coreColor,
                    spotColor = coreColor
                )
                .clip(CircleShape)
                .background(ObsidianDeep.copy(alpha = 0.86f))
                .border(
                    width = 1.8.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            GlassWhite.copy(alpha = 0.72f),
                            secondaryColor.copy(alpha = 0.60f),
                            GlassWhite.copy(alpha = 0.08f),
                            coreColor.copy(alpha = 0.50f)
                        )
                    ),
                    shape = CircleShape
                )
                .testTag("ptt_main_button")
                .pointerInput(enabled, mode) {
                    if (enabled && mode == RadioMode.PUSH_TO_TALK) {
                        detectTapGestures(
                            onPress = {
                                onPressStart()
                                tryAwaitRelease()
                                onPressEnd()
                            }
                        )
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            // Smooth DPI-independent glass gradient & top specular sheen
            Canvas(modifier = Modifier.fillMaxSize()) {
                val orbCenter = Offset(size.width * 0.36f, size.height * 0.32f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            secondaryColor.copy(alpha = if (isTransmitting) 0.52f else 0.28f),
                            coreColor.copy(alpha = if (isTransmitting) 0.30f else 0.14f),
                            Color.Transparent
                        ),
                        center = orbCenter,
                        radius = size.maxDimension * 0.85f
                    )
                )
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            GlassWhite.copy(alpha = 0.22f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height * 0.45f
                    ),
                    radius = size.minDimension * 0.44f,
                    center = Offset(size.width / 2f, size.height * 0.46f)
                )
            }

            // Live reactive liquid sine wave inside the glass orb
            LiveLiquidSineWave(
                micLevel = smoothLevel,
                isActive = isTransmitting || isReceiving,
                primaryColor = coreColor,
                secondaryColor = secondaryColor,
                modifier = Modifier.fillMaxSize()
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (isTransmitting || isReceiving) {
                    LiveAudioWaveBars(
                        micLevel = smoothLevel,
                        isActive = true,
                        barColor = coreColor,
                        accentColor = secondaryColor,
                        modifier = Modifier.size(width = 100.dp, height = 50.dp)
                    )
                } else {
                    val centerIcon = when {
                        mode == RadioMode.ALWAYS_OFF -> Icons.Rounded.MicOff
                        else -> Icons.Rounded.Mic
                    }
                    Icon(
                        imageVector = centerIcon,
                        contentDescription = "زر التحدث الفوري",
                        tint = GlassWhite,
                        modifier = Modifier.size(56.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = when {
                        mode == RadioMode.ALWAYS_OFF -> "مُغلق"
                        mode == RadioMode.ALWAYS_ON -> "بث مستمر"
                        isTransmitting -> "على الهواء"
                        isReceiving -> "استقبال صوتي"
                        else -> "اضغط للتحدث"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = GlassWhite
                )
            }
        }
    }
}

/**
 * Dedicated Liquid Glass Toggle Tile for Always-On and Always-Off controls.
 */
@Composable
fun GlassModeControlButton(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    isActive: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.02f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "mode_btn_scale"
    )

    LiquidGlassSurface(
        modifier = modifier
            .heightIn(min = 66.dp)
            .scale(scale)
            .testTag(testTag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        accentColor = if (isActive) accentColor else GlassWhite,
        tintAlpha = if (isActive) 0.20f else 0.08f,
        borderAlpha = if (isActive) 0.55f else 0.24f
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LuxuryGlassIconBadge(
                icon = icon,
                contentDescription = title,
                accentColor = accentColor,
                isActive = isActive,
                size = 42.dp,
                iconSize = 21.dp
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isActive) GlassWhite else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActive) GlassWhite.copy(alpha = 0.85f) else TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
