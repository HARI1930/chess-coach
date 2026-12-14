package com.assistivechess.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.assistivechess.core.engine.ChessEngine
import com.assistivechess.core.engine.MockEngine
import com.assistivechess.core.engine.UciEngine
import com.assistivechess.core.pipeline.CoachEvent
import com.assistivechess.core.pipeline.CoachListener
import com.assistivechess.core.pipeline.CoachPipeline
import com.assistivechess.core.pipeline.CoachSettings
import com.assistivechess.core.review.GameReview
import com.assistivechess.core.sim.MockBoardSimulator
import com.assistivechess.core.vision.Calibration
import com.assistivechess.core.vision.CalibrationCodec
import com.assistivechess.core.vision.RgbFrame
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CoachApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CoachSession.init(this)
    }
}

/** Picks Stockfish if the APK contains it, otherwise the built-in practice engine. */
object EngineFactory {
    fun create(ctx: Context): ChessEngine {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (bin.exists()) {
            try {
                return UciEngine(listOf(bin.absolutePath))
            } catch (e: Exception) {
                Log.w("CoachEngine", "Stockfish failed to start, using built-in engine", e)
            }
        }
        return MockEngine()
    }
}

/**
 * App-wide coaching state. All chess work runs on one background thread;
 * results are delivered to the HUD, the speaker and the main screen on the
 * main thread.
 */
object CoachSession {
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "coach-worker") }
    private val busy = AtomicBoolean(false)

    var settings = CoachSettings()
        private set
    private var engine: ChessEngine? = null
    private var pipeline: CoachPipeline? = null
    @Volatile private var calibrateRequested = true
    @Volatile var capturing = false
        private set

    var speaker: Speaker? = null
        private set
    private var hud: HudOverlay? = null
    var lastReview: GameReview? = null
        private set
    var engineName: String = "not started"
        private set

    /** Side shown at the bottom of the board (the user's side), once calibrated. */
    val userSide: com.assistivechess.core.chess.Side? get() = pipeline?.takeIf { it.isCalibrated }?.userSide

    /** Main screen subscribes to status text. */
    var statusListener: ((String) -> Unit)? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        speaker = Speaker(app)
    }

    fun updateSettings(s: CoachSettings, speechRate: Float) {
        settings = s
        speaker?.rate = speechRate
        worker.execute { pipeline?.settings = s }
    }

    @Volatile private var lastStatus = ""
    @Volatile private var lastStatusAt = 0L

    private val listener = CoachListener { e ->
        if (e is CoachEvent.Status) {
            // Calibration retries every frame; don't repeat the same message aloud.
            val now = System.currentTimeMillis()
            if (e.speech == lastStatus && now - lastStatusAt < 15_000) return@CoachListener
            lastStatus = e.speech; lastStatusAt = now
        }
        main.post {
            hud?.show(e)
            if (e.speech.isNotBlank()) speaker?.speak(e.speech, interrupt = e is CoachEvent.Hint)
            statusListener?.invoke(e.speech)
        }
        if (e is CoachEvent.Calibrated) saveCalibration()
        if (e is CoachEvent.GameOver) worker.execute { lastReview = pipeline?.buildReview() }
    }

    private fun ensurePipeline() {
        if (pipeline != null) return
        val eng = engine ?: EngineFactory.create(app).also { engine = it }
        engineName = eng.name
        pipeline = CoachPipeline(eng, settings, listener)
    }

    // ------------------------------------------------------------------ capture lifecycle

    fun onCaptureStarted() {
        capturing = true
        calibrateRequested = true
        main.post {
            hud = hud ?: HudOverlay(app)
            hud?.attach()
            hud?.setText("Looking for the board", "Show a chess board on screen. A new game at the starting position works best.")
        }
        worker.execute {
            ensurePipeline()
            listener.onEvent(CoachEvent.Status("Coach started, using ${engineName}. Open your chess app."))
        }
    }

    fun onCaptureStopped() {
        capturing = false
        main.post { hud?.detach() }
        worker.execute { lastReview = pipeline?.buildReview() }
    }

    fun requestCalibration() {
        calibrateRequested = true
        listener.onEvent(CoachEvent.Status("Calibrating. Show the starting position, or a puzzle board."))
    }

    /** Called from the capture thread. Frames that arrive while we are busy are dropped. */
    fun submitFrame(frame: RgbFrame) {
        if (!busy.compareAndSet(false, true)) return
        worker.execute {
            try {
                ensurePipeline()
                val p = pipeline!!
                if (calibrateRequested || !p.isCalibrated) {
                    val ok = p.calibrateFromStart(frame) || (loadCalibration()?.let { p.calibrateWithSaved(frame, it) } ?: false)
                    if (ok) calibrateRequested = false
                } else {
                    p.onFrame(frame)
                }
            } catch (e: Exception) {
                Log.e("CoachSession", "Frame failed", e)
            } finally {
                busy.set(false)
            }
        }
    }

    fun isBusy(): Boolean = busy.get()

    // ------------------------------------------------------------------ HUD buttons

    fun hint() = worker.execute { pipeline?.requestHint() }
    fun describeBoard() = worker.execute { pipeline?.describeBoard() }
    fun repeatLast() = main.post { pipeline?.lastSpeech?.let { speaker?.speak(it, interrupt = true) } }

    fun stopCapture() {
        app.startService(Intent(app, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
    }

    // ------------------------------------------------------------------ review

    fun buildReviewAsync(done: (GameReview?) -> Unit) {
        worker.execute {
            lastReview = pipeline?.buildReview() ?: lastReview
            val r = lastReview
            main.post { done(r) }
        }
    }

    // ------------------------------------------------------------------ offline demo

    /**
     * Replays a scripted game as synthetic screenshots through the real
     * pipeline (vision included). No screen capture or Stockfish needed.
     */
    fun runSimulatorDemo(onDone: () -> Unit) {
        main.post {
            if (android.provider.Settings.canDrawOverlays(app)) {
                hud = hud ?: HudOverlay(app)
                hud?.attach()
            }
        }
        worker.execute {
            val eng = engine ?: EngineFactory.create(app).also { engine = it }
            engineName = eng.name
            val demo = CoachPipeline(eng, settings, listener)
            pipeline = demo
            val sim = MockBoardSimulator()
            val steps = sim.steps()
            listener.onEvent(CoachEvent.Status("Demo started, using ${eng.name}."))
            demo.calibrateFromStart(steps.first().frame)
            for (s in steps.drop(1)) {
                waitForSpeech()
                repeat(settings.stableFrames) { demo.onFrame(s.frame) }
            }
            waitForSpeech()
            lastReview = demo.buildReview()
            main.post { if (!capturing) hud?.detach(); onDone() }
        }
    }

    private fun waitForSpeech() {
        Thread.sleep(600)
        var waited = 0
        while (speaker?.isSpeaking() == true && waited < 20_000) { Thread.sleep(200); waited += 200 }
    }

    // ------------------------------------------------------------------ persistence

    private fun calibrationFile() = File(app.filesDir, "calibration.txt")

    private fun saveCalibration() {
        worker.execute {
            pipeline?.calibration?.let {
                try { calibrationFile().writeText(CalibrationCodec.encode(it)) } catch (_: Exception) {}
            }
        }
    }

    private fun loadCalibration(): Calibration? =
        try { calibrationFile().takeIf { it.exists() }?.readText()?.let { CalibrationCodec.decode(it) } } catch (_: Exception) { null }

    fun shutdown() {
        worker.execute { engine?.close(); engine = null; pipeline = null }
    }
}
