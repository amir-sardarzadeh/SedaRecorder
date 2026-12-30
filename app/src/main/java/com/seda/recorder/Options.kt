package com.seda.recorder

import android.content.Context
import android.media.MediaRecorder.AudioSource
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.seda.recorder.files.FileFormat
import com.seda.recorder.files.FileType
import com.seda.recorder.sound.EqBand
import com.seda.recorder.sound.EqMode
import com.seda.recorder.sound.EqSettings
import com.seda.recorder.sound.Equalizer
import com.seda.recorder.sound.FilterType
import com.seda.recorder.sound.NoteNames
import com.seda.recorder.sound.NoteStyle
import com.seda.recorder.sound.SoundSettings
import com.seda.recorder.speech.Engine
import com.seda.recorder.speech.Language
import com.seda.recorder.tuner.Dastgah
import com.seda.recorder.tuner.PitchSensitivity
import com.seda.recorder.tuner.ReferenceVoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Phones process the microphone's sound differently depending on what an app says it is for. */
enum class MicMode(@StringRes val label: Int, @StringRes val note: Int, val source: Int) {
    STANDARD(R.string.mic_standard, R.string.mic_standard_note, AudioSource.MIC),
    PURE(R.string.mic_pure, R.string.mic_pure_note, AudioSource.UNPROCESSED),
    SPEECH(R.string.mic_speech, R.string.mic_speech_note, AudioSource.VOICE_RECOGNITION),
    CLEAN(R.string.mic_clean, R.string.mic_clean_note, AudioSource.VOICE_COMMUNICATION),
    VIDEO(R.string.mic_video, R.string.mic_video_note, AudioSource.CAMCORDER),
}

/** What the lower box on the recording screen shows. */
enum class FrequencyView(@StringRes val label: Int) {
    SPECTRUM(R.string.view_spectrum), HISTORY(R.string.view_history), NOTES(R.string.view_notes), SHEET(R.string.view_sheet)
}

/** The sounds in a screen recording. */
enum class ScreenInput(@StringRes val label: Int, val microphone: Boolean, val phone: Boolean) {
    BOTH(R.string.input_both, true, true),
    PHONE(R.string.input_phone, false, true),
    MICROPHONE(R.string.input_microphone, true, false),
    NONE(R.string.input_none, false, false),
}

/** The shape of a screen recording. It can't change halfway, so turning the phone leaves black edges. */
enum class ScreenShape(@StringRes val label: Int) { NOW(R.string.shape_now), UPRIGHT(R.string.shape_upright), SIDEWAYS(R.string.shape_sideways) }

data class ScreenOptions(
    val input: ScreenInput = ScreenInput.BOTH,
    /** How loud the phone's own sound is next to the microphone, from 0 to 1. */
    val phoneVolume: Float = 1f,
    /** The shorter side in pixels, or 0 for everything the screen has. */
    val quality: Int = 1080,
    val fps: Int = 30,
    val shape: ScreenShape = ScreenShape.NOW,
    val oneApp: Boolean = false,
    val countdown: Boolean = true,
    val buttons: Boolean = false,
    val camera: Boolean = false,
)

/** What happens when a call begins, once the user has set up call recording. */
enum class CallMode(@StringRes val label: Int) { OFF(R.string.calls_off), ASK(R.string.calls_ask), ALWAYS(R.string.calls_always) }

/** Every choice the user can make. They are remembered between sessions. */
data class Options(
    val format: FileFormat = FileFormat(),
    val sound: SoundSettings = SoundSettings(),
    val mic: MicMode = MicMode.STANDARD,
    /** The name of a plugged-in or Bluetooth microphone, or empty for the phone's own. */
    val device: String = "",
    val monitor: Boolean = false,
    val silencePhone: Boolean = false,
    val rejectCalls: Boolean = false,
    val resumeAfterCall: Boolean = true,
    val skipSilence: Boolean = false,
    val silenceDb: Float = -45f,
    val stopAfterMinutes: Int = 0,
    val keepScreenOn: Boolean = true,
    val view: FrequencyView = FrequencyView.SPECTRUM,
    /** The same choice for finished recordings, where the whole sound can be seen at once. */
    val playerView: FrequencyView = FrequencyView.HISTORY,
    val notes: NoteStyle = NoteStyle(),
    val instrument: String = "",
    val tunerSensitivity: PitchSensitivity = PitchSensitivity.MEDIUM,
    val dastgah: Dastgah? = null,
    val dastgahVoice: ReferenceVoice = ReferenceVoice.PIANO,
    val liveText: Boolean = false,
    val language: Language = Language.PERSIAN,
    val engine: Engine = Engine.PHONE,
    val smooth: Boolean = false,
    val screen: ScreenOptions = ScreenOptions(),
    val calls: CallMode = CallMode.ASK,
)

class OptionStore(context: Context) {
    private val prefs = context.getSharedPreferences("options", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(read())
    val options: StateFlow<Options> = current

    fun change(edit: (Options) -> Options) {
        val next = edit(current.value).let { it.copy(format = it.format.valid()) }
        if (next == current.value) return
        current.value = next
        prefs.edit { putString("options", toJson(next).toString()) }
    }

    /** The user's own equalizer settings, by name. */
    var eqPresets: Map<String, EqSettings>
        get() {
            val json = JSONObject(prefs.getString("eq_presets", null) ?: return emptyMap())
            return json.keys().asSequence().associateWith { eqFromJson(json.getJSONObject(it)) }
        }
        set(value) = prefs.edit {
            putString("eq_presets", JSONObject().apply { value.forEach { (name, eq) -> put(name, eqToJson(eq)) } }.toString())
        }

    private fun read(): Options {
        val text = prefs.getString("options", null) ?: return Options()
        return try {
            fromJson(JSONObject(text))
        } catch (e: JSONException) {
            Options()
        }
    }
}

internal fun toJson(o: Options): JSONObject = JSONObject()
    .put("type", o.format.type.name).put("rate", o.format.sampleRate).put("stereo", o.format.stereo)
    .put("bits", o.format.bits).put("kbps", o.format.kbps)
    .put("gain", o.sound.gainDb.toDouble()).put("lowCut", o.sound.lowCut).put("autoLevel", o.sound.autoLevel)
    .put("limiter", o.sound.limiter).put("eq", eqToJson(o.sound.eq))
    .put("mic", o.mic.name).put("device", o.device).put("monitor", o.monitor)
    .put("silencePhone", o.silencePhone).put("rejectCalls", o.rejectCalls).put("resumeAfterCall", o.resumeAfterCall)
    .put("skipSilence", o.skipSilence).put("silenceDb", o.silenceDb.toDouble()).put("stopAfter", o.stopAfterMinutes)
    .put("keepScreenOn", o.keepScreenOn).put("view", o.view.name).put("playerView", o.playerView.name)
    .put("noteNames", o.notes.names.name).put("quarterTones", o.notes.quarterTones).put("a4", o.notes.a4.toDouble())
    .put("instrument", o.instrument).put("tunerSensitivity", o.tunerSensitivity.name)
    .put("dastgah", o.dastgah?.name).put("dastgahVoice", o.dastgahVoice.name)
    .put("liveText", o.liveText).put("language", o.language.name)
    .put("engine", o.engine.name).put("smooth", o.smooth).put("calls", o.calls.name)
    .put("screenInput", o.screen.input.name).put("screenPhoneVolume", o.screen.phoneVolume.toDouble()).put("screenQuality", o.screen.quality)
    .put("screenFps", o.screen.fps).put("screenShape", o.screen.shape.name).put("screenOneApp", o.screen.oneApp)
    .put("screenCountdown", o.screen.countdown).put("screenButtons", o.screen.buttons).put("screenCamera", o.screen.camera)

internal fun fromJson(j: JSONObject): Options {
    val d = Options()
    return Options(
        format = FileFormat(
            pick(j.optString("type"), d.format.type), j.optInt("rate", d.format.sampleRate), j.optBoolean("stereo", d.format.stereo),
            j.optInt("bits", d.format.bits), j.optInt("kbps", d.format.kbps),
        ).valid(),
        sound = SoundSettings(
            j.optDouble("gain", 0.0).toFloat(), j.optBoolean("lowCut"), j.optBoolean("autoLevel"),
            j.optBoolean("limiter", true), j.optJSONObject("eq")?.let(::eqFromJson) ?: EqSettings(),
        ),
        mic = pick(j.optString("mic"), d.mic),
        device = j.optString("device"),
        monitor = j.optBoolean("monitor"),
        silencePhone = j.optBoolean("silencePhone"),
        rejectCalls = j.optBoolean("rejectCalls"),
        resumeAfterCall = j.optBoolean("resumeAfterCall", d.resumeAfterCall),
        skipSilence = j.optBoolean("skipSilence"),
        silenceDb = j.optDouble("silenceDb", d.silenceDb.toDouble()).toFloat(),
        stopAfterMinutes = j.optInt("stopAfter"),
        keepScreenOn = j.optBoolean("keepScreenOn", d.keepScreenOn),
        view = pick(j.optString("view"), d.view),
        playerView = pick(j.optString("playerView"), d.playerView),
        notes = NoteStyle(pick(j.optString("noteNames"), NoteNames.LETTERS), j.optBoolean("quarterTones"), j.optDouble("a4", 440.0).toFloat()),
        instrument = j.optString("instrument"),
        tunerSensitivity = pick(j.optString("tunerSensitivity"), d.tunerSensitivity),
        dastgah = Dastgah.entries.firstOrNull { it.name == j.optString("dastgah") },
        dastgahVoice = pick(j.optString("dastgahVoice"), d.dastgahVoice),
        liveText = j.optBoolean("liveText"),
        language = pick(j.optString("language"), d.language),
        engine = pick(j.optString("engine"), d.engine),
        smooth = j.optBoolean("smooth"),
        screen = ScreenOptions(
            pick(j.optString("screenInput"), d.screen.input), j.optDouble("screenPhoneVolume", 1.0).toFloat(), j.optInt("screenQuality", d.screen.quality),
            j.optInt("screenFps", d.screen.fps), pick(j.optString("screenShape"), d.screen.shape), j.optBoolean("screenOneApp"),
            j.optBoolean("screenCountdown", d.screen.countdown), j.optBoolean("screenButtons"), j.optBoolean("screenCamera"),
        ),
        calls = pick(j.optString("calls"), d.calls),
    )
}

private fun eqToJson(eq: EqSettings): JSONObject = JSONObject()
    .put("on", eq.on).put("mode", eq.mode.name)
    .put("bands", JSONArray(eq.bands.map { it.toDouble() }))
    .put("curve", JSONArray(eq.curve.map {
        JSONObject().put("type", it.type.name).put("f", it.frequency.toDouble()).put("g", it.gain.toDouble()).put("q", it.q.toDouble()).put("on", it.on)
    }))

private fun eqFromJson(j: JSONObject): EqSettings {
    val bands = j.getJSONArray("bands")
    val curve = j.getJSONArray("curve")
    return EqSettings(
        j.optBoolean("on", true), pick(j.optString("mode"), EqMode.BANDS),
        List(Equalizer.FREQUENCIES.size) { bands.optDouble(it, 0.0).toFloat() },
        List(curve.length()) {
            val b = curve.getJSONObject(it)
            EqBand(pick(b.optString("type"), FilterType.PEAK), b.getDouble("f").toFloat(), b.getDouble("g").toFloat(), b.getDouble("q").toFloat(), b.getBoolean("on"))
        },
    )
}

private inline fun <reified T : Enum<T>> pick(name: String, default: T): T = enumValues<T>().firstOrNull { it.name == name } ?: default
