package com.suzhou.bussentinel.overlay

import kotlin.math.abs
import kotlin.math.roundToInt

enum class IslandMode { AUTO, CAMERA, FLOATING, SYSTEM }

data class IslandPlacement(
    val mode: IslandMode = IslandMode.AUTO,
    val verticalDp: Int = 0,
    val gapDp: Int = 0
)

/** Pixel coordinates on display zero. A safe inset may be much larger than the actual hole. */
data class CutoutBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
}

data class IslandFrame(val left: Int, val top: Int, val wing: Int, val gap: Int, val height: Int) {
    val width get() = wing * 2 + gap
    val centerX get() = left + width / 2
    val bottom get() = top + height
    val centerY get() = top + height / 2
}

object IslandGeometry {
    /** Reject large notches, corner holes and side cutouts. Manual mode also works when
     * the OEM reports a status bar inset but withholds the actual display cutout. */
    fun place(
        width: Int, height: Int, density: Float, statusBar: Int,
        reported: CutoutBox?, contour: CutoutBox?, placement: IslandPlacement
    ): IslandFrame? {
        if (width <= 0 || height <= width || density <= 0 || placement.mode == IslandMode.FLOATING)
            return null
        fun dp(value: Int) = (value * density).roundToInt()
        val margin = minOf(width / 12, dp(28))
        fun nearCenter(box: CutoutBox) = abs(box.centerX - width / 2) <= margin &&
            box.width in dp(4)..dp(88) && box.height in dp(4)..dp(84) && box.top in 0..dp(42)
        val safe = reported?.takeIf { nearCenter(it) }
        val hole = contour?.takeIf { p ->
            nearCenter(p) && p.width <= dp(62) && p.height <= dp(46) &&
                p.bottom <= maxOf(statusBar + dp(8), dp(48)) &&
                (reported == null || (safe != null && p.centerX in safe.left..safe.right))
        }
        if (hole == null && safe == null && placement.mode != IslandMode.CAMERA) return null
        val cx = hole?.centerX ?: safe?.centerX ?: (width / 2)
        val cy = hole?.centerY ?: safe?.centerY ?: (maxOf(statusBar, dp(32)) / 2)
        val diameter = hole?.height ?: safe?.height?.coerceAtMost(dp(30)) ?: dp(24)
        val pillHeight = (diameter + dp(7)).coerceIn(dp(32), dp(52))
        val top = (cy - pillHeight / 2 + dp(placement.verticalDp.coerceIn(-14, 18))).coerceAtLeast(0)
        val holeWidth = hole?.width ?: safe?.width?.coerceAtMost(dp(62)) ?: dp(24)
        val gap = maxOf(dp(34), holeWidth + dp(12)) + dp(placement.gapDp.coerceIn(0, 24))
        // Leave the time, radio and battery indicators to SystemUI.
        val maxWing = minOf(cx, width - cx) - minOf(width * 27 / 100, dp(98)) - gap / 2
        val wing = minOf(dp(66), maxWing)
        if (wing < dp(40)) return null
        return IslandFrame(cx - wing - gap / 2, top, wing, gap, pillHeight)
    }
}
