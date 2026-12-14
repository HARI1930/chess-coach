package com.assistivechess.core.engine

import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import java.io.Closeable
import kotlin.math.abs

/**
 * Evaluation from WHITE's point of view.
 * [mateIn] > 0: White mates in N moves; < 0: Black mates in N moves.
 */
data class Evaluation(val whiteCp: Int, val mateIn: Int? = null) {

    /** Centipawns clipped to +/-[CLIP] so one mate score doesn't dominate averages and graphs. */
    val clippedCp: Int get() = whiteCp.coerceIn(-CLIP, CLIP)

    fun forSide(side: Side): Int = if (side == Side.WHITE) clippedCp else -clippedCp

    fun mateFor(side: Side): Boolean = mateIn != null && ((whiteCp > 0) == (side == Side.WHITE))

    fun spoken(): String {
        if (mateIn != null) {
            val who = if (whiteCp > 0) "White" else "Black"
            val n = abs(mateIn)
            return if (n == 0) "$who has delivered checkmate" else "$who can force checkmate in $n ${if (n == 1) "move" else "moves"}"
        }
        val pawns = abs(whiteCp) / 100.0
        val who = if (whiteCp > 0) "White" else "Black"
        return when {
            abs(whiteCp) < 30 -> "The position is about equal"
            abs(whiteCp) < 100 -> "$who is slightly better"
            abs(whiteCp) < 300 -> "$who is better, by about ${"%.1f".format(pawns)} pawns"
            else -> "$who is winning"
        }
    }

    companion object {
        const val CLIP = 1500
        const val MATE_CP = 100_000

        fun mate(mateIn: Int): Evaluation =
            Evaluation(if (mateIn > 0) MATE_CP - mateIn else -MATE_CP - mateIn, mateIn)

        fun checkmated(loser: Side): Evaluation = Evaluation(if (loser == Side.BLACK) MATE_CP else -MATE_CP, 0)

        /** Evaluation of a position with no legal moves, or null if the game goes on. */
        fun terminal(position: Position): Evaluation? {
            if (position.legalMoves().isNotEmpty()) return null
            return if (position.isInCheck()) checkmated(position.sideToMove) else Evaluation(0)
        }

        /** Converts a score relative to the side to move into White's perspective. */
        fun fromSideToMove(stm: Side, cp: Int?, mate: Int?): Evaluation {
            val sign = if (stm == Side.WHITE) 1 else -1
            return if (mate != null) mate(mate * sign) else Evaluation((cp ?: 0) * sign)
        }
    }
}

data class SearchLimits(val depth: Int = 14, val moveTimeMs: Long = 700)

data class EngineResult(
    val bestMove: Move?,
    val evaluation: Evaluation,
    val principalVariation: List<Move>,
    val depth: Int,
)

interface ChessEngine : Closeable {
    val name: String
    fun analyze(position: Position, limits: SearchLimits = SearchLimits()): EngineResult
}
