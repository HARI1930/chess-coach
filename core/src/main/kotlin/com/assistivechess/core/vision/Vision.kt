package com.assistivechess.core.vision

import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** A captured screen frame in ARGB_8888 (0xAARRGGBB), row-major. */
class RgbFrame(val width: Int, val height: Int, val pixels: IntArray) {
    init { require(pixels.size == width * height) }

    fun at(x: Int, y: Int): Int = pixels[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]

    fun luma(x: Int, y: Int): Int = lumaOf(at(x, y))

    /** Copy of a rectangular region (used for the "what the coach sees" preview). */
    fun crop(left: Int, top: Int, w: Int, h: Int): RgbFrame {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) out[y * w + x] = at(left + x, top + y)
        return RgbFrame(w, h, out)
    }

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
 * best matches a two-tone checker pattern. Samples near the corners of each
 * square (where pieces rarely reach) at several depths and takes a robust median.
 */
object BoardLocator {

    fun locate(frame: RgbFrame, minFraction: Float = 0.45f, hint: BoardRect? = null): BoardRect? {
        val luma = IntArray(frame.width * frame.height) { RgbFrame.lumaOf(frame.pixels[it]) }
        val w = frame.width; val h = frame.height
        if (hint != null && hint.left >= 0 && hint.top >= 0 && hint.left + hint.size <= w && hint.top + hint.size <= h) {
            // Cheap path: re-check a known rectangle and its close neighbours.
            val r = refine(luma, w, h, hint, 3)
            if (r.second >= MIN_SCORE) return r.first
        }
        val maxSize = minOf(w, h)
        val minSize = (maxSize * minFraction).toInt()
        val coarse = maxOf(2, maxSize / 100)
        var best: BoardRect? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var size = maxSize
        while (size >= minSize) {
            var top = 0
            while (top + size <= h) {
                var left = 0
                while (left + size <= w) {
                    val s = score(luma, w, h, left, top, size, fast = true)
                    if (s > bestScore + 0.5f) { bestScore = s; best = BoardRect(left, top, size) }
                    left += coarse
                }
                top += coarse
            }
            size -= coarse
        }
        val found = best ?: return null
        val (rect, sc) = refine(luma, w, h, found, coarse + 1)
        return if (sc >= MIN_SCORE) rect else null
    }

    private fun refine(luma: IntArray, w: Int, h: Int, start: BoardRect, range: Int): Pair<BoardRect, Float> {
        var rect = start
        var bestScore = score(luma, w, h, start.left, start.top, start.size, fast = false)
        for (ds in -range..range) for (dt in -range..range) for (dl in -range..range) {
            val r = BoardRect(start.left + dl, start.top + dt, start.size + ds)
            if (r.left < 0 || r.top < 0 || r.left + r.size > w || r.top + r.size > h || r.size < 64) continue
            val s = score(luma, w, h, r.left, r.top, r.size, fast = false)
            if (s > bestScore) { bestScore = s; rect = r }
        }
        return rect to bestScore
    }

    fun score(frame: RgbFrame, left: Int, top: Int, size: Int): Float {
        val luma = IntArray(frame.width * frame.height) { RgbFrame.lumaOf(frame.pixels[it]) }
        return score(luma, frame.width, frame.height, left, top, size, fast = false)
    }

    /** Contrast between light and dark squares minus their spread. Higher is better. */
    private fun score(luma: IntArray, w: Int, h: Int, left: Int, top: Int, size: Int, fast: Boolean): Float {
        val sq = size / 8f
        var sumL = 0f; var sumD = 0f; var sqL = 0f; var sqD = 0f
        val insets = if (fast) FAST_INSETS else FINE_INSETS
        val v = IntArray(insets.size * 4)
        for (r in 0 until 8) for (c in 0 until 8) {
            val x0 = left + c * sq; val y0 = top + r * sq
            var k = 0
            for (i in insets) {
                val lo = i; val hi = 1f - i
                v[k++] = px(luma, w, h, x0 + sq * lo, y0 + sq * lo)
                v[k++] = px(luma, w, h, x0 + sq * hi, y0 + sq * lo)
                v[k++] = px(luma, w, h, x0 + sq * lo, y0 + sq * hi)
                v[k++] = px(luma, w, h, x0 + sq * hi, y0 + sq * hi)
            }
            v.sort()
            val m = (v[v.size / 2 - 1] + v[v.size / 2]) / 2f
            if ((r + c) % 2 == 0) { sumL += m; sqL += m * m } else { sumD += m; sqD += m * m }
        }
        val mL = sumL / 32; val mD = sumD / 32
        val sdL = sqrt(maxOf(0f, sqL / 32 - mL * mL)); val sdD = sqrt(maxOf(0f, sqD / 32 - mD * mD))
        return abs(mL - mD) - 1.5f * (sdL + sdD)
    }

    private fun px(luma: IntArray, w: Int, h: Int, x: Float, y: Float): Int =
        luma[y.toInt().coerceIn(0, h - 1) * w + x.toInt().coerceIn(0, w - 1)]

    // A grid that is off by even a couple of pixels lands some of these samples
    // in neighbouring squares, so the score falls sharply.
    private val FAST_INSETS = floatArrayOf(0.06f)
    private val FINE_INSETS = floatArrayOf(0.03f, 0.07f, 0.11f)
    private const val MIN_SCORE = 20f
}

/** Foreground mask + colour statistics for one square. [fine] is the 48x48 filled silhouette. */
class SquarePatch(val mask: FloatArray, val fgFraction: Float, val fgLuma: Float, val fine: FloatArray = FloatArray(0))

object PatchExtractor {
    /** Template resolution (cells per side). */
    const val G = 16
    /** Sampling resolution: dense enough that thin piece outlines form closed walls. */
    private const val H = 48
    private const val F = H / G

    fun extract(frame: RgbFrame, rect: BoardRect, row: Int, col: Int): SquarePatch {
        val sq = rect.square
        val inset = sq * 0.08f
        val x0 = rect.left + col * sq + inset
        val y0 = rect.top + row * sq + inset
        val span = sq - 2 * inset
        val colors = IntArray(H * H)
        for (j in 0 until H) for (i in 0 until H) {
            colors[j * H + i] = frame.at((x0 + (i + 0.5f) * span / H).toInt(), (y0 + (j + 0.5f) * span / H).toInt())
        }
        val bg = borderMedian(colors)
        val fine = FloatArray(H * H)
        for (k in colors.indices) fine[k] = ((RgbFrame.dist(colors[k], bg) - 22f) / 30f).coerceIn(0f, 1f)

        // Fill the silhouette: cells enclosed by the outline belong to the piece even
        // when they match the square colour (a white piece on a light square).
        val enclosed = enclosedCells(fine)
        for (k in fine.indices) if (enclosed[k]) fine[k] = 1f
        keepLargestBlob(fine)

        // Colour from the body (enclosed or solid foreground), not the outline.
        val body = ArrayList<Int>()
        for (j in 1 until H - 1) for (i in 1 until H - 1) {
            val k = j * H + i
            val solid = fine[k] > 0.6f && fine[k - 1] > 0.6f && fine[k + 1] > 0.6f && fine[k - H] > 0.6f && fine[k + H] > 0.6f
            if (enclosed[k] || solid) body += RgbFrame.lumaOf(colors[k])
        }
        val luma = if (body.size >= 9) body.sorted()[body.size / 2].toFloat() else {
            val any = colors.indices.filter { fine[it] > 0.5f }.map { RgbFrame.lumaOf(colors[it]) }.sorted()
            if (any.isEmpty()) -1f else any[any.size / 2].toFloat()
        }

        // Average down to the template grid.
        val mask = FloatArray(G * G)
        var fg = 0f
        for (j in 0 until G) for (i in 0 until G) {
            var s = 0f
            for (dy in 0 until F) for (dx in 0 until F) s += fine[(j * F + dy) * H + i * F + dx]
            val m = s / (F * F)
            mask[j * G + i] = m
            fg += m
        }
        return SquarePatch(mask, fg / (G * G), luma, fine)
    }

    /** Side length of [SquarePatch.fine]. */
    const val FINE = H

    /**
     * Keeps only the largest connected blob: coordinate labels in the square's
     * corner, stray specks and detached badges are not part of the piece.
     */
    private fun keepLargestBlob(fine: FloatArray) {
        val label = IntArray(H * H)
        val stack = IntArray(H * H)
        var next = 0; var bestLabel = 0; var bestSize = 0
        for (start in fine.indices) {
            if (fine[start] <= 0.5f || label[start] != 0) continue
            next++
            var sp = 0; var size = 0
            stack[sp++] = start; label[start] = next
            while (sp > 0) {
                val k = stack[--sp]; size++
                val x = k % H; val y = k / H
                for ((nx, ny) in arrayOf(x - 1 to y, x + 1 to y, x to y - 1, x to y + 1)) {
                    if (nx !in 0 until H || ny !in 0 until H) continue
                    val nk = ny * H + nx
                    if (fine[nk] > 0.5f && label[nk] == 0) { label[nk] = next; stack[sp++] = nk }
                }
            }
            if (size > bestSize) { bestSize = size; bestLabel = next }
        }
        if (bestLabel == 0) return
        for (k in fine.indices) if (fine[k] > 0.5f && label[k] != bestLabel) fine[k] = 0f else if (fine[k] <= 0.5f) fine[k] = minOf(fine[k], 0.5f)
    }

    /** Background cells not reachable from the patch border (flood fill), i.e. inside an outline. */
    private fun enclosedCells(mask: FloatArray): BooleanArray {
        val wall = BooleanArray(H * H) { mask[it] > 0.3f }
        val reached = BooleanArray(H * H)
        val queue = IntArray(H * H)
        var head = 0; var tail = 0
        for (i in 0 until H) for (k in intArrayOf(i, (H - 1) * H + i, i * H, i * H + H - 1)) {
            if (!wall[k] && !reached[k]) { reached[k] = true; queue[tail++] = k }
        }
        while (head < tail) {
            val k = queue[head++]
            val x = k % H; val y = k / H
            if (x > 0 && !wall[k - 1] && !reached[k - 1]) { reached[k - 1] = true; queue[tail++] = k - 1 }
            if (x < H - 1 && !wall[k + 1] && !reached[k + 1]) { reached[k + 1] = true; queue[tail++] = k + 1 }
            if (y > 0 && !wall[k - H] && !reached[k - H]) { reached[k - H] = true; queue[tail++] = k - H }
            if (y < H - 1 && !wall[k + H] && !reached[k + H]) { reached[k + H] = true; queue[tail++] = k + H }
        }
        return BooleanArray(H * H) { !wall[it] && !reached[it] }
    }

    private fun borderMedian(colors: IntArray): Int {
        val ring = ArrayList<Int>(4 * H)
        for (i in 0 until H) { ring += colors[i]; ring += colors[(H - 1) * H + i] }
        for (j in 1 until H - 1) { ring += colors[j * H]; ring += colors[j * H + H - 1] }
        fun med(shift: Int): Int = ring.map { (it shr shift) and 0xff }.sorted()[ring.size / 2]
        return (0xff shl 24) or (med(16) shl 16) or (med(8) shl 8) or med(0)
    }
}

/**
 * What the recogniser learned about one board style. Templates are piece
 * silhouettes (colour-independent); colour comes from interior brightness.
 */
class Calibration(
    val rect: BoardRect,
    val whiteAtBottom: Boolean,
    templates: List<Pair<PieceType, FloatArray>>,
    val emptyThreshold: Float,
    val whiteLuma: Float,
    val blackLuma: Float,
) {
    private val base = templates.toList()
    private val learned = ArrayList<Pair<PieceType, FloatArray>>()

    val templates: List<Pair<PieceType, FloatArray>> @Synchronized get() = base + learned

    /** Board square shown at screen cell (row 0 = top). */
    fun squareAt(row: Int, col: Int): Int = if (whiteAtBottom) Sq.of(col, 7 - row) else Sq.of(7 - col, row)

    /** Screen cell (row, col) that shows board square [sq]. */
    fun cellOf(sq: Int): Pair<Int, Int> =
        if (whiteAtBottom) (7 - Sq.rank(sq)) to Sq.file(sq) else Sq.rank(sq) to (7 - Sq.file(sq))

    val bottomSide: Side get() = if (whiteAtBottom) Side.WHITE else Side.BLACK

    fun withRect(newRect: BoardRect, newWhiteAtBottom: Boolean) =
        Calibration(newRect, newWhiteAtBottom, templates, emptyThreshold, whiteLuma, blackLuma)

    /** Adds a confirmed example (e.g. the piece that just moved). Keeps the newest few per type. */
    @Synchronized
    fun learn(type: PieceType, mask: FloatArray) {
        learned += type to mask.copyOf()
        val ofType = learned.filter { it.first == type }
        if (ofType.size > MAX_LEARNED_PER_TYPE) learned.remove(ofType.first())
    }

    private companion object { const val MAX_LEARNED_PER_TYPE = 6 }
}

sealed class CalibrationResult {
    data class Success(val calibration: Calibration) : CalibrationResult()
    data class Failure(val reason: String, val boardFound: Boolean) : CalibrationResult()
}

object Calibrator {

    fun fromStartPosition(frame: RgbFrame, knownRect: BoardRect? = null): CalibrationResult {
        val rect = knownRect ?: BoardLocator.locate(frame)
            ?: return CalibrationResult.Failure("I can't find a chessboard on the screen yet.", false)
        val patches = Array(8) { r -> Array(8) { c -> PatchExtractor.extract(frame, rect, r, c) } }
        val middle = (2..5).flatMap { r -> (0..7).map { c -> patches[r][c] } }
        val occupied = listOf(0, 1, 6, 7).flatMap { r -> (0..7).map { c -> patches[r][c] } }
        val maxEmpty = middle.maxOf { it.fgFraction }
        val minOcc = occupied.minOf { it.fgFraction }
        if (minOcc <= maxEmpty * 1.3f + 0.01f) {
            return CalibrationResult.Failure("I can see the board. To learn this piece style, show the starting position once: start a new game.", true)
        }
        val topLuma = (0..1).flatMap { r -> (0..7).map { c -> patches[r][c].fgLuma } }.average()
        val bottomLuma = (6..7).flatMap { r -> (0..7).map { c -> patches[r][c].fgLuma } }.average()
        val whiteAtBottom = bottomLuma > topLuma
        val start = Position.start()

        val templates = ArrayList<Pair<PieceType, FloatArray>>()
        val whiteL = ArrayList<Float>(); val blackL = ArrayList<Float>()
        for (r in listOf(0, 1, 6, 7)) for (c in 0..7) {
            val sq = if (whiteAtBottom) Sq.of(c, 7 - r) else Sq.of(7 - c, r)
            val piece = start[sq]!!
            templates += piece.type to patches[r][c].mask
            (if (piece.side == Side.WHITE) whiteL else blackL) += patches[r][c].fgLuma
        }
        val wl = whiteL.average().toFloat(); val bl = blackL.average().toFloat()
        if (abs(wl - bl) < 25f) return CalibrationResult.Failure("I can't tell the white pieces from the black ones on this board.", true)
        return CalibrationResult.Success(Calibration(rect, whiteAtBottom, templates, (maxEmpty + minOcc) / 2f, wl, bl))
    }

    /**
     * Outline measurements of one occupied square at fine (48x48) resolution, used to
     * name pieces without templates. All are ratios, so they don't depend on screen size.
     */
    private class Shape(val row: Int, val col: Int, val patch: SquarePatch) {
        /** Height of the piece as a share of the square. */
        val height: Float
        /** Width of the top 12% of the piece relative to its widest row (flat rook top vs pointed bishop). */
        val topWidth: Float
        /** Share of the silhouette with no mirror partner around its own centre line (knights are lopsided). */
        val asym: Float
        val area: Float get() = patch.fgFraction

        init {
            val n = PatchExtractor.FINE
            val m = patch.fine
            val w = IntArray(n) { y -> (0 until n).count { x -> m[y * n + x] > 0.5f } }
            val top = w.indexOfFirst { it > 0 }.coerceAtLeast(0)
            val bottom = w.indexOfLast { it > 0 }.coerceAtLeast(top)
            height = (bottom - top + 1).toFloat() / n
            val maxW = maxOf(1, w.max()).toFloat()
            val band = maxOf(1, ((bottom - top + 1) * 0.12f).toInt())
            topWidth = (top until minOf(n, top + band)).map { w[it] }.average().toFloat() / maxW
            var sx = 0f; var cnt = 0
            for (y in 0 until n) for (x in 0 until n) if (m[y * n + x] > 0.5f) { sx += x; cnt++ }
            val cx = if (cnt > 0) sx / cnt else n / 2f
            var mis = 0
            for (y in 0 until n) for (x in 0 until n) {
                if (m[y * n + x] <= 0.5f) continue
                val mx = Math.round(2 * cx - x)
                if (mx !in 0 until n || m[y * n + mx] <= 0.5f) mis++
            }
            asym = mis / maxOf(1f, cnt.toFloat())
        }
    }

    /**
     * Learns the piece style from ANY position (a game in progress, a puzzle, a
     * finished game). Pieces are named by general outline rules that hold for
     * standard piece sets: pawns are the shortest with a narrow head, rooks have a
     * flat wide top, knights are lopsided, bishops have a narrow point, queens a
     * wide crown, and each side's largest remaining piece is its king. Colours come
     * from brightness, orientation from where each side's pawns stand. The result
     * must form a legal position, otherwise it is rejected.
     */
    fun fromAnyPosition(frame: RgbFrame, knownRect: BoardRect? = null): CalibrationResult {
        val rect = knownRect ?: BoardLocator.locate(frame)
            ?: return CalibrationResult.Failure("I can't find a chessboard on the screen yet.", false)
        val patches = Array(8) { r -> Array(8) { c -> PatchExtractor.extract(frame, rect, r, c) } }
        val all = patches.flatten()

        // Occupied squares: split foreground amounts into two groups (Otsu).
        val emptyThr = maxOf(0.08f, otsu(all.map { it.fgFraction }))
        val shapes = ArrayList<Shape>()
        for (r in 0 until 8) for (c in 0 until 8) if (patches[r][c].fgFraction >= emptyThr && patches[r][c].fgLuma >= 0) shapes += Shape(r, c, patches[r][c])
        if (shapes.size < 3) return CalibrationResult.Failure("I can see the board but not enough pieces on it.", true)

        // Colour: brightness of the piece body splits into two groups.
        val lumaThr = otsu(shapes.map { it.patch.fgLuma })
        val light = shapes.filter { it.patch.fgLuma >= lumaThr }
        val darkSet = shapes.filter { it.patch.fgLuma < lumaThr }
        if (light.isEmpty() || darkSet.isEmpty()) return CalibrationResult.Failure("I can't tell the white pieces from the black ones yet.", true)
        val wl = light.map { it.patch.fgLuma }.average().toFloat()
        val bl = darkSet.map { it.patch.fgLuma }.average().toFloat()
        if (wl - bl < 40f) return CalibrationResult.Failure("I can't tell the white pieces from the black ones yet.", true)

        // Name the pieces. Pawns: clearly the shortest pieces, without a flat top.
        val hMax = shapes.maxOf { it.height }
        val hMin = shapes.minOf { it.height }
        val type = HashMap<Shape, PieceType>()
        for (s in shapes) if (s.height <= hMin + 0.045f && s.height <= hMax - 0.08f && s.topWidth < 0.55f) type[s] = PieceType.PAWN
        for (side in listOf(light, darkSet)) {
            val rest = side.filter { it !in type }
            // King: each side's biggest piece (a narrow cross on top counts in its favour).
            val king = rest.maxByOrNull { it.area - 0.3f * it.topWidth }
                ?: return CalibrationResult.Failure("I can't find both kings yet.", true)
            type[king] = PieceType.KING
            for (s in rest) if (s != king) {
                val rel = s.area / maxOf(0.01f, king.area)
                type[s] = when {
                    s.topWidth >= 0.45f && rel <= 0.78f -> PieceType.ROOK
                    s.asym >= 0.13f -> PieceType.KNIGHT
                    (rel - 0.74f) * 5f + (s.topWidth - 0.31f) * 6f > 0f -> PieceType.QUEEN
                    else -> PieceType.BISHOP
                }
            }
        }

        // Orientation: White's pawns stand lower on the screen when White is at the bottom.
        fun avgRow(list: List<Shape>, t: PieceType) = list.filter { type[it] == t }.map { it.row }.average()
        val wp = avgRow(light, PieceType.PAWN); val bp = avgRow(darkSet, PieceType.PAWN)
        val whiteAtBottom = if (!wp.isNaN() && !bp.isNaN()) wp > bp else avgRow(light, PieceType.KING) > avgRow(darkSet, PieceType.KING)

        val templates = shapes.map { type[it]!! to it.patch.mask }
        val cal = Calibration(rect, whiteAtBottom, templates, emptyThr, wl, bl)

        // Sanity check: the named pieces must make a legal position.
        val grid = arrayOfNulls<Piece>(64)
        for (s in shapes) grid[cal.squareAt(s.row, s.col)] = Piece(if (s in light) Side.WHITE else Side.BLACK, type[s]!!)
        val legal = listOf(Side.WHITE, Side.BLACK).any { side ->
            val p = Position(grid, side, com.assistivechess.core.chess.CastlingRights.NONE, null, 0, 1)
            com.assistivechess.core.chess.Fen.isValid(p.toFen())
        }
        if (!legal) return CalibrationResult.Failure("I can see the board but couldn't read the pieces with confidence. Start a new game once and I'll learn them.", true)
        return CalibrationResult.Success(cal)
    }

    /** Otsu's threshold: the split that best separates values into two groups. */
    private fun otsu(values: List<Float>): Float {
        if (values.size < 2) return values.firstOrNull() ?: 0f
        val sorted = values.sorted()
        var best = sorted[0]; var bestScore = -1.0
        for (i in 1 until sorted.size) {
            val lo = sorted.subList(0, i); val hi = sorted.subList(i, sorted.size)
            val ml = lo.average(); val mh = hi.average()
            val score = lo.size.toDouble() * hi.size * (mh - ml) * (mh - ml)
            if (score > bestScore) { bestScore = score; best = (sorted[i - 1] + sorted[i]) / 2f }
        }
        return best
    }

    /**
     * Re-use saved templates on a board that is not at the start (a puzzle or a
     * game in progress): locate the board, then pick the orientation in which
     * white pawns sit lower than black pawns.
     */
    fun reuse(frame: RgbFrame, saved: Calibration, knownRect: BoardRect? = null): CalibrationResult {
        val rect = knownRect ?: BoardLocator.locate(frame, hint = saved.rect)
            ?: return CalibrationResult.Failure("I can't find a chessboard on the screen yet.", false)
        val grid = BoardRecognizer(saved.withRect(rect, true)).recognize(frame).grid
        var wSum = 0.0; var wN = 0; var bSum = 0.0; var bN = 0
        var wkRank = 0; var bkRank = 7
        for (sq in 0 until 64) {
            val p = grid[sq] ?: continue
            if (p.type == PieceType.PAWN) { if (p.side == Side.WHITE) { wSum += Sq.rank(sq); wN++ } else { bSum += Sq.rank(sq); bN++ } }
            if (p.type == PieceType.KING) { if (p.side == Side.WHITE) wkRank = Sq.rank(sq) else bkRank = Sq.rank(sq) }
        }
        val whiteLower = if (wN > 0 && bN > 0) wSum / wN < bSum / bN else wkRank <= bkRank
        return CalibrationResult.Success(saved.withRect(rect, whiteLower))
    }
}

/**
 * Per-square evidence. [cost] is a negative log-likelihood: low = the square
 * looks like that piece (or empty). The tracker compares whole legal positions
 * against these costs, so a single misread square can't derail move detection.
 */
class Recognition(val grid: Array<Piece?>, private val costs: Array<FloatArray>, val patches: Array<SquarePatch>?) {

    fun cost(sq: Int, piece: Piece?): Float = costs[sq][index(piece)]

    fun totalCost(position: Position): Float {
        var s = 0f
        for (sq in 0 until 64) s += costs[sq][index(position[sq])]
        return s
    }

    fun totalCost(grid: Array<Piece?>): Float {
        var s = 0f
        for (sq in 0 until 64) s += costs[sq][index(grid[sq])]
        return s
    }

    /** Labels for [sq] ordered from most to least likely, with their costs. */
    fun ranked(sq: Int): List<Pair<Piece?, Float>> =
        costs[sq].withIndex().sortedBy { it.value }.map { pieceOf(it.index) to it.value }

    /** 0..1, share of squares read with a clear margin. */
    val confidence: Float by lazy {
        var clear = 0
        for (sq in 0 until 64) {
            val sorted = costs[sq].sorted()
            if (sorted[1] - sorted[0] > 1.0f) clear++
        }
        clear / 64f
    }

    companion object {
        fun index(p: Piece?): Int = if (p == null) 0 else 1 + (if (p.side == Side.WHITE) 0 else 6) + p.type.ordinal

        fun pieceOf(i: Int): Piece? = if (i == 0) null else Piece(if (i <= 6) Side.WHITE else Side.BLACK, PieceType.entries[(i - 1) % 6])

        /** Certain evidence from a known grid (simulator and tests). */
        fun exact(grid: Array<Piece?>): Recognition {
            val costs = Array(64) { sq -> FloatArray(13) { i -> if (pieceOf(i) == grid[sq]) 0f else 6f } }
            return Recognition(grid.copyOf(), costs, null)
        }
    }
}

class BoardRecognizer(val calibration: Calibration) {

    fun recognize(frame: RgbFrame): Recognition {
        val cal = calibration
        val grid = arrayOfNulls<Piece>(64)
        val costs = Array(64) { FloatArray(13) }
        val patches = arrayOfNulls<SquarePatch>(64)
        val templates = cal.templates
        val lumaMid = (cal.whiteLuma + cal.blackLuma) / 2f
        val lumaHalf = maxOf(10f, abs(cal.whiteLuma - cal.blackLuma) / 2f)
        val whiteBrighter = cal.whiteLuma > cal.blackLuma
        for (r in 0 until 8) for (c in 0 until 8) {
            val patch = PatchExtractor.extract(frame, cal.rect, r, c)
            val sq = cal.squareAt(r, c)
            patches[sq] = patch
            val row = costs[sq]

            // Occupancy.
            val occ = (patch.fgFraction - cal.emptyThreshold) / maxOf(cal.emptyThreshold, 0.02f)
            val pOcc = sigmoid(occ * 4f)
            row[0] = nll(1f - pOcc)
            val occCost = nll(pOcc)

            // Colour.
            var z = if (patch.fgLuma < 0) 0f else (patch.fgLuma - lumaMid) / lumaHalf
            if (!whiteBrighter) z = -z
            val pWhite = sigmoid(z * 3f)

            // Shape: best distance per piece type, tolerant to a one-cell shift.
            val dist = FloatArray(6) { Float.MAX_VALUE }
            for ((type, tmpl) in templates) {
                val d = shiftedL1(patch.mask, tmpl)
                if (d < dist[type.ordinal]) dist[type.ordinal] = d
            }
            val best = dist.min()
            val w = FloatArray(6) { if (dist[it] == Float.MAX_VALUE) 0f else exp(-(dist[it] - best) / TAU) }
            val z2 = w.sum()
            for (t in 0 until 6) {
                val typeCost = nll(w[t] / z2)
                row[1 + t] = occCost + nll(pWhite) + typeCost
                row[7 + t] = occCost + nll(1f - pWhite) + typeCost
            }
            var bi = 0
            for (i in 1 until 13) if (row[i] < row[bi]) bi = i
            grid[sq] = Recognition.pieceOf(bi)
        }
        @Suppress("UNCHECKED_CAST")
        return Recognition(grid, costs, patches as Array<SquarePatch>)
    }

    private fun shiftedL1(a: FloatArray, b: FloatArray): Float {
        val g = PatchExtractor.G
        var best = Float.MAX_VALUE
        for (dy in -1..1) for (dx in -1..1) {
            var s = 0f
            for (y in 1 until g - 1) {
                val ya = y * g; val yb = (y + dy) * g + dx
                for (x in 1 until g - 1) s += abs(a[ya + x] - b[yb + x])
            }
            if (s < best) best = s
        }
        return best / ((g - 2) * (g - 2))
    }

    private fun sigmoid(x: Float): Float = 1f / (1f + exp(-x))
    private fun nll(p: Float): Float = -ln(p.coerceIn(0.002f, 1f))

    private companion object { const val TAU = 0.025f }
}

/** Plain-text (de)serialisation so the app can keep templates between sessions. */
object CalibrationCodec {
    fun encode(c: Calibration): String = buildString {
        appendLine("v2")
        appendLine("${c.rect.left} ${c.rect.top} ${c.rect.size} ${c.whiteAtBottom} ${c.emptyThreshold} ${c.whiteLuma} ${c.blackLuma}")
        for ((t, m) in c.templates) appendLine("${t.symbol} " + m.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it) })
    }

    fun decode(text: String): Calibration? = try {
        val lines = text.lines().filter { it.isNotBlank() }
        require(lines.first() == "v2")
        val h = lines[1].split(' ')
        val templates = lines.drop(2).map { line ->
            val type = PieceType.fromSymbol(line[0])!!
            val mask = line.substring(2).split(',').map { it.toFloat() }.toFloatArray()
            require(mask.size == PatchExtractor.G * PatchExtractor.G)
            type to mask
        }
        require(templates.isNotEmpty())
        Calibration(BoardRect(h[0].toInt(), h[1].toInt(), h[2].toInt()), h[3].toBoolean(), templates, h[4].toFloat(), h[5].toFloat(), h[6].toFloat())
    } catch (_: Exception) { null }
}
