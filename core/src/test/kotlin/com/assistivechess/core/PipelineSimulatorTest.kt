package com.assistivechess.core

import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.engine.MockEngine
import com.assistivechess.core.engine.SearchLimits
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.pipeline.CoachEvent
import com.assistivechess.core.pipeline.CoachMode
import com.assistivechess.core.pipeline.CoachPipeline
import com.assistivechess.core.pipeline.CoachSettings
import com.assistivechess.core.sim.BoardRenderer
import com.assistivechess.core.sim.MockBoardSimulator
import com.assistivechess.core.vision.BoardLocator
import com.assistivechess.core.vision.BoardRecognizer
import com.assistivechess.core.vision.CalibrationCodec
import com.assistivechess.core.vision.CalibrationResult
import com.assistivechess.core.vision.Calibrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PipelineSimulatorTest {
    private val renderer = BoardRenderer()

    @Test fun locatorFindsBoard() {
        val rect = BoardLocator.locate(renderer.render(Position.start()))!!
        assertTrue("$rect", abs(rect.left - renderer.rect.left) <= 3)
        assertTrue("$rect", abs(rect.top - renderer.rect.top) <= 3)
        assertTrue("$rect", abs(rect.size - renderer.rect.size) <= 6)
    }

    @Test fun calibrationAndRecognitionBothOrientations() {
        for (whiteBottom in listOf(true, false)) {
            val cal = (Calibrator.fromStartPosition(renderer.render(Position.start(), whiteBottom)) as CalibrationResult.Success).calibration
            assertEquals(whiteBottom, cal.whiteAtBottom)
            val mid = Fen.parse("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4")
            val rec = BoardRecognizer(cal).recognize(renderer.render(mid, whiteBottom, null))
            assertTrue("orientation $whiteBottom: ${Position(rec.grid, Side.WHITE, mid.castling, null, 0, 1).placementFen()}", mid.samePlacement(rec.grid))
        }
    }

    @Test fun calibrationFailsWhenNotAtStart() {
        val r = Calibrator.fromStartPosition(renderer.render(Fen.parse("4k3/8/8/8/8/8/8/4K3 w - - 0 1")))
        assertTrue(r is CalibrationResult.Failure)
    }

    @Test fun savedTemplatesWorkOnPuzzleBoardFlipped() {
        val cal = (Calibrator.fromStartPosition(renderer.render(Position.start())) as CalibrationResult.Success).calibration
        val restored = CalibrationCodec.decode(CalibrationCodec.encode(cal))!!
        val puzzle = Fen.parse("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4")
        val frame = renderer.render(puzzle, whiteAtBottom = false)
        val reused = (Calibrator.reuse(frame, restored) as CalibrationResult.Success).calibration
        assertEquals(false, reused.whiteAtBottom)
        assertTrue(puzzle.samePlacement(BoardRecognizer(reused).recognize(frame).grid))
    }

    @Test fun fullPipelineCoachesScholarsMate() {
        val events = ArrayList<CoachEvent>()
        val pipeline = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.BOT_PRACTICE, limits = SearchLimits(depth = 3))) { events += it }
        val steps = MockBoardSimulator().steps()
        assertTrue(pipeline.calibrateFromStart(steps.first().frame) is CalibrationResult.Success)
        for (s in steps) repeat(3) { pipeline.onFrame(s.frame) } // repeated frames = stable screen

        val moves = events.filterIsInstance<CoachEvent.MovePlayed>()
        assertEquals(MockBoardSimulator.DEMO_GAME, moves.map { it.record.move.uci() })
        assertTrue(moves.all { it.explanation != null })
        val blunder = moves.first { it.record.move.uci() == "g8f6" }
        assertEquals(MoveQuality.BLUNDER, blunder.explanation!!.quality)
        assertTrue(blunder.speech, blunder.speech.contains("force checkmate"))
        assertTrue(moves.last().speech.contains("checkmate"))
        val over = events.filterIsInstance<CoachEvent.GameOver>().single()
        assertEquals("White wins by checkmate", over.result)

        val review = pipeline.buildReview()
        assertEquals(7, review.plies.size)
        assertEquals(8, review.evalSeries.size)
        assertTrue((review.black.counts[MoveQuality.BLUNDER] ?: 0) >= 1)
        assertTrue(review.white.accuracy > review.black.accuracy)
        assertTrue(review.lessons.isNotEmpty())
        val spoken = review.spokenSummary(Side.BLACK)
        assertTrue(spoken, spoken.contains("blunder"))
    }

    @Test fun hintsRespectTurnAndMode() {
        val events = ArrayList<CoachEvent>()
        val p = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.PUZZLE, limits = SearchLimits(depth = 2))) { events += it }
        assertTrue(p.calibrateFromStart(renderer.render(Position.start())) is CalibrationResult.Success)
        val hint = p.requestHint()
        assertTrue(hint is CoachEvent.Hint)
        assertEquals(1, (hint as CoachEvent.Hint).level)
        assertTrue(p.requestHint().let { it is CoachEvent.Hint && it.level == 2 && it.speech.startsWith("Suggested move") })

        val narrate = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.NARRATE_ONLY)) { }
        narrate.calibrateFromStart(renderer.render(Position.start()))
        assertTrue(narrate.requestHint() is CoachEvent.Status)
    }

    @Test fun narrateModeDefersAnalysisToReview() {
        val events = ArrayList<CoachEvent>()
        val p = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.NARRATE_ONLY, limits = SearchLimits(depth = 2))) { events += it }
        val steps = MockBoardSimulator().steps()
        p.calibrateFromStart(steps.first().frame)
        steps.forEach { s -> repeat(2) { p.onGrid(s.position.placement()) } }
        val moves = events.filterIsInstance<CoachEvent.MovePlayed>()
        assertEquals(7, moves.size)
        assertTrue(moves.all { it.explanation == null })
        assertEquals("You played pawn from e2 to e4.", moves.first().speech)
        val review = p.buildReview()
        assertEquals(7, review.plies.size)
        assertNotNull(review.plies.first().explanation.quality)
    }

    @Test fun unstableFramesAreIgnoredAndNewPuzzleResyncs() {
        val events = ArrayList<CoachEvent>()
        val p = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.PUZZLE, limits = SearchLimits(depth = 1))) { events += it }
        p.calibrateFromStart(renderer.render(Position.start()))
        val after = Position.start().play(com.assistivechess.core.chess.Move.parseUci("e2e4")!!)
        p.onGrid(after.placement()) // seen once only: ignored
        p.onGrid(Position.start().placement())
        p.onGrid(Position.start().placement())
        assertNull(events.filterIsInstance<CoachEvent.MovePlayed>().firstOrNull())

        val puzzle = Fen.parse("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1")
        repeat(4) { p.onGrid(puzzle.placement()) }
        val changed = events.filterIsInstance<CoachEvent.PositionChanged>().last()
        assertEquals(Side.WHITE, changed.position.sideToMove)
        p.requestHint()
        val h2 = p.requestHint() as CoachEvent.Hint
        assertTrue(h2.speech, h2.speech.contains("Rd8#"))
    }
}
