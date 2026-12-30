package com.suzhou.bussentinel.service

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.suzhou.bussentinel.domain.logic.CommuteChime
import com.suzhou.bussentinel.domain.model.ReminderMode

internal data class SignalReport(
    val sound: Boolean = false,
    val vibration: Boolean = false,
    val issue: String? = null,
) {
    val started get() = sound || vibration
}

/** One short, local signal for both live alerts and previews. No alarm or notification sound. */
internal class DirectReminderPlayer(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    @Suppress("DEPRECATION")
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else context.getSystemService(Vibrator::class.java)
    }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private var track: AudioTrack? = null
    private var vibrating = false
    private var owner: Int? = null
    private var cleanup: Runnable? = null

    private fun quietHours(): Boolean = notifications.currentInterruptionFilter in setOf(
        NotificationManager.INTERRUPTION_FILTER_NONE, NotificationManager.INTERRUPTION_FILTER_ALARMS,
        NotificationManager.INTERRUPTION_FILTER_PRIORITY)

    private fun audioIssue(): String? = when {
        audio.ringerMode != AudioManager.RINGER_MODE_NORMAL -> "手机处于静音或振动模式，当前不播放提示音。"
        audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0 -> "通知音量为零，请调高铃声和通知音量再试。"
        else -> null
    }

    fun warning(mode: ReminderMode): String? = when {
        quietHours() -> "勿扰模式已开启，提示音和振动已暂停。"
        mode.sound && audioIssue() != null -> audioIssue()
        mode.vibrate && vibrator?.hasVibrator() != true -> "当前设备没有可用的振动器。"
        mode.vibrate && audio.ringerMode == AudioManager.RINGER_MODE_SILENT -> "静音模式可能限制振动。"
        else -> null
    }

    @Synchronized
    fun play(id: Int, mode: ReminderMode): SignalReport {
        if (id == NotificationHelper.TEST_ID && owner != null && owner != id) {
            return SignalReport(issue = "正在提醒乘车，请稍后再试。")
        }
        stopLocked()
        if (quietHours()) return SignalReport(issue = "勿扰模式已开启，提示音和振动已暂停。")
        owner = id
        val issues = mutableListOf<String>()
        if (mode.vibrate) {
            runCatching { vibrate() }.onFailure {
                Log.w("BusReminder", "Vibration unavailable", it)
                issues += "未能启动振动，请检查手机振动设置。"
            }
        }
        if (mode.sound) {
            val problem = audioIssue()
            if (problem != null) issues += problem
            else runCatching { playChime() }.onFailure {
                Log.w("BusReminder", "Playback unavailable", it)
                stopAudio()
                issues += "无法播放提示音，请检查音频设备或通话状态。"
            }
        }
        val report = SignalReport(track != null, vibrating, issues.joinToString("").ifBlank { null })
        if (report.started) {
            val end = object : Runnable {
                override fun run() = synchronized(this@DirectReminderPlayer) {
                    if (cleanup === this) stopLocked()
                }
            }
            cleanup = end
            main.postDelayed(end, CommuteChime.DURATION_MS + 250L)
        } else owner = null
        return report
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val motor = checkNotNull(vibrator)
        check(motor.hasVibrator())
        val timings = CommuteChime.pulses
        val effect = if (motor.hasAmplitudeControl()) {
            val levels = IntArray(timings.size) { if (it % 2 == 0) 0 else 255 }
            VibrationEffect.createWaveform(timings, levels, -1)
        } else VibrationEffect.createWaveform(timings, -1)
        if (Build.VERSION.SDK_INT >= 33) {
            motor.vibrate(effect, VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_NOTIFICATION).build())
        } else {
            motor.vibrate(effect, AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        }
        vibrating = true
    }

    private fun playChime() {
        val samples = CommuteChime.samples
        // A finite event sound mixes with other playback. This is not a
        // media session and does not take audio focus away from another app.
        val player = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(CommuteChime.RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        track = player
        check(player.write(samples, 0, samples.size) == samples.size)
        player.play()
        check(player.playState == AudioTrack.PLAYSTATE_PLAYING)
    }

    @Synchronized
    fun cancel(id: Int) {
        if (owner == id) stopLocked()
    }

    private fun stopAudio() {
        track?.let { current ->
            runCatching { current.stop() }
            runCatching { current.release() }
        }
        track = null
    }

    private fun stopLocked() {
        cleanup?.let(main::removeCallbacks)
        cleanup = null
        stopAudio()
        if (vibrating) runCatching { vibrator?.cancel() }
        vibrating = false
        owner = null
    }
}
