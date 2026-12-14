package com.assistivechess.core.pipeline

import com.assistivechess.core.chess.Notation
import com.assistivechess.core.chess.Piece
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.engine.ChessEngine
import com.assistivechess.core.engine.EngineResult
import com.assistivechess.core.engine.Evaluation
import com.assistivechess.core.engine.SearchLimits
import com.assistivechess.core.explain.MoveExplainer
import com.assistivechess.core.explain.MoveExplanation
import com.assistivechess.core.explain.Verbosity
import com.assistivechess.core.review.AnalyzedPly
import com.assistivechess.core.review.GameReview
import com.assistivechess.core.review.ReviewBuilder
import com.assistivechess.core.tracking.GameTracker
import com.assistivechess.core.tracking.PlyRecord
import com.assistivechess.core.tracking.TrackResult
import com.assistivechess.core.vision.BoardRecognizer
import com.assistivechess.core.vision.Calibration
import com.assistivechess.core.vision.CalibrationResult
import com.assistivechess.core.vision.Calibrator
import com.assistivechess.core.vision.RgbFrame

enum class CoachMode(val label: String, val allowsLiveAnalysis: Boolean) {
    /** Puzzles and positions you set up yourself: live evaluation and hints. */
    PUZZLE("Puzzle training", true),
    /** Games against a computer bot: live evaluation and hints. */
    BOT_PRACTICE("Practice vs bot", true),
    /** Any game: moves are read aloud only. Analysis waits for the post-game review. */
    NARRATE_ONLY("Narrate moves only", false),
}

data class CoachSettings(
    val mode: CoachMode = CoachMode.NARRATE_ONLY,
    val verbosity: Verbosity = Verbosity.DETAILED,
    val autoHint: Boolean = false,
    val limits: SearchLimits = SearchLimits(),
    val stableFrames: Int = 2,
    val minConfidence: Float = 0.15f,
)

sealed class CoachEvent {
    abstract val speech: String

    data class Status(override val speech: String) : CoachEvent()
    data class Calibrated(val userSide: Side, override val speech: String) : CoachEvent()
    data class MovePlayed(
        val record: PlyRecord,
        val byUser: Boolean,
        val explanation: MoveExplanation?,
        val evalAfter: Evaluation?,
        override val speech: String,
    ) : CoachEvent()
    data class Hint(val level: Int, override val speech: String) : CoachEvent()
    data class PositionChanged(val position: Position, override val speech: String) : CoachEvent()
    data class GameOver(val result: String, override val speech: String) : CoachEvent()
}

fun interface CoachListener {
    fun onEvent(event: CoachEvent)
}

/**
 * Screen frame -> board grid -> legal move -> engine -> explanation -> events.
 * Synchronous and single-threaded by design: the app calls it from one
 * background worker, tests call it directly.
 */
class CoachPipeline(
    private val engine: ChessEngine,
    settings: CoachSettings,
    private val listener: CoachListener,
) {
    var settings: CoachSettings = settings
        set(value) { field = value; explainer.verbosity = value.verbosity }

    private val explainer = MoveExplainer(settings.verbosity)
    val tracker = GameTracker()
    var calibration: Calibration? = null
        private set
    private var recognizer: BoardRecognizer? = null
    var userSide: Side = Side.WHITE

    private val evalCache = HashMap<String, EngineResult>()
    private val analyzed = ArrayList<AnalyzedPly>()
    private val pendingAnalysis = ArrayList<PlyRecord>()
    private var candidate: Array<Piece?>? = null
    private var candidateCount = 0
    private var hintLevel = 0
    private var gameResult: String? = null
    var lastSpeech: String = ""
        private set

    val isCalibrated: Boolean get() = calibration != null
    val position: Position get() = tracker.current

    // ------------------------------------------------------------------ calibration

    fun calibrateFromStart(frame: RgbFrame): Boolean = when (val r = Calibrator.fromStartPosition(frame)) {
        is CalibrationResult.Success -> { applyCalibration(r.calibration, Position.start()); true }
        is CalibrationResult.Failure -> { emit(CoachEvent.Status(r.reason)); false }
    }

    /** Use previously saved templates on a mid-game or puzzle board. */
    fun calibrateWithSaved(frame: RgbFrame, saved: Calibration): Boolean {
        val r = Calibrator.reuse(frame, saved)
        if (r !is CalibrationResult.Success) { emit(CoachEvent.Status((r as CalibrationResult.Failure).reason)); return false }
        calibration = r.calibration
        recognizer = BoardRecognizer(r.calibration)
        userSide = r.calibration.bottomSide
        resetGameState()
        val grid = recognizer!!.recognize(frame).grid
        val pos = GameTracker.positionFromGrid(grid, userSide) ?: GameTracker.positionFromGrid(grid, userSide.opposite)
        if (pos == null) {
            emit(CoachEvent.Status("I found the board but could not read a legal position yet."))
            return true
        }
        tracker.reset(pos)
        emit(CoachEvent.Calibrated(userSide, "Board found. You are playing ${userSide.spoken}. ${pos.sideToMove.spoken} to move."))
        return true
    }

    fun applyCalibration(cal: Calibration, start: Position) {
        calibration = cal
        recognizer = BoardRecognizer(cal)
        userSide = cal.bottomSide
        resetGameState()
        tracker.reset(start)
        emit(CoachEvent.Calibrated(userSide, "Board found. You are playing ${userSide.spoken}."))
    }

    private fun resetGameState() {
        analyzed.clear(); pendingAnalysis.clear(); evalCache.clear()
        candidate = null; candidateCount = 0; hintLevel = 0; gameResult = null
    }

    // ------------------------------------------------------------------ frames

    fun onFrame(frame: RgbFrame) {
        val rec = recognizer ?: return
        val r = rec.recognize(frame)
        if (r.confidence < settings.minConfidence) return
        onGrid(r.grid)
    }

    /** Entry point that bypasses vision (simulator, tests). Debounces animations. */
    fun onGrid(grid: Array<Piece?>) {
        val prev = candidate
        if (prev != null && prev.contentEquals(grid)) candidateCount++ else { candidate = grid.copyOf(); candidateCount = 1 }
        if (candidateCount != settings.stableFrames) return
        when (val t = tracker.observe(grid, userSide)) {
            TrackResult.NoChange -> {}
            is TrackResult.Moves -> t.plies.forEach { handlePly(it) }
            is TrackResult.Resynced -> {
                resetGameState()
                candidate = grid.copyOf(); candidateCount = settings.stableFrames
                emit(CoachEvent.PositionChanged(t.position, "New position detected. ${t.position.sideToMove.spoken} to move."))
            }
            is TrackResult.Rejected -> {}
        }
    }

    private fun handlePly(ply: PlyRecord) {
        val byUser = ply.before.sideToMove == userSide
        hintLevel = 0
        val event = if (settings.mode.allowsLiveAnalysis) {
            val before = analyze(ply.before)
            val after = analyze(ply.after)
            val exp = explainer.explain(ply.before, ply.move, before, after)
            analyzed += AnalyzedPly(ply, before.evaluation, after.evaluation, exp)
            CoachEvent.MovePlayed(ply, byUser, exp, after.evaluation, exp.text)
        } else {
            pendingAnalysis += ply
            val who = if (byUser) "You played" else "${ply.before.sideToMove.spoken} played"
            val said = Notation.spoken(ply.before, ply.move)
            val text = if (said.startsWith("Castles")) "${if (byUser) "You" else ply.before.sideToMove.spoken} castled${said.removePrefix("Castles")}."
            else "$who ${said.replaceFirstChar { it.lowercase() }}."
            CoachEvent.MovePlayed(ply, byUser, null, null, text)
        }
        emit(event)

        val pos = ply.after
        when {
            pos.isCheckmate() -> finish("${pos.sideToMove.opposite.spoken} wins by checkmate")
            pos.isStalemate() -> finish("Draw by stalemate")
            pos.isInsufficientMaterial() -> finish("Draw by insufficient material")
            settings.autoHint && settings.mode.allowsLiveAnalysis && !byUser && pos.sideToMove == userSide -> {
                hintLevel = 2
                emit(CoachEvent.Hint(2, explainer.hint(pos, analyze(pos), 2)))
            }
        }
    }

    private fun finish(result: String) {
        gameResult = result
        emit(CoachEvent.GameOver(result, "$result. Open the review to see what happened."))
    }

    // ------------------------------------------------------------------ user actions

    fun requestHint(): CoachEvent {
        val pos = tracker.current
        val e = when {
            !settings.mode.allowsLiveAnalysis ->
                CoachEvent.Status("Hints are off in narrate mode. Switch to puzzle or bot practice to use hints.")
            pos.legalMoves().isEmpty() -> CoachEvent.Status("The game is over.")
            pos.sideToMove != userSide -> CoachEvent.Status("It is not your turn yet.")
            else -> { hintLevel++; CoachEvent.Hint(hintLevel, explainer.hint(pos, analyze(pos), hintLevel)) }
        }
        emit(e)
        return e
    }

    fun describeBoard(): String {
        val text = Notation.describeBoard(tracker.current)
        emit(CoachEvent.Status(text))
        return text
    }

    /** Analyses any narrated-only moves, then builds the post-game review. */
    fun buildReview(): GameReview {
        if (pendingAnalysis.isNotEmpty()) {
            for (ply in pendingAnalysis) {
                val before = analyze(ply.before)
                val after = analyze(ply.after)
                analyzed += AnalyzedPly(ply, before.evaluation, after.evaluation, explainer.explain(ply.before, ply.move, before, after))
            }
            pendingAnalysis.clear()
            analyzed.sortBy { it.record.index }
        }
        return ReviewBuilder.build(analyzed.toList(), gameResult)
    }

    private fun analyze(pos: Position): EngineResult =
        evalCache.getOrPut(pos.key()) { engine.analyze(pos, settings.limits) }

    private fun emit(e: CoachEvent) {
        lastSpeech = e.speech
        listener.onEvent(e)
    }
}
