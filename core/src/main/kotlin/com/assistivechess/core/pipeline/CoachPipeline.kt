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
import com.assistivechess.core.tracking.Decision
import com.assistivechess.core.tracking.GameTracker
import com.assistivechess.core.tracking.PlyRecord
import com.assistivechess.core.vision.BoardRecognizer
import com.assistivechess.core.vision.BoardRect
import com.assistivechess.core.vision.Calibration
import com.assistivechess.core.vision.CalibrationResult
import com.assistivechess.core.vision.Calibrator
import com.assistivechess.core.vision.Recognition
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
    /** Deeper search used when the player presses "Best move". */
    val bestMoveLimits: SearchLimits = SearchLimits(depth = 22, moveTimeMs = 1500),
    val stableFrames: Int = 2,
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
    private var hintLevel = 0
    private var gameResult: String? = null
    var lastSpeech: String = ""
        private set

    val isCalibrated: Boolean get() = calibration != null
    val position: Position get() = tracker.current

    // ------------------------------------------------------------------ calibration

    /** Board area marked by hand (screen-frame pixels); skips automatic board search. */
    var manualRect: BoardRect? = null

    /** Last reading, for the live mini-board and the "what the coach sees" screen. */
    @Volatile var lastRecognition: Recognition? = null
        private set
    @Volatile var lastFrame: RgbFrame? = null
        private set

    /**
     * Calibrates from the starting position. Returns the failure (or null on success)
     * so the caller can decide how often to tell the user.
     */
    fun calibrateFromStart(frame: RgbFrame): CalibrationResult {
        lastFrame = frame
        val r = Calibrator.fromStartPosition(frame, manualRect)
        if (r is CalibrationResult.Success) applyCalibration(r.calibration, Position.start())
        return r
    }

    /** Uses previously learned piece templates on a game in progress or a puzzle. */
    fun calibrateWithSaved(frame: RgbFrame, saved: Calibration): Boolean {
        lastFrame = frame
        val r = Calibrator.reuse(frame, saved, manualRect)
        if (r !is CalibrationResult.Success) return false
        val rec = BoardRecognizer(r.calibration).recognize(frame)
        val pos = GameTracker.positionFromRecognition(rec, r.calibration.bottomSide) ?: return false
        calibration = r.calibration
        recognizer = BoardRecognizer(r.calibration)
        userSide = r.calibration.bottomSide
        resetGameState()
        tracker.reset(pos)
        lastRecognition = rec
        emit(CoachEvent.Calibrated(userSide, "Board found. You are playing ${userSide.spoken}. ${pos.sideToMove.spoken} to move."))
        return true
    }

    /**
     * Learns the piece style from whatever is on the board right now (game in
     * progress, puzzle, finished game) and adopts that position.
     */
    fun calibrateFromAny(frame: RgbFrame): CalibrationResult {
        lastFrame = frame
        val r = Calibrator.fromAnyPosition(frame, manualRect)
        if (r !is CalibrationResult.Success) return r
        val rz = BoardRecognizer(r.calibration)
        val rec = rz.recognize(frame)
        val pos = GameTracker.positionFromRecognition(rec, r.calibration.bottomSide)
            ?: return CalibrationResult.Failure("I can see the board but couldn't read the position yet. Press Scan again.", true)
        calibration = r.calibration
        recognizer = rz
        userSide = r.calibration.bottomSide
        resetGameState()
        tracker.reset(pos)
        lastRecognition = rec
        lastClearFrame = frame
        val turn = if (pos.legalMoves().isEmpty()) "The game is over." else if (pos.sideToMove == userSide) "It's your move." else "It's your opponent's move."
        emit(CoachEvent.Calibrated(userSide, "Board found. You are playing ${userSide.spoken}. $turn"))
        return r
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
        pendingKey = null; pendingCount = 0; hintLevel = 0; gameResult = null; unclearFrames = 0
    }

    // ------------------------------------------------------------------ frames

    private var pendingKey: String? = null
    private var pendingCount = 0
    private var unclearFrames = 0

    fun onFrame(frame: RgbFrame) {
        val rec = recognizer ?: return
        lastFrame = frame
        val r = rec.recognize(frame)
        lastRecognition = r
        if (onRecognition(r) !is Decision.Unclear) lastClearFrame = frame
    }

    /** Latest frame in which the board was clearly readable (not covered by a menu or the notification shade). */
    @Volatile var lastClearFrame: RgbFrame? = null
        private set

    /** Entry point that bypasses vision (simulator, tests). */
    fun onGrid(grid: Array<Piece?>) = onRecognition(Recognition.exact(grid))

    /** A decision must repeat on [CoachSettings.stableFrames] frames in a row (ignores animations). */
    fun onRecognition(r: Recognition): Decision {
        val d = tracker.evaluate(r, userSide)
        if (d.key == pendingKey) pendingCount++ else { pendingKey = d.key; pendingCount = 1 }
        if (d is Decision.Unclear) {
            unclearFrames++
            if (unclearFrames == UNCLEAR_WARN_FRAMES) emit(CoachEvent.Status(d.reason))
            return d
        }
        unclearFrames = 0
        // A whole new position (new game, puzzle) must be seen for longer than a move,
        // so a pop-up briefly covering part of the board can't reset the game.
        val needed = if (d is Decision.NewPosition) settings.stableFrames * 2 else settings.stableFrames
        if (pendingCount != needed) return d
        when (d) {
            is Decision.Moves -> {
                val plies = tracker.apply(d)
                learnFrom(r, plies)
                plies.forEach { handlePly(it) }
            }
            is Decision.NewPosition -> {
                tracker.apply(d)
                val keep = settings
                resetGameState()
                pendingKey = d.key; pendingCount = keep.stableFrames * 2
                // A new game shows every piece on its home square: re-learn the exact piece
                // shapes, which also corrects any guess made from a mid-game position.
                val frame = lastFrame
                val cal = calibration
                if (d.isNewGame && frame != null && cal != null) {
                    val r = Calibrator.fromStartPosition(frame, cal.rect)
                    if (r is CalibrationResult.Success) {
                        calibration = r.calibration
                        recognizer = BoardRecognizer(r.calibration)
                        userSide = r.calibration.bottomSide
                        emit(CoachEvent.Calibrated(userSide, "New game. You are playing ${userSide.spoken}."))
                        return d
                    }
                }
                val text = if (d.isNewGame) "New game. You are playing ${userSide.spoken}." else "New position. ${d.position.sideToMove.spoken} to move."
                emit(CoachEvent.PositionChanged(d.position, text))
            }
            else -> {}
        }
        return d
    }

    /** Every confirmed move teaches the recogniser how this app draws the moved piece. */
    private fun learnFrom(r: Recognition, plies: List<PlyRecord>) {
        val cal = calibration ?: return
        val patches = r.patches ?: return
        for (p in plies) {
            val piece = p.after[p.move.to] ?: continue
            cal.learn(piece.type, patches[p.move.to].mask)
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

    /**
     * Reads [frame] right now (no waiting for stable frames) and brings the
     * tracked position up to date: catches up on moves, or adopts a new position.
     */
    fun syncNow(frame: RgbFrame?): Position {
        val rz = recognizer
        if (frame != null && rz != null) {
            val r = rz.recognize(frame)
            lastRecognition = r
            when (val d = tracker.evaluate(r, userSide)) {
                is Decision.Moves -> {
                    val plies = tracker.apply(d)
                    learnFrom(r, plies)
                    plies.forEach { handlePly(it) }
                }
                is Decision.NewPosition -> {
                    tracker.apply(d)
                    resetGameState()
                }
                else -> {}
            }
            pendingKey = null; pendingCount = 0
        }
        return tracker.current
    }

    /** "Best move" button: deeper engine search on the live board, spoken with the reasons. */
    fun bestMoveNow(frame: RgbFrame?): CoachEvent {
        val e = when {
            !settings.mode.allowsLiveAnalysis ->
                CoachEvent.Status("Best move is off in narrate mode. Choose Puzzles or Bot games on the main screen.")
            !isCalibrated -> CoachEvent.Status("I haven't read the board yet. Open your chess game, then press Scan.")
            else -> {
                val pos = syncNow(frame)
                when {
                    pos.legalMoves().isEmpty() -> CoachEvent.Status("The game is over.")
                    pos.sideToMove != userSide -> CoachEvent.Status("It's your opponent's turn. Press Best move again when it's your move.")
                    else -> {
                        val r = engine.analyze(pos, settings.bestMoveLimits)
                        evalCache[pos.key()] = r
                        CoachEvent.Hint(3, explainer.bestMove(pos, r))
                    }
                }
            }
        }
        emit(e)
        return e
    }

    /** "Scan" button: re-read the board now and say what the coach sees. */
    fun scanNow(frame: RgbFrame?): CoachEvent {
        if (!isCalibrated) return CoachEvent.Status("Looking for the board.").also { emit(it) }
        val pos = syncNow(frame)
        val turn = if (pos.sideToMove == userSide) "It's your move." else "It's your opponent's move."
        val e = CoachEvent.Status("Board scanned. You are ${userSide.spoken}. $turn ${pos.legalMoves().size} legal moves.")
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

    private companion object { const val UNCLEAR_WARN_FRAMES = 8 }

    private fun emit(e: CoachEvent) {
        lastSpeech = e.speech
        listener.onEvent(e)
    }
}
