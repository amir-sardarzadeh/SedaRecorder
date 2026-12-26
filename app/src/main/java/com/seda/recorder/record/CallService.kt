package com.seda.recorder.record

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.seda.recorder.CallMode
import com.seda.recorder.app
import com.seda.recorder.screen.CallPrompt

/**
 * Makes it possible to record calls. During a call, Android gives silence to every app except its own
 * and those the user has switched on as an accessibility service. This one asks for nothing else: it
 * can't read the screen or press buttons, it only notices when a call begins and ends.
 */
class CallService : AccessibilityService() {
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var prompt: CallPrompt? = null
    private var stopWatching = {}

    override fun onServiceConnected() {
        running = this
        stopWatching = watch()
        check()
    }

    /** Has [check] called whenever a call may have begun or ended. */
    private fun watch(): () -> Unit {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnModeChangedListener { check() }
            audio.addOnModeChangedListener(mainExecutor, listener)
            return { audio.removeOnModeChangedListener(listener) }
        }
        val handler = Handler(Looper.getMainLooper())
        // The mode changes a moment after these are called.
        fun soon() = listOf(0L, 700L, 2000L).forEach { handler.postDelayed(::check, it) }
        val phone = getSystemService(TelephonyManager::class.java)

        @Suppress("DEPRECATION")
        val calls = object : PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onCallStateChanged(state: Int, number: String?) = soon()
        }
        @Suppress("DEPRECATION")
        phone.listen(calls, PhoneStateListener.LISTEN_CALL_STATE)
        // Calls in apps like WhatsApp show up as sound being played.
        val sounds = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) = soon()
        }
        audio.registerAudioPlaybackCallback(sounds, handler)
        return {
            @Suppress("DEPRECATION")
            phone.listen(calls, PhoneStateListener.LISTEN_NONE)
            audio.unregisterAudioPlaybackCallback(sounds)
        }
    }

    private fun check() {
        val now = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
        if (now == inCall) return
        inCall = now
        prompt?.close()
        prompt = null
        if (!now || Recorder.state.value.phase != Phase.IDLE) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        when (app.options.options.value.calls) {
            CallMode.OFF -> Unit
            CallMode.ASK -> prompt = CallPrompt.show(this) { record() }
            CallMode.ALWAYS -> record()
        }
    }

    private fun record() {
        prompt?.close()
        prompt = null
        try {
            RecorderService.start(this)
        } catch (e: IllegalStateException) {
            Log.e("CallService", "Android doesn't allow recording now", e)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        stopWatching()
        prompt?.close()
        prompt = null
        running = null
        inCall = false
        return super.onUnbind(intent)
    }

    @SuppressLint("StaticFieldLeak") // Cleared when Android ends the service.
    companion object {
        /** The service while the user has it switched on. */
        @Volatile
        var running: CallService? = null
            private set

        /** True during a call that can be recorded. */
        @Volatile
        var inCall = false
            private set

        /** Whether it is switched on in Android's settings. It can take a moment until it is [running]. */
        fun allowed(context: Context): Boolean =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').any { it.startsWith("${context.packageName}/") && it.endsWith(CallService::class.java.simpleName) }
    }
}
