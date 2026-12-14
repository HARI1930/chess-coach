package com.assistivechess.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.assistivechess.core.explain.Verbosity
import com.assistivechess.core.pipeline.CoachMode
import com.assistivechess.core.pipeline.CoachSettings

/** Setup screen: permissions, mode, speech settings, start/stop, demo, review. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var modeGroup: RadioGroup
    private lateinit var detailed: Switch
    private lateinit var autoHint: Switch
    private lateinit var rate: SeekBar

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(32))
        }
        val scroll = ScrollView(this).apply { addView(col) }
        // Android 15 draws edge to edge; keep content clear of the system bars.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)

        fun heading(t: String) = TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(0, dp(18), 0, dp(6))
            isFocusable = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            col.addView(this)
        }
        fun para(t: String) = TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, dp(4), 0, dp(4))
            col.addView(this)
        }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            minHeight = dp(56)
            setOnClickListener { onClick() }
            col.addView(this)
        }

        heading("Chess Coach")
        para("Reads a chessboard from your screen, says each move out loud, explains why moves are strong or weak, and reviews the game afterwards.")

        heading("1. Mode")
        modeGroup = RadioGroup(this)
        CoachMode.entries.forEachIndexed { i, m ->
            modeGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = m
                text = when (m) {
                    CoachMode.PUZZLE -> "Puzzle training: hints and live explanations"
                    CoachMode.BOT_PRACTICE -> "Practice against a computer bot: hints and live explanations"
                    CoachMode.NARRATE_ONLY -> "Narrate only: reads moves aloud, analysis after the game"
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                minHeight = dp(48)
                if (i == CoachMode.entries.size - 1) isChecked = true
            })
        }
        col.addView(modeGroup)
        para("Fair play: use hints and live analysis only for puzzles, games against bots, and your own analysis. Chess sites ban engine help in games against people. Narrate only is safe for any game.").apply {
            setTextColor(Color.rgb(230, 160, 40))
        }

        heading("2. Speech")
        detailed = Switch(this).apply { text = "Detailed explanations"; isChecked = true; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); minHeight = dp(48) }
        autoHint = Switch(this).apply { text = "Suggest a move automatically on my turn"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); minHeight = dp(48) }
        col.addView(detailed); col.addView(autoHint)
        para("Speech speed")
        rate = SeekBar(this).apply {
            max = 150; progress = 50 // 0.5x .. 2.0x, default 1.0x
            contentDescription = "Speech speed"
            minimumHeight = dp(48)
        }
        col.addView(rate)

        heading("3. Permissions")
        button("Allow floating coach card") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        heading("4. Coach")
        button("Start screen coaching") { startCoaching() }
        button("Stop coaching") { CoachSession.stopCapture() }
        button("Run offline demo (no capture needed)") {
            applySettings()
            status.text = "Running demo…"
            CoachSession.runSimulatorDemo { startActivity(Intent(this, ReviewActivity::class.java)) }
        }
        button("Open game review") { startActivity(Intent(this, ReviewActivity::class.java)) }

        heading("Status")
        status = para("Ready. For the first calibration, open a new game so the board shows the starting position.").apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
    }

    override fun onResume() {
        super.onResume()
        CoachSession.statusListener = { runOnUiThread { status.text = it } }
        if (!Settings.canDrawOverlays(this)) status.text = "Tip: allow the floating coach card (step 3) to see explanations over your chess app."
    }

    override fun onPause() {
        CoachSession.statusListener = null
        super.onPause()
    }

    private fun applySettings() {
        val mode = modeGroup.findViewById<RadioButton>(modeGroup.checkedRadioButtonId)?.tag as? CoachMode ?: CoachMode.NARRATE_ONLY
        val s = CoachSettings(
            mode = mode,
            verbosity = if (detailed.isChecked) Verbosity.DETAILED else Verbosity.BRIEF,
            autoHint = autoHint.isChecked,
        )
        CoachSession.updateSettings(s, 0.5f + rate.progress / 100f)
    }

    private fun startCoaching() {
        applySettings()
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Coaching will speak, but the floating card needs the overlay permission (step 3)."
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // A new consent is required for every capture session (Android 14+).
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            ScreenCaptureService.start(this, resultCode, data)
            status.text = "Coaching started. Switch to your chess app."
            moveTaskToBack(true)
        } else {
            status.text = "Screen capture was not allowed, so coaching did not start."
        }
    }

    private companion object {
        const val REQ_CAPTURE = 41
        const val REQ_NOTIFY = 42
    }
}
