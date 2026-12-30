package com.suzhou.bussentinel.scheduler

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.res.Configuration
import android.util.Log
import com.suzhou.bussentinel.domain.logic.MonitorContinuity
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.service.MonitorLoop
import kotlinx.coroutines.*

/** Android may defer a job or revoke its execution time. Respect both decisions. */
class MonitorJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val key = params.jobId
        graph.scheduler.started(key)
        running[key] = scope.launch {
            var retry = false
            try {
                handle(params)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BusSchedule", "Unable to handle monitoring job", e)
                retry = true
            } finally {
                if (running[key] === coroutineContext.job) {
                    running.remove(key)
                    jobFinished(params, retry)
                    graph.scheduler.finished(key)
                }
            }
        }
        return true
    }

    private suspend fun handle(params: JobParameters) {
        val extras = params.extras
        val id = extras.getLong(MonitorActionReceiver.ID)
        val due = extras.getLong(MonitorScheduler.DUE)
        val repository = graph.repository
        if (id <= 0 || due <= 0L) return
        val session = withContext(Dispatchers.IO) {
            when (extras.getInt(MonitorScheduler.KIND)) {
                MonitorScheduler.START -> {
                    if (repository.onScheduledStart(id)) repository.begin(id, temporary = false) else null
                }
                MonitorScheduler.CHECK -> {
                    val token = extras.getLong(MonitorActionReceiver.TOKEN)
                    val leaving = extras.getBoolean(MonitorScheduler.LEAVING)
                    if (repository.mayResume(id, token, leaving)) repository.restore()?.takeIf {
                        MonitorContinuity.matches(it.snapshot, id, token, System.currentTimeMillis())
                    } else null
                }
                MonitorScheduler.END -> {
                    repository.finish(id, due = due)
                    null
                }
                else -> null
            }
        } ?: return
        if (session.rule.id != id) return
        // Room may have just replaced a temporary session on this line. Allow its
        // observer to close the old loop before testing ownership of the new one.
        graph.activeLoop?.takeIf { it.session.token != session.token }?.let { previous ->
            withTimeoutOrNull(2_000) { previous.finished.await() }
        }
        if (graph.activeLoop != null) return
        if (BusMonitorService.send(this, BusMonitorService.RESUME, id, session.token, fromJob = true)) {
            withTimeoutOrNull(4_500) {
                while (graph.activeLoop == null) delay(100)
            }
        }
        if (graph.activeLoop != null) return

        // Newer Android versions can refuse a foreground service from a background
        // job. Use only this job's remaining execution time and yield on onStopJob.
        val current = withContext(Dispatchers.IO) { repository.restore() } ?: return
        if (graph.activeLoop != null || current.token != session.token || current.rule.id != id) return
        val loop = MonitorLoop(this, current, backgroundJob = true)
        try {
            loop.start()
            loop.finished.await()
        } finally {
            loop.close()
            if (graph.activeLoop == null) graph.notifications.clearOngoing()
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        graph.scheduler.finished(params.jobId)
        // A session has its own next check. If the OS interrupted a short
        // scheduling operation, retry only while its original window is valid.
        return params.extras.getInt(MonitorScheduler.KIND) != MonitorScheduler.CHECK &&
            graph.runningMonitorToken == null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        graph.activeLoop?.takeIf { it.backgroundJob }?.pill?.configurationChanged()
    }

    override fun onDestroy() {
        running.keys.forEach(graph.scheduler::finished)
        running.clear()
        scope.cancel()
        super.onDestroy()
    }
}
