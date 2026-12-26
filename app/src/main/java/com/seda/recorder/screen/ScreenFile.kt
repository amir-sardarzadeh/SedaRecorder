package com.seda.recorder.screen

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import com.seda.recorder.ScreenOptions
import com.seda.recorder.ScreenShape
import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.FileType
import com.seda.recorder.files.Mp4Writer
import com.seda.recorder.files.RecordingFile
import com.seda.recorder.files.VideoFile
import java.io.Closeable
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

/** The user's permission to record the screen. Android hands out a new one for every recording. */
object Screen {
    @Volatile
    var permit: MediaProjection? = null

    /** The sound in every screen recording. */
    val SOUND = FileFormat(FileType.M4A, 48000, true, kbps = 192)

    /** The screen as the phone is held now. */
    fun size(context: Context): Point {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return Point(bounds.width(), bounds.height())
        }
        @Suppress("DEPRECATION")
        return Point().also { context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it) }
    }
}

/** How a screen recording is made. */
data class VideoSetup(val width: Int, val height: Int, val fps: Int) {
    /** Generous, because text on a screen shows every flaw. */
    val bitRate get() = (width.toLong() * height * 30 * 0.12 * if (fps > 30) 1.5 else 1.0).toInt()
    val label get() = "${min(width, height)}p · $fps fps"

    companion object {
        /** [screen] made smaller until its short side is [quality], with sides that [step] divides. */
        fun of(screen: Point, options: ScreenOptions, quality: Int = options.quality, step: Int = 2): VideoSetup {
            val short = minOf(screen.x, screen.y)
            val long = maxOf(screen.x, screen.y)
            val scale = if (quality == 0) 1f else min(1f, quality.toFloat() / short)
            fun side(pixels: Int) = (pixels * scale / step).roundToInt() * step
            val upright = when (options.shape) {
                ScreenShape.NOW -> screen.y >= screen.x
                ScreenShape.UPRIGHT -> true
                ScreenShape.SIDEWAYS -> false
            }
            return if (upright) VideoSetup(side(short), side(long), options.fps) else VideoSetup(side(long), side(short), options.fps)
        }
    }
}

/** A screen recording being written. */
class ScreenFile private constructor(private val video: VideoFile, private val pictures: ScreenPictures) : RecordingFile by video {
    val setup get() = pictures.setup
    private var frames = 0L

    override fun write(samples: FloatArray, frames: Int) {
        video.write(samples, frames)
        this.frames += frames
        pictures.write(video.mp4, this.frames * 1_000_000 / Screen.SOUND.sampleRate)
    }

    override fun pause() = pictures.pause()

    override fun finish(name: String): Long {
        pictures.finish(video.mp4)
        pictures.close()
        return video.finish(name)
    }

    override fun rescue(): Long? {
        pictures.close()
        return video.rescue()
    }

    override fun discard() {
        pictures.close()
        video.discard()
    }

    override fun close() {
        pictures.close()
        video.close()
    }

    companion object {
        fun create(context: Context, name: String, options: ScreenOptions): ScreenFile {
            val permit = Screen.permit ?: throw IOException("No permission to record the screen")
            val pictures = ScreenPictures(context, permit, options)
            try {
                return ScreenFile(VideoFile.create(context, name, Screen.SOUND), pictures)
            } catch (e: Exception) {
                pictures.close()
                throw e
            }
        }
    }
}

/**
 * Has the phone's video encoder record the screen. Sound and pictures come with different clocks, and
 * only the sound knows about pauses. So every picture gets its time from how far the sound is.
 */
class ScreenPictures(context: Context, permit: MediaProjection, options: ScreenOptions) : Closeable {
    val setup: VideoSetup
    private val codec: MediaCodec
    private val surface: Surface
    private val display: VirtualDisplay
    private val info = MediaCodec.BufferInfo()
    private var bytes = ByteArray(1 shl 16)
    private var paused = false
    private var ended = false

    /** The phone's clock when the sound was at zero, in microseconds. */
    private var zero = Long.MIN_VALUE
    private var late = 0
    private var last = -1L

    /** When it was paused. The encoder repeats the last picture for a while, but no time passes in the video. */
    private var held = Long.MAX_VALUE

    init {
        val screen = Screen.size(context)
        var found: Pair<VideoSetup, MediaCodec>? = null
        // Not every phone manages every size. Something smaller is better than nothing.
        for (quality in listOf(options.quality, 1080, 720, 480).distinct().dropWhile { it != options.quality }) {
            if (options.quality in 1 until quality) continue
            for (profile in listOf(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, null)) found = found ?: open(screen, options, quality, profile)
        }
        val (setup, codec) = found ?: throw IOException("This phone can't record video")
        this.setup = setup
        this.codec = codec
        try {
            surface = codec.createInputSurface()
            codec.start()
            display = permit.createVirtualDisplay(
                "Seda", setup.width, setup.height, context.resources.configuration.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null,
            ) ?: throw IOException("Android refused to share the screen")
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    private fun open(screen: Point, options: ScreenOptions, quality: Int, profile: Int?): Pair<VideoSetup, MediaCodec>? {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val abilities = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities!!
            val setup = VideoSetup.of(screen, options, quality, maxOf(2, abilities.widthAlignment, abilities.heightAlignment))
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, setup.width, setup.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, min(setup.bitRate, abilities.bitrateRange.upper))
                setInteger(MediaFormat.KEY_FRAME_RATE, setup.fps)
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, setup.fps.toFloat())
                // A whole picture every second. A video can be cut there without loss.
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                // A screen where nothing moves gives no pictures, which some players don't like.
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                if (profile != null) setInteger(MediaFormat.KEY_PROFILE, profile)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return setup to codec
        } catch (e: IllegalStateException) {
            Log.w("ScreenPictures", "Not possible: $quality, profile $profile", e)
        } catch (e: IllegalArgumentException) {
            Log.w("ScreenPictures", "Not possible: $quality, profile $profile", e)
        }
        codec.release()
        return null
    }

    /** Called with every bit of sound. [soundUs] is how long the recording is now. */
    fun write(mp4: Mp4Writer, soundUs: Long) {
        val measured = System.nanoTime() / 1000 - soundUs
        if (paused) {
            paused = false
            held = Long.MAX_VALUE
            zero = Long.MIN_VALUE
            display.surface = surface
        }
        // Sound can arrive late, but never early, so the earliest is the truth. It may still drift
        // slowly, and if it stays late, sound is really missing.
        late = if (measured > zero + 100_000) late + 1 else 0
        zero = if (zero == Long.MIN_VALUE || measured < zero || late > 150) measured else zero + (measured - zero) / 500
        drain(mp4)
    }

    /** The screen isn't recorded until the next [write]. */
    fun pause() {
        paused = true
        held = System.nanoTime() / 1000
        display.surface = null
    }

    fun finish(mp4: Mp4Writer) {
        display.surface = null
        codec.signalEndOfInputStream()
        val end = System.nanoTime() + 2_000_000_000
        while (!ended && System.nanoTime() < end) drain(mp4, 20_000)
    }

    private fun drain(mp4: Mp4Writer, waitUs: Long = 0) {
        while (!ended) {
            val index = codec.dequeueOutputBuffer(info, waitUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                mp4.startVideo(setup.width, setup.height, unit(format, "csd-0"), unit(format, "csd-1"))
                continue
            }
            if (index < 0) return
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                if (bytes.size < info.size) bytes = ByteArray(info.size * 2)
                val buffer = codec.getOutputBuffer(index)!!
                buffer.position(info.offset)
                buffer.get(bytes, 0, info.size)
                // Pictures from around a pause can be out of place by a moment. They must still follow each other.
                last = maxOf(last + 1000, min(info.presentationTimeUs, held) - zero + SOUND_LATENCY_US)
                mp4.picture(bytes, info.size, last, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
        }
    }

    /** One of the two descriptions the encoder gives, without its start code. */
    private fun unit(format: MediaFormat, name: String): ByteArray {
        val buffer = format.getByteBuffer(name)?.duplicate() ?: throw IOException("No $name")
        val all = ByteArray(buffer.remaining()).also { buffer.get(it) }
        return all.copyOfRange(all.indexOfFirst { it.toInt() == 1 } + 1, all.size)
    }

    override fun close() {
        display.release()
        codec.release()
        surface.release()
    }

    private companion object {
        /** From a sound in the phone until it is in the file, plus the delay of AAC. */
        const val SOUND_LATENCY_US = 60_000L + VideoFile.SOUND_DELAY * 1_000_000L / 48_000
    }
}
