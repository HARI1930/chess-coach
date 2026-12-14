package com.assistivechess.core.vision

import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq
import kotlin.math.abs
import kotlin.math.sqrt

/** A captured screen frame in ARGB_8888 (0xAARRGGBB), row-major. */
class RgbFrame(val width: Int, val height: Int, val pixels: IntArray) {
    init { require(pixels.size == width * height) }

    fun at(x: Int, y: Int): Int = pixels[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]

    fun luma(x: Int, y: Int): Int = lumaOf(at(x, y))

    companion object {
        fun lumaOf(c: Int): Int = (((c shr 16) and 0xff) * 299 + ((c shr 8) and 0xff) * 587 + (c and 0xff) * 114) / 1000
        fun dist(a: Int, b: Int): Float {
            val dr = ((a shr 16) and 0xff) - ((b shr 16) and 0xff)
            val dg = ((a shr 8) and 0xff) - ((b shr 8) and 0xff)
            val db = (a and 0xff) - (b and 0xff)
            return sqrt((dr * dr + dg * dg + db * db).toFloat())
        }
    }
}

/** Square board region on screen, in frame pixels. */
data class BoardRect(val left: Int, val top: Int, val size: Int) {
    val square: Float get() = size / 8f
}

/**
 * Finds the chessboard by searching for the square region whose 8x8 grid
 * best matches a two-tone checker pattern. Samples the corners of each
 * square, where pieces rarely reach, and takes a robust median.
 */
object BoardLocator {

    fun locate(frame: RgbFrame, minFraction: Float = 0.5f): BoardRect? {
        val w = frame.width; val h = frame.height
        val maxSize = minOf(w, h)
        val minSize = (maxSize * minFraction).toInt()
        val coarse = maxOf(2, maxSize / 100)
        var best: Pair<BoardRect, Float>? = null
        var size = maxSize
        while (size >= minSize) {
            var top = 0
            while (top + size <= h) {
                var left = 0
                while (left + size <= w) {
                    val s = score(frame, left, top, size)
                    if (best == null || s > best.second + 0.5f) best = BoardRect(left, top, size) to s
                    left += coarse
                }
                top += coarse
            }
            size -= coarse
        }
        var (rect, bestScore) = best ?: return null
        // Refine around the coarse optimum.
        for (ds in -coarse..coarse) for (dt in -coarse..coarse) for (dl in -coarse..coarse) {
            val r = BoardRect(rect.left + dl, rect.top + dt, rect.size + ds)
            if (r.left < 0 || r.top < 0 || r.left + r.size > w || r.top + r.size > h) continue
            val s = score(frame, r.left, r.top, r.size)
            if (s > bestScore) { bestScore = s; rect = r }
        }
        return if (bestScore >= MIN_SCORE) rect else null
    }

    /** Contrast between light and dark squares minus their spread. Higher is better. */
    fun score(frame: RgbFrame, left: Int, top: Int, size: Int): Float {
        val sq = size / 8f
        var sumL = 0f; var sumD = 0f; var sqL = 0f; var sqD = 0f
        val v = IntArray(4)
        for (r in 0 until 8) for (c in 0 until 8) {
            val x0 = left + c * sq; val y0 = top + r * sq
            v[0] = frame.luma((x0 + sq * LO).toInt(), (y0 + sq * LO).toInt())
            v[1] = frame.luma((x0 + sq * HI).toInt(), (y0 + sq * LO).toInt())
            v[2] = frame.luma((x0 + sq * LO).toInt(), (y0 + sq * HI).toInt())
            v[3] = frame.luma((x0 + sq * HI).toInt(), (y0 + sq * HI).toInt())
            v.sort()
            val m = (v[1] + v[2]) / 2f
            if ((r + c) % 2 == 0) { sumL += m; sqL += m * m } else { sumD += m; sqD += m * m }
        }
        val mL = sumL / 32; val mD = sumD / 32
        val sdL = sqrt(maxOf(0f, sqL / 32 - mL * mL)); val sdD = sqrt(maxOf(0f, sqD / 32 - mD * mD))
        return abs(mL - mD) - 1.5f * (sdL + sdD)
    }

    // Sample close to the square corners: a grid that is off by even a few
    // pixels then lands in neighbouring squares and the score drops sharply.
    private const val LO = 0.06f
    private const val HI = 0.94f
    private const val MIN_SCORE = 25f
}

/** Foreground mask + colour statistics for one square. */
class SquarePatch(val mask: FloatArray, val fgFraction: Float, val fgLuma: Float)

object PatchExtractor {
    const val G = 16

    fun extract(frame: RgbFrame, rect: BoardRect, row: Int, col: Int): SquarePatch {
        val sq = rect.square
        val inset = sq * 0.06f
        val x0 = rect.left + col * sq + inset
        val y0 = rect.top + row * sq + inset
        val span = sq - 2 * inset
        val colors = IntArray(G * G)
        for (j in 0 until G) for (i in 0 until G) {
            colors[j * G + i] = frame.at((x0 + (i + 0.5f) * span / G).toInt(), (y0 + (j + 0.5f) * span / G).toInt())
        }
        val bg = borderMedian(colors)
        val mask = FloatArray(G * G)
        var fg = 0f; var lumaSum = 0f; var lumaW = 0f
        for (k in colors.indices) {
            val d = RgbFrame.dist(colors[k], bg)
            val m = ((d - 18f) / 30f).coerceIn(0f, 1f)
            mask[k] = m
            fg += m
            if (m > 0.5f) { lumaSum += RgbFrame.lumaOf(colors[k]); lumaW += 1f }
        }
        return SquarePatch(mask, fg / (G * G), if (lumaW > 0) lumaSum / lumaW else -1f)
    }

    private fun borderMedian(colors: IntArray): Int {
        val ring = ArrayList<Int>()
        for (i in 0 until G) { ring += colors[i]; ring += colors[(G - 1) * G + i] }
        for (j in 1 until G - 1) { ring += colors[j * G]; ring += colors[j * G + G - 1] }
        fun med(shift: Int): Int = ring.map { (it shr shift) and 0xff }.sorted()[ring.size / 2]
        return (0xff shl 24) or (med(16) shl 16) or (med(8) shl 8) or med(0)
    }
}

/** Templates learned from a known position on screen (normally the start position). */
class Calibration(
    val rect: BoardRect,
    val whiteAtBottom: Boolean,
    val templates: List<Pair<Piece, FloatArray>>,
    val emptyThreshold: Float,
    val colorThreshold: Float,
) {
    /** Board square shown at screen cell (row 0 = top). */
    fun squareAt(row: Int, col: Int): Int = if (whiteAtBottom) Sq.of(col, 7 - row) else Sq.of(7 - col, row)

    val bottomSide: Side get() = if (whiteAtBottom) Side.WHITE else Side.BLACK

    fun withRect(newRect: BoardRect, newWhiteAtBottom: Boolean) =
        Calibration(newRect, newWhiteAtBottom, templates, emptyThreshold, colorThreshold)
}

sealed class CalibrationResult {
    data class Success(val calibration: Calibration) : CalibrationResult()
    data class Failure(val reason: String) : CalibrationResult()
}

object Calibrator {

    /** Calibrate from a frame that shows the standard starting position (either orientation). */
    fun fromStartPosition(frame: RgbFrame): CalibrationResult {
        val rect = BoardLocator.locate(frame) ?: return CalibrationResult.Failure("I could not find a chessboard on the screen.")
        val patches = Array(8) { r -> Array(8) { c -> PatchExtractor.extract(frame, rect, r, c) } }

        val middle = (2..5).flatMap { r -> (0..7).map { c -> patches[r][c] } }
        val occupied = (listOf(0, 1, 6, 7)).flatMap { r -> (0..7).map { c -> patches[r][c] } }
        val maxEmpty = middle.maxOf { it.fgFraction }
        val minOcc = occupied.minOf { it.fgFraction }
        if (minOcc <= maxEmpty * 1.3f + 0.01f) {
            return CalibrationResult.Failure("The board is not at the starting position. Start a new game, then calibrate again.")
        }
        val topLuma = (0..1).flatMap { r -> (0..7).map { c -> patches[r][c].fgLuma } }.average()
        val bottomLuma = (6..7).flatMap { r -> (0..7).map { c -> patches[r][c].fgLuma } }.average()
        val whiteAtBottom = bottomLuma > topLuma
        val start = Position.start()

        val templates = ArrayList<Pair<Piece, FloatArray>>()
        val whiteL = ArrayList<Float>(); val blackL = ArrayList<Float>()
        for (r in listOf(0, 1, 6, 7)) for (c in 0..7) {
            val sq = if (whiteAtBottom) Sq.of(c, 7 - r) else Sq.of(7 - c, r)
            val piece = start[sq] ?: return CalibrationResult.Failure("Unexpected empty square during calibration.")
            templates += piece to patches[r][c].mask
            (if (piece.side == Side.WHITE) whiteL else blackL) += patches[r][c].fgLuma
        }
        val wl = whiteL.average().toFloat(); val bl = blackL.average().toFloat()
        if (abs(wl - bl) < 25f) return CalibrationResult.Failure("I could not tell white pieces from black pieces.")
        val cal = Calibration(rect, whiteAtBottom, templates, (maxEmpty + minOcc) / 2f, (wl + bl) / 2f)
        return CalibrationResult.Success(cal)
    }

    /**
     * Re-use saved piece templates on a board that is not at the start (a puzzle):
     * locate the board again, then choose the orientation in which white pawns
     * sit lower than black pawns.
     */
    fun reuse(frame: RgbFrame, saved: Calibration): CalibrationResult {
        val rect = BoardLocator.locate(frame) ?: return CalibrationResult.Failure("I could not find a chessboard on the screen.")
        val asIs = saved.withRect(rect, true)
        val grid = BoardRecognizer(asIs).recognize(frame).grid
        var wSum = 0.0; var wN = 0; var bSum = 0.0; var bN = 0
        var wkRank = 0; var bkRank = 0
        for (sq in 0 until 64) {
            val p = grid[sq] ?: continue
            if (p.type == PieceType.PAWN) { if (p.side == Side.WHITE) { wSum += Sq.rank(sq); wN++ } else { bSum += Sq.rank(sq); bN++ } }
            if (p.type == PieceType.KING) { if (p.side == Side.WHITE) wkRank = Sq.rank(sq) else bkRank = Sq.rank(sq) }
        }
        val whiteLower = if (wN > 0 && bN > 0) wSum / wN < bSum / bN else wkRank <= bkRank
        return CalibrationResult.Success(saved.withRect(rect, whiteLower))
    }
}

data class Recognition(val grid: Array<Piece?>, val confidence: Float)

class BoardRecognizer(private val cal: Calibration) {

    fun recognize(frame: RgbFrame): Recognition {
        val grid = arrayOfNulls<Piece>(64)
        var worst = 1f
        for (r in 0 until 8) for (c in 0 until 8) {
            val patch = PatchExtractor.extract(frame, cal.rect, r, c)
            val sq = cal.squareAt(r, c)
            if (patch.fgFraction < cal.emptyThreshold) {
                worst = minOf(worst, ((cal.emptyThreshold - patch.fgFraction) / cal.emptyThreshold * 4f).coerceAtMost(1f))
                continue
            }
            val side = if (patch.fgLuma >= cal.colorThreshold) Side.WHITE else Side.BLACK
            var bestType: PieceType? = null; var bestD = Float.MAX_VALUE; var secondD = Float.MAX_VALUE
            for ((piece, tmpl) in cal.templates) {
                if (piece.side != side) continue
                val d = l1(patch.mask, tmpl)
                if (d < bestD) {
                    if (piece.type != bestType) secondD = bestD
                    bestD = d; bestType = piece.type
                } else if (d < secondD && piece.type != bestType) secondD = d
            }
            if (bestType == null) continue
            grid[sq] = Piece(side, bestType)
            val margin = if (secondD == Float.MAX_VALUE) 1f else ((secondD - bestD) / (secondD + 1e-3f) * 5f).coerceIn(0f, 1f)
            worst = minOf(worst, margin)
        }
        return Recognition(grid, worst)
    }

    private fun l1(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += abs(a[i] - b[i])
        return s / a.size
    }
}

/** Plain-text (de)serialisation so the app can save templates between sessions. */
object CalibrationCodec {
    fun encode(c: Calibration): String = buildString {
        appendLine("v1")
        appendLine("${c.rect.left} ${c.rect.top} ${c.rect.size} ${c.whiteAtBottom} ${c.emptyThreshold} ${c.colorThreshold}")
        for ((p, m) in c.templates) appendLine("${p.fenChar} " + m.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it) })
    }

    fun decode(text: String): Calibration? = try {
        val lines = text.lines().filter { it.isNotBlank() }
        require(lines.first() == "v1")
        val h = lines[1].split(' ')
        val templates = lines.drop(2).map { line ->
            val piece = Piece.fromFenChar(line[0])!!
            val mask = line.substring(2).split(',').map { it.toFloat() }.toFloatArray()
            require(mask.size == PatchExtractor.G * PatchExtractor.G)
            piece to mask
        }
        require(templates.isNotEmpty())
        Calibration(BoardRect(h[0].toInt(), h[1].toInt(), h[2].toInt()), h[3].toBoolean(), templates, h[4].toFloat(), h[5].toFloat())
    } catch (_: Exception) { null }
}
