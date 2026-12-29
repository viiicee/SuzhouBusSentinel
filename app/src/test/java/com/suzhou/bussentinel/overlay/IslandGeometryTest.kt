package com.suzhou.bussentinel.overlay

import org.junit.Assert.*
import org.junit.Test

class IslandGeometryTest {
    // Android 15's hole emulation reserves more than twice the width of its physical contour.
    private val reserved = CutoutBox(480, 0, 625, 136)
    private val circle = CutoutBox(506, 34, 574, 102)
    private fun place(
        rect: CutoutBox? = reserved, path: CutoutBox? = circle,
        prefs: IslandPlacement = IslandPlacement(), w: Int = 1080, h: Int = 2400,
        density: Float = 2.625f, status: Int = 136
    ) = IslandGeometry.place(w, h, density, status, rect, path, prefs)

    @Test fun exactContourOverridesReservedBounds() {
        val frame = requireNotNull(place())
        assertEquals(circle.centerX, frame.centerX)
        assertEquals(circle.centerY, frame.centerY)
        assertEquals(317, frame.left)
        assertEquals(25, frame.top)
        assertEquals(86, frame.height)
        assertTrue(frame.left + frame.wing < circle.left)
        assertTrue(frame.left + frame.wing + frame.gap > circle.right)
        assertTrue(frame.bottom > circle.bottom)
        assertTrue(frame.bottom < 136)
    }

    @Test fun legacyBoundsAndMissingContourStillProvideAnAnchor() {
        val frame = requireNotNull(place(path = null))
        assertEquals(reserved.centerX, frame.centerX)
        assertEquals(reserved.centerY, frame.centerY)
        assertEquals(frame, place(path = CutoutBox(0, 0, 1080, 2400)))
        assertEquals(circle.centerX, requireNotNull(place(rect = null)).centerX)
    }

    @Test fun avoidsNotchesAndUnknownHoles() {
        assertNull(place(null, null))
        assertNull(place(CutoutBox(15, 0, 111, 92), null))
        assertNull(place(CutoutBox(260, 0, 820, 140), null))
        assertNull(place(CutoutBox(495, 580, 585, 712), null))
        assertNull(place(CutoutBox(0, 0, 0, 0), null))
        assertNull(place(CutoutBox(22, 0, 102, 80), circle))
    }

    @Test fun manualCenterOnlyForPortraitAndMovableModeIsAlwaysIndependent() {
        val forced = IslandPlacement(IslandMode.CAMERA)
        val frame = requireNotNull(place(null, null, forced))
        assertEquals(540, frame.centerX)
        assertEquals(68, frame.centerY)
        assertNull(place(prefs = IslandPlacement(IslandMode.FLOATING)))
        assertNull(place(prefs = forced, w = 2400, h = 1080))
        assertNull(place(null, null, forced, w = 0))
        assertNull(place(prefs = forced, density = 0f))
        assertNull(place(null, null, forced, w = 120, h = 320))
    }

    @Test fun calibrationMovesOnlyYAndWidensOnlyTheBlackCenter() {
        val original = requireNotNull(place())
        val shifted = requireNotNull(place(prefs = IslandPlacement(verticalDp = 4, gapDp = 12)))
        assertEquals(original.centerX, shifted.centerX)
        assertEquals(original.centerY + 11, shifted.centerY)
        assertEquals(original.gap + 32, shifted.gap)
        assertEquals(0, requireNotNull(place(prefs = IslandPlacement(verticalDp = -14))).top)
        assertEquals(place(prefs = IslandPlacement(verticalDp = 18, gapDp = 24)),
            place(prefs = IslandPlacement(verticalDp = 999, gapDp = 99)))
    }

    @Test fun commonScreenDensitiesKeepTheWingsInsideTheStatusBarAndClearOfIcons() {
        for (dpi in listOf(1f, 1.5f, 2f, 2.625f, 3f, 3.5f, 4f)) {
            for (dp in listOf(320, 360, 393, 411, 480, 600)) {
                val w = (dp * dpi).toInt()
                val radius = (11 * dpi).toInt()
                val cy = (22 * dpi).toInt()
                val hole = CutoutBox(w / 2 - radius, cy - radius, w / 2 + radius, cy + radius)
                val frame = requireNotNull(place(hole, hole, w = w, h = w * 2, density = dpi, status = cy * 2))
                assertTrue(frame.left >= 0 && frame.left + frame.width <= w)
                assertTrue(frame.top >= 0 && frame.top < hole.top && frame.bottom > hole.bottom)
                assertTrue(frame.wing >= 40 * dpi - 1)
                assertTrue(frame.gap > hole.width)
                assertEquals(w / 2, frame.centerX)
                assertEquals(cy, frame.centerY)
            }
        }
    }
}
