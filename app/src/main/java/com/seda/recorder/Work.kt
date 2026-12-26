package com.seda.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class Task(val title: String, val progress: Float = 0f, val error: Throwable? = null)

/** Long jobs that go on while the app is in the background: transcripts and model downloads. */
object Work {
    private val current = MutableStateFlow<Map<String, Task>>(emptyMap())

    /** Running jobs, and failed ones until they are dismissed. */
    val tasks: StateFlow<Map<String, Task>> = current
    private val jobs = mutableMapOf<String, Job>()

    fun start(context: Context, key: String, title: String, work: suspend ((Float) -> Unit) -> Unit) {
        if (jobs[key]?.isActive == true) return
        current.update { it + (key to Task(title)) }
        ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
        jobs[key] = context.app.scope.launch {
            try {
                var last = 0f
                work { progress ->
                    // Hundreds of updates a second would only slow the work down.
                    if (progress - last >= 0.005f || progress < last) {
                        last = progress
                        current.update { tasks -> tasks[key]?.let { tasks + (key to it.copy(progress = progress)) } ?: tasks }
                    }
                }
                current.update { it - key }
            } catch (e: CancellationException) {
                current.update { it - key }
                throw e
            } catch (e: Exception) {
                Log.e("Work", "Failed: $key", e)
                current.update { it + (key to Task(title, error = e)) }
            }
        }
    }

    fun cancel(key: String) {
        jobs.remove(key)?.cancel()
        current.update { it - key }
    }

    fun cancelAll() = jobs.keys.toList().forEach(::cancel)
}

/** Tells Android that the app is busy, so that it isn't stopped halfway. */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wakeLock: PowerManager.WakeLock
    private var watching = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_work), NotificationManager.IMPORTANCE_LOW))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "seda:work")
        wakeLock.acquire(TimeUnit.HOURS.toMillis(6))
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (watching) return START_NOT_STICKY
        watching = true
        scope.launch {
            Work.tasks.sample(700).collect { tasks ->
                if (tasks.none { it.value.error == null }) stopSelf()
                else getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
            }
        }
        return START_NOT_STICKY
    }

    /** Android limits background work to six hours a day and calls this when time is up. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Work.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val task = Work.tasks.value.values.firstOrNull { it.error == null }
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_text)
            .setContentTitle(task?.title ?: getString(R.string.app_name))
            .setProgress(100, ((task?.progress ?: 0f) * 100).toInt(), false)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private companion object {
        const val CHANNEL = "work"
        const val NOTIFICATION = 2
    }
}
