package com.suzhou.bussentinel.rear

import java.util.Locale

data class RearPanel(val id: Int, val name: String, val width: Int, val height: Int)

/** Do not send travel data to a television, desktop monitor or arbitrary virtual display.
 * Xiaomi's internal rear panel is not always listed in DISPLAY_CATEGORY_PRESENTATION. */
object RearDisplayPolicy {
    fun matches(panel: RearPanel, manufacturer: String, emulator: Boolean = false): Boolean {
        val name = panel.name.lowercase(Locale.ROOT)
        val longEdge = maxOf(panel.width, panel.height)
        val shortEdge = minOf(panel.width, panel.height)
        if (panel.id <= 0 || longEdge !in 640..1440 || shortEdge !in 360..900) return false
        if (longEdge.toFloat() / shortEdge !in 1.2f..2.15f) return false
        if (emulator && (name.contains("overlay") || name.contains("叠加") || name.contains("模拟"))) return true
        if (!manufacturer.equals("xiaomi", ignoreCase = true)) return false
        if (listOf("wireless", "wifi", "cast", "virtual", "hdmi", "overlay", "投屏", "无线", "虚拟")
                .any { it in name }) return false
        val rearName = listOf("rear", "back screen", "subscreen", "sub display", "背屏", "副屏", "后屏", "背面")
            .any { it in name }
        val internal = listOf("built-in", "internal", "内置", "内建", "local display").any { it in name }
        val knownSize = longEdge == 976 && shortEdge == 596
        return rearName || (panel.id == 1 && (internal || knownSize))
    }
}
