package com.framelink.app.ui.theme

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object LiquidGlassCapabilities {
    const val MIN_BLUR_API = Build.VERSION_CODES.S // API 31 (Android 12)

    fun supportsRuntimeBlur(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        return sdkInt >= MIN_BLUR_API
    }
}

/**
 * Static-page backdrop powered by interactive [WaterRippleBackdrop]:
 * calm deep water surface that ripples and flows under finger touches/swipes and settles gently
 * on release. Auto-degrades on low-end / power-saving devices. NEVER used over live video.
 */
@Composable
fun LiquidGlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    WaterRippleBackdrop(modifier = modifier, content = content)
}

/**
 * Liquid Glass translucent card with 24-28dp rounded corners, multi-stop frosted glass fill,
 * and diagonal specular highlight rim border.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 26.dp,
    accentBorderColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val useBlur = LiquidGlassCapabilities.supportsRuntimeBlur()
    val shape = RoundedCornerShape(cornerRadius)

    val topFill = if (useBlur) Color.White.copy(alpha = 0.11f) else Color(0xFF1F2A42).copy(alpha = 0.88f)
    val midFill = if (useBlur) Color(0xFF152036).copy(alpha = 0.68f) else Color(0xFF141D30).copy(alpha = 0.90f)
    val bottomFill = if (useBlur) Color(0xFF0C1220).copy(alpha = 0.78f) else Color(0xFF0E1525).copy(alpha = 0.92f)

    val borderBrush = if (accentBorderColor != null) {
        Brush.linearGradient(
            colors = listOf(
                accentBorderColor.copy(alpha = 0.68f),
                Color.White.copy(alpha = 0.20f),
                accentBorderColor.copy(alpha = 0.28f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.34f),
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.18f)
            )
        )
    }

    val clickableMod = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(topFill, midFill, bottomFill)
                )
            )
            .border(width = 1.dp, brush = borderBrush, shape = shape)
            .then(clickableMod),
        content = content
    )
}

/**
 * Frosted inset panel used inside LiquidGlassCard (e.g. room code display, disk usage strip).
 */
@Composable
fun LiquidGlassInset(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    accentBorderColor: Color? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            (accentBorderColor ?: Color.White).copy(alpha = if (accentBorderColor != null) 0.45f else 0.16f),
            Color.White.copy(alpha = 0.06f)
        )
    )
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0x99080D18))
            .border(1.dp, borderBrush, shape),
        content = content
    )
}

/**
 * Translucent glass pill button / badge.
 */
@Composable
fun LiquidGlassPill(
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = CircleShape
    val fill = accentColor?.copy(alpha = 0.16f) ?: Color.White.copy(alpha = 0.09f)
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            (accentColor ?: Color.White).copy(alpha = if (accentColor != null) 0.55f else 0.30f),
            Color.White.copy(alpha = 0.08f)
        )
    )
    val clickMod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(1.dp, borderBrush, shape)
            .then(clickMod),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/**
 * Glass selectable option chip used in mode selectors, resolution/FPS/bitrate selectors, filters.
 */
@Composable
fun LiquidGlassChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    accentColor: Color = AccentCyan,
    height: Dp = 40.dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    val bgBrush = if (selected) {
        Brush.linearGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.28f),
                accentColor.copy(alpha = 0.14f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.08f),
                Color(0xFF141E33).copy(alpha = 0.55f)
            )
        )
    }
    val borderBrush = if (selected) {
        Brush.linearGradient(
            colors = listOf(accentColor.copy(alpha = 0.85f), accentColor.copy(alpha = 0.35f))
        )
    } else {
        Brush.linearGradient(
            colors = listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.07f))
        )
    }
    val textColor = when {
        !enabled && !selected -> TextSecondary.copy(alpha = 0.42f)
        selected -> accentColor
        else -> TextPrimary
    }

    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, borderBrush, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

/**
 * Liquid Glass warning / status banner.
 */
@Composable
fun LiquidGlassWarningBanner(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        color.copy(alpha = 0.22f),
                        Color(0xFF121826).copy(alpha = 0.78f)
                    )
                )
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    colors = listOf(color.copy(alpha = 0.60f), color.copy(alpha = 0.22f))
                ),
                shape
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary
            )
        }
    }
}

/**
 * FrameLink orange infinity-loop brand badge (matches Android launcher icon & Web icon.svg).
 */
@Composable
fun FrameLinkBrandBadge(
    modifier: Modifier = Modifier,
    size: Dp = 48.dp
) {
    val shape = RoundedCornerShape(size * 0.30f)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(BrandOrangeLight, BrandOrange)
                )
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.50f), Color.White.copy(alpha = 0.12f))
                ),
                shape
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sx = this.size.width / 108f
            val sy = this.size.height / 108f
            val path = Path().apply {
                moveTo(54f * sx, 54f * sy)
                cubicTo(58.2f * sx, 47.8f * sy, 62.6f * sx, 41.8f * sy, 69.2f * sx, 41.8f * sy)
                cubicTo(75.9f * sx, 41.8f * sy, 80.4f * sx, 47.0f * sy, 80.4f * sx, 54f * sy)
                cubicTo(80.4f * sx, 61.0f * sy, 75.9f * sx, 66.2f * sy, 69.2f * sx, 66.2f * sy)
                cubicTo(62.6f * sx, 66.2f * sy, 58.2f * sx, 60.2f * sy, 54f * sx, 54f * sy)
                cubicTo(49.8f * sx, 47.8f * sy, 45.4f * sx, 41.8f * sy, 38.8f * sx, 41.8f * sy)
                cubicTo(32.1f * sx, 41.8f * sy, 27.6f * sx, 47.0f * sy, 27.6f * sx, 54f * sy)
                cubicTo(27.6f * sx, 61.0f * sy, 32.1f * sx, 66.2f * sy, 38.8f * sx, 66.2f * sy)
                cubicTo(45.4f * sx, 66.2f * sy, 49.8f * sx, 60.2f * sy, 54f * sx, 54f * sy)
                close()
            }
            drawPath(
                path = path,
                color = Color.White,
                style = Stroke(
                    width = 7.6f * sx,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}
