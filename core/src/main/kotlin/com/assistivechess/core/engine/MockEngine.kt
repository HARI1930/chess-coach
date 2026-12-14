package com.assistivechess.core.engine

import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq

/**
 * Small, deterministic, dependency-free engine (alpha-beta + capture search).
 * Used when no Stockfish binary is available (emulator, tests, first build),
 * so the whole coaching pipeline can run offline. It plays sensibly at short
 * range but is far weaker than Stockfish.
 */
class MockEngine(private val maxDepth: Int = 3) : ChessEngine {
    override val name: String = "Built-in practice engine (depth $maxDepth)"

    private var nodes = 0

    override fun analyze(position: Position, limits: SearchLimits): EngineResult {
        Evaluation.terminal(position)?.let { return EngineResult(null, it, emptyList(), 0) }
        val depth = minOf(maxDepth, limits.depth).coerceAtLeast(1)
        nodes = 0
        var bestMove: Move? = null
        var bestScore = -INF
        var bestPv: List<Move> = emptyList()
        for (m in ordered(position, position.legalMoves())) {
            val pv = ArrayList<Move>()
            val score = -search(position.applyUnchecked(m), depth - 1, -INF, -bestScore.coerceAtLeast(-INF + 1), 1, pv)
            if (bestMove == null || score > bestScore) {
                bestScore = score; bestMove = m; bestPv = listOf(m) + pv
            }
        }
        val stm = position.sideToMove
        val eval = if (kotlin.math.abs(bestScore) >= MATE - 100) {
            val plies = MATE - kotlin.math.abs(bestScore)
            val moves = (plies + 1) / 2
            Evaluation.fromSideToMove(stm, null, if (bestScore > 0) moves else -moves)
        } else Evaluation.fromSideToMove(stm, bestScore, null)
        return EngineResult(bestMove, eval, bestPv, depth)
    }

    private fun search(pos: Position, depth: Int, alphaIn: Int, beta: Int, ply: Int, pv: MutableList<Move>): Int {
        nodes++
        val moves = pos.legalMoves()
        if (moves.isEmpty()) return if (pos.isInCheck()) -(MATE - ply) else 0
        if (depth <= 0) return quiesce(pos, alphaIn, beta, 0)
        var alpha = alphaIn
        for (m in ordered(pos, moves)) {
            val childPv = ArrayList<Move>()
            val score = -search(pos.applyUnchecked(m), depth - 1, -beta, -alpha, ply + 1, childPv)
            if (score > alpha) {
                alpha = score
                pv.clear(); pv.add(m); pv.addAll(childPv)
                if (alpha >= beta) break
            }
        }
        return alpha
    }

    private fun quiesce(pos: Position, alphaIn: Int, beta: Int, qDepth: Int): Int {
        val stand = evaluate(pos)
        if (stand >= beta || qDepth >= 6) return stand
        var alpha = maxOf(alphaIn, stand)
        val captures = pos.legalMoves().filter { pos.isCapture(it) || it.promotion != null }
        for (m in ordered(pos, captures)) {
            val score = -quiesce(pos.applyUnchecked(m), -beta, -alpha, qDepth + 1)
            if (score > alpha) {
                alpha = score
                if (alpha >= beta) break
            }
        }
        return alpha
    }

    /** MVV-LVA ordering, then promotions, then checks are not computed (too costly). */
    private fun ordered(pos: Position, moves: List<Move>): List<Move> = moves.sortedByDescending { m ->
        val victim = pos.capturedBy(m)?.type?.value ?: 0
        val attacker = pos[m.from]?.type?.value ?: 0
        (if (victim > 0) victim * 10 - attacker / 10 else 0) + (m.promotion?.value ?: 0)
    }

    /** Static evaluation from the side to move's point of view. */
    private fun evaluate(pos: Position): Int {
        var score = 0
        for (sq in 0 until 64) {
            val p = pos[sq] ?: continue
            var v = if (p.type == PieceType.KING) 0 else p.type.value
            val f = Sq.file(sq); val r = Sq.rank(sq)
            val rel = if (p.side == Side.WHITE) r else 7 - r
            val center = 3 - minOf(kotlin.math.abs(3.5 - f), kotlin.math.abs(3.5 - r)).toInt()
            v += when (p.type) {
                PieceType.PAWN -> rel * 6 + (if (f in 2..5) center * 4 else 0)
                PieceType.KNIGHT, PieceType.BISHOP -> center * 8 - (if (rel == 0) 15 else 0)
                PieceType.ROOK -> if (rel == 6) 15 else 0
                PieceType.QUEEN -> center * 2
                PieceType.KING -> if (rel == 0 && (f <= 2 || f >= 6)) 20 else -rel * 5
            }
            score += if (p.side == Side.WHITE) v else -v
        }
        return if (pos.sideToMove == Side.WHITE) score else -score
    }

    override fun close() {}

    private companion object {
        const val INF = 1_000_000
        const val MATE = 100_000
    }
}
