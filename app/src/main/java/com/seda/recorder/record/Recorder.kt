package com.seda.recorder.record

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.seda.recorder.MicMode
import com.seda.recorder.Options
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.FileType
import com.seda.recorder.files.Shelf
import com.seda.recorder.files.SoundFile
import com.seda.recorder.files.VideoFile
import com.seda.recorder.library.Details
import com.seda.recorder.library.SoundMaps
import com.seda.recorder.screen.Screen
import com.seda.recorder.screen.ScreenFile
import com.seda.recorder.sound.Limiter
import com.seda.recorder.sound.SilenceSkipper
import com.seda.recorder.sound.SoundAnalyzer
import com.seda.recorder.sound.SoundChain
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class Phase { IDLE, RECORDING, PAUSED, SAVING }

/** What is being recorded. [CALL] is the microphone during a call, which only works with [CallService]. */
enum class Kind { SOUND, CALL, SCREEN }

/** Why a recording paused without the user asking. It goes on by itself when the reason is gone. */
enum class Interruption { CALL, OTHER_APP }

enum class RecorderProblem(val text: Int) {
    NO_MICROPHONE(R.string.problem_microphone), NO_SPACE(R.string.problem_space), CANNOT_START(R.string.problem_start), NOT_FINISHED(R.string.problem_unfinished)
}

data class RecorderState(
    val phase: Phase = Phase.IDLE,
    val kind: Kind = Kind.SOUND,
    val interruption: Interruption? = null,
    /** Waiting for sound, because long silence is left out. */
    val skipping: Boolean = false,
    val seconds: Float = 0f,
    val bytes: Long = 0,
    val freeBytes: Long = Long.MAX_VALUE,
    val markers: List<Float> = emptyList(),
    val format: FileFormat? = null,
    /** File type and quality in words, and how fast the file grows. */
    val description: String = "",
    val megabytesPerMinute: Float = 0f,
    val microphone: String? = null,
    val monoOnly: Boolean = false,
    val problem: RecorderProblem? = null,
    /** The last recording that was saved, until the next one starts. */
    val saved: Long? = null,
) {
    val active get() = phase == Phase.RECORDING || phase == Phase.PAUSED
}

/**
 * Owns the microphone. Everything happens on one thread that reads 20 ms of sound at a time and in
 * between does what it is asked to, so pausing and resuming can never collide with writing.
 */
@SuppressLint("StaticFieldLeak") // Holds the application context, which lives as long as this does.
object Recorder {
    private lateinit var context: Context
    private val requests = LinkedBlockingQueue<() -> Unit>()
    private val current = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = current
    val live = LiveSound()

    /** Gets the finished sound of a recording as it is made, for the live transcript. */
    @Volatile
    var listener: ((samples: FloatArray, frames: Int, rate: Int, channels: Int) -> Unit)? = null

    // Only used on the recorder's own thread:
    private var watchers = 0
    private var mic: Microphone? = null
    private var session: Session? = null
    private var phase = Phase.IDLE
    private var interruption: Interruption? = null
    private var inCall = false

    /** The user went on recording although there is a call. */
    private var throughCall = false
    private var chain: SoundChain? = null
    private var limiter: Limiter? = null
    private var idle: SoundAnalyzer? = null
    private var monitor: Monitor? = null
    private var block = FloatArray(0)

    fun init(context: Context) {
        this.context = context
        Thread(::run, "Recorder").start()
    }

    /** Screens that show the live sound keep the microphone on, also when nothing is recorded. */
    fun watch(on: Boolean) = ask { watchers += if (on) 1 else -1 }

    fun start(kind: Kind = Kind.SOUND) = ask {
        if (session != null) return@ask
        try {
            session = Session(context, kind, options)
            phase = Phase.RECORDING
            interruption = null
            throughCall = false
            inCall = kind == Kind.CALL
            current.value = RecorderState(microphone = current.value.microphone)
            publish()
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start a recording", e)
            current.update { it.copy(problem = RecorderProblem.CANNOT_START) }
        }
    }

    fun pause(reason: Interruption? = null) = ask {
        if (phase != Phase.RECORDING) return@ask
        phase = Phase.PAUSED
        interruption = reason
        session?.pause()
        publish()
    }

    fun resume() = ask {
        if (phase != Phase.PAUSED) return@ask
        phase = Phase.RECORDING
        interruption = null
        throughCall = inCall && CallService.running != null
        publish()
    }

    fun mark() = ask {
        session?.mark()
        publish()
    }

    fun stop() = ask { finish(null) }

    fun discard() = ask {
        session?.discard()
        end(null, null)
    }

    fun dismissProblem() = current.update { it.copy(problem = null) }

    fun dismissSaved() = current.update { it.copy(saved = null) }

    /** Called twice a second while recording: makes way for calls, and comes back afterwards. */
    fun checkInterruption(inCall: Boolean) = ask {
        this.inCall = inCall
        if (!inCall) throughCall = false
        val silenced = mic?.silenced == true
        when {
            session?.kind == Kind.CALL -> if (!inCall) finish(null)
            // The picture goes on, whatever happens to the microphone.
            session?.kind == Kind.SCREEN || throughCall -> Unit
            phase == Phase.RECORDING && inCall -> pause(Interruption.CALL)
            phase == Phase.RECORDING && silenced -> pause(Interruption.OTHER_APP)
            interruption == Interruption.CALL && !inCall -> if (options.resumeAfterCall) resume() else interruption = null
            interruption == Interruption.OTHER_APP && !silenced && mic != null && !inCall -> resume()
        }
    }

    /** Saves recordings that were cut off when the app was killed or the phone was full. Returns the id of the last one. */
    @Synchronized
    fun recover(): Long? {
        var last: Long? = null
        for (note in context.filesDir.listFiles { file -> file.name.startsWith(NOTE) }.orEmpty()) {
            try {
                val json = JSONObject(note.readText())
                val uri = json.getString("uri")
                if (uri in unfinished) continue
                // How much was saved isn't known exactly, so Android's own measurement is used.
                val found = uri.toUri()
                (if (Shelf.of(found) == Shelf.VIDEO) VideoFile.recover(context, found) else SoundFile.recover(context, found))?.let { id ->
                    last = id
                    saveDetails(id, json.put("seconds", 0))
                }
                note.delete()
            } catch (e: FileNotFoundException) {
                note.delete()
            } catch (e: JSONException) {
                note.delete()
            } catch (e: Exception) {
                // Probably still no space. There will be another chance.
                Log.e(TAG, "Cannot recover a recording", e)
            }
        }
        return last
    }

    private val options: Options get() = context.app.options.options.value

    private fun ask(request: () -> Unit) {
        requests.put(request)
    }

    private fun needsMic() = (session != null && (phase == Phase.RECORDING || interruption == Interruption.OTHER_APP)) ||
        (watchers > 0 && session?.kind != Kind.SCREEN && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        while (true) {
            if (!needsMic()) {
                closeMic()
                requests.take()()
                continue
            }
            requests.poll()?.let {
                it()
                continue
            }
            val mic = openMic()
            if (mic == null) {
                current.update { it.copy(problem = RecorderProblem.NO_MICROPHONE) }
                requests.poll(1, TimeUnit.SECONDS)?.invoke()
                continue
            }
            val frames = mic.read(block)
            if (frames > 0) process(mic, frames) else closeMic()
        }
    }

    private fun openMic(): Microphone? {
        val o = options
        val session = session
        val format = session?.format ?: o.format
        // During a call, Android lets an accessibility service listen, but only to this kind of source.
        val calling = session != null && inCall && CallService.running != null
        val setup = MicSetup(
            format.sampleRate, format.channels, if (calling) MicMode.SPEECH else o.mic, if (calling) "" else o.device,
            session?.input,
        )
        mic?.let { if (it.setup == setup) return it }
        closeMic()
        val opened = Mic.open(context, setup) ?: return null
        mic = opened
        block = FloatArray(Mic.blockFrames(setup) * 2)
        // A phone without a second microphone still gives two (equal) channels, so the file stays as chosen.
        chain = SoundChain(setup.sampleRate, setup.channels)
        limiter = Limiter(setup.sampleRate, setup.channels)
        idle = analyzer(setup.sampleRate, setup.channels) { false }
        current.update { it.copy(problem = if (it.problem == RecorderProblem.NO_MICROPHONE) null else it.problem) }
        return opened
    }

    private fun analyzer(rate: Int, channels: Int, onColumn: (ByteArray) -> Boolean): SoundAnalyzer {
        lateinit var analyzer: SoundAnalyzer
        analyzer = SoundAnalyzer(rate, channels) { live.add(it, analyzer, onColumn(it)) }
        return analyzer
    }

    private fun closeMic() {
        monitor?.close()
        monitor = null
        mic?.close() ?: return
        mic = null
        live.clear()
    }

    private fun process(mic: Microphone, frames: Int) {
        val channels = mic.setup.channels
        if (mic.channels < channels) for (i in frames - 1 downTo 0) {
            block[i * 2 + 1] = block[i]
            block[i * 2] = block[i]
        }
        val o = options
        val chain = chain!!
        // In a call, the other voice is much quieter than the user's own.
        chain.set(if (session?.kind == Kind.CALL) o.sound.copy(autoLevel = true) else o.sound)
        chain.process(block, frames)

        if (o.monitor && Monitor.possible(context)) {
            val monitor = monitor ?: Monitor(mic.setup.sampleRate, channels).also { monitor = it }
            monitor.play(block, frames)
        } else {
            monitor?.close()
            monitor = null
        }

        if (mic.addPhoneSound(block, frames, o.screen.phoneVolume) && session?.input?.microphone == true) limiter!!.process(block, frames)

        val session = session
        if (session == null || phase != Phase.RECORDING) {
            idle!!.accept(block, frames)
            if (session == null && current.value.microphone != mic.name) {
                current.update { it.copy(microphone = mic.name, monoOnly = mic.channels < channels) }
            }
            return
        }
        try {
            session.accept(block, frames)
        } catch (e: IOException) {
            Log.e(TAG, "Cannot write", e)
            finish(RecorderProblem.NO_SPACE, broken = true)
            return
        }
        if (session.skipping) idle!!.accept(block, frames)
        if (session.isDue()) {
            publish()
            val limit = o.stopAfterMinutes
            if (limit > 0 && session.seconds >= limit * 60) finish(null)
            else if (current.value.freeBytes < SMALLEST_FREE) finish(RecorderProblem.NO_SPACE)
        }
    }

    private fun publish() {
        val session = session ?: return
        current.update {
            it.copy(
                phase = phase, kind = session.kind, description = session.description, megabytesPerMinute = session.megabytesPerMinute,
                interruption = interruption, skipping = session.skipping && phase == Phase.RECORDING,
                seconds = session.seconds, bytes = session.bytes, freeBytes = session.free, markers = session.markers.toList(),
                format = session.format, microphone = mic?.name ?: it.microphone, monoOnly = mic?.let { m -> m.channels < m.setup.channels } ?: it.monoOnly,
            )
        }
    }

    private fun finish(problem: RecorderProblem?, broken: Boolean = false) {
        val session = session ?: return
        current.update { it.copy(phase = Phase.SAVING) }
        try {
            end(session.finish(broken), problem)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot save", e)
            end(null, RecorderProblem.NOT_FINISHED)
        }
    }

    private fun end(saved: Long?, problem: RecorderProblem?) {
        session?.let { unfinished -= it.uri }
        session = null
        phase = Phase.IDLE
        interruption = null
        current.value = RecorderState(microphone = current.value.microphone, monoOnly = current.value.monoOnly, problem = problem, saved = saved)
        context.app.library.refresh()
    }

    private fun saveDetails(id: Long, json: JSONObject) {
        val markers = json.getJSONArray("markers")
        context.app.library.details.save(
            id,
            Details(
                seconds = json.getDouble("seconds").toFloat(),
                markers = List(markers.length()) { markers.getDouble(it).toFloat() },
                quality = json.getString("quality"),
                call = json.optBoolean("call"),
            ),
        )
    }

    /** One recording, from start to stop. */
    private class Session(private val context: Context, val kind: Kind, options: Options) {
        val format = if (kind == Kind.SCREEN) Screen.SOUND else options.format
        val input = if (kind == Kind.SCREEN) options.screen.input else null
        private val name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")).let {
            when (kind) {
                Kind.SOUND -> it
                Kind.CALL -> context.getString(R.string.call_name, it)
                Kind.SCREEN -> context.getString(R.string.screen_name, it)
            }
        }
        private val file = if (kind == Kind.SCREEN) ScreenFile.create(context, name, options.screen) else SoundFile.create(context, name, format)
        private val video = (file as? ScreenFile)?.setup
        private val quality = video?.label ?: quality(format)
        val description = if (video != null) "MP4 · $quality" else "${format.type.label} · $quality"
        val megabytesPerMinute = format.megabytesPerMinute + (video?.let { it.bitRate / 8f * 60 / 1e6f } ?: 0f)
        val uri = file.uri.toString()
        private val note = File(context.filesDir, "$NOTE${file.uri.lastPathSegment}.json")
        private val reserve = File(context.filesDir, "reserve")

        /** The picture of the sound, or null if it couldn't be written. It is then made again later. */
        private var map: OutputStream? = try {
            SoundMaps.writer(File(context.filesDir, LIVE_MAP), format.channels)
        } catch (e: IOException) {
            null
        }
        private val analyzer = analyzer(format.sampleRate, format.channels) { column ->
            drawing { it.write(column) }
            true
        }
        private val skipper = if (options.skipSilence && video == null) SilenceSkipper(format.sampleRate, format.channels, options.silenceDb, 1.5f) else null
        private val last = FloatArray(format.channels)
        private var joining = false
        private var frames = 0L
        private var saved = 0L
        private var reported = 0L

        val markers = mutableListOf<Float>()
        val seconds get() = frames.toFloat() / format.sampleRate
        val bytes get() = file.bytes
        val skipping get() = skipper?.skipping == true
        var free = freeSpace()
            private set

        init {
            unfinished += uri
            remember()
            // A little space is kept back, so that a recording can still be finished when the phone is full.
            if (reserve.length() < RESERVE && free > SMALLEST_FREE * 5) reserve.writeBytes(ByteArray(RESERVE))
        }

        /** M4A is put together at the end, which for a moment takes twice the space. */
        private fun freeSpace() = if (format.type == FileType.M4A && video == null) (freeBytes() - file.bytes) / 2 else freeBytes()

        private fun drawing(step: (OutputStream) -> Unit) {
            try {
                map?.let(step)
            } catch (e: IOException) {
                Log.w(TAG, "Cannot write the picture of the sound", e)
                map = null
            }
        }

        fun accept(samples: FloatArray, count: Int) {
            if (skipper != null) skipper.accept(samples, count, ::write) else write(samples, count)
        }

        private fun write(samples: FloatArray, count: Int) {
            if (joining) join(samples, count)
            file.write(samples, count)
            analyzer.accept(samples, count)
            try {
                listener?.invoke(samples, count, format.sampleRate, format.channels)
            } catch (e: RuntimeException) {
                // The recording matters more than its live transcript.
                Log.e(TAG, "The live transcript failed", e)
                listener = null
            }
            frames += count
            for (c in last.indices) last[c] = samples[(count - 1) * last.size + c]
            if (frames - saved >= format.sampleRate * 5L) {
                saved = frames
                file.checkpoint()
                drawing { it.flush() }
                free = freeSpace()
                remember()
            }
        }

        fun pause() {
            joining = true
            file.pause()
            file.checkpoint()
            remember()
        }

        /** Bends the first 10 ms after a pause so that they continue where the sound stopped, without a click. */
        private fun join(samples: FloatArray, count: Int) {
            joining = false
            val length = minOf(count, format.sampleRate / 100)
            for (c in last.indices) {
                val jump = last[c] - samples[c]
                for (i in 0 until length) samples[i * last.size + c] += jump * (1 + cos(PI.toFloat() * i / length)) / 2
            }
        }

        fun mark() {
            if (markers.lastOrNull()?.let { seconds - it < 0.3f } == true) return
            markers += seconds
            remember()
        }

        /** True ten times a second. */
        fun isDue(): Boolean {
            if (frames - reported < format.sampleRate / 10) return false
            reported = frames
            return true
        }

        /** Returns the id of the saved recording. If this fails, [recover] still has the notes to try again. */
        fun finish(broken: Boolean): Long {
            if (broken || freeBytes() < SMALLEST_FREE) reserve.delete()
            drawing { it.close() }
            val id = try {
                if (broken) file.rescue() else file.finish(name)
            } catch (e: Exception) {
                if (broken) throw e
                Log.e(TAG, "Cannot finish normally", e)
                file.rescue()
            } ?: throw IOException("Nothing was recorded")
            try {
                saveDetails(id, json())
            } catch (e: IOException) {
                Log.e(TAG, "Cannot save the markers", e)
            }
            if (map != null) File(context.filesDir, LIVE_MAP).renameTo(context.app.maps.file(id))
            note.delete()
            return id
        }

        fun discard() {
            drawing { it.close() }
            file.discard()
            note.delete()
        }

        /** Notes down what [recover] needs, without ever leaving half a note. */
        private fun remember() {
            val next = File(context.filesDir, "next.json")
            try {
                next.writeText(json().toString())
                next.renameTo(note)
            } catch (e: IOException) {
                Log.w(TAG, "Cannot write notes", e)
            }
        }

        private fun json() = JSONObject().put("uri", uri).put("seconds", seconds.toDouble())
            .put("markers", JSONArray(markers.map { it.toDouble() })).put("quality", quality).put("call", kind == Kind.CALL)
    }

    fun quality(format: FileFormat): String {
        val rate = "%.1f kHz".format(java.util.Locale.ROOT, format.sampleRate / 1000f).replace(".0 ", " ")
        val depth = if (format.type.lossless) "${format.bits} bit" else "${format.kbps} kbps"
        return "$rate · $depth"
    }

    private fun freeBytes(): Long = try {
        @Suppress("DEPRECATION")
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    } catch (e: IllegalArgumentException) {
        Long.MAX_VALUE
    }

    private const val TAG = "Recorder"
    private const val LIVE_MAP = "live.map"
    private const val NOTE = "unsaved-"
    private const val RESERVE = 4_000_000
    private const val SMALLEST_FREE = 40_000_000L

    /** What is being recorded now. */
    private val unfinished: MutableSet<String> = ConcurrentHashMap.newKeySet()
}
