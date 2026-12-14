package com.assistivechess.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tiny view-building kit so every screen shares one dark, high-contrast, large-text style. */
class UiKit(private val a: Activity) {

    fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()

    /** Scrollable page root. Returns the column to add content to. */
    fun page(): LinearLayout {
        a.window.statusBarColor = Palette.bg
        a.window.navigationBarColor = Palette.bg
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(40))
        }
        val scroll = ScrollView(a).apply {
            setBackgroundColor(Palette.bg)
            isFillViewport = true
            addView(col)
        }
        // Android 15 draws edge to edge; keep content clear of the system bars.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        a.setContentView(scroll)
        return col
    }

    fun card(parent: ViewGroup, accent: Int = Palette.cardStroke): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(16))
        background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(Palette.card); setStroke(dp(1), accent) }
        parent.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
    }

    fun title(parent: ViewGroup, text: String, sp: Float = 30f): TextView = text(parent, text, sp, Palette.text, bold = true).apply { heading() }

    fun heading(parent: ViewGroup, text: String): TextView = text(parent, text, 20f, Palette.gold, bold = true).apply {
        setPadding(0, 0, 0, dp(6)); heading()
    }

    fun body(parent: ViewGroup, text: String, color: Int = Palette.text, sp: Float = 17f): TextView = text(parent, text, sp, color)

    fun muted(parent: ViewGroup, text: String): TextView = text(parent, text, 15f, Palette.muted)

    private fun text(parent: ViewGroup, t: String, sp: Float, color: Int, bold: Boolean = false) = TextView(a).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        setLineSpacing(0f, 1.15f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(3), 0, dp(3))
        parent.addView(this)
    }

    private fun TextView.heading() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }

    fun primary(parent: ViewGroup, text: String, onClick: () -> Unit): Button = button(parent, text, Palette.gold, Color.BLACK, onClick)

    fun secondary(parent: ViewGroup, text: String, onClick: () -> Unit): Button = button(parent, text, Palette.cardStroke, Palette.text, onClick)

    private fun button(parent: ViewGroup, t: String, bg: Int, fg: Int, onClick: () -> Unit) = Button(a).apply {
        text = t
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(fg)
        typeface = Typeface.DEFAULT_BOLD
        minHeight = dp(56); minimumHeight = dp(56)
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(bg) }
        setOnClickListener { onClick() }
        parent.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    /** A row with a coloured status dot and a label. */
    fun statusRow(parent: ViewGroup, ok: Boolean?, label: String): TextView {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        val dot = View(a).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(when (ok) { true -> Palette.green; false -> Palette.red; null -> Palette.amber })
            }
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) })
        val tv = TextView(a).apply { text = label; setTextColor(Palette.text); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f) }
        row.addView(tv)
        parent.addView(row)
        return tv
    }
}
