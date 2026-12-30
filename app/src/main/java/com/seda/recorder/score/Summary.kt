package com.seda.recorder.score

import kotlin.math.abs
import kotlin.math.max

enum class Level { EASY, MEDIUM, HARD, EXPERT }

/** What one hand plays, or a singer. */
class HandSummary(val staff: Staff, val count: Int, val lowest: Written, val highest: Written)

class Summary(val hands: List<HandSummary>, val seconds: Float, val level: Level, /** The number of the hardest bar, or 0. */ val hardest: Int)

fun summarize(score: Score): Summary {
    val several = score.staves.count { it.part != Part.VOICE } > 1
    val hands = score.staves.mapNotNull { staff ->
        val own = score.notes.indices.filter { id ->
            (score.notes[id].part == Part.VOICE) == (staff.part == Part.VOICE) && (staff.part == Part.VOICE || !several || score.hands[id] == staff.hand)
        }
        if (own.isEmpty()) null else HandSummary(staff, own.size, score.written[own.minBy { score.notes[it].pitch }], score.written[own.maxBy { score.notes[it].pitch }])
    }
    // Quick notes, big jumps and full chords are what makes a bar hard.
    var hardest = 0
    var most = 0f
    val efforts = mutableListOf<Float>()
    for ((i, bar) in score.bars.withIndex()) {
        val seconds = max(0.3f, score.timing.clock.seconds(bar.end.toFloat()) - score.timing.clock.seconds(bar.start.toFloat()))
        var effort = 0f
        for (hand in 0..1) {
            val own = score.timing.notes.filter { it.start >= bar.start && it.start < bar.end && it.heard.part != Part.VOICE && score.hands[it.id] == hand }.groupBy { it.start }.toSortedMap().values.toList()
            effort += own.size / seconds
            effort += own.sumOf { (it.size - 1).toDouble() }.toFloat() * 0.35f / seconds
            effort += own.zipWithNext { a, b -> max(0f, abs(a.map { it.heard.pitch }.average() - b.map { it.heard.pitch }.average()).toFloat() - 7) }.sum() * 0.08f / seconds
        }
        efforts += effort
        if (effort > most) { most = effort; hardest = i + 1 }
    }
    val usual = efforts.sorted().let { if (it.isEmpty()) 0f else it[it.size * 3 / 4] }
    val level = when { usual < 3.2f -> Level.EASY; usual < 7f -> Level.MEDIUM; usual < 12f -> Level.HARD; else -> Level.EXPERT }
    val length = if (score.notes.isEmpty()) 0f else score.notes.maxOf { it.end } - score.notes.minOf { it.start }
    return Summary(hands, length, level, if (score.free) 0 else hardest)
}
