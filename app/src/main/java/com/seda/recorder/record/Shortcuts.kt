package com.seda.recorder.record

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.RemoteViews
import com.seda.recorder.MainActivity
import com.seda.recorder.R
import com.seda.recorder.screen.ScreenStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A button in the pull-down panel that follows the recording as long as the panel is open. */
abstract class LiveTile : TileService() {
    private var job: Job? = null

    override fun onStartListening() {
        job?.cancel()
        // Runs once right away, before Android can end this again.
        job = MainScope().launch(Dispatchers.Main.immediate) {
            Recorder.state.map { it.phase }.distinctUntilChanged().collect { qsTile?.let(::show) }
        }
    }

    override fun onStopListening() {
        job?.cancel()
    }

    abstract fun show(tile: Tile)
}

/** Starts, pauses and resumes. */
class RecorderTile : LiveTile() {
    override fun show(tile: Tile) {
        val phase = Recorder.state.value.phase
        tile.state = if (phase == Phase.RECORDING) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(
            when (phase) {
                Phase.RECORDING -> R.string.pause
                Phase.PAUSED -> R.string.resume
                else -> R.string.record
            },
        )
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        when (Recorder.state.value.phase) {
            Phase.RECORDING -> Recorder.pause()
            Phase.PAUSED -> Recorder.resume()
            else -> if (CallService.inCall) {
                RecorderService.start(this)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(startIntent(this))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(MainActivity.recordIntent(this))
            }
        }
    }
}

/** Starts and stops a screen recording. */
class ScreenTile : LiveTile() {
    private val recording get() = Recorder.state.value.let { it.active && it.kind == Kind.SCREEN }

    override fun show(tile: Tile) {
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(if (recording) R.string.stop_screen else R.string.screen_recorder)
        tile.updateTile()
    }

    override fun onClick() {
        if (recording) Recorder.stop() else if (isLocked) unlockAndRun(::open) else open()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open() {
        val intent = Intent(this, ScreenStart::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 4, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class RecorderWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = ids.forEach { manager.updateAppWidget(it, views(context)) }

    companion object {
        fun update(context: Context) =
            AppWidgetManager.getInstance(context).updateAppWidget(ComponentName(context, RecorderWidget::class.java), views(context))

        private fun views(context: Context): RemoteViews {
            val state = Recorder.state.value
            val recording = state.phase == Phase.RECORDING
            val views = RemoteViews(context.packageName, R.layout.widget)
            views.setTextViewText(
                R.id.title,
                context.getString(if (recording) R.string.recording else if (state.active) R.string.paused else R.string.app_name),
            )
            views.setViewVisibility(R.id.ready, if (state.active) View.GONE else View.VISIBLE)
            views.setChronometer(R.id.time, SystemClock.elapsedRealtime() - (state.seconds * 1000).toLong(), null, recording)
            views.setViewVisibility(R.id.time, if (state.active) View.VISIBLE else View.GONE)
            views.setImageViewResource(R.id.main, if (recording) R.drawable.ic_pause else R.drawable.ic_mic)
            views.setContentDescription(
                R.id.main,
                context.getString(if (recording) R.string.pause else if (state.active) R.string.resume else R.string.record),
            )
            views.setOnClickPendingIntent(
                R.id.main,
                when {
                    recording -> RecorderService.pending(context, RecorderService.PAUSE)
                    state.active -> RecorderService.pending(context, RecorderService.RESUME)
                    else -> startIntent(context)
                },
            )
            views.setViewVisibility(R.id.stop, if (state.active) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.stop, RecorderService.pending(context, RecorderService.STOP))
            return views
        }
    }
}

/** Android only lets an app start using the microphone from its own screen, so these open it. */
private fun startIntent(context: Context): PendingIntent =
    PendingIntent.getActivity(context, 1, MainActivity.recordIntent(context), PendingIntent.FLAG_IMMUTABLE)
