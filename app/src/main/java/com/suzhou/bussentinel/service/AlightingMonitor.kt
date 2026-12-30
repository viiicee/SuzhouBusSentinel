package com.suzhou.bussentinel.service

import android.content.Context
import com.suzhou.bussentinel.data.api.BusApi
import com.suzhou.bussentinel.domain.logic.AlightingEvaluator
import com.suzhou.bussentinel.domain.logic.AlightingSession
import com.suzhou.bussentinel.domain.model.ReminderMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Zero-GPS alighting reminder monitor. Polls /Query_BusBySegmentID every 12 seconds
 * for the locked busNo and plays a local chime/vibration when approaching the destination stop.
 */
class AlightingMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val api: () -> BusApi,
) {
    private val player = DirectReminderPlayer(context.applicationContext)
    private val current = MutableStateFlow<AlightingSession?>(null)
    val session = current.asStateFlow()

    private var job: Job? = null

    fun start(target: AlightingSession) {
        stop()
        current.value = target
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val active = current.value ?: break
                try {
                    val buses = api().busesBySegment(active.segmentId)
                    currentCoroutineContext().ensureActive()
                    val eval = AlightingEvaluator.evaluate(active, buses)
                    current.value = eval.session
                    if (eval.shouldAlertNow) {
                        player.play(ALIGHTING_ALERT_ID, ReminderMode.BOTH)
                    }
                    if (eval.shouldAutoStop) {
                        delay(8_000L)
                        if (current.value?.busNo == active.busNo && current.value?.targetStationId == active.targetStationId) {
                            current.value = null
                        }
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    current.value = current.value?.copy(updateFailed = true)
                }
                delay(12_000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        player.cancel(ALIGHTING_ALERT_ID)
        current.value = null
    }

    companion object {
        private const val ALIGHTING_ALERT_ID = 9001
    }
}
