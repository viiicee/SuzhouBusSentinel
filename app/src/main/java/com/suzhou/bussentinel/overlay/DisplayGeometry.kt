package com.suzhou.bussentinel.overlay

import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt

data class DisplayGeometry(
    val width: Int, val height: Int, val density: Float, val status: Int,
    val reported: CutoutBox?, val contour: CutoutBox?
) {
    fun frame(placement: IslandPlacement) =
        IslandGeometry.place(width, height, density, status, reported, contour, placement)

    companion object {
        @Suppress("DEPRECATION")
        fun read(manager: WindowManager, display: Display, density: Float): DisplayGeometry {
            val size = Point()
            val metrics = if (Build.VERSION.SDK_INT >= 30) manager.currentWindowMetrics else null
            if (Build.VERSION.SDK_INT >= 30 && metrics != null) {
                size.set(metrics.bounds.width(), metrics.bounds.height())
            } else display.getRealSize(size)
            val insets = if (Build.VERSION.SDK_INT >= 30) metrics?.windowInsets else null
            val cutout = if (Build.VERSION.SDK_INT >= 30) (insets?.displayCutout ?: display.cutout) else display.cutout
            val status = if (Build.VERSION.SDK_INT >= 30)
                insets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top ?: 0 else 0
            fun Rect.box() = CutoutBox(left, top, right, bottom)
            val topBox = cutout?.boundingRectTop?.takeUnless { it.isEmpty }?.box()
            val exact = if (Build.VERSION.SDK_INT >= 31) {
                cutout?.cutoutPath?.let { path ->
                    val bounds = RectF()
                    path.computeBounds(bounds, true)
                    Rect().also { bounds.roundOut(it) }.box()
                }
            } else null
            return DisplayGeometry(size.x, size.y, density,
                maxOf(status, cutout?.safeInsetTop ?: 0, (density * 24).roundToInt()), topBox, exact)
        }
    }
}
