package com.assistivechess.core.sim

import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq
import com.assistivechess.core.vision.RgbFrame
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/** Board colour theme similar to popular chess apps (colours only, no artwork). */
data class BoardTheme(val name: String, val light: Int, val dark: Int, val highlightLight: Int, val highlightDark: Int, val background: Int)

/**
 * Harsh, phone-like screenshots for testing the board reader: full-width
 * board touching the screen edges, coordinate labels inside the corner
 * squares, last-move highlights, shaded and anti-aliased pieces, player bars,
 * the capture's half-resolution blur and sensor-like noise.
 */
class RealisticRenderer(
    val theme: BoardTheme = THEMES[0],
    /** Final (captured) frame size, e.g. half of a 1080x2400 phone. */
    val width: Int = 540,
    val height: Int = 1200,
    val boardTop: Int = 300,
    val boardLeft: Int = 0,
    val boardSize: Int = 540,
    private val seed: Int = 7,
) {
    private val ss = 2 // render at 2x, then box-filter down (simulates scaling blur)

    fun render(pos: Position, whiteAtBottom: Boolean = true, lastMove: Move? = null): RgbFrame {
        val w = width * ss; val h = height * ss
        val px = IntArray(w * h) { theme.background }
        val rnd = Random(seed)
        // Status bar, top/bottom player bars with "avatars", bottom navigation.
        rect(px, w, h, 0, 0, w, 60 * ss, 0xFF1F1E1C.toInt())
        playerBar(px, w, h, (boardTop - 70) * ss)
        playerBar(px, w, h, (boardTop + boardSize + 14) * ss)
        rect(px, w, h, 0, h - 110 * ss, w, 110 * ss, 0xFF21201D.toInt())
        for (i in 0 until 4) circle(px, w, h, (60 + i * 140) * ss, h - 55 * ss, 18 * ss, 0xFF8B8987.toInt())

        val sq = boardSize * ss / 8.0
        val bl = boardLeft * ss; val bt = boardTop * ss
        for (row in 0 until 8) for (col in 0 until 8) {
            val square = if (whiteAtBottom) Sq.of(col, 7 - row) else Sq.of(7 - col, row)
            val x0 = (bl + col * sq).toInt(); val y0 = (bt + row * sq).toInt()
            val x1 = (bl + (col + 1) * sq).toInt(); val y1 = (bt + (row + 1) * sq).toInt()
            val isLight = (row + col) % 2 == 0
            var base = if (isLight) theme.light else theme.dark
            if (lastMove != null && (square == lastMove.from || square == lastMove.to)) base = if (isLight) theme.highlightLight else theme.highlightDark
            rect(px, w, h, x0, y0, x1 - x0, y1 - y0, base)
            val labelColor = if (isLight) theme.dark else theme.light
            // Rank numbers in the top-left of the left column, file letters bottom-right of the bottom row.
            if (col == 0) glyph(px, w, h, x0 + (sq * 0.05).toInt(), y0 + (sq * 0.04).toInt(), (sq * 0.16).toInt(), labelColor, row)
            if (row == 7) glyph(px, w, h, x1 - (sq * 0.2).toInt(), y1 - (sq * 0.22).toInt(), (sq * 0.15).toInt(), labelColor, col + 3)
            val piece = pos[square] ?: continue
            drawPiece(px, w, h, x0, y0, x1 - x0, y1 - y0, piece.type, piece.side)
        }
        // Downscale with a box filter and add noise.
        val out = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            var r = 0; var g = 0; var b = 0
            for (dy in 0 until ss) for (dx in 0 until ss) {
                val c = px[(y * ss + dy) * w + x * ss + dx]
                r += (c shr 16) and 0xff; g += (c shr 8) and 0xff; b += c and 0xff
            }
            val n = ss * ss
            val noise = rnd.nextInt(-3, 4)
            fun cl(v: Int) = (v / n + noise).coerceIn(0, 255)
            out[y * width + x] = (0xff shl 24) or (cl(r) shl 16) or (cl(g) shl 8) or cl(b)
        }
        return RgbFrame(width, height, out)
    }

    private fun drawPiece(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, sw: Int, sh: Int, t: PieceType, side: Side) {
        val outline = if (side == Side.WHITE) 0xFF3A3A3A.toInt() else 0xFF161616.toInt()
        for (y in y0 until y0 + sh) for (x in x0 until x0 + sw) {
            val u = (x - x0 + 0.5f) / sw; val v = (y - y0 + 0.5f) / sh
            if (!inside(t, u, v)) continue
            val d = 0.03f
            val edge = !inside(t, u + d, v) || !inside(t, u - d, v) || !inside(t, u, v + d) || !inside(t, u, v - d)
            val shade = (1f - v) * 0.6f + 0.4f // lighter at the top
            val c = when {
                edge -> outline
                side == Side.WHITE -> grey((200 + 55 * shade).toInt())
                else -> grey((40 + 50 * shade).toInt())
            }
            if (x in 0 until w && y in 0 until h) px[y * w + x] = c
        }
        // Soft drop shadow at the base, like many piece sets.
        for (y in (y0 + sh * 0.86f).toInt() until (y0 + sh * 0.9f).toInt()) for (x in (x0 + sw * 0.25f).toInt() until (x0 + sw * 0.75f).toInt()) {
            if (x in 0 until w && y in 0 until h) px[y * w + x] = blend(px[y * w + x], 0xFF000000.toInt(), 0.25f)
        }
    }

    /**
     * Staunton-style silhouettes in square units (u right, v down, base at v = 0.9):
     * king tallest with a cross, queen with a crown of balls, bishop with a mitre,
     * knight a lopsided horse head, rook with a flat crenellated top, pawn shortest.
     */
    private fun inside(t: PieceType, u: Float, v: Float): Boolean {
        val x = u - 0.5f
        fun ell(cx: Float, cy: Float, rx: Float, ry: Float) = ((u - cx) / rx).let { it * it } + ((v - cy) / ry).let { it * it } < 1f
        fun trap(v0: Float, v1: Float, w0: Float, w1: Float): Boolean {
            if (v < v0 || v > v1) return false
            val w = w0 + (w1 - w0) * (v - v0) / (v1 - v0)
            return abs(x) < w
        }
        val base = abs(x) < 0.3f && v in 0.8f..0.9f
        return base || when (t) {
            PieceType.PAWN -> trap(0.55f, 0.8f, 0.09f, 0.2f) || ell(0.5f, 0.46f, 0.13f, 0.13f)
            PieceType.ROOK -> trap(0.38f, 0.8f, 0.13f, 0.17f) ||
                (abs(x) < 0.21f && v in 0.25f..0.38f && !(v < 0.31f && abs(x) in 0.04f..0.09f))
            PieceType.KNIGHT -> trap(0.42f, 0.8f, 0.13f, 0.22f).let { body -> body && u > 0.36f } ||
                ell(0.43f, 0.34f, 0.22f, 0.13f) || (u in 0.5f..0.66f && v in 0.2f..0.5f) ||
                (u in 0.54f..0.62f && v in 0.12f..0.22f)
            PieceType.BISHOP -> trap(0.5f, 0.8f, 0.1f, 0.22f) || ell(0.5f, 0.37f, 0.15f, 0.19f) || ell(0.5f, 0.14f, 0.045f, 0.045f)
            PieceType.QUEEN -> trap(0.24f, 0.52f, 0.31f, 0.16f) || trap(0.52f, 0.8f, 0.16f, 0.27f) ||
                listOf(0.24f, 0.37f, 0.5f, 0.63f, 0.76f).any { ell(it, 0.2f, 0.045f, 0.045f) }
            PieceType.KING -> trap(0.27f, 0.52f, 0.34f, 0.2f) || trap(0.52f, 0.8f, 0.2f, 0.3f) ||
                (abs(x) < 0.035f && v in 0.04f..0.27f) || (abs(v - 0.13f) < 0.035f && abs(x) < 0.1f)
        }
    }

    private fun playerBar(px: IntArray, w: Int, h: Int, y: Int) {
        circle(px, w, h, 40 * ss, y + 28 * ss, 22 * ss, 0xFF7FA650.toInt())
        rect(px, w, h, 80 * ss, y + 15 * ss, 160 * ss, 12 * ss, 0xFFDDDDDD.toInt())
        rect(px, w, h, width * ss - 130 * ss, y + 8 * ss, 110 * ss, 40 * ss, 0xFF989795.toInt())
    }

    /** Small blocky "character" standing in for a coordinate label. */
    private fun glyph(px: IntArray, w: Int, h: Int, x: Int, y: Int, size: Int, c: Int, variant: Int) {
        val t = maxOf(2, size / 5)
        rect(px, w, h, x, y, size * 2 / 3, t, c)
        rect(px, w, h, x + (variant % 3) * size / 4, y, t, size, c)
        rect(px, w, h, x, y + size - t, size * 2 / 3, t, c)
    }

    private fun rect(px: IntArray, w: Int, h: Int, x: Int, y: Int, rw: Int, rh: Int, c: Int) {
        for (yy in maxOf(0, y) until minOf(h, y + rh)) for (xx in maxOf(0, x) until minOf(w, x + rw)) px[yy * w + xx] = c
    }

    private fun circle(px: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Int, c: Int) {
        for (yy in maxOf(0, cy - r) until minOf(h, cy + r)) for (xx in maxOf(0, cx - r) until minOf(w, cx + r)) {
            val dx = (xx - cx).toDouble(); val dy = (yy - cy).toDouble()
            if (sqrt(dx * dx + dy * dy) < r) px[yy * w + xx] = c
        }
    }

    private fun grey(v: Int): Int { val c = v.coerceIn(0, 255); return (0xff shl 24) or (c shl 16) or (c shl 8) or c }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((((a shr s) and 0xff) * (1 - t)) + (((b shr s) and 0xff) * t)).toInt()
        return (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    companion object {
        private fun c(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        val THEMES = listOf(
            BoardTheme("green", c(235, 236, 208), c(115, 149, 82), c(245, 246, 130), c(185, 202, 67), c(48, 46, 43)),
            BoardTheme("brown", c(240, 217, 181), c(181, 136, 99), c(205, 210, 106), c(170, 162, 58), c(22, 21, 18)),
            BoardTheme("blue", c(222, 227, 230), c(140, 162, 173), c(195, 216, 135), c(150, 180, 110), c(38, 36, 33)),
            BoardTheme("grey", c(220, 220, 220), c(150, 150, 150), c(240, 220, 140), c(190, 170, 90), c(30, 30, 30)),
        )
    }
}
