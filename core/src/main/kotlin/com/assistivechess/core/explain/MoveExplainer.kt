package com.assistivechess.core.explain

import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Notation
import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq
import com.assistivechess.core.engine.EngineResult
import kotlin.math.abs
import kotlin.math.max

enum class MoveQuality(val label: String, val spoken: String) {
    BEST("Best", "the best move"),
    EXCELLENT("Excellent", "an excellent move"),
    GOOD("Good", "a good move"),
    FORCED("Only move", "the only legal move"),
    INACCURACY("Inaccuracy", "an inaccuracy"),
    MISTAKE("Mistake", "a mistake"),
    BLUNDER("Blunder", "a blunder");

    val isBad: Boolean get() = this == INACCURACY || this == MISTAKE || this == BLUNDER
}

enum class Theme {
    CHECKMATE, CHECK, CAPTURE_FREE, CAPTURE_TRADE, CAPTURE_LOSING, PROMOTION, CASTLE,
    FORK, THREAT, DEVELOPMENT, CENTER, HANGS_MOVED_PIECE, LEAVES_PIECE_HANGING,
    ALLOWS_MATE, MISSED_MATE, STALEMATE,
}

data class ThemeHit(val theme: Theme, val phrase: String)

enum class Verbosity { BRIEF, DETAILED }

data class MoveExplanation(
    val move: Move,
    val san: String,
    val mover: Side,
    val quality: MoveQuality?,
    val cpLoss: Int?,
    val themes: List<ThemeHit>,
    val betterMove: Move?,
    val betterMoveSan: String?,
    val betterMoveThemes: List<ThemeHit>,
    val text: String,
)

/**
 * Turns an engine evaluation plus simple, deterministic board patterns into
 * short plain-English explanations. One idea per sentence, no jargon beyond
 * piece and square names, so it reads well aloud.
 */
class MoveExplainer(var verbosity: Verbosity = Verbosity.DETAILED) {

    fun classify(cpLoss: Int): MoveQuality = when {
        cpLoss <= 10 -> MoveQuality.BEST
        cpLoss <= 30 -> MoveQuality.EXCELLENT
        cpLoss <= 80 -> MoveQuality.GOOD
        cpLoss <= 150 -> MoveQuality.INACCURACY
        cpLoss <= 300 -> MoveQuality.MISTAKE
        else -> MoveQuality.BLUNDER
    }

    /** Explains a move that was played. Engine results are optional (narrate-only mode). */
    fun explain(before: Position, move: Move, evalBefore: EngineResult?, evalAfter: EngineResult?): MoveExplanation {
        val mover = before.sideToMove
        val san = Notation.san(before, move)
        val themes = themesOf(before, move).toMutableList()

        var quality: MoveQuality? = null
        var loss: Int? = null
        if (evalBefore != null && evalAfter != null) {
            val legalCount = before.legalMoves().size
            loss = max(0, evalBefore.evaluation.forSide(mover) - evalAfter.evaluation.forSide(mover))
            quality = when {
                legalCount == 1 -> MoveQuality.FORCED
                evalBefore.bestMove == move -> MoveQuality.BEST
                else -> classify(loss)
            }
            val hadMate = evalBefore.evaluation.mateFor(mover)
            val stillMate = evalAfter.evaluation.mateFor(mover)
            if (hadMate && !stillMate && quality != MoveQuality.BEST && quality != MoveQuality.FORCED) {
                themes += ThemeHit(Theme.MISSED_MATE, "it misses a forced checkmate")
                if (!quality.isBad) quality = MoveQuality.MISTAKE
            }
            val oppMateAfter = evalAfter.evaluation.mateFor(mover.opposite) && evalAfter.evaluation.mateIn != 0
            if (oppMateAfter && !evalBefore.evaluation.mateFor(mover.opposite)) {
                themes += ThemeHit(Theme.ALLOWS_MATE, "it allows ${mover.opposite.spoken} to force checkmate")
                quality = MoveQuality.BLUNDER
            }
        }

        val best = evalBefore?.bestMove?.takeIf { it != move && quality?.isBad == true }
        val bestSan = best?.let { Notation.san(before, it) }
        val bestThemes = best?.let { themesOf(before, it) } ?: emptyList()

        val text = compose(before, move, mover, quality, themes, bestSan, bestThemes, evalAfter)
        return MoveExplanation(move, san, mover, quality, loss, themes, best, bestSan, bestThemes, text)
    }

    /** Spoken hint for the side to move. Level 1 = nudge, level 2+ = full move with reasons. */
    fun hint(position: Position, result: EngineResult, level: Int): String {
        val best = result.bestMove ?: return "There are no legal moves in this position."
        val piece = position[best.from] ?: return "No hint available."
        if (level <= 1) {
            val themes = themesOf(position, best).map { it.theme }
            val idea = when {
                Theme.CHECKMATE in themes -> "There is a checkmate available."
                Theme.CAPTURE_FREE in themes -> "Something can be captured for free."
                Theme.FORK in themes -> "Look for a move that attacks two things at once."
                Theme.CHECK in themes -> "Consider checking moves."
                else -> null
            }
            return listOfNotNull("Hint: look at your ${piece.type.spoken} on ${Sq.name(best.from)}.", idea).joinToString(" ")
        }
        val reasons = themesOf(position, best).filter { !it.theme.isNegative() }.map { it.phrase }
        val why = if (reasons.isEmpty()) "It keeps your position strongest according to the engine." else "It ${joinPhrases(reasons)}."
        return "Suggested move: ${Notation.spoken(position, best)}. That is ${Notation.san(position, best)}. $why"
    }

    /** Text for the "Best move" button: the move, why, and what the engine expects. */
    fun bestMove(position: Position, result: EngineResult): String {
        val best = result.bestMove ?: return "There are no legal moves in this position."
        val reasons = themesOf(position, best).filter { !it.theme.isNegative() }.map { it.phrase }
        val why = if (reasons.isEmpty()) "" else " It ${joinPhrases(reasons)}."
        val reply = result.principalVariation.getOrNull(1)?.let { r ->
            val after = position.applyUnchecked(best)
            if (after.isLegal(r)) " Expected reply: ${Notation.san(after, r)}." else ""
        } ?: ""
        return "Best move: ${Notation.spoken(position, best)}. That is ${Notation.san(position, best)}.$why$reply ${result.evaluation.spoken()}."
    }

    // ------------------------------------------------------------------ patterns

    fun themesOf(before: Position, move: Move): List<ThemeHit> {
        val hits = ArrayList<ThemeHit>()
        val mover = before.sideToMove
        val piece = before[move.from] ?: return hits
        val after = before.applyUnchecked(move)
        val placed = after[move.to] ?: return hits
        val captured = before.capturedBy(move)

        if (after.isCheckmate()) hits += ThemeHit(Theme.CHECKMATE, "delivers checkmate")
        else if (after.isStalemate()) hits += ThemeHit(Theme.STALEMATE, "causes stalemate, which is a draw")
        else if (after.isInCheck()) hits += ThemeHit(Theme.CHECK, "gives check")

        if (piece.type == PieceType.KING && abs(Sq.file(move.to) - Sq.file(move.from)) == 2) {
            hits += ThemeHit(Theme.CASTLE, "castles, which keeps the king safe and brings the rook into play")
        }
        if (move.promotion != null) hits += ThemeHit(Theme.PROMOTION, "promotes the pawn to a ${move.promotion.spoken}")

        val movedIsAttacked = after.isSquareAttacked(move.to, mover.opposite)
        if (captured != null) {
            val name = "${captured.type.spoken} on ${Sq.name(move.to)}"
            when {
                !movedIsAttacked -> hits += ThemeHit(Theme.CAPTURE_FREE, "wins the $name for free")
                captured.type.value >= placed.type.value -> hits += ThemeHit(Theme.CAPTURE_TRADE, "captures the $name")
                else -> hits += ThemeHit(Theme.CAPTURE_LOSING, "takes the $name, but your ${placed.type.spoken} can be taken back")
            }
        }

        // Attacks created by the moved piece.
        if (!after.isCheckmate()) {
            val targets = after.attacksFrom(move.to).mapNotNull { sq ->
                val t = after[sq] ?: return@mapNotNull null
                if (t.side == mover) return@mapNotNull null
                val valuable = t.type == PieceType.KING || t.type.value > placed.type.value ||
                    (t.type != PieceType.KING && !after.isSquareAttacked(sq, mover.opposite))
                if (valuable) sq to t else null
            }
            val safe = !isHanging(after, move.to)
            if (targets.size >= 2 && safe) {
                val names = targets.sortedByDescending { it.second.type.value }.take(2).map { it.second.type.spoken }
                hits += ThemeHit(Theme.FORK, "attacks the ${names[0]} and the ${names[1]} at the same time, a fork")
            } else if (targets.size == 1 && targets[0].second.type != PieceType.KING && targets[0].second.type.value > placed.type.value) {
                hits += ThemeHit(Theme.THREAT, "attacks the ${targets[0].second.type.spoken} on ${Sq.name(targets[0].first)}")
            }
        }

        if ((piece.type == PieceType.KNIGHT || piece.type == PieceType.BISHOP) &&
            Sq.rank(move.from) == (if (mover == Side.WHITE) 0 else 7) && before.fullmoveNumber <= 15
        ) hits += ThemeHit(Theme.DEVELOPMENT, "develops the ${piece.type.spoken} toward the center")

        if (move.to in CENTER && piece.type != PieceType.KING && piece.type != PieceType.QUEEN) {
            hits += ThemeHit(Theme.CENTER, "takes space in the center")
        }

        // Negative patterns.
        val capturedValue = captured?.type?.value ?: 0
        if (placed.type != PieceType.KING && isHanging(after, move.to) && capturedValue < placed.type.value) {
            val attacker = cheapestAttacker(after, move.to, mover.opposite)
            val by = attacker?.let { " by the ${it.type.spoken}" } ?: ""
            hits += ThemeHit(Theme.HANGS_MOVED_PIECE, "puts the ${placed.type.spoken} on ${Sq.name(move.to)} where it can be captured$by")
        }
        val newlyHanging = after.squaresOf(mover).filter { sq ->
            sq != move.to && after[sq]?.type != PieceType.KING && isHanging(after, sq) &&
                !(before[sq] == after[sq] && isHanging(before, sq))
        }
        newlyHanging.maxByOrNull { after[it]!!.type.value }?.let { sq ->
            hits += ThemeHit(Theme.LEAVES_PIECE_HANGING, "leaves the ${after[sq]!!.type.spoken} on ${Sq.name(sq)} unprotected")
        }
        return hits
    }

    /** A piece is hanging if attacked and either undefended or attacked by a cheaper piece. */
    fun isHanging(pos: Position, sq: Int): Boolean {
        val p = pos[sq] ?: return false
        val attackers = pos.attackersOf(sq, p.side.opposite)
        if (attackers.isEmpty()) return false
        val defended = pos.attackersOf(sq, p.side).isNotEmpty()
        if (!defended) return true
        val cheapest = attackers.minOf { pos[it]!!.type.value }
        return cheapest < p.type.value
    }

    private fun cheapestAttacker(pos: Position, sq: Int, by: Side): Piece? =
        pos.attackersOf(sq, by).map { pos[it]!! }.minByOrNull { it.type.value }

    // ------------------------------------------------------------------ text

    private fun compose(
        before: Position, move: Move, mover: Side, quality: MoveQuality?, themes: List<ThemeHit>,
        bestSan: String?, bestThemes: List<ThemeHit>, evalAfter: EngineResult?,
    ): String {
        val sb = StringBuilder()
        val said = Notation.spoken(before, move)
        if (said.startsWith("Castles")) sb.append(mover.spoken).append(" castled").append(said.removePrefix("Castles")).append(". ")
        else sb.append(mover.spoken).append(" played ").append(said.replaceFirstChar { it.lowercase() }).append(". ")
        val good = themes.filter { !it.theme.isNegative() }.map { it.phrase }
        val bad = themes.filter { it.theme.isNegative() }.map { it.phrase }

        if (quality != null) sb.append("This is ").append(quality.spoken).append(". ")
        if (good.isNotEmpty()) sb.append("It ").append(joinPhrases(if (verbosity == Verbosity.BRIEF) good.take(1) else good)).append(". ")
        if (bad.isNotEmpty() && (quality == null || quality.isBad || verbosity == Verbosity.DETAILED)) {
            sb.append(if (good.isEmpty()) "It " else "However, it ").append(joinPhrases(bad)).append(". ")
        }
        if (bestSan != null) {
            val why = bestThemes.filter { !it.theme.isNegative() }.map { it.phrase }
            sb.append("A stronger move was ").append(bestSan)
            if (why.isNotEmpty()) sb.append(", which ").append(joinPhrases(why.take(2)))
            sb.append(". ")
        }
        if (verbosity == Verbosity.DETAILED && evalAfter != null) sb.append(evalAfter.evaluation.spoken()).append(".")
        return sb.toString().trim()
    }

    private fun joinPhrases(p: List<String>): String = when (p.size) {
        0 -> ""
        1 -> p[0]
        else -> p.dropLast(1).joinToString(", ") + " and " + p.last()
    }

    private fun Theme.isNegative(): Boolean = this == Theme.HANGS_MOVED_PIECE || this == Theme.LEAVES_PIECE_HANGING ||
        this == Theme.ALLOWS_MATE || this == Theme.MISSED_MATE || this == Theme.CAPTURE_LOSING || this == Theme.STALEMATE

    private companion object {
        val CENTER = setOf(Sq.of(3, 3), Sq.of(4, 3), Sq.of(3, 4), Sq.of(4, 4))
    }
}
