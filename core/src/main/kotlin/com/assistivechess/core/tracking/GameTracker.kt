package com.assistivechess.core.tracking

import com.assistivechess.core.chess.CastlingRights
import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.FenResult
import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Notation
import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.vision.Recognition

data class PlyRecord(val index: Int, val before: Position, val move: Move, val san: String, val after: Position)

/** What the tracker thinks a frame shows. Decisions are compared across frames before being applied. */
sealed class Decision {
    abstract val key: String

    object NoChange : Decision() { override val key = "same" }
    data class Moves(val moves: List<Move>) : Decision() { override val key = "moves:" + moves.joinToString(",") { it.uci() } }
    data class NewPosition(val position: Position, val isNewGame: Boolean) : Decision() { override val key = "new:" + position.placementFen() }
    data class Unclear(val reason: String) : Decision() { override val key = "unclear" }
}

/**
 * Turns noisy board readings into a legal move history.
 *
 * Instead of trusting each square, it scores whole candidate positions against
 * the per-square evidence: the current position (nothing happened), every legal
 * move, and every legal move-plus-reply. The best-scoring candidate wins only
 * if it beats the alternatives by a clear margin. A reading that fits none of
 * them is treated as a new position (new game or puzzle) only when it is a
 * legal, strictly validated position.
 */
class GameTracker(start: Position = Position.start()) {
    var current: Position = start
        private set
    private val _history = mutableListOf<PlyRecord>()
    val history: List<PlyRecord> get() = _history

    fun reset(position: Position) {
        current = position
        _history.clear()
    }

    fun evaluate(rec: Recognition, sideToMoveIfUnknown: Side): Decision {
        val start = Position.start()
        val stayCost = rec.totalCost(current)

        // A fresh starting position always means a new game.
        if (!current.samePlacement(start.placement()) || _history.isNotEmpty()) {
            val startCost = rec.totalCost(start)
            if (startCost < stayCost - MARGIN && startCost < FIT) return Decision.NewPosition(start, true)
        }

        var best1: Move? = null; var best1Cost = Float.MAX_VALUE
        val moves = current.legalMoves()
        val afters = moves.map { current.applyUnchecked(it) }
        for (i in moves.indices) {
            val c = rec.totalCost(afters[i])
            if (c < best1Cost) { best1Cost = c; best1 = moves[i] }
        }
        if (stayCost <= best1Cost && stayCost < FIT) return Decision.NoChange
        if (best1 != null && best1Cost < stayCost - MARGIN && best1Cost < FIT) return Decision.Moves(listOf(best1))

        // Two plies (fast bot reply between two readable frames).
        var best2: List<Move>? = null; var best2Cost = Float.MAX_VALUE
        for (i in moves.indices) {
            val n1 = afters[i]
            for (m2 in n1.legalMoves()) {
                val c = rec.totalCost(n1.applyUnchecked(m2))
                if (c < best2Cost) { best2Cost = c; best2 = listOf(moves[i], m2) }
            }
        }
        if (best2 != null && best2Cost < minOf(stayCost, best1Cost) - MARGIN && best2Cost < FIT) return Decision.Moves(best2)
        if (stayCost < FIT) return Decision.NoChange

        // Nothing legal explains it: maybe a different position (puzzle, new game, jump in history).
        val pos = positionFromRecognition(rec, sideToMoveIfUnknown)
            ?: return Decision.Unclear("The board doesn't match a legal position. Something may be covering it.")
        return Decision.NewPosition(pos, pos.samePlacement(start.placement()))
    }

    /** Applies a decision and returns the plies that were played (if any). */
    fun apply(decision: Decision): List<PlyRecord> = when (decision) {
        is Decision.Moves -> decision.moves.map { record(it) }
        is Decision.NewPosition -> { reset(decision.position); emptyList() }
        else -> emptyList()
    }

    private fun record(m: Move): PlyRecord {
        val before = current
        val after = before.applyUnchecked(m)
        val rec = PlyRecord(_history.size, before, m, Notation.san(before, m), after)
        _history += rec
        current = after
        return rec
    }

    companion object {
        /** A candidate must beat the alternatives by this much (about two clearly read squares). */
        const val MARGIN = 3.0f
        /** Above this total cost the reading fits the candidate badly. */
        const val FIT = 18f

        /**
         * Most likely legal position for a reading. If the square-by-square reading
         * is not legal (e.g. a misread gives Black two queens), tries the next-best
         * label on the least certain squares, one or two at a time.
         */
        fun positionFromRecognition(rec: Recognition, preferredSide: Side): Position? {
            fun valid(g: Array<Piece?>) = positionFromGrid(g, preferredSide) ?: positionFromGrid(g, preferredSide.opposite)
            valid(rec.grid)?.let { return it }
            data class Alt(val sq: Int, val piece: Piece?, val extra: Float)
            val alts = (0 until 64).flatMap { sq ->
                val r = rec.ranked(sq)
                r.drop(1).take(2).map { Alt(sq, it.first, it.second - r[0].second) }
            }.filter { it.extra < 4f }.sortedBy { it.extra }.take(12)
            var best: Position? = null; var bestExtra = Float.MAX_VALUE
            for (a in alts) {
                if (a.extra >= bestExtra) break
                val g = rec.grid.copyOf(); g[a.sq] = a.piece
                valid(g)?.let { best = it; bestExtra = a.extra }
            }
            for (i in alts.indices) for (j in i + 1 until alts.size) {
                val a = alts[i]; val b = alts[j]
                if (a.sq == b.sq || a.extra + b.extra >= bestExtra) continue
                val g = rec.grid.copyOf(); g[a.sq] = a.piece; g[b.sq] = b.piece
                valid(g)?.let { best = it; bestExtra = a.extra + b.extra }
            }
            return best
        }

        /** Builds and strictly validates a position from a placement grid. */
        fun positionFromGrid(grid: Array<Piece?>, sideToMove: Side): Position? {
            val wk = Piece(Side.WHITE, PieceType.KING); val wr = Piece(Side.WHITE, PieceType.ROOK)
            val bk = Piece(Side.BLACK, PieceType.KING); val br = Piece(Side.BLACK, PieceType.ROOK)
            val rights = CastlingRights(
                grid[4] == wk && grid[7] == wr, grid[4] == wk && grid[0] == wr,
                grid[60] == bk && grid[63] == br, grid[60] == bk && grid[56] == br,
            )
            val draft = Position(grid, sideToMove, rights, null, 0, 1)
            return (Fen.validate(draft.toFen()) as? FenResult.Valid)?.position
        }
    }
}
