package com.seda.recorder.play

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.seda.recorder.MainActivity
import com.seda.recorder.R
import com.seda.recorder.library.Recording
import com.seda.recorder.sound.EqSettings
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class PlaybackState(
    val recording: Long? = null,
    val playing: Boolean = false,
    val speed: Float = 1f,
    /** Higher or lower, in semitones, without changing the speed. */
    val shift: Int = 0,
    val skipSilence: Boolean = false,
    val repeat: Boolean = false,
    /** The part that repeats, in seconds. */
    val loopStart: Float? = null,
    val loopEnd: Float? = null,
    val eq: EqSettings = EqSettings(),
    val failed: Boolean = false,
    /** Width divided by height, for videos. */
    val shape: Float? = null,
)

/** Plays one recording at a time, also while the screen is off. Only for the main thread. */
@OptIn(UnstableApi::class)
@SuppressLint("StaticFieldLeak") // Holds the application context, which lives as long as this does.
object Playback {
    private lateinit var context: Context
    private val equalizer = EqProcessor()
    private val handler = Handler(Looper.getMainLooper())
    private val current = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = current

    private var created = false
    private val player: ExoPlayer by lazy {
        created = true
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(equalizer)).build()
        }
        val sound = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        ExoPlayer.Builder(context, renderers)
            .setAudioAttributes(sound, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(JUMP * 1000L).setSeekForwardIncrementMs(JUMP * 1000L)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        current.update { it.copy(playing = isPlaying) }
                        watchLoop()
                    }

                    override fun onVideoSizeChanged(size: VideoSize) {
                        if (size.height > 0) current.update { it.copy(shape = size.width * size.pixelWidthHeightRatio / size.height) }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.e("Playback", "Cannot play", error)
                        current.update { it.copy(failed = true, playing = false) }
                    }
                })
            }
    }

    val session: MediaSession by lazy {
        val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        MediaSession.Builder(context, player).setSessionActivity(open).build()
    }

    fun init(context: Context) {
        this.context = context
    }

    // The player tells its place only a few times a second. What it said last, when that was, and what was shown since.
    private var told = -1L
    private var toldAt = 0L
    private var shown = 0f

    /** Where it is now. Between two reports of the player it is calculated, so that a needle glides instead of jumping. */
    val seconds: Float get() {
        if (!created) return 0f
        val place = player.currentPosition
        val now = SystemClock.elapsedRealtime()
        if (place != told || !player.isPlaying) {
            told = place
            toldAt = now
        }
        val exact = (place + min(now - toldAt, 500L) * player.playbackParameters.speed) / 1000f
        // A report that comes a moment late must not move the needle back. A real jump does.
        shown = if (player.isPlaying && exact < shown && exact > shown - 0.15f) shown else exact
        return shown
    }

    /** Loads a recording without starting it. Speed and equalizer stay as they were set last. */
    fun open(recording: Recording) {
        if (current.value.recording == recording.id && !current.value.failed) return
        val item = MediaItem.Builder().setUri(recording.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(recording.name).setArtist(context.getString(R.string.app_name)).build()).build()
        player.setMediaItem(item)
        player.playWhenReady = false
        player.prepare()
        current.update { it.copy(recording = recording.id, loopStart = null, loopEnd = null, failed = false, shape = null) }
    }

    /** Where to show the pictures of a video. */
    fun showOn(view: TextureView) = player.setVideoTextureView(view)

    fun hideFrom(view: TextureView) = player.clearVideoTextureView(view)

    fun toggle() = if (current.value.playing) pause() else play()

    fun play() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(((current.value.loopStart ?: 0f) * 1000).toLong())
        player.play()
    }

    fun pause() {
        if (created) player.pause()
    }

    fun close() {
        if (!created) return
        player.stop()
        player.clearMediaItems()
        current.update { it.copy(recording = null, playing = false) }
    }

    fun seek(seconds: Float) {
        player.seekTo((seconds * 1000).toLong().coerceAtLeast(0))
        told = -1
        shown = 0f
    }

    fun jump(seconds: Float) = seek((this.seconds + seconds).coerceIn(0f, maxOf(0f, player.duration / 1000f)))

    fun setSpeed(speed: Float) = tempo(speed.coerceIn(SLOWEST, FASTEST), current.value.shift)

    fun setShift(semitones: Int) = tempo(current.value.speed, semitones.coerceIn(-12, 12))

    private fun tempo(speed: Float, shift: Int) {
        player.playbackParameters = PlaybackParameters(speed, 2f.pow(shift / 12f))
        current.update { it.copy(speed = speed, shift = shift) }
    }

    fun setSkipSilence(on: Boolean) {
        player.skipSilenceEnabled = on
        current.update { it.copy(skipSilence = on) }
    }

    fun setRepeat(on: Boolean) {
        player.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        current.update { it.copy(repeat = on) }
    }

    fun setEq(eq: EqSettings) {
        equalizer.eq = eq
        current.update { it.copy(eq = eq) }
    }

    /** First press: start here. Second press: end here. Third press: no loop. */
    fun nextLoopPoint() {
        val now = seconds
        current.update {
            when {
                it.loopStart == null -> it.copy(loopStart = now)
                it.loopEnd == null && now > it.loopStart + 0.2f -> it.copy(loopEnd = now)
                else -> it.copy(loopStart = null, loopEnd = null)
            }
        }
        watchLoop()
    }

    /** Repeats what lies between two moments, or nothing. */
    fun setLoop(start: Float?, end: Float?) {
        current.update { it.copy(loopStart = start, loopEnd = end) }
        watchLoop()
    }

    private val loop = object : Runnable {
        override fun run() {
            val state = current.value
            val start = state.loopStart ?: return
            val end = state.loopEnd ?: return
            if (!state.playing) return
            // Also catches a loop that ends exactly where the recording does.
            if (seconds >= end - 0.02f) seek(start)
            handler.postDelayed(this, 20)
        }
    }

    private fun watchLoop() {
        handler.removeCallbacks(loop)
        handler.post(loop)
    }

    const val JUMP = 10
    const val SLOWEST = 0.25f
    const val FASTEST = 4f
}

/** Lets playback go on in the background, with controls in the notification and on the lock screen. */
class PlayerService : MediaSessionService() {
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = Playback.session

    override fun onTaskRemoved(rootIntent: Intent?) {
        Playback.pause()
        stopSelf()
    }
}
