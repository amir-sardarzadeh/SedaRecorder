package com.seda.recorder

import com.seda.recorder.sound.*
import com.seda.recorder.speech.EvenVolume
import com.seda.recorder.speech.Mono
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundTest {
    private fun tone(rate: Int, hz: Double, seconds: Double, level: Double = 0.5, overtones: Int = 1, vibratoCents: Double = 0.0): FloatArray {
        var phase = 0.0
        return samples((rate * seconds).toInt()) { i ->
            val f = hz * Math.pow(2.0, vibratoCents / 1200 * sin(2 * PI * 5.5 * i / rate))
            phase += 2 * PI * f / rate
            // The second overtone is the strongest, as in many voices, which fools simple note finders.
            level * (1..overtones).filter { it * hz < rate * 0.45 }.sumOf { n -> sin(n * phase) * (if (n == 2) 1.6 else 1.0 / n) } / (if (overtones > 1) 2.4 else 1.0)
        }
    }

    private fun samples(size: Int, f: (Int) -> Double) = FloatArray(size) { f(it).toFloat() }

    @Test
    fun eqStartsFlatAndDoesNothing() {
        val eq = EqSettings()
        assertTrue(eq.isFlat && !eq.active && Equalizer.design(eq, 48000).isEmpty())
        assertTrue(EqSettings(mode = EqMode.CURVE).isFlat)
    }

    @Test
    fun bandsReallyGiveWhatTheSlidersShow() {
        var worst = 0.0
        val shapes = EqPreset.entries.map { it.bands() } + listOf(
            List(31) { if (it in 10..14) 9f else 0f }, List(31) { if (it % 2 == 0) 6f else -6f }, List(31) { 12f },
            List(31) { if (it == 17) 18f else 0f },
        )
        for (rate in listOf(44100, 48000, 96000, 16000)) for (shape in shapes) {
            val filters = Equalizer.design(EqSettings(bands = shape), rate)
            for ((i, f) in Equalizer.FREQUENCIES.withIndex()) if (f < rate * 0.46) {
                worst = maxOf(worst, abs(Equalizer.decibelsAt(filters, f.toDouble(), rate) - shape[i]))
            }
        }
        println("EQ bands: largest difference from the sliders %.2f dB".format(worst))
        assertTrue("$worst", worst < 0.6)
    }

    @Test
    fun filtersChangeTheSoundAsMuchAsTheCurveSays() {
        val rate = 48000
        val eq = EqSettings(mode = EqMode.CURVE, curve = listOf(EqBand(FilterType.PEAK, 1000f, 12f, 1f), EqBand(FilterType.LOW_CUT, 200f, q = 0.71f)))
        val filters = Equalizer.design(eq, rate)
        for (hz in listOf(100.0, 500.0, 1000.0, 5000.0)) {
            val chain = SoundChain(rate, 1).apply { set(SoundSettings(limiter = false, eq = eq)) }
            val sound = tone(rate, hz, 1.0, 0.1)
            chain.process(sound, sound.size)
            val level = decibels(rmsOf(sound, rate / 2, rate)) - decibels(0.1f / 1.41421f)
            assertEquals(Equalizer.decibelsAt(filters, hz, rate), level.toDouble(), 0.05)
        }
    }

    private fun rmsOf(x: FloatArray, from: Int, to: Int): Float {
        var s = 0.0
        for (i in from until to) s += x[i] * x[i]
        return Math.sqrt(s / (to - from)).toFloat()
    }

    @Test
    fun limiterHoldsTheCeilingWithoutTouchingQuietSound() {
        val rate = 48000
        val quiet = tone(rate, 440.0, 1.0, 0.5)
        val loud = tone(rate, 440.0, 1.0, 3.0)
        val sound = quiet + loud + quiet
        val original = sound.copyOf()
        val limiter = Limiter(rate, 1)
        for (start in sound.indices step 960) {
            val block = sound.copyOfRange(start, minOf(start + 960, sound.size))
            limiter.process(block, block.size)
            block.copyInto(sound, start)
        }
        assertTrue(sound.all { abs(it) <= Limiter.CEILING + 1e-6f })
        val delay = rate / 200 - 1
        assertTrue((delay until rate / 2).all { abs(sound[it] - original[it - delay]) < 1e-5 })
        // After the loud part, the volume comes back.
        assertEquals(0.5f / 1.41421f, rmsOf(sound, rate * 5 / 2, rate * 3), 0.003f)
    }

    @Test
    fun automaticLevelEvensOutVoices() {
        val rate = 16000
        for (level in listOf(0.02, 0.1, 0.8)) {
            val sound = tone(rate, 300.0, 20.0, level)
            AutoLevel(rate, 1).process(sound, sound.size)
            assertEquals(-20f, decibels(rmsOf(sound, rate * 18, rate * 20)), 1f)
        }
        val noise = samples(rate * 10) { Random(it).nextDouble() * 0.001 }
        val before = rmsOf(noise, 0, noise.size)
        AutoLevel(rate, 1).process(noise, noise.size)
        assertEquals(before, rmsOf(noise, 0, noise.size), before * 0.01f)
    }

    @Test
    fun findsNotesPreciselyAcrossTheWholeRange() {
        var worst = 0f
        for (rate in listOf(16000, 44100, 48000, 96000)) {
            val detector = PitchDetector(rate)
            // From a bass guitar's E to the top of a soprano.
            for (midi in 28..90) for (overtones in listOf(1, 6)) for (offset in listOf(0f, 0.37f)) {
                val hz = Notes.frequency(midi + offset)
                val found = detector.detect(tone(rate, hz.toDouble(), 0.2, 0.2, overtones))
                assertTrue("no note for $hz at $rate, $overtones overtones", found > 0)
                val error = abs(Notes.midi(found) - midi - offset) * 100
                if (error > 5) println("  $hz Hz at $rate with $overtones overtones: found $found")
                worst = maxOf(worst, error)
            }
        }
        println("Note detection: largest error %.2f cents (hundredths of a semitone)".format(worst))
        assertTrue("$worst cents", worst < 5)
    }

    @Test
    fun noiseAndSilenceAreNotNotes() {
        val detector = PitchDetector(48000)
        val random = Random(1)
        var wrong = 0
        repeat(200) { if (detector.detect(samples(detector.window) { random.nextDouble() * 0.4 - 0.2 }) > 0) wrong++ }
        assertTrue("$wrong of 200", wrong <= 2)
        assertEquals(0f, detector.detect(FloatArray(detector.window)))
        val voice = tone(48000, 220.0, 0.2, 0.3, 6)
        val noisy = samples(voice.size) { voice[it] + (random.nextDouble() - 0.5) * 0.15 }
        assertEquals(57f, Notes.midi(detector.detect(noisy)), 0.1f)
    }

    @Test
    fun namesNotesIncludingQuarterTones() {
        val plain = NoteStyle()
        assertEquals("A4", Notes.nearest(440f, plain).label)
        assertEquals("C4", Notes.nearest(261.63f, plain).label)
        assertEquals("Do♯4", Notes.nearest(277.18f, plain.copy(names = NoteNames.SOLFEGE)).label)
        assertEquals(20f, Notes.nearest(440f * 1.01162f, plain).cents, 0.1f)
        assertEquals("A4", Notes.nearest(432f, plain.copy(a4 = 432f)).label)
        val persian = plain.copy(quarterTones = true)
        assertEquals("E4 koron", Notes.nearestMidi(63.5f, persian).label)
        assertEquals("F4 sori", Notes.nearestMidi(65.5f, persian).label)
        assertEquals("A4 koron", Notes.nearestMidi(68.5f, persian).label)
        assertEquals("E4", Notes.nearestMidi(64.1f, persian).label)
        assertEquals("C4 sori", Notes.nearestMidi(60.45f, persian).label)
    }

    @Test
    fun melodyBecomesNotesDespiteVibratoAndConsonants() {
        val rate = 48000
        val melody = listOf(60, 62, 64, 64, 67)
        val sound = melody.flatMap { m -> (tone(rate, Notes.frequency(m.toFloat()).toDouble(), 0.5, 0.3, 5, 40.0).toList() + FloatArray(rate / 8).toList()) }.toFloatArray()
        val pitches = mutableListOf<Float>()
        val analyzer = SoundAnalyzer(rate, 1) { c -> val b = ByteBuffer.wrap(c); val f = MapFormat(1); pitches += f.pitch(b, 0, 0); pitches += f.pitch(b, 0, 1) }
        analyzer.accept(sound, sound.size)
        val notes = heldNotes(pitches.toFloatArray(), 0.02f)
        assertEquals(melody, notes.map { it.key })
        assertTrue(notes.all { abs(it.midi - it.key) < 0.2 && it.end - it.start in 0.4f..0.62f })
    }

    @Test
    fun soundMapShowsTheRightFrequencyLevelAndChannels() {
        val rate = 48000
        val left = tone(rate, 1000.0, 1.0, 0.5)
        val stereo = FloatArray(left.size * 2) { if (it % 2 == 0) left[it / 2] else 0f }
        var columns = 0
        var last = ByteArray(0)
        val analyzer = SoundAnalyzer(rate, 2) { columns++; last = it.copyOf() }
        for (start in 0 until left.size step 700) {
            val frames = minOf(700, left.size - start)
            analyzer.accept(stereo.copyOfRange(start * 2, (start + frames) * 2), frames)
        }
        val format = analyzer.format
        val column = ByteBuffer.wrap(last)
        assertEquals(25, columns)
        assertEquals(0.5f, format.high(column, 0, 1, 0), 0.01f)
        assertEquals(-0.5f, format.low(column, 0, 1, 0), 0.01f)
        assertEquals(0f, format.high(column, 0, 1, 1), 0f)
        val loudest = (0 until MapFormat.ROWS).maxBy { format.loudness(column, 0, it) }
        assertEquals(83, MapFormat.LOWEST_KEY + loudest) // B5, the key nearest to 1000 Hz
        // Mixed to mono the tone is half as loud: -12 dB.
        assertEquals(-12f, format.loudness(column, 0, loudest) / 2.55f - 100, 0.6f)
        val point = analyzer.line.indices.maxBy { analyzer.line[it] }
        assertEquals(1000f, SoundAnalyzer.lineFrequency(point.toFloat()), 25f)
    }

    @Test
    fun resamplingKeepsSpeechAndRemovesWhatWouldFold() {
        for (rate in listOf(48000, 44100, 96000, 8000)) {
            val sound = tone(rate, 1000.0, 1.0, 0.5)
            val resampler = Resampler(rate, 16000)
            var total = 0
            val all = FloatArray(17000)
            for (start in sound.indices step 1111) {
                val part = sound.copyOfRange(start, minOf(start + 1111, sound.size))
                val out = resampler.process(part, part.size)
                out.copyInto(all, total, 0, resampler.count)
                total += resampler.count
            }
            assertEquals(16000f, total.toFloat(), 40f)
            assertEquals(1000f, PitchDetector(16000).detect(all.copyOfRange(4000, 8000)), 1f)
            assertEquals(0.5f / 1.41421f, rmsOf(all, 2000, 14000), 0.004f)
        }
        val high = tone(48000, 11000.0, 1.0, 0.5)
        val resampler = Resampler(48000, 16000)
        val out = resampler.process(high, high.size)
        assertTrue(decibels(rmsOf(out, 1000, resampler.count - 1000)) < -60)
    }

    @Test
    fun speechIsMixedToOneChannelAt16k() {
        val left = tone(48000, 1000.0, 1.0, 0.8)
        val heard = mutableListOf<Float>()
        val mono = Mono(48000, 2) { out, count -> for (i in 0 until count) heard += out[i] }
        for (start in left.indices step 960) mono.accept(FloatArray(1920) { if (it % 2 == 0) left[start + it / 2] else 0f }, 960)
        val all = heard.toFloatArray()
        assertEquals(16000f, all.size.toFloat(), 40f)
        assertEquals(1000f, PitchDetector(16000).detect(all.copyOfRange(4000, 8000)), 1f)
        assertEquals(0.4f / 1.41421f, rmsOf(all, 2000, 14000), 0.004f)
    }

    @Test
    fun quietVoicesAreTurnedUpForTheSpeechDetector() {
        val volume = EvenVolume(512)
        // Someone near the phone for two seconds, then someone 30 dB quieter.
        val sound = tone(16000, 200.0, 2.0, 0.4) + tone(16000, 200.0, 4.0, 0.0126)
        for (start in 0..sound.size - 512 step 512) {
            val part = sound.copyOfRange(start, start + 512)
            volume.adjust(part)
            part.copyInto(sound, start)
        }
        assertEquals(0.283f, rmsOf(sound, 8000, 30000), 0.003f)
        assertEquals(0.1f, rmsOf(sound, 16000 * 4, 16000 * 5), 0.003f)
        assertTrue(sound.all { abs(it) <= 1f })
    }

    @Test
    fun silenceSkippingKeepsTheFirstSyllable() {
        val rate = 16000
        val skipper = SilenceSkipper(rate, 1, -40f, 1f)
        val written = mutableListOf<Float>()
        val talk = tone(rate, 200.0, 1.0, 0.3)
        val sound = talk + FloatArray(rate * 10) { 0.001f } + talk
        for (start in sound.indices step 320) skipper.accept(sound.copyOfRange(start, start + 320), 320) { s, n -> for (i in 0 until n) written += s[i] }
        // Speech, one second of quiet, the 0.4 s before the sound returns, and speech again.
        assertEquals(3.4f, written.size / rate.toFloat(), 0.05f)
    }
}
