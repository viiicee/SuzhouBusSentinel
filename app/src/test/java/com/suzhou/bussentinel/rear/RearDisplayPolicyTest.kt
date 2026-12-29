package com.suzhou.bussentinel.rear

import org.junit.Assert.*
import org.junit.Test

class RearDisplayPolicyTest {
    private val panel = RearPanel(1, "Built-in Screen", 976, 596)
    @Test fun acceptsInternalDisplayWithRotatedOrDifferentSizes() {
        assertTrue(RearDisplayPolicy.matches(panel, "Xiaomi"))
        assertTrue(RearDisplayPolicy.matches(panel.copy(width = 596, height = 976), "XIAOMI"))
        assertTrue(RearDisplayPolicy.matches(RearPanel(3, "妙享背屏", 920, 600), "Xiaomi"))
    }
    @Test fun excludesDefaultDisplaysAndCasting() {
        assertFalse(RearDisplayPolicy.matches(panel.copy(id = 0), "Xiaomi"))
        assertFalse(RearDisplayPolicy.matches(panel.copy(name = "Wireless display"), "Xiaomi"))
        assertFalse(RearDisplayPolicy.matches(panel.copy(name = "HDMI"), "Xiaomi"))
        assertFalse(RearDisplayPolicy.matches(panel.copy(width = 1920, height = 1080), "Xiaomi"))
        assertFalse(RearDisplayPolicy.matches(panel, "Other"))
        assertFalse(RearDisplayPolicy.matches(panel.copy(name = "Overlay #1"), "Xiaomi"))
    }
}
