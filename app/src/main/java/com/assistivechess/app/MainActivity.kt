package com.assistivechess.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.assistivechess.core.explain.Verbosity
import com.assistivechess.core.pipeline.CoachMode
import com.assistivechess.core.pipeline.CoachSettings

/** Home screen: live status, setup checklist, mode, voice settings, actions. */
class MainActivity : Activity() {

    private lateinit var ui: UiKit
    private lateinit var status: TextView
    private lateinit var stateLine: TextView
    private lateinit var checklist: LinearLayout
    private lateinit var modeGroup: RadioGroup
    private lateinit var detailed: Switch
    private lateinit var autoHint: Switch
    private lateinit var vibrate: Switch
    private lateinit var rate: SeekBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        val col = ui.page()

        ui.title(col, "♞ Chess Coach")
        ui.muted(col, "Your voice coach for puzzles and bot games. It reads the board on your screen, says every move, explains why, and reviews the game afterwards.")

        // Live status
        val live = ui.card(col, Palette.gold)
        stateLine = ui.heading(live, CoachSession.state.label)
        status = ui.body(live, "Ready.").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        ui.primary(live, "▶  Start coaching") { startCoaching() }
        ui.secondary(live, "■  Stop") { CoachSession.stopCapture() }

        // Setup checklist
        val setup = ui.card(col)
        ui.heading(setup, "Setup")
        checklist = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setup.addView(checklist)
        ui.secondary(setup, "Allow the floating coach card") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        // Mode
        val modeCard = ui.card(col)
        ui.heading(modeCard, "Mode")
        modeGroup = RadioGroup(this)
        CoachMode.entries.forEach { m ->
            modeGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = m
                text = when (m) {
                    CoachMode.PUZZLE -> "Puzzles: hints + live explanations"
                    CoachMode.BOT_PRACTICE -> "Bot games: hints + live explanations"
                    CoachMode.NARRATE_ONLY -> "Narrate only: reads moves aloud, analysis after the game"
                }
                setTextColor(Palette.text)
                buttonTintList = ColorStateList.valueOf(Palette.gold)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                minHeight = ui.dp(52)
                isChecked = m == CoachMode.BOT_PRACTICE
            })
        }
        modeCard.addView(modeGroup)
        ui.body(modeCard, "Fair play: hints are for puzzles, bots and your own analysis. Chess sites ban engine help in games against people. Narrate only is safe for any game.", Palette.amber, 15f)

        // Voice and feel
        val voice = ui.card(col)
        ui.heading(voice, "Voice and feel")
        fun switch(label: String, on: Boolean) = Switch(this).apply {
            text = label; isChecked = on
            setTextColor(Palette.text); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            minHeight = ui.dp(52)
            voice.addView(this)
        }
        detailed = switch("Detailed explanations", true)
        autoHint = switch("Suggest a move automatically on my turn", false)
        vibrate = switch("Vibrate on moves (long buzz = mistake)", true)
        ui.body(voice, "Speech speed")
        rate = SeekBar(this).apply {
            max = 150; progress = 50 // 0.5x .. 2.0x
            contentDescription = "Speech speed"
            minimumHeight = ui.dp(48)
            progressTintList = ColorStateList.valueOf(Palette.gold)
            thumbTintList = ColorStateList.valueOf(Palette.gold)
        }
        voice.addView(rate)

        // Tools
        val tools = ui.card(col)
        ui.heading(tools, "Tools")
        ui.secondary(tools, "🎧  Try the offline demo") {
            applySettings()
            status.text = "Playing the demo game…"
            CoachSession.runSimulatorDemo { startActivity(Intent(this, ReviewActivity::class.java)) }
        }
        ui.secondary(tools, "👁  What the coach sees") { startActivity(Intent(this, DiagnosticsActivity::class.java)) }
        ui.secondary(tools, "📊  Game review") { startActivity(Intent(this, ReviewActivity::class.java)) }

        val tips = ui.card(col)
        ui.heading(tips, "How to get a good reading")
        ui.body(tips, "★ Best move: reads the live board and says the strongest move for you (Puzzles and Bot games). It's on the floating card, in the notification, and as a Quick Settings tile (pull down the shade → ✎ edit → drag “Best move” in).\n" +
            "⟳ Scan: re-reads the board now and tells you whose move it is.\n\n" +
            "1. Tap Start coaching and choose “Entire screen” if asked.\n" +
            "2. Open your chess game. The coach reads the board by itself, even mid-game. For the most exact reading, let it see a new game's starting position once.\n" +
            "3. Keep the floating card below the board. Drag its title to move it.\n" +
            "4. The mini-board on the card shows what the coach reads. If it doesn't match, tap Find, or use “Mark the board by hand” in What the coach sees.", sp = 16f)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
    }

    override fun onResume() {
        super.onResume()
        CoachSession.uiVisible = true
        CoachSession.statusListener = { msg -> runOnUiThread { status.text = msg; stateLine.text = CoachSession.state.label } }
        refreshChecklist()
    }

    override fun onPause() {
        CoachSession.uiVisible = false
        CoachSession.statusListener = null
        super.onPause()
    }

    private fun refreshChecklist() {
        checklist.removeAllViews()
        val overlay = Settings.canDrawOverlays(this)
        ui.statusRow(checklist, overlay, if (overlay) "Floating card allowed" else "Floating card not allowed yet")
        if (!overlay) {
            ui.body(checklist,
                "If Android says the setting is blocked or restricted (common for apps installed from an APK):\n" +
                    "1. Tap “Open app info” below.\n" +
                    "2. Tap ⋮ (three dots, top right) → “Allow restricted settings”, and confirm with your PIN or fingerprint.\n" +
                    "3. Come back and tap “Allow the floating coach card”, then switch it on.\n" +
                    "Xiaomi / Redmi / POCO: App info → Other permissions → turn on “Display pop-up windows” and “Display pop-up windows while running in the background”.\n" +
                    "Samsung: the switch is called “Appear on top”.",
                Palette.amber, 15f)
            ui.secondary(checklist, "Open app info") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            ui.body(checklist, "No card? Coaching still works: use ★ Best move and Scan in the notification, or add the “Best move” tile to Quick Settings.", Palette.muted, 15f)
        }
        val notify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ui.statusRow(checklist, notify, if (notify) "Notifications allowed" else "Notifications off (coaching still works)")
        val sf = EngineFactory.stockfishBundled(this)
        ui.statusRow(checklist, sf, if (sf) "Stockfish engine installed" else "Stockfish missing: using the simple built-in engine")
        val snap = CoachSession.snapshot()
        ui.statusRow(checklist, if (snap.hasSavedPieces) true else null,
            if (snap.hasSavedPieces) "Piece style learned" else "Piece style: will be learned from your board")
        stateLine.text = CoachSession.state.label
    }

    private fun applySettings() {
        val mode = modeGroup.findViewById<RadioButton>(modeGroup.checkedRadioButtonId)?.tag as? CoachMode ?: CoachMode.BOT_PRACTICE
        CoachSession.updateSettings(
            CoachSettings(
                mode = mode,
                verbosity = if (detailed.isChecked) Verbosity.DETAILED else Verbosity.BRIEF,
                autoHint = autoHint.isChecked,
            ),
            0.5f + rate.progress / 100f,
            vibrate.isChecked,
        )
    }

    private fun startCoaching() {
        applySettings()
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Tip: allow the floating card in Setup to see the coach over your chess app. Voice still works."
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // A new consent is needed for every session. On Android 14+ ask for the
        // whole screen, so the coach keeps seeing the board when you switch apps.
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        startActivityForResult(intent, REQ_CAPTURE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            ScreenCaptureService.start(this, resultCode, data)
            status.text = "Coaching started. Open your chess app."
            moveTaskToBack(true)
        } else {
            status.text = "Screen capture wasn't allowed, so coaching didn't start."
        }
    }

    private companion object {
        const val REQ_CAPTURE = 41
        const val REQ_NOTIFY = 42
    }
}
