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
 * Floating coaching card (SYSTEM_ALERT_WINDOW). Large, high-contrast text and
 * big buttons. Drag the title bar to move it; keep it off the board, because
 * the card is part of the captured screen.
 */
class HudOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var params: WindowManager.LayoutParams

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        if (root != null || !Settings.canDrawOverlays(ctx)) return
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(240, 18, 18, 24))
                setStroke(dp(2), Color.rgb(255, 214, 10))
            }
        }
        title = TextView(ctx).apply {
            setTextColor(Color.rgb(255, 214, 10))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            text = "Chess coach  ⠿ drag"
            contentDescription = "Chess coach card. Drag to move."
        }
        body = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            maxLines = 6
            setPadding(0, dp(4), 0, dp(8))
        }
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, spoken: String, action: () -> Unit) = Button(ctx).apply {
            text = label
            contentDescription = spoken
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minHeight = dp(48)
            setOnClickListener { action() }
            buttons.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        button("Hint", "Get a hint. Tap again for the full move.") { CoachSession.hint() }
        button("Repeat", "Repeat the last message") { CoachSession.repeatLast() }
        button("Board", "Describe the whole board") { CoachSession.describeBoard() }
        button("Calib.", "Find the board again") { CoachSession.requestCalibration() }
        button("Stop", "Stop coaching") { CoachSession.stopCapture() }

        card.addView(title); card.addView(body); card.addView(buttons)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(24)
        }

        var downY = 0f
        var startY = 0
        title.setOnTouchListener { _, ev ->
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
        root = card
    }

    fun detach() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
    }

    fun setText(headline: String, detail: String) {
        if (root == null) return
        title.text = headline
        body.text = detail
        body.contentDescription = detail
    }

    fun show(e: CoachEvent) {
        if (root == null) return
        val headline = when (e) {
            is CoachEvent.MovePlayed -> {
                val q = e.explanation?.quality
                val who = if (e.byUser) "You" else "Opponent"
                val eval = e.evalAfter?.let { ev -> ev.mateIn?.let { "  M${kotlin.math.abs(it)}" } ?: "  %+.1f".format(ev.whiteCp / 100.0) } ?: ""
                "$who: ${e.record.san}${q?.let { "  •  ${it.label}" } ?: ""}$eval"
            }
            is CoachEvent.Hint -> if (e.level <= 1) "Hint" else "Suggested move"
            is CoachEvent.GameOver -> "Game over"
            is CoachEvent.Calibrated -> "Board found"
            is CoachEvent.PositionChanged -> "New position"
            is CoachEvent.Status -> "Coach"
        }
        title.setTextColor(
            when ((e as? CoachEvent.MovePlayed)?.explanation?.quality) {
                MoveQuality.BLUNDER, MoveQuality.MISTAKE -> Color.rgb(255, 110, 110)
                MoveQuality.INACCURACY -> Color.rgb(255, 190, 90)
                MoveQuality.BEST, MoveQuality.EXCELLENT -> Color.rgb(120, 230, 140)
                else -> Color.rgb(255, 214, 10)
            },
        )
        setText(headline, e.speech)
        root?.visibility = View.VISIBLE
    }
}
