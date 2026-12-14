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

data class PlyRecord(val index: Int, val before: Position, val move: Move, val san: String, val after: Position)

sealed class TrackResult {
    object NoChange : TrackResult()
    data class Moves(val plies: List<PlyRecord>) : TrackResult()
    data class Resynced(val position: Position) : TrackResult()
    data class Rejected(val reason: String) : TrackResult()
}

/**
 * Turns a stream of observed piece placements into a legal move history.
 * A change is accepted only if one or two legal moves explain it exactly;
 * anything else is treated as a new position (e.g. a new puzzle) and must
 * pass strict FEN validation before it is used.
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

    fun observe(grid: Array<Piece?>, sideToMoveIfUnknown: Side): TrackResult {
        require(grid.size == 64)
        if (current.samePlacement(grid)) return TrackResult.NoChange

        for (m in current.legalMoves()) {
            val next = current.applyUnchecked(m)
            if (next.samePlacement(grid)) return TrackResult.Moves(listOf(record(m)))
        }
        // Both sides may have moved between two stable frames (fast bot replies).
        for (m1 in current.legalMoves()) {
            val n1 = current.applyUnchecked(m1)
            for (m2 in n1.legalMoves()) {
                if (n1.applyUnchecked(m2).samePlacement(grid)) {
                    val first = record(m1)
                    val second = record(m2)
                    return TrackResult.Moves(listOf(first, second))
                }
            }
        }
        val resynced = positionFromGrid(grid, sideToMoveIfUnknown)
            ?: positionFromGrid(grid, sideToMoveIfUnknown.opposite)
            ?: return TrackResult.Rejected("The board on screen is not a legal chess position")
        reset(resynced)
        return TrackResult.Resynced(resynced)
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
