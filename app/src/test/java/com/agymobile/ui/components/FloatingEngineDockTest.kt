package com.agymobile.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingEngineDockTest {

    @Test
    fun computeSafeBoundsRespectsInsetsAndMargins() {
        val bounds = EngineDockGeometry.computeSafeBounds(
            containerWidthPx = 1080f,
            containerHeightPx = 2388f,
            itemWidthPx = 144f,
            itemHeightPx = 144f,
            topInsetPx = 120f,
            bottomInsetPx = 200f,
            edgeMarginPx = 36f,
            cornerSafeMarginPx = 48f,
        )

        assertEquals(36f, bounds.minX, 0.01f)
        assertEquals(900f, bounds.maxX, 0.01f)
        assertEquals(204f, bounds.minY, 0.01f)
        assertEquals(1960f, bounds.maxY, 0.01f)
    }

    @Test
    fun clampPositionKeepsDockInsideSafeArea() {
        val bounds = EngineDockGeometry.SafeBounds(
            minX = 24f,
            maxX = 900f,
            minY = 180f,
            maxY = 1900f,
        )

        val clampedTopLeft = EngineDockGeometry.clampPosition(
            EngineDockGeometry.DockPosition(-100f, -50f),
            bounds,
        )
        assertEquals(24f, clampedTopLeft.x, 0.01f)
        assertEquals(180f, clampedTopLeft.y, 0.01f)

        val clampedBottomRight = EngineDockGeometry.clampPosition(
            EngineDockGeometry.DockPosition(2000f, 3000f),
            bounds,
        )
        assertEquals(900f, clampedBottomRight.x, 0.01f)
        assertEquals(1900f, clampedBottomRight.y, 0.01f)
    }

    @Test
    fun snapToEdgeSnapsToNearestHorizontalEdge() {
        val bounds = EngineDockGeometry.SafeBounds(
            minX = 36f,
            maxX = 900f,
            minY = 180f,
            maxY = 1900f,
        )

        val leftSnap = EngineDockGeometry.snapToEdge(
            position = EngineDockGeometry.DockPosition(x = 300f, y = 800f),
            containerWidthPx = 1080f,
            itemWidthPx = 144f,
            bounds = bounds,
        )
        assertEquals(36f, leftSnap.x, 0.01f)
        assertEquals(800f, leftSnap.y, 0.01f)

        val rightSnap = EngineDockGeometry.snapToEdge(
            position = EngineDockGeometry.DockPosition(x = 650f, y = 2500f),
            containerWidthPx = 1080f,
            itemWidthPx = 144f,
            bounds = bounds,
        )
        assertEquals(900f, rightSnap.x, 0.01f)
        assertEquals(1900f, rightSnap.y, 0.01f)
    }

    @Test
    fun computeExpandedPositionNeverOverflowsScreen() {
        val expandedFromRight = EngineDockGeometry.computeExpandedPosition(
            collapsedPosition = EngineDockGeometry.DockPosition(x = 900f, y = 1400f),
            collapsedSizePx = 144f,
            expandedWidthPx = 792f,
            expandedHeightPx = 156f,
            containerWidthPx = 1080f,
            containerHeightPx = 2388f,
            topInsetPx = 120f,
            bottomInsetPx = 200f,
            edgeMarginPx = 36f,
        )

        assertTrue(expandedFromRight.x >= 36f)
        assertTrue(expandedFromRight.x + 792f <= 1080f - 36f + 0.01f)
        assertTrue(expandedFromRight.y >= 156f)
        assertTrue(expandedFromRight.y + 156f <= 2388f - 236f + 0.01f)

        val expandedFromLeft = EngineDockGeometry.computeExpandedPosition(
            collapsedPosition = EngineDockGeometry.DockPosition(x = 36f, y = 120f),
            collapsedSizePx = 144f,
            expandedWidthPx = 792f,
            expandedHeightPx = 156f,
            containerWidthPx = 1080f,
            containerHeightPx = 2388f,
            topInsetPx = 120f,
            bottomInsetPx = 200f,
            edgeMarginPx = 36f,
        )
        assertEquals(36f, expandedFromLeft.x, 0.01f)
        assertEquals(156f, expandedFromLeft.y, 0.01f)
    }

    @Test
    fun collapsedTouchTargetMeetsAccessibilityMinimum() {
        assertTrue(EngineDockGeometry.COLLAPSED_TOUCH_DP >= 48f)
        assertEquals(44f, EngineDockGeometry.COLLAPSED_VISUAL_DP, 0.01f)
    }
}
