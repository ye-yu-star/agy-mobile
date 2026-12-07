package com.agymobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Runtime status reflected on the floating engine dock breathing dot.
 */
enum class EngineDockStatus {
    READY,
    BUSY,
    STOPPED,
}

/**
 * Pure-Kotlin geometry helper for [FloatingEngineDock], modeled after DSH-Mobile's
 * safe-area clamping and edge-snapping dock calculations so it can be unit-tested on JVM.
 */
object EngineDockGeometry {
    const val COLLAPSED_VISUAL_DP: Float = 44f
    const val COLLAPSED_TOUCH_DP: Float = 48f
    const val EXPANDED_CAPSULE_WIDTH_DP: Float = 264f
    const val EXPANDED_CAPSULE_HEIGHT_DP: Float = 52f
    const val EDGE_MARGIN_DP: Float = 12f
    const val CORNER_SAFE_MARGIN_DP: Float = 24f

    data class DockPosition(
        val x: Float,
        val y: Float,
    )

    data class SafeBounds(
        val minX: Float,
        val maxX: Float,
        val minY: Float,
        val maxY: Float,
    )

    /**
     * Computes safe-area bounds for a dock item of size [itemWidthPx] x [itemHeightPx]
     * inside a container of [containerWidthPx] x [containerHeightPx], respecting system insets
     * and corner clearance.
     */
    fun computeSafeBounds(
        containerWidthPx: Float,
        containerHeightPx: Float,
        itemWidthPx: Float,
        itemHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        edgeMarginPx: Float,
        cornerSafeMarginPx: Float = 0f,
    ): SafeBounds {
        val minX = edgeMarginPx
        val maxX = (containerWidthPx - itemWidthPx - edgeMarginPx).coerceAtLeast(minX)
        val minY = topInsetPx + edgeMarginPx + cornerSafeMarginPx
        val maxY = (containerHeightPx - bottomInsetPx - itemHeightPx - edgeMarginPx - cornerSafeMarginPx)
            .coerceAtLeast(minY)
        return SafeBounds(minX = minX, maxX = maxX, minY = minY, maxY = maxY)
    }

    /**
     * Clamps a raw drag position to the given [bounds].
     */
    fun clampPosition(position: DockPosition, bounds: SafeBounds): DockPosition {
        return DockPosition(
            x = position.x.coerceIn(bounds.minX, bounds.maxX),
            y = position.y.coerceIn(bounds.minY, bounds.maxY),
        )
    }

    /**
     * Snaps the collapsed dock horizontally to the nearest safe left or right screen edge,
     * while clamping Y inside [bounds].
     */
    fun snapToEdge(
        position: DockPosition,
        containerWidthPx: Float,
        itemWidthPx: Float,
        bounds: SafeBounds,
    ): DockPosition {
        val centerX = position.x + itemWidthPx / 2f
        val snappedX = if (centerX < containerWidthPx / 2f) {
            bounds.minX
        } else {
            bounds.maxX
        }
        return DockPosition(
            x = snappedX.coerceIn(bounds.minX, bounds.maxX),
            y = position.y.coerceIn(bounds.minY, bounds.maxY),
        )
    }

    /**
     * Computes the default resting position (right edge, lower-middle thumb zone).
     */
    fun defaultPosition(bounds: SafeBounds): DockPosition {
        val preferredY = bounds.minY + (bounds.maxY - bounds.minY) * 0.68f
        return DockPosition(
            x = bounds.maxX,
            y = preferredY.coerceIn(bounds.minY, bounds.maxY),
        )
    }

    /**
     * Computes the top-left offset for the expanded capsule so it stays fully inside
     * the horizontal and vertical safe bounds regardless of which edge the orb rested on.
     */
    fun computeExpandedPosition(
        collapsedPosition: DockPosition,
        collapsedSizePx: Float,
        expandedWidthPx: Float,
        expandedHeightPx: Float,
        containerWidthPx: Float,
        containerHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        edgeMarginPx: Float,
    ): DockPosition {
        val expandedBounds = computeSafeBounds(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            itemWidthPx = expandedWidthPx,
            itemHeightPx = expandedHeightPx,
            topInsetPx = topInsetPx,
            bottomInsetPx = bottomInsetPx,
            edgeMarginPx = edgeMarginPx,
        )
        val collapsedCenterX = collapsedPosition.x + collapsedSizePx / 2f
        val targetX = if (collapsedCenterX < containerWidthPx / 2f) {
            expandedBounds.minX
        } else {
            expandedBounds.maxX
        }
        val targetY = collapsedPosition.y + (collapsedSizePx - expandedHeightPx) / 2f
        return clampPosition(DockPosition(targetX, targetY), expandedBounds)
    }
}

/**
 * DSH-Mobile inspired collapsible floating engine orb.
 *
 * - Collapsed: 44dp visual circle inside a >=48dp touch target, dark frosted surface + hairline border +
 *   breathing engine status dot (green=ready, amber=busy/starting, red=stopped/error). Draggable with
 *   spring edge-snapping into safe screen margins.
 * - Expanded: compact horizontal capsule containing exactly 4 actions:
 *   1. 重启 (Restart engine)
 *   2. 终端 (Open engine terminal & live logs sheet)
 *   3. 缩小 (Collapse back to orb)
 *   4. 引擎设置 (Open independent Engine Advanced Settings screen)
 */
@Composable
fun FloatingEngineDock(
    status: EngineDockStatus,
    onRestartEngine: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenEngineSettings: () -> Unit,
    modifier: Modifier = Modifier,
    topSafePaddingDp: Float = 64f,
    bottomSafePaddingDp: Float = 96f,
) {
    val density = LocalDensity.current
    val collapsedTouchPx = with(density) { EngineDockGeometry.COLLAPSED_TOUCH_DP.dp.toPx() }
    val expandedWidthPx = with(density) { EngineDockGeometry.EXPANDED_CAPSULE_WIDTH_DP.dp.toPx() }
    val expandedHeightPx = with(density) { EngineDockGeometry.EXPANDED_CAPSULE_HEIGHT_DP.dp.toPx() }
    val edgeMarginPx = with(density) { EngineDockGeometry.EDGE_MARGIN_DP.dp.toPx() }
    val cornerSafePx = with(density) { EngineDockGeometry.CORNER_SAFE_MARGIN_DP.dp.toPx() }
    val topInsetPx = with(density) { topSafePaddingDp.dp.toPx() }
    val bottomInsetPx = with(density) { bottomSafePaddingDp.dp.toPx() }

    var isExpanded by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var rawPosition by remember { mutableStateOf<EngineDockGeometry.DockPosition?>(null) }

    val statusColor = when (status) {
        EngineDockStatus.READY -> Color(0xFF2DD4BF)
        EngineDockStatus.BUSY -> Color(0xFFF59E0B)
        EngineDockStatus.STOPPED -> Color(0xFFF87171)
    }

    val pulseTransition = rememberInfiniteTransition(label = "engineDockPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = if (status == EngineDockStatus.BUSY) 0.35f else 0.75f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (status == EngineDockStatus.BUSY) 700 else 1600),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "engineDockDotAlpha",
    )

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerWidthPx = with(density) { maxWidth.toPx() }
        val containerHeightPx = with(density) { maxHeight.toPx() }

        val safeBounds = remember(
            containerWidthPx,
            containerHeightPx,
            collapsedTouchPx,
            topInsetPx,
            bottomInsetPx,
            edgeMarginPx,
            cornerSafePx,
        ) {
            EngineDockGeometry.computeSafeBounds(
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                itemWidthPx = collapsedTouchPx,
                itemHeightPx = collapsedTouchPx,
                topInsetPx = topInsetPx,
                bottomInsetPx = bottomInsetPx,
                edgeMarginPx = edgeMarginPx,
                cornerSafeMarginPx = cornerSafePx,
            )
        }

        val currentPos = rawPosition ?: EngineDockGeometry.defaultPosition(safeBounds)
        LaunchedEffect(safeBounds) {
            rawPosition = EngineDockGeometry.clampPosition(
                rawPosition ?: EngineDockGeometry.defaultPosition(safeBounds),
                safeBounds,
            )
        }

        val animatedCollapsedOffset by animateOffsetAsState(
            targetValue = Offset(currentPos.x, currentPos.y),
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = if (isDragging) Spring.StiffnessHigh else Spring.StiffnessMediumLow,
            ),
            label = "engineDockSnapOffset",
        )

        val expandedPos = remember(
            currentPos,
            collapsedTouchPx,
            expandedWidthPx,
            expandedHeightPx,
            containerWidthPx,
            containerHeightPx,
            topInsetPx,
            bottomInsetPx,
            edgeMarginPx,
        ) {
            EngineDockGeometry.computeExpandedPosition(
                collapsedPosition = currentPos,
                collapsedSizePx = collapsedTouchPx,
                expandedWidthPx = expandedWidthPx,
                expandedHeightPx = expandedHeightPx,
                containerWidthPx = containerWidthPx,
                containerHeightPx = containerHeightPx,
                topInsetPx = topInsetPx,
                bottomInsetPx = bottomInsetPx,
                edgeMarginPx = edgeMarginPx,
            )
        }

        // Transparent backdrop to dismiss expanded capsule when tapping outside.
        if (isExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isExpanded = false },
                    ),
            )
        }

        // Collapsed draggable orb
        AnimatedVisibility(
            visible = !isExpanded,
            enter = fadeIn() + scaleIn(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.offset {
                IntOffset(
                    x = animatedCollapsedOffset.x.roundToInt(),
                    y = animatedCollapsedOffset.y.roundToInt(),
                )
            },
        ) {
            Box(
                modifier = Modifier
                    .size(EngineDockGeometry.COLLAPSED_TOUCH_DP.dp)
                    .pointerInput(safeBounds, containerWidthPx, collapsedTouchPx) {
                        detectDragGestures(
                            onDragStart = { isDragging = true },
                            onDragCancel = {
                                isDragging = false
                                rawPosition = EngineDockGeometry.snapToEdge(
                                    position = rawPosition ?: EngineDockGeometry.defaultPosition(safeBounds),
                                    containerWidthPx = containerWidthPx,
                                    itemWidthPx = collapsedTouchPx,
                                    bounds = safeBounds,
                                )
                            },
                            onDragEnd = {
                                isDragging = false
                                rawPosition = EngineDockGeometry.snapToEdge(
                                    position = rawPosition ?: EngineDockGeometry.defaultPosition(safeBounds),
                                    containerWidthPx = containerWidthPx,
                                    itemWidthPx = collapsedTouchPx,
                                    bounds = safeBounds,
                                )
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val base = rawPosition ?: EngineDockGeometry.defaultPosition(safeBounds)
                                rawPosition = EngineDockGeometry.clampPosition(
                                    EngineDockGeometry.DockPosition(
                                        x = base.x + dragAmount.x,
                                        y = base.y + dragAmount.y,
                                    ),
                                    safeBounds,
                                )
                            },
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { isExpanded = true },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier.size(EngineDockGeometry.COLLAPSED_VISUAL_DP.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.9f)),
                    shadowElevation = 4.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = AgyIcons.Terminal,
                            contentDescription = stringResource(com.agymobile.R.string.expand_engine_dock),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 7.dp, end = 7.dp)
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor.copy(alpha = pulseAlpha)),
                        )
                    }
                }
            }
        }

        // Expanded 4-button horizontal capsule
        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn() + scaleIn(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.offset {
                IntOffset(
                    x = expandedPos.x.roundToInt(),
                    y = expandedPos.y.roundToInt(),
                )
            },
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    EngineDockActionItem(
                        icon = AgyIcons.Refresh,
                        label = stringResource(com.agymobile.R.string.restart),
                        accentColor = statusColor,
                        onClick = {
                            isExpanded = false
                            onRestartEngine()
                        },
                    )
                    EngineDockActionItem(
                        icon = AgyIcons.Terminal,
                        label = stringResource(com.agymobile.R.string.terminal),
                        accentColor = MaterialTheme.colorScheme.onSurface,
                        onClick = {
                            isExpanded = false
                            onOpenTerminal()
                        },
                    )
                    EngineDockActionItem(
                        icon = DockCompressIcon,
                        label = stringResource(com.agymobile.R.string.collapse),
                        accentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = { isExpanded = false },
                    )
                    EngineDockActionItem(
                        icon = AgyIcons.Sliders,
                        label = stringResource(com.agymobile.R.string.engine_settings),
                        accentColor = MaterialTheme.colorScheme.primary,
                        onClick = {
                            isExpanded = false
                            onOpenEngineSettings()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EngineDockActionItem(
    icon: ImageVector,
    label: String,
    accentColor: Color,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .sizeIn(minWidth = 56.dp, minHeight = 44.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = accentColor,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

private val DockCompressIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "AgyDockCompress",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4f, 14f)
            horizontalLineTo(10f)
            verticalLineTo(20f)
            moveTo(10f, 14f)
            lineTo(4f, 20f)
            moveTo(20f, 10f)
            horizontalLineTo(14f)
            verticalLineTo(4f)
            moveTo(14f, 10f)
            lineTo(20f, 4f)
        }
    }.build()
}
