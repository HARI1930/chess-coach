package com.assistivechess.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.PieceType
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq

/** Shared colours for a consistent dark, high-contrast look. */
object Palette {
    val bg = Color.rgb(14, 15, 19)
    val card = Color.rgb(27, 29, 36)
    val cardStroke = Color.rgb(52, 56, 68)
    val text = Color.rgb(242, 242, 245)
    val muted = Color.rgb(160, 164, 178)
    val gold = Color.rgb(255, 196, 0)
    val green = Color.rgb(88, 204, 120)
    val amber = Color.rgb(255, 170, 60)
    val red = Color.rgb(255, 99, 99)
    val light = Color.rgb(238, 238, 210)
    val dark = Color.rgb(118, 150, 86)
    val highlight = Color.argb(150, 255, 230, 80)
}

/** Distinct vibration patterns so moves can be felt without looking or listening. */
class Haptics(ctx: Context) {
    @Suppress("DEPRECATION")
    private val vib: Vibrator? = ctx.getSystemService(Vibrator::class.java)

    private fun play(timings: LongArray) {
        val v = vib ?: return
        if (!v.hasVibrator()) return
        v.vibrate(VibrationEffect.createWaveform(timings, -1))
    }

    fun tick() = play(longArrayOf(0, 35))
    fun yourTurn() = play(longArrayOf(0, 40, 90, 40))
    fun warning() = play(longArrayOf(0, 300))
    fun gameOver() = play(longArrayOf(0, 80, 80, 80, 80, 200))
}

/**
 * Small board drawing of what the coach currently reads. Lets a sighted helper
 * check at a glance that the coach sees the same position as the chess app.
 */
class MiniBoardView(ctx: Context) : View(ctx) {
    private var grid: Array<Piece?>? = null
    private var whiteAtBottom = true
    private var lastMove: Move? = null
    private val sqPaint = Paint()
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; style = Paint.Style.STROKE }
    private val emptyText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Palette.muted }

    init {
        contentDescription = "Board as the coach reads it. Not available yet."
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun update(g: Array<Piece?>?, whiteBottom: Boolean, last: Move?) {
        grid = g?.copyOf(); whiteAtBottom = whiteBottom; lastMove = last
        contentDescription = if (g == null) "Board as the coach reads it. Not available yet." else "Board as the coach reads it. Use the Board button to hear every piece."
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) w else minOf(w, h)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = width / 8f
        val g = grid
        for (row in 0 until 8) for (col in 0 until 8) {
            val sq = if (whiteAtBottom) Sq.of(col, 7 - row) else Sq.of(7 - col, row)
            sqPaint.color = if ((row + col) % 2 == 0) Palette.light else Palette.dark
            val r = RectF(col * s, row * s, (col + 1) * s, (row + 1) * s)
            canvas.drawRect(r, sqPaint)
            val lm = lastMove
            if (lm != null && (sq == lm.from || sq == lm.to)) { sqPaint.color = Palette.highlight; canvas.drawRect(r, sqPaint) }
            val p = g?.get(sq) ?: continue
            val ch = SYMBOLS[p.type] ?: continue
            glyph.textSize = s * 0.86f
            outline.textSize = s * 0.86f
            outline.strokeWidth = s * 0.06f
            val y = row * s + s * 0.8f
            val x = col * s + s / 2
            if (p.side == Side.WHITE) {
                glyph.color = Color.WHITE; outline.color = Color.BLACK
            } else {
                glyph.color = Color.BLACK; outline.color = Color.argb(160, 255, 255, 255)
            }
            canvas.drawText(ch, x, y, outline)
            canvas.drawText(ch, x, y, glyph)
        }
        if (g == null) {
            emptyText.textSize = s * 0.7f
            canvas.drawText("…", width / 2f, height / 2f, emptyText)
        }
    }

    private companion object {
        // Solid glyphs for both colours; the text-presentation selector stops ♟ becoming an emoji.
        val SYMBOLS = mapOf(
            PieceType.KING to "♚︎", PieceType.QUEEN to "♛︎", PieceType.ROOK to "♜︎",
            PieceType.BISHOP to "♝︎", PieceType.KNIGHT to "♞︎", PieceType.PAWN to "♟︎",
        )
    }
}

/**
 * Full-screen overlay for marking the board by hand: tap its top-left corner,
 * then its bottom-right corner. Used when automatic board finding fails.
 */
class BoardMarker(
    private val ctx: Context,
    private val onDone: (left: Float, top: Float, right: Float, bottom: Float) -> Unit,
    private val onCancel: () -> Unit,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun show() {
        val surface = MarkSurface(ctx)
        val frame = FrameLayout(ctx)
        frame.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(235, 20, 20, 26))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true // taps on the panel must not count as board corners
        }
        val prompt = TextView(ctx).apply {
            setTextColor(Palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            text = "Tap the TOP-LEFT corner of the chessboard."
        }
        val cancel = Button(ctx).apply { text = "Cancel"; setOnClickListener { close(); onCancel() } }
        panel.addView(prompt); panel.addView(cancel)
        frame.addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        surface.onPoint = { count ->
            if (count == 1) prompt.text = "Now tap the BOTTOM-RIGHT corner of the chessboard."
            if (count == 2) {
                val (a, b) = surface.points
                close()
                onDone(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
            }
        }
        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.TRANSLUCENT,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(frame, params)
        root = frame
    }

    private fun close() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }

    private class MarkSurface(ctx: Context) : View(ctx) {
        val points = ArrayList<Pair<Float, Float>>()
        var onPoint: ((Int) -> Unit)? = null
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.gold }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.gold; style = Paint.Style.STROKE; strokeWidth = 6f }

        init { setBackgroundColor(Color.argb(50, 0, 0, 0)) }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP && points.size < 2) {
                points += event.rawX to event.rawY
                invalidate()
                onPoint?.invoke(points.size)
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            for ((x, y) in points) canvas.drawCircle(x - loc[0], y - loc[1], 18f, dot)
            if (points.size == 2) {
                val (a, b) = points
                canvas.drawRect(a.first - loc[0], a.second - loc[1], b.first - loc[0], b.second - loc[1], line)
            }
        }
    }
}
