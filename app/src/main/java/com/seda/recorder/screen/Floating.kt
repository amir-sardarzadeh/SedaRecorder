package com.seda.recorder.screen

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Chronometer
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.seda.recorder.R
import com.seda.recorder.record.CallService
import com.seda.recorder.record.Kind
import com.seda.recorder.record.Phase
import com.seda.recorder.record.Recorder
import com.seda.recorder.record.RecorderState
import kotlin.math.abs

/** A small window on top of other apps, which can be dragged around. */
class Overlay private constructor(private val manager: WindowManager, private val type: Int) {
    private var view: View? = null
    private var place = WindowManager.LayoutParams()

    /** Returns false if Android refuses. */
    fun show(view: View, full: Boolean = false, position: WindowManager.LayoutParams.() -> Unit = {}): Boolean {
        val size = if (full) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        place = WindowManager.LayoutParams(
            size, size, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }.apply(position)
        return try {
            manager.addView(view, place)
            this.view = view
            true
        } catch (e: RuntimeException) {
            Log.w("Overlay", "Android doesn't allow windows over other apps", e)
            false
        }
    }

    /** Lets a finger on [handle] move the whole window. A touch without moving counts as [onTap]. */
    @SuppressLint("ClickableViewAccessibility") // It does call performClick.
    fun draggable(handle: View, onTap: () -> Unit) {
        val slop = ViewConfiguration.get(handle.context).scaledTouchSlop
        var from = Pair(0f, 0f)
        var start = Pair(0, 0)
        var moved = false
        handle.setOnClickListener { onTap() }
        handle.setOnTouchListener { _, event ->
            val x = event.rawX - from.first
            val y = event.rawY - from.second
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    from = event.rawX to event.rawY
                    start = place.x to place.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> if (moved || abs(x) > slop || abs(y) > slop) {
                    moved = true
                    // With the window on the right, x counts from there.
                    val side = if (place.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.RIGHT) -1 else 1
                    view?.let {
                        // No further than the edge, or it would take a while to come back from there.
                        val screen = it.resources.displayMetrics
                        place.x = (start.first + x.toInt() * side).coerceIn(0, maxOf(0, screen.widthPixels - it.width))
                        place.y = (start.second + y.toInt()).coerceIn(0, maxOf(0, screen.heightPixels - it.height))
                        manager.updateViewLayout(it, place)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) handle.performClick()
            }
            true
        }
    }

    /** Puts the window above all others, where it is. */
    fun raise() = view?.let {
        manager.removeViewImmediate(it)
        manager.addView(it, place)
    }

    fun resize(side: Int) {
        place.width = side
        place.height = side
        view?.let { manager.updateViewLayout(it, place) }
    }

    fun close() {
        view?.let(manager::removeView)
        view = null
    }

    companion object {
        fun allowed(context: Context) = CallService.running != null || Settings.canDrawOverlays(context)

        /** Returns the window, and the context its views need, or null without permission. */
        fun open(context: Context): Pair<Overlay, Context>? {
            val service = CallService.running
            val type = if (service != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            if (service == null && !Settings.canDrawOverlays(context)) return null
            val base = service ?: context
            return Overlay(base.getSystemService(WindowManager::class.java), type) to base
        }
    }
}

private const val SHADE = 0xEB10201D.toInt()
private const val EDGE = 0x33D8FFF6
private const val RED = 0xFFFF7A5C.toInt()

private fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

private fun pill(context: Context) = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    background = GradientDrawable().apply { setColor(SHADE); setStroke(context.dp(1), EDGE); cornerRadius = context.dp(26).toFloat() }
    setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2))
}

private fun LinearLayout.button(icon: Int, label: Int, onClick: () -> Unit) = ImageButton(context).also {
    it.setImageResource(icon)
    it.imageTintList = ColorStateList.valueOf(Color.WHITE)
    it.contentDescription = context.getString(label)
    it.background = null
    it.setOnClickListener { onClick() }
    addView(it, context.dp(48), context.dp(48))
}

/** Pause, pen and stop, on top of whatever is on the screen. Folds up into just the time. */
class FloatingButtons private constructor(private val overlay: Overlay, private val context: Context, private val kind: Kind) {
    private val root = pill(context)
    private val time = Chronometer(context).apply {
        setTextColor(Color.WHITE)
        textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        minHeight = context.dp(48)
        gravity = Gravity.CENTER
        setPadding(context.dp(14), 0, context.dp(14), 0)
        contentDescription = context.getString(R.string.recording_controls)
    }
    private val pause: ImageButton
    private val others: List<View>
    private var pen: Pen? = null
    private var phase = Phase.IDLE

    // Not the timer of the view: that one loses track while the view is taken down for the pen.
    private val clock = Handler(Looper.getMainLooper())
    private val fold = Runnable { open(false) }

    init {
        root.addView(time)
        pause = root.button(R.drawable.ic_pause, R.string.pause) {
            if (phase == Phase.PAUSED) Recorder.resume() else Recorder.pause()
            foldLater()
        }
        val marker = root.button(R.drawable.ic_flag, R.string.marker) { Recorder.mark(); foldLater() }
        val draw = if (kind == Kind.SCREEN) root.button(R.drawable.ic_edit, R.string.pen) { togglePen(); foldLater() } else null
        val stop = root.button(R.drawable.ic_stop, R.string.finish) { Recorder.stop() }
        others = listOfNotNull(pause, marker, draw, stop)
        overlay.draggable(time) { open(others[0].visibility == View.GONE) }
        open(true)
    }

    private fun open(on: Boolean) {
        others.forEach { it.visibility = if (on) View.VISIBLE else View.GONE }
        root.alpha = if (on) 1f else 0.6f
        foldLater()
    }

    /** Folds up when nobody has touched it for a while. */
    private fun foldLater() {
        clock.removeCallbacks(fold)
        if (pen == null) clock.postDelayed(fold, 5000)
    }

    fun update(state: RecorderState) {
        if (!state.active) return
        phase = state.phase
        val recording = phase == Phase.RECORDING
        time.base = SystemClock.elapsedRealtime() - (state.seconds * 1000).toLong()
        if (recording) time.start() else time.stop()
        time.setTextColor(if (recording) RED else Color.WHITE)
        pause.setImageResource(if (recording) R.drawable.ic_pause else R.drawable.ic_mic)
        pause.contentDescription = context.getString(if (recording) R.string.pause else R.string.resume)
    }

    /** Draws under the buttons, so that they stay within reach. */
    private fun togglePen() {
        val drawing = pen
        if (drawing != null) {
            drawing.close()
            pen = null
            return
        }
        pen = Pen.show(context) ?: return
        overlay.raise()
    }

    private fun show() = overlay.show(root) {
        gravity = Gravity.TOP or Gravity.RIGHT
        x = context.dp(8)
        y = context.dp(if (kind == Kind.CALL) 48 else 96)
    }

    fun close() {
        clock.removeCallbacks(fold)
        time.stop()
        pen?.close()
        overlay.close()
    }

    companion object {
        fun show(context: Context, kind: Kind): FloatingButtons? {
            val (overlay, base) = Overlay.open(context) ?: return null
            return FloatingButtons(overlay, base, kind).takeIf { it.show() }
        }
    }
}

/** Draws on the screen with a finger. The drawing disappears with it. */
private class Pen(private val overlay: Overlay) {
    fun close() = overlay.close()

    private class Paper(context: Context) : View(context) {
        private val path = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = RED
            style = Paint.Style.STROKE
            strokeWidth = context.dp(5).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) = canvas.drawPath(path, paint)

        @SuppressLint("ClickableViewAccessibility") // There is nothing to click.
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    path.moveTo(event.x, event.y)
                    path.lineTo(event.x, event.y)
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.historySize) path.lineTo(event.getHistoricalX(i), event.getHistoricalY(i))
                    path.lineTo(event.x, event.y)
                }
            }
            invalidate()
            return true
        }
    }

    companion object {
        fun show(context: Context): Pen? {
            val (overlay, base) = Overlay.open(context) ?: return null
            return Pen(overlay).takeIf { overlay.show(Paper(base), full = true) }
        }
    }
}

/** Offers to record when a call begins. */
class CallPrompt private constructor(private val overlay: Overlay) {
    fun close() = overlay.close()

    companion object {
        fun show(context: Context, onRecord: () -> Unit): CallPrompt? {
            val (overlay, base) = Overlay.open(context) ?: return null
            val prompt = CallPrompt(overlay)
            val root = pill(base)
            val text = TextView(base).apply {
                text = base.getString(R.string.record_call) + if (onSpeaker(base)) "" else "\n" + base.getString(R.string.speaker_hint)
                setTextColor(Color.WHITE)
                textSize = 15f
                maxWidth = base.dp(230)
                setPadding(base.dp(4), base.dp(12), base.dp(8), base.dp(12))
            }
            root.button(R.drawable.ic_mic, R.string.record_call, onRecord).imageTintList = ColorStateList.valueOf(RED)
            root.addView(text)
            root.button(R.drawable.ic_close, R.string.close) { prompt.close() }
            overlay.draggable(text, onRecord)
            return prompt.takeIf { overlay.show(root) { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = base.dp(48) } }
        }

        private fun onSpeaker(context: Context): Boolean {
            val audio = context.getSystemService(AudioManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            @Suppress("DEPRECATION")
            return audio.isSpeakerphoneOn
        }
    }
}
