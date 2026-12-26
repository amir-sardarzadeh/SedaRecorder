package com.seda.recorder.record

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.seda.recorder.R
import com.seda.recorder.app

/** Keeps the phone from ringing, buzzing and beeping into a recording. */
class Quiet(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val prefs = context.getSharedPreferences("quiet", Context.MODE_PRIVATE)

    val allowed get() = manager.isNotificationPolicyAccessGranted

    fun begin(kind: Kind) {
        if (!allowed || prefs.contains(BEFORE)) return
        prefs.edit(commit = true) { putInt(BEFORE, manager.currentInterruptionFilter) }
        // Total silence would also mute the user's own voice in the headphones, and what a screen recording shows.
        val listening = context.app.options.options.value.monitor || kind == Kind.SCREEN
        manager.setInterruptionFilter(
            if (listening) NotificationManager.INTERRUPTION_FILTER_ALARMS else NotificationManager.INTERRUPTION_FILTER_NONE,
        )
    }

    /** Puts everything back as it was. Also called when the app starts, in case it was killed while recording. */
    fun end() {
        if (!prefs.contains(BEFORE)) return
        val before = prefs.getInt(BEFORE, NotificationManager.INTERRUPTION_FILTER_ALL)
        if (allowed) {
            // Since Android 15 an app only switches its own rule on and off, next to the user's own setting.
            val untouched = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
            val back = if (untouched || before == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) NotificationManager.INTERRUPTION_FILTER_ALL else before
            manager.setInterruptionFilter(back)
        }
        prefs.edit { remove(BEFORE) }
    }

    private companion object {
        const val BEFORE = "filter_before"
    }
}

/** Turns callers away while a recording is running, if the user wants that, and leaves a note about who called. */
class CallBlocker : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val reject = details.callDirection == Call.Details.DIRECTION_INCOMING &&
            app.options.options.value.rejectCalls && Recorder.state.value.let { it.phase == Phase.RECORDING && it.kind != Kind.CALL }
        respondToCall(
            details,
            CallResponse.Builder().setDisallowCall(reject).setRejectCall(reject).setSkipCallLog(false).setSkipNotification(false).build(),
        )
        if (reject) tell(details.handle)
    }

    /** Android lists these as blocked calls, where hardly anyone looks. */
    private fun tell(caller: Uri?) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_calls), NotificationManager.IMPORTANCE_DEFAULT))
        val number = caller?.schemeSpecificPart.orEmpty()
        val time = System.currentTimeMillis()
        val call = PendingIntent.getActivity(this, number.hashCode(), Intent(Intent.ACTION_DIAL, caller), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(number.ifEmpty { getString(R.string.unknown_caller) })
            .setContentText(getString(R.string.call_turned_away))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setWhen(time).setShowWhen(true).setAutoCancel(true)
            .apply { if (number.isNotEmpty()) setContentIntent(call) }
            .build()
        manager.notify("call", time.hashCode(), notification)
    }

    companion object {
        private const val CHANNEL = "calls"

        fun allowed(context: Context): Boolean {
            val roles = context.getSystemService(RoleManager::class.java)
            return roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }
    }
}
