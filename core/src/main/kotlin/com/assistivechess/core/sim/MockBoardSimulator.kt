package com.assistivechess.core.sim

import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq
import com.assistivechess.core.vision.BoardRect
import com.assistivechess.core.vision.RgbFrame
import kotlin.math.abs

/**
 * Draws synthetic "phone screenshots" of a chessboard so the whole pipeline
 * (board locator -> recogniser -> tracker -> engine -> explainer -> review)
 * can be exercised offline, in unit tests and from the app's demo button.
 * Pieces are simple distinct shapes, not real piece art.
 */
class BoardRenderer(
    val screenWidth: Int = 540,
    val screenHeight: Int = 960,
    val rect: BoardRect = BoardRect(10, 220, 520),
    private val light: Int = 0xFFEBECD0.toInt(),
    private val dark: Int = 0xFF779556.toInt(),
    private val highlight: Int = 0xFFF5F682.toInt(),
) {
    fun render(pos: Position, whiteAtBottom: Boolean = true, lastMove: Move? = null): RgbFrame {
        val px = IntArray(screenWidth * screenHeight) { 0xFF262421.toInt() }
        // Fake app chrome above and below the board.
        fill(px, 0, 0, screenWidth, 120, 0xFF312E2B.toInt())
        fill(px, 0, screenHeight - 140, screenWidth, 140, 0xFF312E2B.toInt())
        val sq = rect.size / 8f
        for (row in 0 until 8) for (col in 0 until 8) {
            val square = if (whiteAtBottom) Sq.of(col, 7 - row) else Sq.of(7 - col, row)
            val x0 = (rect.left + col * sq).toInt(); val y0 = (rect.top + row * sq).toInt()
            val x1 = (rect.left + (col + 1) * sq).toInt(); val y1 = (rect.top + (row + 1) * sq).toInt()
            var base = if ((row + col) % 2 == 0) light else dark
            if (lastMove != null && (square == lastMove.from || square == lastMove.to)) base = blend(base, highlight)
            fill(px, x0, y0, x1 - x0, y1 - y0, base)
            val piece = pos[square] ?: continue
            val fillC = if (piece.side == Side.WHITE) 0xFFF8F8F8.toInt() else 0xFF2B2B2B.toInt()
            val outline = if (piece.side == Side.WHITE) 0xFF1E1E1E.toInt() else 0xFF0A0A0A.toInt()
            for (y in y0 until y1) for (x in x0 until x1) {
                val u = (x - x0 + 0.5f) / (x1 - x0); val v = (y - y0 + 0.5f) / (y1 - y0)
                if (!inside(piece.type, u, v)) continue
                val d = 0.035f
                val edge = !inside(piece.type, u + d, v) || !inside(piece.type, u - d, v) ||
                    !inside(piece.type, u, v + d) || !inside(piece.type, u, v - d)
                px[y * screenWidth + x] = if (edge) outline else fillC
            }
        }
        return RgbFrame(screenWidth, screenHeight, px)
    }

    private fun inside(t: PieceType, u: Float, v: Float): Boolean {
        val cx = u - 0.5f; val cy = v - 0.5f
        return when (t) {
            PieceType.PAWN -> (cx * cx + (cy + 0.05f) * (cy + 0.05f) < 0.03f) || (abs(cx) < 0.22f && cy in 0.18f..0.32f)
            PieceType.KNIGHT -> (abs(cx + 0.08f) < 0.12f && cy in -0.3f..0.32f) || (cx in -0.2f..0.28f && cy in -0.3f..-0.12f)
            PieceType.BISHOP -> cy in -0.32f..0.32f && abs(cx) < (cy + 0.32f) * 0.5f
            PieceType.ROOK -> (abs(cx) < 0.26f && cy in -0.12f..0.32f) || (abs(cx) < 0.3f && cy in -0.32f..-0.12f && ((u * 10).toInt() % 2 == 0))
            PieceType.QUEEN -> abs(cx) + abs(cy) < 0.36f
            PieceType.KING -> (abs(cx) < 0.09f && abs(cy) < 0.36f) || (abs(cy + 0.08f) < 0.09f && abs(cx) < 0.3f)
        }
    }

    private fun fill(px: IntArray, x: Int, y: Int, w: Int, h: Int, c: Int) {
        for (yy in y until minOf(y + h, screenHeight)) for (xx in x until minOf(x + w, screenWidth)) px[yy * screenWidth + xx] = c
    }

    private fun blend(a: Int, b: Int): Int {
        fun ch(s: Int) = (((a shr s) and 0xff) + ((b shr s) and 0xff)) / 2
        return (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** A scripted practice game replayed as a stream of screen frames. */
class MockBoardSimulator(
    private val renderer: BoardRenderer = BoardRenderer(),
    val whiteAtBottom: Boolean = true,
    val moves: List<String> = DEMO_GAME,
) {
    data class Step(val frame: RgbFrame, val position: Position, val lastMove: Move?)

    /** First step is the start position; each later step is the board after one more move. */
    fun steps(): List<Step> {
        var pos = Position.start()
        val out = ArrayList<Step>()
        out += Step(renderer.render(pos, whiteAtBottom), pos, null)
        for (uci in moves) {
            val m = Move.parseUci(uci) ?: error("Bad move $uci")
            pos = pos.play(m)
            out += Step(renderer.render(pos, whiteAtBottom, m), pos, m)
        }
        return out
    }

    companion object {
        /**
         * Short teaching game (Scholar's mate): Black answers the queen's
         * attack on f7 with 3...Nf6??, a blunder, and White mates with Qxf7#.
         */
        val DEMO_GAME = listOf(
            "e2e4", "e7e5",
            "f1c4", "b8c6",
            "d1h5", "g8f6",
            "h5f7",
        )
    }
}
