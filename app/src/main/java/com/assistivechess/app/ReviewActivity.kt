package com.assistivechess.app

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import com.assistivechess.core.chess.Side
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.review.GameReview
import com.assistivechess.core.review.ReviewBuilder

/** Post-game learning dashboard: accuracy, mistakes, evaluation graph, key moments, every move explained. */
class ReviewActivity : Activity() {
    private lateinit var ui: UiKit
    private lateinit var col: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        col = ui.page()
        ui.body(col, "Preparing review…")
        CoachSession.buildReviewAsync { render(it) }
    }

    override fun onResume() { super.onResume(); CoachSession.uiVisible = true }
    override fun onPause() { CoachSession.uiVisible = false; super.onPause() }

    private fun render(review: GameReview?) {
        col.removeAllViews()
        ui.title(col, "Game review", 28f)
        if (review == null || review.plies.isEmpty()) {
            ui.body(col, "No game to review yet. Play some moves with coaching on, or try the offline demo.")
            return
        }
        review.result?.let { ui.heading(col, it) }
        val me = userSide(review)
        ui.primary(col, "🔊  Read the summary aloud") { CoachSession.speaker?.speak(review.spokenSummary(me), interrupt = true) }

        val acc = ui.card(col, Palette.gold)
        ui.heading(acc, "Accuracy")
        for (s in listOf(review.white, review.black)) {
            val counts = listOf(MoveQuality.BLUNDER, MoveQuality.MISTAKE, MoveQuality.INACCURACY)
                .joinToString(" · ") { q -> "${s.counts[q] ?: 0} ${q.label.lowercase()}" }
            ui.body(acc, "${s.side.spoken}${if (s.side == me) " (you)" else ""}: ${s.accuracy.toInt()}%", sp = 20f)
            ui.muted(acc, "${s.moves} moves · $counts")
        }

        val graph = ui.card(col)
        ui.heading(graph, "Evaluation")
        ui.muted(graph, "Above the middle line White is better, below it Black is better.")
        graph.addView(EvalGraphView(this, review.evalSeries), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(170)))

        if (review.keyMoments.isNotEmpty()) {
            val km = ui.card(col)
            ui.heading(km, "Key moments")
            review.keyMoments.forEach { k ->
                ui.body(km, k.moveLabel, Palette.gold, 18f)
                ui.body(km, k.explanation, sp = 16f)
            }
        }
        if (review.lessons.isNotEmpty()) {
            val ls = ui.card(col)
            ui.heading(ls, "What to practise")
            review.lessons.forEach { ui.body(ls, "• $it", sp = 16f) }
        }

        val all = ui.card(col)
        ui.heading(all, "Every move")
        for (p in review.plies) {
            val q = p.explanation.quality
            val color = when (q) {
                MoveQuality.BLUNDER, MoveQuality.MISTAKE -> Palette.red
                MoveQuality.INACCURACY -> Palette.amber
                MoveQuality.BEST, MoveQuality.EXCELLENT -> Palette.green
                else -> Palette.text
            }
            ui.body(all, "${ReviewBuilder.moveLabel(p)}${q?.let { "  ·  ${it.label}" } ?: ""}", color, 18f)
            ui.muted(all, p.explanation.text)
        }
    }

    private fun userSide(review: GameReview): Side =
        CoachSession.userSide ?: if (review.white.moves >= review.black.moves) Side.WHITE else Side.BLACK
}

/** Dependency-free evaluation graph (White advantage above the line). */
class EvalGraphView(ctx: Context, private val series: List<Int>) : View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.gold; strokeWidth = 6f; style = Paint.Style.STROKE }
    private val axis = Paint().apply { color = Color.GRAY; strokeWidth = 2f }
    private val whiteFill = Paint().apply { color = Color.rgb(225, 225, 225) }
    private val blackFill = Paint().apply { color = Color.rgb(40, 40, 46) }

    init {
        val worst = series.zipWithNext().withIndex().maxByOrNull { (_, p) -> kotlin.math.abs(p.second - p.first) }
        contentDescription = "Evaluation graph over ${maxOf(0, series.size - 1)} moves. Final evaluation " +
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
