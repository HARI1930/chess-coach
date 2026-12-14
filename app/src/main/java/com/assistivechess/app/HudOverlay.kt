package com.assistivechess.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.pipeline.CoachEvent

/**
 * Floating coaching card (SYSTEM_ALERT_WINDOW): live mini-board of what the
 * coach reads, a status dot, the latest explanation, and large buttons.
 * Drag the title row to move it. Keep it off the board, because the card is
 * part of the captured screen.
 */
class HudOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var title: TextView? = null
    private var body: TextView? = null
    private var dot: View? = null
    var board: MiniBoardView? = null
        private set
    private lateinit var params: WindowManager.LayoutParams
    private var collapsed = false

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    fun attach() {
        if (root != null || !Settings.canDrawOverlays(ctx)) return
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(242, 20, 21, 27))
                setStroke(dp(2), Palette.gold)
            }
        }

        // Title row: status dot + headline (drag handle) + collapse.
        val titleRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val statusDot = View(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Palette.amber) }
        }
        titleRow.addView(statusDot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(8) })
        val t = TextView(ctx).apply {
            setTextColor(Palette.gold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            text = "Chess Coach"
            maxLines = 1
            contentDescription = "Chess coach card. Drag here to move it."
        }
        titleRow.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val collapse = TextView(ctx).apply {
            text = "▾"
            setTextColor(Palette.muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(12), 0, dp(4), 0)
            contentDescription = "Show or hide details"
        }
        titleRow.addView(collapse)

        // Content row: mini board + explanation.
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
        val mini = MiniBoardView(ctx)
        content.addView(mini, LinearLayout.LayoutParams(dp(104), dp(104)).apply { marginEnd = dp(10) })
        val b = TextView(ctx).apply {
            setTextColor(Palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 6
            text = "Starting…"
        }
        content.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val keyRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        fun button(row: LinearLayout, label: String, spoken: String, weight: Float, primary: Boolean, action: () -> Unit) = Button(ctx).apply {
            text = label
            contentDescription = spoken
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (primary) 18f else 14f)
            setTextColor(if (primary) Color.BLACK else Palette.text)
            minHeight = dp(if (primary) 56 else 48); minimumHeight = dp(if (primary) 56 else 48)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (primary) Palette.gold else Palette.card)
                setStroke(dp(1), if (primary) Palette.gold else Palette.cardStroke)
            }
            setOnClickListener { action() }
            row.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply { marginEnd = dp(4) })
        }
        button(keyRow, "★ Best move", "Best move. Reads the board now and says the strongest move.", 2f, true) { CoachSession.bestMove() }
        button(keyRow, "⟳ Scan", "Scan. Reads the board now and says what the coach sees.", 1f, true) { CoachSession.scan() }
        button(buttons, "Hint", "Get a hint. Tap again for more.", 1f, false) { CoachSession.hint() }
        button(buttons, "Repeat", "Repeat the last message", 1f, false) { CoachSession.repeatLast() }
        button(buttons, "Board", "Hear every piece on the board", 1f, false) { CoachSession.describeBoard() }
        button(buttons, "Find", "Find the board again", 1f, false) { CoachSession.requestCalibration() }
        button(buttons, "Stop", "Stop coaching", 1f, false) { CoachSession.stopCapture() }

        card.addView(titleRow); card.addView(content); card.addView(keyRow); card.addView(buttons)

        collapse.setOnClickListener {
            collapsed = !collapsed
            content.visibility = if (collapsed) View.GONE else View.VISIBLE
            collapse.text = if (collapsed) "▴" else "▾"
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(16)
        }

        var downY = 0f
        var startY = 0
        titleRow.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downY = ev.rawY; startY = params.y; true }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY - (ev.rawY - downY)).toInt().coerceAtLeast(0)
                    root?.let { wm.updateViewLayout(it, params) }
                    true
                }
                else -> false
            }
        }
        wm.addView(card, params)
        root = card; title = t; body = b; dot = statusDot; board = mini
        setState(CoachSession.state)
    }

    fun detach() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null; title = null; body = null; dot = null; board = null
    }

    fun setState(s: CoachState) {
        val color = when (s) {
            CoachState.TRACKING -> Palette.green
            CoachState.NEED_START -> Palette.amber
            CoachState.SEARCHING -> Palette.amber
            CoachState.IDLE -> Palette.muted
        }
        (dot?.background as? GradientDrawable)?.setColor(color)
        dot?.contentDescription = s.label
    }

    fun setText(headline: String, detail: String) {
        title?.text = headline
        body?.text = detail
        body?.contentDescription = detail
    }

    fun show(e: CoachEvent) {
        val t = title ?: return
        val headline = when (e) {
            is CoachEvent.MovePlayed -> {
                val q = e.explanation?.quality
                val who = if (e.byUser) "You" else "Opponent"
                val eval = e.evalAfter?.let { ev -> ev.mateIn?.let { "  M${kotlin.math.abs(it)}" } ?: "  %+.1f".format(ev.whiteCp / 100.0) } ?: ""
                "$who: ${e.record.san}${q?.let { " • ${it.label}" } ?: ""}$eval"
            }
            is CoachEvent.Hint -> when { e.level >= 3 -> "★ Best move"; e.level <= 1 -> "Hint"; else -> "Suggested move" }
            is CoachEvent.GameOver -> "Game over"
            is CoachEvent.Calibrated -> "Board found"
            is CoachEvent.PositionChanged -> "New position"
            is CoachEvent.Status -> "Chess Coach"
        }
        t.setTextColor(
            when ((e as? CoachEvent.MovePlayed)?.explanation?.quality) {
                MoveQuality.BLUNDER, MoveQuality.MISTAKE -> Palette.red
                MoveQuality.INACCURACY -> Palette.amber
                MoveQuality.BEST, MoveQuality.EXCELLENT -> Palette.green
                else -> Palette.gold
            },
        )
        setText(headline, e.speech)
    }
}
