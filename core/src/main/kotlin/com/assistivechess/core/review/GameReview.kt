package com.assistivechess.core.review

import com.assistivechess.core.chess.Side
import com.assistivechess.core.engine.Evaluation
import com.assistivechess.core.explain.MoveExplanation
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.explain.Theme
import com.assistivechess.core.tracking.PlyRecord
import kotlin.math.exp

data class AnalyzedPly(
    val record: PlyRecord,
    val evalBefore: Evaluation,
    val evalAfter: Evaluation,
    val explanation: MoveExplanation,
)

data class SideSummary(
    val side: Side,
    val moves: Int,
    val accuracy: Double,
    val averageCpLoss: Double,
    val counts: Map<MoveQuality, Int>,
)

data class KeyMoment(val plyIndex: Int, val moveLabel: String, val swingCp: Int, val explanation: String)

data class GameReview(
    val plies: List<AnalyzedPly>,
    val white: SideSummary,
    val black: SideSummary,
    /** White-perspective clipped centipawns, one entry for the start plus one per ply. */
    val evalSeries: List<Int>,
    val keyMoments: List<KeyMoment>,
    val lessons: List<String>,
    val result: String?,
) {
    fun summaryFor(side: Side): SideSummary = if (side == Side.WHITE) white else black

    fun spokenSummary(userSide: Side): String {
        val me = summaryFor(userSide)
        val sb = StringBuilder()
        result?.let { sb.append(it).append(". ") }
        sb.append("Game review for ${userSide.spoken}. You made ${me.moves} moves with an accuracy of ${me.accuracy.toInt()} percent. ")
        val bad = listOf(MoveQuality.BLUNDER, MoveQuality.MISTAKE, MoveQuality.INACCURACY)
            .mapNotNull { q -> me.counts[q]?.takeIf { it > 0 }?.let { "$it ${q.label.lowercase()}${if (it > 1) "s" else ""}" } }
        sb.append(if (bad.isEmpty()) "You made no clear mistakes. Well played. " else "You had ${bad.joinToString(", ")}. ")
        keyMoments.firstOrNull()?.let { sb.append("The key moment was move ${it.moveLabel}. ${it.explanation} ") }
        if (lessons.isNotEmpty()) sb.append("Lesson to practise: ${lessons.first()}")
        return sb.toString().trim()
    }
}

object ReviewBuilder {

    fun build(plies: List<AnalyzedPly>, result: String?): GameReview {
        val series = ArrayList<Int>()
        plies.firstOrNull()?.let { series += it.evalBefore.clippedCp }
        plies.forEach { series += it.evalAfter.clippedCp }

        val moments = plies.map { p ->
            val swing = p.evalBefore.forSide(p.explanation.mover) - p.evalAfter.forSide(p.explanation.mover)
            KeyMoment(p.record.index, moveLabel(p), swing, p.explanation.text)
        }.filter { it.swingCp >= 100 }.sortedByDescending { it.swingCp }.take(3)

        return GameReview(
            plies = plies,
            white = summarize(Side.WHITE, plies),
            black = summarize(Side.BLACK, plies),
            evalSeries = series,
            keyMoments = moments,
            lessons = lessons(plies),
            result = result,
        )
    }

    fun moveLabel(p: AnalyzedPly): String {
        val n = p.record.before.fullmoveNumber
        return if (p.explanation.mover == Side.WHITE) "$n. ${p.record.san}" else "$n... ${p.record.san}"
    }

    /** Win percentage curve used by Lichess-style accuracy. */
    fun winPercent(cp: Int): Double = 50 + 50 * (2 / (1 + exp(-0.00368208 * cp)) - 1)

    fun moveAccuracy(before: Int, after: Int): Double {
        val drop = (winPercent(before) - winPercent(after)).coerceAtLeast(0.0)
        return (103.1668 * exp(-0.04354 * drop) - 3.1669).coerceIn(0.0, 100.0)
    }

    private fun summarize(side: Side, plies: List<AnalyzedPly>): SideSummary {
        val mine = plies.filter { it.explanation.mover == side }
        if (mine.isEmpty()) return SideSummary(side, 0, 100.0, 0.0, emptyMap())
        val acc = mine.map { moveAccuracy(it.evalBefore.forSide(side), it.evalAfter.forSide(side)) }.average()
        val loss = mine.map { (it.explanation.cpLoss ?: 0).toDouble() }.average()
        val counts = mine.mapNotNull { it.explanation.quality }.groupingBy { it }.eachCount()
        return SideSummary(side, mine.size, acc, loss, counts)
    }

    private fun lessons(plies: List<AnalyzedPly>): List<String> {
        val bad = plies.filter { it.explanation.quality?.isBad == true }
        val themes = bad.flatMap { it.explanation.themes.map { t -> t.theme } }
        val missed = bad.flatMap { it.explanation.betterMoveThemes.map { t -> t.theme } }
        val out = LinkedHashSet<String>()
        if (Theme.ALLOWS_MATE in themes) out += "Before every move, ask: what checks can my opponent give next?"
        if (Theme.HANGS_MOVED_PIECE in themes) out += "Before you move a piece, check whether it can be captured on its new square."
        if (Theme.LEAVES_PIECE_HANGING in themes) out += "When a piece moves away, check which of your other pieces it was protecting."
        if (Theme.MISSED_MATE in themes || Theme.CHECKMATE in missed) out += "Look at every check first. Sometimes one of them is checkmate."
        if (Theme.CAPTURE_FREE in missed) out += "Scan for undefended enemy pieces. Free material is easy to miss."
        if (Theme.FORK in missed) out += "Look for squares where one piece can attack two targets at once."
        if (out.isEmpty() && bad.isNotEmpty()) out += "Slow down on moves where the position changes a lot, such as captures and checks."
        return out.toList()
    }
}
