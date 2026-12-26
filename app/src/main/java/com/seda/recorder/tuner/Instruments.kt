package com.seda.recorder.tuner

import androidx.annotation.StringRes
import com.seda.recorder.R

/** The notes that an instrument's open strings are tuned to, as MIDI numbers, in playing order. */
enum class Instrument(@StringRes val label: Int, val strings: List<Int>) {
    GUITAR(R.string.guitar, notes("E2 A2 D3 G3 B3 E4")),
    GUITAR_DROP_D(R.string.guitar_drop_d, notes("D2 A2 D3 G3 B3 E4")),
    BASS(R.string.bass, notes("E1 A1 D2 G2")),
    UKULELE(R.string.ukulele, notes("G4 C4 E4 A4")),
    VIOLIN(R.string.violin, notes("G3 D4 A4 E5")),
    VIOLA(R.string.viola, notes("C3 G3 D4 A4")),
    CELLO(R.string.cello, notes("C2 G2 D3 A3")),
    SETAR(R.string.setar, notes("C4 G3 C4 C3")),
    TAR(R.string.tar, notes("C4 G3 C4 C3")),
    KAMANCHEH(R.string.kamancheh, notes("D4 A4 D5 A5")),
    OUD_ARABIC(R.string.oud_arabic, notes("C2 F2 A2 D3 G3 C4")),
    OUD_TURKISH(R.string.oud_turkish, notes("E2 A2 B2 E3 A3 D4")),
    BAGLAMA(R.string.baglama, notes("G3 D3 A3")),
    SANTUR(R.string.santur, notes("D#3 F3 G3 G#3 A#3 C4 D4 D#4 F4 G4 G#4 A#4 C5 D5 D#5 F5")),
}

private fun notes(names: String): List<Int> = names.split(' ').map { name ->
    val sharp = '#' in name
    val step = intArrayOf(9, 11, 0, 2, 4, 5, 7)[name[0] - 'A']
    (name.last() - '0' + 1) * 12 + step + if (sharp) 1 else 0
}
