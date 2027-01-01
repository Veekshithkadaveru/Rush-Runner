package com.example.rushrunner.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.rushrunner.R

internal object ArcadeColors {
    val DeepNavy = Color(0xFF040916)
    val PanelTop = Color(0xEE142544)
    val PanelBottom = Color(0xF2081022)
    val TileBackground = Color(0xCC0D1932)
    val TileBorder = Color(0x4489E7D7)

    val TextPrimary = Color(0xFFF7FAFF)
    val TextSecondary = Color(0xFF9EB3CA)

    val MintLight = Color(0xFF93F5E4)
    val MintMain = Color(0xFF3CD8BF)
    val MintDark = Color(0xFF008C85)
    val MintBevel = Color(0xFF005B5E)

    val OrangeLight = Color(0xFFFFB44A)
    val OrangeMain = Color(0xFFFF6E24)
    val OrangeDark = Color(0xFFDC4510)
    val OrangeBevel = Color(0xFF8C2406)

    val GoldLight = Color(0xFFFFEC85)
    val GoldMain = Color(0xFFFFCC39)
    val GoldDark = Color(0xFFE0960A)
    val GoldBevel = Color(0xFF945800)

    val SlateLight = Color(0xFF33486B)
    val SlateMain = Color(0xFF1F304D)
    val SlateDark = Color(0xFF132036)
    val SlateBevel = Color(0xFF091020)

    val HazardCoral = Color(0xFFFF7A59)
    val HudBackdrop = Color(0xD90A1428)
    val HudBorder = Color(0xAA4D6B8E)
}

internal enum class ArcadeButtonStyle(
    val faceTop: Color,
    val faceBottom: Color,
    val bevel: Color,
    val rim: Color,
    val content: Color,
) {
    PRIMARY_PLAY(
        faceTop = ArcadeColors.OrangeLight,
        faceBottom = ArcadeColors.OrangeMain,
        bevel = ArcadeColors.OrangeBevel,
        rim = Color(0xFFFFDF9E),
        content = Color(0xFF1B0B02),
    ),
    PRIMARY_MINT(
        faceTop = ArcadeColors.MintLight,
        faceBottom = ArcadeColors.MintMain,
        bevel = ArcadeColors.MintBevel,
        rim = Color(0xFFD6FFF8),
        content = ArcadeColors.DeepNavy,
    ),
    PRIMARY_GOLD(
        faceTop = ArcadeColors.GoldLight,
        faceBottom = ArcadeColors.GoldMain,
        bevel = ArcadeColors.GoldBevel,
        rim = Color(0xFFFFF8C9),
        content = Color(0xFF231300),
    ),
    SECONDARY_SLATE(
        faceTop = ArcadeColors.SlateLight,
        faceBottom = ArcadeColors.SlateMain,
        bevel = ArcadeColors.SlateBevel,
        rim = Color(0xFF5D78A3),
        content = ArcadeColors.TextPrimary,
    ),
    SECONDARY_AMBER(
        faceTop = Color(0xFF47311E),
        faceBottom = Color(0xFF2D1E13),
        bevel = Color(0xFF180F09),
        rim = ArcadeColors.GoldDark,
        content = ArcadeColors.GoldLight,
    ),
}

@Composable
internal fun ArcadeActionButton(
    text: String,
    style: ArcadeButtonStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = 52.dp,
    fontSize: TextUnit = 16.sp,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bevelDepth = 5.dp
    val pressOffset by animateDpAsState(
        targetValue = if (pressed) 3.dp else 0.dp,
        animationSpec = spring(stiffness = 700f),
        label = "arcade_btn_offset",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(stiffness = 700f),
        label = "arcade_btn_scale",
    )
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .shadow(elevation = if (pressed) 2.dp else 8.dp, shape = shape, clip = false)
            .sizeIn(minHeight = minHeight + bevelDepth)
            .clip(shape)
            .background(style.bevel)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = bevelDepth)
                .offset(y = pressOffset)
                .sizeIn(minHeight = minHeight)
                .clip(shape)
                .background(
                    Brush.verticalGradient(listOf(style.faceTop, style.faceBottom)),
                )
                .border(BorderStroke(1.5.dp, style.rim.copy(alpha = 0.72f)), shape),
            contentAlignment = Alignment.Center,
        ) {
            // Subtle glossy top highlight strip for tactile arcade depth.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 3.dp)
                    .height(10.dp)
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.0f)),
                        ),
                    ),
            )
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (leadingIcon != null) {
                    leadingIcon()
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = text.uppercase(),
                    color = style.content,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun ArcadeGlassPanel(
    modifier: Modifier = Modifier,
    accentBorder: Color = ArcadeColors.MintMain.copy(alpha = 0.55f),
    cornerRadius: Dp = 24.dp,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .shadow(elevation = 16.dp, shape = shape, clip = false)
            .clip(shape)
            .background(
                Brush.verticalGradient(listOf(ArcadeColors.PanelTop, ArcadeColors.PanelBottom)),
            )
            .border(BorderStroke(1.5.dp, accentBorder), shape),
    ) {
        // Subtle top rim sheen.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(2.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, accentBorder.copy(alpha = 0.95f), Color.Transparent),
                    ),
                ),
        )
        content()
    }
}

@Composable
internal fun ArcadeStrokedText(
    text: String,
    fillBrush: Brush,
    strokeColor: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    strokeWidthPx: Float = 12f,
    shadowOffset: Dp = 4.dp,
    letterSpacing: TextUnit = 1.5.sp,
) {
    val baseStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        fontSize = fontSize,
        letterSpacing = letterSpacing,
        lineHeight = fontSize * 1.02f,
    )
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            text = text,
            modifier = Modifier.offset(x = shadowOffset * 0.6f, y = shadowOffset),
            color = ArcadeColors.DeepNavy.copy(alpha = 0.85f),
            style = baseStyle.copy(
                drawStyle = Stroke(width = strokeWidthPx, join = StrokeJoin.Round, cap = StrokeCap.Round),
            ),
            maxLines = 1,
        )
        Text(
            text = text,
            color = strokeColor,
            style = baseStyle.copy(
                drawStyle = Stroke(width = strokeWidthPx, join = StrokeJoin.Round, cap = StrokeCap.Round),
            ),
            maxLines = 1,
        )
        Text(
            text = text,
            style = baseStyle.copy(brush = fillBrush),
            maxLines = 1,
        )
    }
}

@Composable
internal fun ArcadeTitleLogo(compact: Boolean, modifier: Modifier = Modifier) {
    val rushSize = if (compact) 38.sp else 54.sp
    val runnerSize = if (compact) 28.sp else 38.sp
    val strokePx = if (compact) 11f else 15f
    val description = stringResource(R.string.app_name)

    Box(
        modifier = modifier
            .semantics {
                heading()
                contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        // Stylized lightning emblem sitting behind the title lockup.
        Canvas(
            modifier = Modifier.size(if (compact) 84.dp else 118.dp),
        ) {
            val w = size.width
            val h = size.height
            val bolt = Path().apply {
                moveTo(w * 0.58f, h * 0.04f)
                lineTo(w * 0.24f, h * 0.54f)
                lineTo(w * 0.49f, h * 0.54f)
                lineTo(w * 0.38f, h * 0.96f)
                lineTo(w * 0.78f, h * 0.40f)
                lineTo(w * 0.53f, h * 0.40f)
                close()
            }
            drawPath(
                path = bolt,
                color = ArcadeColors.DeepNavy.copy(alpha = 0.50f),
                style = Stroke(width = w * 0.10f, join = StrokeJoin.Round),
            )
            drawPath(
                path = bolt,
                brush = Brush.verticalGradient(
                    listOf(
                        ArcadeColors.GoldLight.copy(alpha = 0.36f),
                        ArcadeColors.OrangeMain.copy(alpha = 0.22f),
                    ),
                ),
            )
        }
        Column(
            modifier = Modifier.graphicsLayer { rotationZ = -3f },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ArcadeStrokedText(
                text = stringResource(R.string.title_rush),
                fillBrush = Brush.verticalGradient(
                    listOf(ArcadeColors.GoldLight, ArcadeColors.GoldMain, ArcadeColors.OrangeMain),
                ),
                strokeColor = Color(0xFF0A1630),
                fontSize = rushSize,
                strokeWidthPx = strokePx,
                shadowOffset = if (compact) 3.dp else 5.dp,
                letterSpacing = 3.sp,
            )
            ArcadeStrokedText(
                text = stringResource(R.string.title_runner),
                fillBrush = Brush.verticalGradient(
                    listOf(Color.White, ArcadeColors.MintLight, ArcadeColors.MintMain),
                ),
                strokeColor = Color(0xFF0A1630),
                fontSize = runnerSize,
                strokeWidthPx = strokePx * 0.85f,
                shadowOffset = if (compact) 2.dp else 4.dp,
                letterSpacing = 4.sp,
                modifier = Modifier.offset(y = if (compact) (-4).dp else (-8).dp),
            )
        }
    }
}

@Composable
internal fun BestDistanceTrophyPill(bestDistanceMeters: Long, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(999.dp)
    Surface(
        modifier = modifier
            .shadow(elevation = 6.dp, shape = shape)
            .border(BorderStroke(1.5.dp, ArcadeColors.GoldMain.copy(alpha = 0.85f)), shape),
        color = ArcadeColors.HudBackdrop,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TrophyIcon(modifier = Modifier.size(16.dp))
            Text(
                text = stringResource(R.string.best_distance_upper, bestDistanceMeters),
                color = ArcadeColors.GoldLight,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp,
                letterSpacing = 0.6.sp,
            )
        }
    }
}

internal enum class GestureIconKind { LANES, JUMP, SLIDE }

@Composable
internal fun GestureHintPill(
    kind: GestureIconKind,
    label: String,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = modifier.border(BorderStroke(1.dp, ArcadeColors.HudBorder.copy(alpha = 0.65f)), shape),
        color = ArcadeColors.HudBackdrop,
        shape = shape,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 24.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ArcadeColors.SlateMain)
                    .border(BorderStroke(1.dp, ArcadeColors.MintMain.copy(alpha = 0.55f)), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                GestureArrowIcon(kind = kind, modifier = Modifier.size(width = 24.dp, height = 16.dp))
            }
            Text(
                text = label.uppercase(),
                color = ArcadeColors.TextPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.8.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun ArcadeStatTile(
    label: String,
    value: String,
    valueColor: Color = ArcadeColors.TextPrimary,
    accentColor: Color = ArcadeColors.TileBorder,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(ArcadeColors.TileBackground)
            .border(BorderStroke(1.dp, accentColor), shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) icon()
            Text(
                text = label.uppercase(),
                color = ArcadeColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp,
                maxLines = 1,
            )
        }
        Text(
            text = value,
            color = valueColor,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Black,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LightningCoinIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val r = minOf(w, h) * 0.5f
        val center = Offset(w * 0.5f, h * 0.5f)
        drawCircle(color = ArcadeColors.GoldBevel, radius = r, center = center)
        drawCircle(
            brush = Brush.verticalGradient(listOf(ArcadeColors.GoldLight, ArcadeColors.GoldMain, ArcadeColors.GoldDark)),
            radius = r * 0.88f,
            center = center,
        )
        drawCircle(
            color = Color(0xFF7D4300),
            radius = r * 0.68f,
            center = center,
        )
        val bolt = Path().apply {
            moveTo(w * 0.56f, h * 0.18f)
            lineTo(w * 0.31f, h * 0.54f)
            lineTo(w * 0.49f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.82f)
            lineTo(w * 0.69f, h * 0.45f)
            lineTo(w * 0.51f, h * 0.45f)
            close()
        }
        drawPath(path = bolt, color = ArcadeColors.GoldLight)
    }
}

@Composable
internal fun TrophyIcon(
    tint: Color = ArcadeColors.GoldMain,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cup = Path().apply {
            moveTo(w * 0.24f, h * 0.16f)
            lineTo(w * 0.76f, h * 0.16f)
            lineTo(w * 0.69f, h * 0.54f)
            lineTo(w * 0.56f, h * 0.64f)
            lineTo(w * 0.56f, h * 0.77f)
            lineTo(w * 0.44f, h * 0.77f)
            lineTo(w * 0.44f, h * 0.64f)
            lineTo(w * 0.31f, h * 0.54f)
            close()
        }
        val handleStroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawArc(
            color = tint,
            startAngle = 90f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.08f, h * 0.21f),
            size = Size(w * 0.24f, h * 0.28f),
            style = handleStroke,
        )
        drawArc(
            color = tint,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.68f, h * 0.21f),
            size = Size(w * 0.24f, h * 0.28f),
            style = handleStroke,
        )
        drawPath(path = cup, color = tint)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.28f, h * 0.79f),
            size = Size(w * 0.44f, h * 0.13f),
            cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
        )
    }
}

@Composable
internal fun PlayTriangleIcon(tint: Color = Color(0xFF1B0B02), modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.22f, h * 0.12f)
            lineTo(w * 0.88f, h * 0.50f)
            lineTo(w * 0.22f, h * 0.88f)
            close()
        }
        drawPath(path = path, color = tint)
    }
}

@Composable
internal fun PauseBarsIcon(tint: Color = ArcadeColors.TextPrimary, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val barWidth = size.width * 0.27f
        val barHeight = size.height * 0.82f
        val top = (size.height - barHeight) * 0.5f
        val radius = CornerRadius(barWidth * 0.42f, barWidth * 0.42f)
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.16f, top),
            size = Size(barWidth, barHeight),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.57f, top),
            size = Size(barWidth, barHeight),
            cornerRadius = radius,
        )
    }
}

@Composable
internal fun HazardTriangleIcon(tint: Color = ArcadeColors.HazardCoral, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val triangle = Path().apply {
            moveTo(w * 0.5f, h * 0.10f)
            lineTo(w * 0.92f, h * 0.88f)
            lineTo(w * 0.08f, h * 0.88f)
            close()
        }
        drawPath(path = triangle, color = tint, style = Stroke(width = w * 0.11f, join = StrokeJoin.Round))
        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.36f),
            end = Offset(w * 0.5f, h * 0.62f),
            strokeWidth = w * 0.11f,
            cap = StrokeCap.Round,
        )
        drawCircle(color = tint, radius = w * 0.065f, center = Offset(w * 0.5f, h * 0.75f))
    }
}

@Composable
internal fun GestureArrowIcon(kind: GestureIconKind, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = h * 0.18f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val color = ArcadeColors.MintLight
        when (kind) {
            GestureIconKind.LANES -> {
                val left = Path().apply {
                    moveTo(w * 0.28f, h * 0.18f)
                    lineTo(w * 0.10f, h * 0.50f)
                    lineTo(w * 0.28f, h * 0.82f)
                }
                val right = Path().apply {
                    moveTo(w * 0.72f, h * 0.18f)
                    lineTo(w * 0.90f, h * 0.50f)
                    lineTo(w * 0.72f, h * 0.82f)
                }
                drawLine(color, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.42f, h * 0.50f), strokeWidth = h * 0.16f, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.58f, h * 0.50f), Offset(w * 0.86f, h * 0.50f), strokeWidth = h * 0.16f, cap = StrokeCap.Round)
                drawPath(left, color, style = stroke)
                drawPath(right, color, style = stroke)
            }
            GestureIconKind.JUMP -> {
                val up = Path().apply {
                    moveTo(w * 0.30f, h * 0.44f)
                    lineTo(w * 0.50f, h * 0.12f)
                    lineTo(w * 0.70f, h * 0.44f)
                }
                drawLine(color, Offset(w * 0.50f, h * 0.18f), Offset(w * 0.50f, h * 0.88f), strokeWidth = h * 0.16f, cap = StrokeCap.Round)
                drawPath(up, color, style = stroke)
            }
            GestureIconKind.SLIDE -> {
                val down = Path().apply {
                    moveTo(w * 0.30f, h * 0.56f)
                    lineTo(w * 0.50f, h * 0.88f)
                    lineTo(w * 0.70f, h * 0.56f)
                }
                drawLine(color, Offset(w * 0.50f, h * 0.12f), Offset(w * 0.50f, h * 0.82f), strokeWidth = h * 0.16f, cap = StrokeCap.Round)
                drawPath(down, color, style = stroke)
            }
        }
    }
}
