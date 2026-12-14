package com.assistivechess.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.Side
import com.assistivechess.core.engine.ChessEngine
import com.assistivechess.core.engine.MockEngine
import com.assistivechess.core.engine.UciEngine
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.pipeline.CoachEvent
import com.assistivechess.core.pipeline.CoachListener
import com.assistivechess.core.pipeline.CoachPipeline
import com.assistivechess.core.pipeline.CoachSettings
import com.assistivechess.core.review.GameReview
import com.assistivechess.core.sim.MockBoardSimulator
import com.assistivechess.core.vision.BoardLocator
import com.assistivechess.core.vision.BoardRect
import com.assistivechess.core.vision.Calibration
import com.assistivechess.core.vision.CalibrationCodec
import com.assistivechess.core.vision.CalibrationResult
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

    fun stockfishBundled(ctx: Context): Boolean = File(ctx.applicationInfo.nativeLibraryDir, "libstockfish.so").exists()
}

/** What the coach is doing right now (shown on the card and the main screen). */
enum class CoachState(val label: String) {
    IDLE("Not running"),
    SEARCHING("Looking for a chessboard"),
    NEED_START("Board seen: show the starting position once"),
    TRACKING("Watching the board"),
}

/**
 * App-wide coaching state. All chess work runs on one background thread;
 * results go to the card, the speaker, haptics and the screens on the main thread.
 *
 * Speech policy: game events are always spoken; status messages are spoken
 * only when the coach's state changes, never on every frame.
 */
object CoachSession {
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "coach-worker") }
    private val busy = AtomicBoolean(false)

    var settings = CoachSettings()
        private set
    @Volatile var vibrate = true
    private var engine: ChessEngine? = null
    private var pipeline: CoachPipeline? = null

    @Volatile var state = CoachState.IDLE
        private set
    @Volatile var capturing = false
        private set
    /** Our own screens are open: don't analyse frames of them. */
    @Volatile var uiVisible = false
    /** Captured frame width divided by real screen width (set by the capture service). */
    @Volatile var frameScale = 0.5f
    @Volatile private var marking = false
    @Volatile private var lastSearchAt = 0L

    var speaker: Speaker? = null
        private set
    private var haptics: Haptics? = null
    private var hud: HudOverlay? = null
    var lastReview: GameReview? = null
        private set
    @Volatile var engineName: String = "not started yet"
        private set

    /** Most recent frame in which a board was visible, for the diagnostics screen. */
    @Volatile var lastBoardFrame: RgbFrame? = null
        private set
    @Volatile var lastAnyFrame: RgbFrame? = null
        private set
    @Volatile var lastSeenRect: BoardRect? = null
        private set

    /** Main screen subscribes to status text. */
    var statusListener: ((String) -> Unit)? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        speaker = Speaker(app)
        haptics = Haptics(app)
        manualRect = loadManualRect()
    }

    fun updateSettings(s: CoachSettings, speechRate: Float, vibrateOn: Boolean) {
        settings = s
        vibrate = vibrateOn
        speaker?.rate = speechRate
        worker.execute { pipeline?.settings = s }
    }

    val userSide: Side? get() = pipeline?.takeIf { it.isCalibrated }?.userSide

    // ------------------------------------------------------------------ events

    private val listener = CoachListener { e -> deliver(e) }

    private fun deliver(e: CoachEvent) {
        if (e is CoachEvent.Calibrated) { state = CoachState.TRACKING; saveCalibration() }
        main.post {
            if (capturing && e.speech.isNotBlank()) ScreenCaptureService.update(app, e.speech)
            hud?.setState(state)
            hud?.show(e)
            if (e.speech.isNotBlank()) speaker?.speak(e.speech, interrupt = e is CoachEvent.Hint)
            statusListener?.invoke(e.speech)
            if (vibrate) when (e) {
                is CoachEvent.MovePlayed -> when (e.explanation?.quality) {
                    MoveQuality.BLUNDER, MoveQuality.MISTAKE -> haptics?.warning()
                    else -> if (e.byUser) haptics?.tick() else haptics?.yourTurn()
                }
                is CoachEvent.GameOver -> haptics?.gameOver()
                is CoachEvent.Calibrated -> haptics?.tick()
                else -> {}
            }
            refreshHudBoard()
        }
        if (e is CoachEvent.GameOver) worker.execute { lastReview = pipeline?.buildReview() }
    }

    /** Speaks [message] only when the state actually changes. */
    private fun setState(s: CoachState, message: String?) {
        if (state == s) return
        state = s
        main.post {
            hud?.setState(s)
            if (message != null) {
                if (capturing) ScreenCaptureService.update(app, message)
                hud?.setText(s.label, message)
                speaker?.speak(message)
                statusListener?.invoke(message)
            }
        }
    }

    private fun refreshHudBoard() {
        val p = pipeline ?: return
        val cal = p.calibration ?: return
        val last = p.tracker.history.lastOrNull()?.move
        hud?.board?.update(p.position.placement(), cal.whiteAtBottom, last)
    }

    private fun newPipeline(): CoachPipeline {
        val eng = engine ?: EngineFactory.create(app).also { engine = it }
        engineName = eng.name
        return CoachPipeline(eng, settings, listener).also { it.manualRect = manualRect }
    }

    private fun ensurePipeline() {
        if (pipeline == null) pipeline = newPipeline()
    }

    // ------------------------------------------------------------------ capture lifecycle

    fun onCaptureStarted() {
        capturing = true
        state = CoachState.IDLE
        main.post {
            hud = hud ?: HudOverlay(app)
            hud?.attach()
        }
        worker.execute {
            ensurePipeline()
            if (pipeline!!.isCalibrated) setState(CoachState.TRACKING, "Coach is on. Watching the board.")
            else setState(CoachState.SEARCHING, "Coach is on. Open your chess app and show the board.")
        }
    }

    fun onCaptureStopped() {
        capturing = false
        state = CoachState.IDLE
        main.post { hud?.detach() }
        worker.execute { lastReview = pipeline?.buildReview() ?: lastReview }
    }

    /** Forget the current board and look for it again (new app, new theme, board moved). */
    fun requestCalibration() {
        worker.execute {
            pipeline = newPipeline()
            lastSearchAt = 0L
            state = CoachState.IDLE
            setState(CoachState.SEARCHING, "Looking for the board again.")
        }
    }

    fun isBusy(): Boolean = busy.get()

    /** Called from the capture thread. Frames that arrive while we are busy are dropped. */
    fun submitFrame(frame: RgbFrame) {
        if (uiVisible || marking) return
        if (!busy.compareAndSet(false, true)) return
        worker.execute {
            try {
                lastAnyFrame = frame
                ensurePipeline()
                val p = pipeline!!
                if (!p.isCalibrated) {
                    search(p, frame)
                } else {
                    p.onFrame(frame)
                    lastBoardFrame = frame
                    lastSeenRect = p.calibration?.rect
                    main.post { refreshHudBoard() }
                }
            } catch (e: Exception) {
                Log.e("CoachSession", "Frame failed", e)
            } finally {
                busy.set(false)
            }
        }
    }

    /** Board search is expensive, so automatic attempts run at most every 1.2 s. */
    private fun search(p: CoachPipeline, frame: RgbFrame) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSearchAt < 1200) return
        lastSearchAt = now
        tryCalibrate(p, frame)
    }

    /**
     * Learns the board from this frame, best method first:
     * 1. starting position (exact piece shapes),
     * 2. piece shapes saved from an earlier game,
     * 3. any position, from general piece outlines (a game in progress or a puzzle).
     */
    private fun tryCalibrate(p: CoachPipeline, frame: RgbFrame): Boolean {
        val start = p.calibrateFromStart(frame)
        if (start is CalibrationResult.Success) { lastBoardFrame = frame; lastSeenRect = start.calibration.rect; return true }
        if (start is CalibrationResult.Failure && !start.boardFound) {
            if (state != CoachState.NEED_START) setState(CoachState.SEARCHING, null)
            return false
        }
        lastBoardFrame = frame
        lastSeenRect = manualRect ?: BoardLocator.locate(frame)
        val saved = loadCalibration()
        if (saved != null && p.calibrateWithSaved(frame, saved)) return true
        val any = p.calibrateFromAny(frame)
        if (any is CalibrationResult.Success) return true
        setState(CoachState.NEED_START, (any as CalibrationResult.Failure).reason)
        return false
    }

    // ------------------------------------------------------------------ manual board marking

    @Volatile var manualRect: BoardRect? = null
        private set

    fun startBoardMarking() {
        if (!capturing) {
            speaker?.speak("Start screen coaching first, then mark the board.")
            return
        }
        if (!android.provider.Settings.canDrawOverlays(app)) {
            speaker?.speak("Allow the floating coach card first.")
            return
        }
        marking = true
        main.post {
            hud?.detach()
            BoardMarker(app, onDone = { l, t, r, b ->
                val s = frameScale
                val size = ((r - l + b - t) / 2f * s).toInt()
                setManualRect(BoardRect((l * s).toInt(), (t * s).toInt(), size))
                marking = false
                hud?.attach()
                speaker?.speak("Board marked. Show the starting position once so I can learn the pieces.")
            }, onCancel = {
                marking = false
                hud?.attach()
            }).show()
        }
    }

    fun setManualRect(rect: BoardRect?) {
        manualRect = rect
        try {
            val f = File(app.filesDir, "manual_board.txt")
            if (rect == null) f.delete() else f.writeText("${rect.left} ${rect.top} ${rect.size}")
        } catch (_: Exception) {}
        requestCalibration()
    }

    private fun loadManualRect(): BoardRect? = try {
        File(app.filesDir, "manual_board.txt").takeIf { it.exists() }?.readText()?.trim()?.split(' ')?.let {
            BoardRect(it[0].toInt(), it[1].toInt(), it[2].toInt())
        }
    } catch (_: Exception) { null }

    // ------------------------------------------------------------------ card buttons

    fun hint() = worker.execute { pipeline?.requestHint() }

    /** Best move on the live board (card button, notification button or Quick Settings tile). */
    fun bestMove() {
        if (!capturing) { speaker?.speak("Start coaching first, then open your chess app."); return }
        worker.execute {
            ensurePipeline()
            val p = pipeline!!
            if (!p.isCalibrated) {
                val f = lastAnyFrame
                if (f == null || !tryCalibrate(p, f)) {
                    deliver(com.assistivechess.core.pipeline.CoachEvent.Status(
                        if (state == CoachState.NEED_START) "I can see the board but can't read the pieces yet. Start a new game once and I'll learn them."
                        else "I can't find a chessboard on the screen. Open your chess game, then press Best move again."))
                    return@execute
                }
            }
            p.bestMoveNow(p.lastClearFrame ?: lastAnyFrame)
        }
    }

    /** Re-read the board right now and say what the coach sees. */
    fun scan() {
        if (!capturing) { speaker?.speak("Start coaching first, then open your chess app."); return }
        worker.execute {
            ensurePipeline()
            val p = pipeline!!
            if (!p.isCalibrated) {
                val f = lastAnyFrame
                if (f != null && tryCalibrate(p, f)) return@execute // "Board found…" is spoken
                deliver(com.assistivechess.core.pipeline.CoachEvent.Status(
                    if (state == CoachState.NEED_START) "I can see the board but can't read the pieces yet. Start a new game once and I'll learn them."
                    else "I can't find a chessboard on the screen. Open your chess game and press Scan again."))
                return@execute
            }
            p.scanNow(p.lastClearFrame ?: lastAnyFrame)
        }
    }

    fun describeBoard() = worker.execute { pipeline?.describeBoard() }
    fun repeatLast() = main.post { pipeline?.lastSpeech?.takeIf { it.isNotBlank() }?.let { speaker?.speak(it, interrupt = true) } }

    fun stopCapture() {
        app.startService(Intent(app, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
    }

    // ------------------------------------------------------------------ review & diagnostics

    fun buildReviewAsync(done: (GameReview?) -> Unit) {
        worker.execute {
            lastReview = pipeline?.buildReview()?.takeIf { it.plies.isNotEmpty() } ?: lastReview
            val r = lastReview
            main.post { done(r) }
        }
    }

    class Snapshot(
        val frame: RgbFrame?,
        val rect: BoardRect?,
        val grid: Array<Piece?>?,
        val whiteAtBottom: Boolean,
        val state: CoachState,
        val engine: String,
        val stockfish: Boolean,
        val hasSavedPieces: Boolean,
        val manual: Boolean,
        val confidence: Float?,
        val moves: Int,
    )

    fun snapshot(): Snapshot {
        val p = pipeline
        val cal = p?.calibration
        return Snapshot(
            frame = lastBoardFrame ?: lastAnyFrame,
            rect = cal?.rect ?: lastSeenRect,
            grid = if (p != null && cal != null) p.position.placement() else null,
            whiteAtBottom = cal?.whiteAtBottom ?: true,
            state = state,
            engine = engineName,
            stockfish = EngineFactory.stockfishBundled(app),
            hasSavedPieces = calibrationFile().exists(),
            manual = manualRect != null,
            confidence = p?.lastRecognition?.confidence,
            moves = p?.tracker?.history?.size ?: 0,
        )
    }

    fun forgetLearnedPieces() {
        calibrationFile().delete()
        requestCalibration()
    }

    // ------------------------------------------------------------------ offline demo

    /** Replays a scripted game as synthetic screenshots through the real pipeline (vision included). */
    fun runSimulatorDemo(onDone: () -> Unit) {
        main.post {
            if (android.provider.Settings.canDrawOverlays(app)) {
                hud = hud ?: HudOverlay(app)
                hud?.attach()
            }
        }
        worker.execute {
            val demo = newPipeline()
            pipeline = demo
            val steps = MockBoardSimulator().steps()
            deliver(CoachEvent.Status("Demo game, analysed by $engineName."))
            demo.calibrateFromStart(steps.first().frame)
            for (s in steps.drop(1)) {
                waitForSpeech()
                repeat(settings.stableFrames) { demo.onFrame(s.frame) }
            }
            waitForSpeech()
            lastReview = demo.buildReview()
            pipeline = null // the next real session starts clean
            state = CoachState.IDLE
            main.post { if (!capturing) hud?.detach(); onDone() }
        }
    }

    private fun waitForSpeech() {
        Thread.sleep(700)
        var waited = 0
        while (speaker?.isSpeaking() == true && waited < 25_000) { Thread.sleep(200); waited += 200 }
    }

    // ------------------------------------------------------------------ persistence

    private fun calibrationFile() = File(app.filesDir, "pieces_v2.txt")

    private fun saveCalibration() {
        worker.execute {
            pipeline?.calibration?.let {
                try { calibrationFile().writeText(CalibrationCodec.encode(it)) } catch (_: Exception) {}
            }
        }
    }

    private fun loadCalibration(): Calibration? =
        try { calibrationFile().takeIf { it.exists() }?.readText()?.let { CalibrationCodec.decode(it) } } catch (_: Exception) { null }
}
