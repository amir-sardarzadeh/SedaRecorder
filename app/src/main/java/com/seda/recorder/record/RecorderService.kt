package com.seda.recorder.record

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.seda.recorder.MainActivity
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.play.Playback
import com.seda.recorder.screen.CameraBubble
import com.seda.recorder.screen.FloatingButtons
import com.seda.recorder.screen.Screen
import com.seda.recorder.speech.LiveText
import com.seda.recorder.ui.clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps a recording going while other apps are used or the screen is off, and shows its controls. */
class RecorderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val quiet by lazy { Quiet(this) }
    private lateinit var wakeLock: PowerManager.WakeLock
    private var started = false
    private var kind = Kind.SOUND
    private var floating: FloatingButtons? = null
    private var camera: CameraBubble? = null

    override fun onBind(intent: Intent?) = null

    @SuppressLint("WakelockTimeout") // Released when the recording ends, however long that takes.
    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL, getString(R.string.channel_recording), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "seda:recording")
        wakeLock.acquire()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> begin(intent)
            PAUSE -> Recorder.pause()
            RESUME -> Recorder.resume()
            MARK -> Recorder.mark()
            STOP -> Recorder.stop()
        }
        if (!started) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        if (started) return
        kind = Kind.valueOf(intent.getStringExtra(KIND) ?: Kind.SOUND.name)
        Playback.pause()
        try {
            startForeground(NOTIFICATION, notification(RecorderState(phase = Phase.RECORDING, kind = kind)), types())
        } catch (e: RuntimeException) {
            // Only happens if the phone's maker is stricter than Android.
            Log.e("RecorderService", "Not allowed to record now", e)
            return
        }
        if (kind == Kind.SCREEN && !shareScreen(intent)) return
        started = true
        val options = app.options.options.value
        if (options.silencePhone && kind != Kind.CALL) quiet.begin(kind)
        LiveText.begin(this)
        Recorder.start(kind)
        if (kind == Kind.CALL || (kind == Kind.SCREEN && options.screen.buttons)) floating = FloatingButtons.show(this, kind)
        if (kind == Kind.SCREEN && options.screen.camera) camera = CameraBubble.show(this)

        scope.launch {
            val audio = getSystemService(AudioManager::class.java)
            while (true) {
                Recorder.checkInterruption(audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION)
                delay(500)
            }
        }
        scope.launch {
            var seen = false
            Recorder.state.map { Shown(it.phase, it.interruption, it.markers.size) }.distinctUntilChanged().collect {
                val state = Recorder.state.value
                if (state.active) seen = true
                floating?.update(state)
                if (state.phase == Phase.IDLE && (seen || state.problem != null)) {
                    LiveText.end(state.saved)
                    if (kind != Kind.SOUND) tell(state)
                    stopSelf()
                } else if (state.active) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(state))
                    refreshControls(this@RecorderService)
                }
            }
        }
    }

    /** What the app is about to use. Android checks this against its permissions. */
    private fun types(): Int {
        fun allowed(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        val microphone = if (allowed(Manifest.permission.RECORD_AUDIO)) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        if (kind != Kind.SCREEN) return microphone
        val camera = app.options.options.value.screen.camera && allowed(Manifest.permission.CAMERA)
        return ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or microphone or if (camera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
    }

    private fun shareScreen(intent: Intent): Boolean {
        val data = IntentCompat.getParcelableExtra(intent, PERMIT, Intent::class.java) ?: return false
        val permit = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data) ?: return false
        permit.registerCallback(object : MediaProjection.Callback() {
            // The user can also stop it in the status bar, and newer phones stop it when they are locked.
            override fun onStop() = Recorder.stop()
        }, Handler(Looper.getMainLooper()))
        Screen.permit = permit
        return true
    }

    /** After a call or a screen recording, the user is somewhere else and wouldn't see that it was saved. */
    private fun tell(state: RecorderState) {
        val saved = state.saved
        if (saved == null && state.problem == null) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(SAVED_CHANNEL, getString(R.string.channel_saved), NotificationManager.IMPORTANCE_DEFAULT))
        val target = if (saved != null) MainActivity.openIntent(this, saved) else Intent(this, MainActivity::class.java)
        val open = PendingIntent.getActivity(this, 5, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = if (saved == null) R.string.not_saved else if (kind == Kind.CALL) R.string.call_saved else R.string.screen_saved
        val text = getString(state.problem?.text ?: R.string.tap_to_open)
        val notification = NotificationCompat.Builder(this, SAVED_CHANNEL)
            .setSmallIcon(R.drawable.ic_check)
            .setColor(getColor(R.color.accent))
            .setContentTitle(getString(title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        manager.notify(SAVED_NOTIFICATION, notification)
    }

    private data class Shown(val phase: Phase, val interruption: Interruption?, val markers: Int)

    override fun onDestroy() {
        LiveText.end(null) // Does nothing if the recording ended normally.
        quiet.end()
        scope.cancel()
        floating?.close()
        camera?.close()
        Screen.permit?.stop()
        Screen.permit = null
        wakeLock.release()
        refreshControls(this)
        super.onDestroy()
    }

    private fun notification(state: RecorderState): Notification {
        val recording = state.phase == Phase.RECORDING
        val title = when {
            recording -> when (state.kind) {
                Kind.SOUND -> R.string.recording
                Kind.CALL -> R.string.recording_call
                Kind.SCREEN -> R.string.recording_screen
            }
            state.interruption == Interruption.CALL -> R.string.paused_call
            state.interruption == Interruption.OTHER_APP -> R.string.paused_other_app
            else -> R.string.paused
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (recording) R.drawable.ic_mic else R.drawable.ic_pause)
            .setColor(getColor(if (recording) R.color.record else R.color.accent))
            .setContentTitle(getString(title))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (recording) {
            // Android counts the seconds itself, which saves battery.
            builder.setUsesChronometer(true).setWhen(System.currentTimeMillis() - (state.seconds * 1000).toLong())
            builder.addAction(R.drawable.ic_pause, getString(R.string.pause), pending(this, PAUSE))
        } else {
            builder.setShowWhen(false).setContentText(clock(state.seconds))
            builder.addAction(R.drawable.ic_mic, getString(R.string.resume), pending(this, RESUME))
        }
        builder.addAction(R.drawable.ic_stop, getString(R.string.finish), pending(this, STOP))
        if (recording) builder.addAction(R.drawable.ic_flag, getString(R.string.marker), pending(this, MARK))
        return builder.build()
    }

    companion object {
        const val START = "start"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val STOP = "stop"
        const val MARK = "mark"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION = 1
        private const val SAVED_CHANNEL = "saved"
        private const val SAVED_NOTIFICATION = 3
        private const val KIND = "kind"
        private const val PERMIT = "permit"

        /**
         * Records the call if there is one and [CallService] is on, and otherwise the microphone. Without
         * that service this only works while the app is on the screen.
         */
        fun start(context: Context) = start(context, if (CallService.inCall) Kind.CALL else Kind.SOUND, null)

        /** [permit] is what Android returned after asking the user. */
        fun startScreen(context: Context, permit: Intent) = start(context, Kind.SCREEN, permit)

        private fun start(context: Context, kind: Kind, permit: Intent?) {
            val intent = Intent(context, RecorderService::class.java).setAction(START).putExtra(KIND, kind.name).putExtra(PERMIT, permit)
            ContextCompat.startForegroundService(context, intent)
        }

        fun pending(context: Context, action: String): PendingIntent = PendingIntent.getService(
            context, 0, Intent(context, RecorderService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
        )

        fun refreshControls(context: Context) {
            for (tile in listOf(RecorderTile::class.java, ScreenTile::class.java)) TileService.requestListeningState(context, ComponentName(context, tile))
            RecorderWidget.update(context)
        }
    }
}
