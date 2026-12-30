package com.suzhou.bussentinel.domain.logic

import kotlin.math.PI
import kotlin.math.sin

/** Two ascending three-note chimes in mono PCM16. No phone ringtone or downloadable file. */
internal object CommuteChime {
    const val RATE = 24_000
    const val DURATION_MS = 2_900
    val pulses get() = longArrayOf(0, 440, 180, 560, 220, 440, 180, 680)
    val samples: ShortArray by lazy {
        val data = ShortArray(RATE * DURATION_MS / 1_000)
        fun note(start: Int, duration: Int, hz: Double) {
            val offset = RATE * start / 1_000
            val length = RATE * duration / 1_000
            val attack = RATE / 100
            val release = RATE / 12
            for (i in 0 until length) {
                val phase = 2 * PI * hz * i / RATE
                val envelope = minOf(1.0, i.toDouble() / attack, (length - 1 - i).toDouble() / release)
                val sample = (sin(phase) + .16 * sin(2 * phase)) * envelope * 23_000
                data[offset + i] = sample.toInt().toShort()
            }
        }
        for (start in listOf(0, 1_480)) {
            note(start, 270, 659.26)
            note(start + 315, 270, 880.0)
            note(start + 630, 615, 1_174.66)
        }
        data
    }
}
