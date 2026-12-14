package com.assistivechess.app

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.assistivechess.core.chess.Side
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.review.GameReview
import com.assistivechess.core.review.ReviewBuilder

/** Post-game learning dashboard: accuracy, mistakes, evaluation graph, key moments, every move explained. */
class ReviewActivity : Activity() {
    private lateinit var col: LinearLayout

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(32)) }
        val scroll = ScrollView(this).apply { addView(col) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)
        text("Preparing review…", 18f)
        CoachSession.buildReviewAsync { render(it) }
    }

    private fun text(t: String, sp: Float, color: Int? = null, heading: Boolean = false): TextView = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        color?.let { setTextColor(it) }
        setPadding(0, dp(if (heading) 16 else 4), 0, dp(4))
        if (heading && android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        col.addView(this)
    }

    private fun render(review: GameReview?) {
        col.removeAllViews()
        if (review == null || review.plies.isEmpty()) {
            text("No game to review yet. Play some moves with coaching on, or run the offline demo.", 18f)
            return
        }
        text("Game review", 26f, heading = true)
        review.result?.let { text(it, 19f) }

        Button(this).apply {
            text = "Read summary aloud"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            minHeight = dp(56)
            setOnClickListener { CoachSession.speaker?.speak(review.spokenSummary(userSide(review)), interrupt = true) }
            col.addView(this)
        }

        text("Accuracy", 21f, heading = true)
        for (s in listOf(review.white, review.black)) {
            val counts = listOf(MoveQuality.BLUNDER, MoveQuality.MISTAKE, MoveQuality.INACCURACY)
                .joinToString(", ") { q -> "${s.counts[q] ?: 0} ${q.label.lowercase()}" }
            text("${s.side.spoken}: ${s.accuracy.toInt()}% accuracy over ${s.moves} moves. $counts.", 17f)
        }

        text("Evaluation graph", 21f, heading = true)
        col.addView(EvalGraphView(this, review.evalSeries), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(160)))

        if (review.keyMoments.isNotEmpty()) {
            text("Key moments", 21f, heading = true)
            review.keyMoments.forEach { k -> text("${k.moveLabel}: ${k.explanation}", 17f) }
        }
        if (review.lessons.isNotEmpty()) {
            text("What to practise", 21f, heading = true)
            review.lessons.forEach { text("• $it", 17f) }
        }

        text("Every move", 21f, heading = true)
        for (p in review.plies) {
            val q = p.explanation.quality
            val color = when (q) {
                MoveQuality.BLUNDER, MoveQuality.MISTAKE -> Color.rgb(220, 70, 70)
                MoveQuality.INACCURACY -> Color.rgb(225, 150, 40)
                MoveQuality.BEST, MoveQuality.EXCELLENT -> Color.rgb(60, 170, 90)
                else -> null
            }
            text("${ReviewBuilder.moveLabel(p)}${q?.let { " — ${it.label}" } ?: ""}", 18f, color)
            text(p.explanation.text, 16f)
        }
    }

    private fun userSide(review: GameReview): Side =
        CoachSession.userSide ?: if (review.white.moves >= review.black.moves) Side.WHITE else Side.BLACK
}

/** Simple, dependency-free evaluation graph (White advantage above the line). */
class EvalGraphView(ctx: Context, private val series: List<Int>) : View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 214, 10); strokeWidth = 5f; style = Paint.Style.STROKE }
    private val axis = Paint().apply { color = Color.GRAY; strokeWidth = 2f }
    private val whiteFill = Paint().apply { color = Color.rgb(235, 235, 235) }
    private val blackFill = Paint().apply { color = Color.rgb(45, 45, 45) }

    init {
        val worst = series.zipWithNext().withIndex().maxByOrNull { (_, p) -> kotlin.math.abs(p.second - p.first) }
        contentDescription = "Evaluation graph over ${series.size - 1} moves. Final evaluation " +
            "%+.1f pawns for White.".format((series.lastOrNull() ?: 0) / 100.0) +
            (worst?.let { " Biggest swing after half-move ${it.index + 1}." } ?: "")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h / 2, whiteFill)
        canvas.drawRect(0f, h / 2, w, h, blackFill)
        canvas.drawLine(0f, h / 2, w, h / 2, axis)
        if (series.size < 2) return
        val path = Path()
        series.forEachIndexed { i, cp ->
            val x = i * w / (series.size - 1)
            val y = h / 2 - (cp.coerceIn(-1000, 1000) / 1000f) * (h / 2 - 6)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, line)
    }
}
