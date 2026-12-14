package com.assistivechess.app

import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import com.assistivechess.core.vision.RgbFrame

/**
 * "What the coach sees": the last captured screen with the detected board
 * outlined, the position the coach reads, and the coach's status. Snapshots
 * can be saved to Pictures/ChessCoach to share when reporting a problem.
 */
class DiagnosticsActivity : Activity() {
    private lateinit var ui: UiKit
    private lateinit var col: LinearLayout
    private var shown: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        col = ui.page()
        render()
    }

    override fun onResume() { super.onResume(); CoachSession.uiVisible = true }
    override fun onPause() { CoachSession.uiVisible = false; super.onPause() }

    private fun render() {
        col.removeAllViews()
        val s = CoachSession.snapshot()
        ui.title(col, "What the coach sees", 26f)

        val status = ui.card(col, Palette.gold)
        ui.heading(status, s.state.label)
        ui.statusRow(status, s.frame != null, if (s.frame != null) "Screen capture is working" else "No screen captured yet: start coaching first")
        ui.statusRow(status, s.rect != null, s.rect?.let { "Board found at ${it.left},${it.top}, size ${it.size}px${if (s.manual) " (marked by hand)" else ""}" } ?: "Board not found yet")
        ui.statusRow(status, s.grid != null, if (s.grid != null) "Reading pieces, ${s.moves} moves tracked" else "Pieces not learned yet: show a new game once")
        s.confidence?.let { ui.statusRow(status, it > 0.85f, "Reading clarity ${(it * 100).toInt()}%") }
        ui.statusRow(status, s.stockfish, "Engine: ${s.engine}")

        s.frame?.let { frame ->
            val card = ui.card(col)
            ui.heading(card, "Captured screen")
            ui.muted(card, "Yellow box = where the coach thinks the board is.")
            val bmp = toBitmap(frame, s.rect)
            shown = bmp
            val iv = ImageView(this).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                contentDescription = "Last captured screen with the detected board outlined"
            }
            card.addView(iv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(420)))
        }

        if (s.grid != null) {
            val card = ui.card(col)
            ui.heading(card, "Position the coach reads")
            ui.muted(card, "This should match your chess app exactly.")
            val mini = MiniBoardView(this)
            mini.update(s.grid, s.whiteAtBottom, null)
            card.addView(mini, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val fix = ui.card(col)
        ui.heading(fix, "Fix problems")
        ui.secondary(fix, "↻  Refresh") { render() }
        ui.secondary(fix, "🔍  Find the board again") { CoachSession.requestCalibration(); toast("Searching. Show the board in your chess app.") }
        ui.secondary(fix, "✋  Mark the board by hand") {
            CoachSession.startBoardMarking()
            moveTaskToBack(true)
        }
        if (s.manual) ui.secondary(fix, "Use automatic board finding again") { CoachSession.setManualRect(null); render() }
        ui.secondary(fix, "Forget learned piece style") { CoachSession.forgetLearnedPieces(); toast("Show a new game once so the coach can learn again."); render() }
        ui.secondary(fix, "💾  Save snapshot to Pictures") { saveSnapshot() }
        ui.muted(fix, "If the coach still can't read your board, save a snapshot and share it with the developer.")
    }

    private fun toBitmap(f: RgbFrame, rect: com.assistivechess.core.vision.BoardRect?): Bitmap {
        val bmp = Bitmap.createBitmap(f.pixels, f.width, f.height, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        if (rect != null) {
            val c = Canvas(bmp)
            val p = Paint().apply { color = Palette.gold; style = Paint.Style.STROKE; strokeWidth = 4f }
            c.drawRect(rect.left.toFloat(), rect.top.toFloat(), (rect.left + rect.size).toFloat(), (rect.top + rect.size).toFloat(), p)
            val sq = rect.size / 8f
            p.strokeWidth = 1f
            for (i in 1 until 8) {
                c.drawLine(rect.left + i * sq, rect.top.toFloat(), rect.left + i * sq, (rect.top + rect.size).toFloat(), p)
                c.drawLine(rect.left.toFloat(), rect.top + i * sq, (rect.left + rect.size).toFloat(), rect.top + i * sq, p)
            }
        }
        return bmp
    }

    private fun saveSnapshot() {
        val bmp = shown ?: return toast("Nothing captured yet. Start coaching first.")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return toast("Saving needs Android 10 or newer.")
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "chess-coach-${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ChessCoach")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return toast("Couldn't save.")
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            toast("Saved to Pictures/ChessCoach")
        } catch (e: Exception) {
            toast("Couldn't save: ${e.message}")
        }
    }

    private fun toast(msg: String) { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
}
