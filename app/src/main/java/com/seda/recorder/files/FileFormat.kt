package com.seda.recorder.files

/** The kinds of files the app can record. All of them play on any Android phone. */
enum class FileType(
    val label: String,
    val extension: String,
    val mimeType: String,
    val rates: List<Int>,
    val bits: List<Int> = emptyList(),
    val kbps: List<Int> = emptyList(),
) {
    FLAC("FLAC", "flac", "audio/flac", listOf(16000, 44100, 48000, 96000), bits = listOf(16, 24)),
    WAV("WAV", "wav", "audio/x-wav", listOf(8000, 16000, 44100, 48000, 96000), bits = listOf(16, 24, 32)),
    MP3("MP3", "mp3", "audio/mpeg", listOf(16000, 44100, 48000), kbps = listOf(96, 128, 192, 256, 320)),
    OGG("OGG", "ogg", "audio/ogg", listOf(16000, 24000, 48000), kbps = listOf(24, 48, 96, 160, 256)),
    M4A("M4A", "m4a", "audio/mp4", listOf(16000, 44100, 48000), kbps = listOf(64, 128, 192, 256));

    val lossless get() = bits.isNotEmpty()
}

data class FileFormat(
    val type: FileType = FileType.FLAC,
    val sampleRate: Int = 48000,
    val stereo: Boolean = true,
    val bits: Int = 24,
    val kbps: Int = 192,
) {
    val channels get() = if (stereo) 2 else 1

    /** Replaces choices the file type doesn't offer with the closest one it does. */
    fun valid(): FileFormat = copy(
        sampleRate = type.rates.minBy { kotlin.math.abs(it - sampleRate) },
        bits = if (type.lossless) type.bits.minBy { kotlin.math.abs(it - bits) } else bits,
        kbps = if (type.lossless) kbps else type.kbps.minBy { kotlin.math.abs(it - kbps) },
    )

    /** About how much space a minute takes. FLAC varies with the sound; 60% is typical for voice. */
    val megabytesPerMinute: Float
        get() {
            val raw = sampleRate.toFloat() * channels * bits / 8 * 60 / 1e6f
            return when {
                type == FileType.FLAC -> raw * 0.6f
                type.lossless -> raw
                else -> kbps * 1000f / 8 * 60 / 1e6f
            }
        }
}
