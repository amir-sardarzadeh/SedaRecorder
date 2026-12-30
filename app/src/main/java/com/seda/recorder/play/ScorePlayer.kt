package com.seda.recorder.play

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.seda.recorder.score.Part
import com.seda.recorder.score.Score
import com.seda.recorder.sound.Notes
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** How the notes of a sheet can be played. */
data class ScoreSound(
    val speed: Float = 1f,
    /** Which hands are heard. Practising one hand, the phone can play the other. */
    val right: Boolean = true,
    val left: Boolean = true,
    val voice: Boolean = true,
    val click: Boolean = false,
    val plucked: Boolean = false,
)

/** Plays the written notes with strings that are calculated, so that also korons sound right. */
class ScorePlayer(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    // Another app that begins to play stops this, as it does with recordings.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(MUSIC)
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }.build()
    var playing by mutableStateOf(false)
        private set
    private var engine: Engine? = null
    private var resting = 0f

    /** Where it is in the piece, in seconds of the recording. */
    val seconds: Float get() = engine?.seconds ?: resting

    fun play(score: Score, from: Float, sound: ScoreSound) {
        engine?.stop()
        audio.requestAudioFocus(focus)
        playing = true
        engine = Engine(score, from, sound) { done -> if (engine === done) { resting = 0f; engine = null; playing = false; audio.abandonAudioFocusRequest(focus) } }
    }

    fun pause() {
        if (engine == null) return
        resting = seconds
        engine?.stop()
        engine = null
        audio.abandonAudioFocusRequest(focus)
        playing = false
    }

    fun seek(to: Float) { resting = to }

    private class Strike(val frame: Long, val pitch: Float, val gain: Float, val end: Long, val sung: Boolean)

    private class Sounding(val strike: Strike, val sound: FloatArray?) {
        var at = 0
        var fade = 1f
        var phase = 0.0
    }

    private class Engine(score: Score, private val from: Float, private val sound: ScoreSound, private val onEnd: (Engine) -> Unit) {
        @Volatile private var stopped = false
        private val track = AudioTrack.Builder()
            .setAudioAttributes(MUSIC)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(RATE / 6 * 4).setTransferMode(AudioTrack.MODE_STREAM).setSessionId(AudioManager.AUDIO_SESSION_ID_GENERATE).build()
        @Volatile private var begun = false

        val seconds: Float get() = from + if (begun) (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) / RATE.toFloat() * sound.speed else 0f

        private val strikes: List<Strike>
        private val clicks: List<Pair<Long, Boolean>>
        private val end: Long

        init {
            if (STRINGS.size > 130) STRINGS.clear()
            fun frame(seconds: Float) = ((seconds - from) / sound.speed * RATE).toLong()
            strikes = score.notes.mapIndexedNotNull { id, note ->
                val heard = if (note.part == Part.VOICE) sound.voice else if (score.hands[id] == 1) sound.left else sound.right
                // A note that already sounds where the playing begins isn't struck again.
                if (!heard || note.start < from - 0.03f) null
                else Strike(frame(note.start), note.pitch, 0.25f + 0.75f * note.force.pow(1.3f), frame(note.end), note.part == Part.VOICE)
            }.sortedBy { it.frame }
            val last = score.timing.notes.maxOfOrNull { it.end } ?: 0
            val meter = score.meter
            clicks = if (!sound.click || score.free) emptyList() else (0..last step meter.beatTicks)
                .map { frame(score.timing.clock.seconds(it.toFloat())) to (it % meter.barTicks == 0) }.filter { it.first >= 0 }
            end = (strikes.maxOfOrNull { it.end } ?: 0) + RATE / 2
            thread(name = "score", priority = Thread.MAX_PRIORITY) { run() }
        }

        fun stop() { stopped = true }

        private fun run() {
            val block = FloatArray(BLOCK)
            val sounding = mutableListOf<Sounding>()
            var next = 0
            var beat = 0
            var now = 0L
            // The first strings are made before the music begins, the others while it plays.
            strikes.takeWhile { it.frame < 2 * RATE }.filter { !it.sung }.map { it.pitch }.distinct().forEach { string(it) }
            val ahead = thread(name = "strings") { for (strike in strikes) { if (stopped) return@thread; if (!strike.sung) string(strike.pitch) } }
            try {
                track.play()
                begun = true
                while (!stopped && now < end) {
                    block.fill(0f)
                    while (next < strikes.size && strikes[next].frame < now + BLOCK) {
                        val strike = strikes[next++]
                        sounding += Sounding(strike, if (strike.sung) null else string(strike.pitch))
                    }
                    val all = sounding.iterator()
                    while (all.hasNext()) if (!mix(all.next(), block, now)) all.remove()
                    while (beat < clicks.size && clicks[beat].first < now) beat++
                    var b = beat
                    while (b < clicks.size && clicks[b].first < now + BLOCK) click(block, (clicks[b].first - now).toInt(), clicks[b++].second)
                    // Many notes at once get softer instead of harsh.
                    for (i in block.indices) { val x = block[i]; block[i] = x / sqrt(1 + x * x) }
                    if (track.write(block, 0, BLOCK, AudioTrack.WRITE_BLOCKING) < 0) break
                    now += BLOCK
                }
            } finally {
                val finished = !stopped
                stopped = true
                ahead.join()
                track.pause()
                track.flush()
                track.release()
                if (finished) android.os.Handler(android.os.Looper.getMainLooper()).post { onEnd(this) }
            }
        }

        private fun mix(note: Sounding, block: FloatArray, now: Long): Boolean {
            val strike = note.strike
            val start = (strike.frame + note.at - now).toInt().coerceAtLeast(0)
            val release = if (strike.sung) 0.9985f else 0.9994f
            if (note.sound != null) {
                for (i in start until BLOCK) {
                    if (note.at >= note.sound.size || note.fade < 0.001f) return false
                    if (now + i > strike.end) note.fade *= release
                    block[i] += note.sound[note.at++] * strike.gain * note.fade * 0.24f
                }
            } else {
                val step = 2 * PI * Notes.frequency(strike.pitch) / RATE
                for (i in start until BLOCK) {
                    if (note.fade < 0.001f) return false
                    if (now + i > strike.end) note.fade *= release
                    val seconds = note.at / RATE.toFloat()
                    val shake = 1 + 0.006 * sin(2 * PI * 5.4 * seconds) * min(1f, seconds * 2)
                    note.phase += step * shake
                    val p = note.phase
                    block[i] += ((sin(p) + 0.35 * sin(2 * p) + 0.16 * sin(3 * p) + 0.06 * sin(4 * p)) * min(1f, seconds / 0.04f) * strike.gain * note.fade * 0.14).toFloat()
                    note.at++
                }
            }
            return true
        }

        private fun click(block: FloatArray, at: Int, first: Boolean) {
            val step = 2 * PI * (if (first) 1760 else 1175) / RATE
            // Longer than a block it is cut off, which a click can take.
            for (i in at until min(BLOCK, at + RATE / 40)) { val k = i - at; block[i] += (sin(step * k) * exp(-k / (RATE * 0.006)) * 0.5).toFloat() }
        }

        private fun string(pitch: Float): FloatArray {
            val key = (pitch * 2).roundToInt() * 2 + if (sound.plucked) 1 else 0
            return STRINGS.getOrPut(key) { strike(Notes.frequency(pitch).toDouble(), sound.plucked) }
        }
    }

    private companion object {
        val MUSIC: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        const val RATE = 32000
        const val BLOCK = 320
        val STRINGS = ConcurrentHashMap<Int, FloatArray>()

        /** The sound of a string that is struck by a hammer, or plucked. Every overtone dies away in its own time. */
        fun strike(frequency: Double, plucked: Boolean): FloatArray {
            val length = (if (plucked) 1.6 else 3.2) * (220 / frequency).pow(0.25).coerceIn(0.6, 1.5)
            val out = FloatArray((length * RATE).toInt())
            val stiff = 0.00012 * (frequency / 220).pow(1.3)
            var sum = 0.0
            for (h in 1..24) {
                val f = h * frequency * sqrt(1 + stiff * h * h)
                if (f > RATE * 0.42) break
                // Where the hammer hits decides which overtones are missing.
                val place = kotlin.math.abs(sin(PI * h * if (plucked) 0.19 else 0.125))
                val level = (if (plucked) h.toDouble().pow(-0.75) else h.toDouble().pow(-0.9) * exp(-f / 3800)) * place
                sum += level
                val slow = (if (plucked) 2.6 else 1.1) + f * (if (plucked) 0.0022 else 0.0011)
                for ((share, decay, off) in listOf(Triple(0.72, slow * 2.6, 0.0), Triple(0.28, slow * 0.7, 0.35))) {
                    val turn = 2 * PI * (f + off) / RATE
                    val r = exp(-decay / RATE)
                    val a = 2 * cos(turn) * r
                    val b = r * r
                    var y1 = 0.0
                    var y2 = -sin(turn) / r
                    // Nobody hears the rest of it.
                    for (i in 0 until min(out.size, (9 / decay * RATE).toInt())) {
                        val y = a * y1 - b * y2
                        out[i] += (y * level * share).toFloat()
                        y2 = y1
                        y1 = y
                    }
                }
            }
            // The ear hears high notes better than low ones.
            val gain = (1.7 / sum * (262 / frequency).pow(0.2)).toFloat()
            val soft = RATE / 400
            for (i in out.indices) out[i] *= gain * min(1f, (i + 1f) / soft) * min(1f, (out.size - i) / (RATE * 0.1f))
            return out
        }
    }
}
