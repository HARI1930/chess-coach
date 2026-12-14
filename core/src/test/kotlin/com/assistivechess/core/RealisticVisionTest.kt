package com.assistivechess.core

import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Position
import com.assistivechess.core.engine.MockEngine
import com.assistivechess.core.engine.SearchLimits
import com.assistivechess.core.pipeline.CoachEvent
import com.assistivechess.core.pipeline.CoachMode
import com.assistivechess.core.pipeline.CoachPipeline
import com.assistivechess.core.pipeline.CoachSettings
import com.assistivechess.core.sim.RealisticRenderer
import com.assistivechess.core.vision.BoardLocator
import com.assistivechess.core.vision.CalibrationCodec
import com.assistivechess.core.vision.CalibrationResult
import com.assistivechess.core.vision.Calibrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Phone-like screenshots: full-width board touching the screen edges,
 * coordinate labels, last-move highlights, shaded pieces, scaling blur and
 * noise, four colour themes, both orientations.
 */
class RealisticVisionTest {

    private val game = listOf(
        "e2e4", "c7c5", "g1f3", "d7d6", "d2d4", "c5d4", "f3d4", "g8f6", "b1c3", "a7a6",
        "c1e3", "e7e5", "d4b3", "c8e6", "f2f3", "f8e7", "d1d2", "e8g8", "e1c1", "b8d7",
    )

    private fun quietPipeline(events: MutableList<CoachEvent>) =
        CoachPipeline(MockEngine(1), CoachSettings(mode = CoachMode.NARRATE_ONLY, limits = SearchLimits(depth = 1))) { events += it }

    @Test fun locatesFullWidthBoardOnEveryTheme() {
        for (theme in RealisticRenderer.THEMES) {
            val r = RealisticRenderer(theme)
            val rect = BoardLocator.locate(r.render(Position.start(), true, Move.parseUci("e2e4")))!!
            assertTrue("${theme.name} $rect", abs(rect.left - r.boardLeft) <= 3 && abs(rect.top - r.boardTop) <= 3 && abs(rect.size - r.boardSize) <= 5)
        }
    }

    @Test fun tracksAFullGameOnEveryThemeAndOrientation() {
        for (theme in RealisticRenderer.THEMES) for (whiteBottom in listOf(true, false)) {
            val r = RealisticRenderer(theme, seed = theme.name.length)
            val events = ArrayList<CoachEvent>()
            val p = quietPipeline(events)
            assertTrue("${theme.name}/$whiteBottom calibrate", p.calibrateFromStart(r.render(Position.start(), whiteBottom)) is CalibrationResult.Success)
            var pos = Position.start()
            for (uci in game) {
                val m = Move.parseUci(uci)!!
                pos = pos.play(m)
                val frame = r.render(pos, whiteBottom, m)
                repeat(2) { p.onFrame(frame) }
            }
            val played = events.filterIsInstance<CoachEvent.MovePlayed>().map { it.record.move.uci() }
            assertEquals("${theme.name} whiteBottom=$whiteBottom", game, played)
            assertEquals(pos.placementFen(), p.position.placementFen())
        }
    }

    @Test fun joinsGameInProgressWithSavedTemplates() {
        val r = RealisticRenderer()
        val cal = (Calibrator.fromStartPosition(r.render(Position.start())) as CalibrationResult.Success).calibration
        val saved = CalibrationCodec.decode(CalibrationCodec.encode(cal))!!
        val mid = Fen.parse("r2q1rk1/pp2bppp/2n1pn2/2pp4/3P1B2/2PBPN2/PP1N1PPP/R2QK2R w KQ - 0 9")
        for (whiteBottom in listOf(true, false)) {
            val p = quietPipeline(ArrayList())
            assertTrue(p.calibrateWithSaved(r.render(mid, whiteBottom), saved))
            assertEquals(mid.placementFen(), p.position.placementFen())
            assertEquals(whiteBottom, p.calibration!!.whiteAtBottom)
        }
    }

    @Test fun detectsNewGameAfterAGame() {
        val r = RealisticRenderer()
        val events = ArrayList<CoachEvent>()
        val p = quietPipeline(events)
        p.calibrateFromStart(r.render(Position.start()))
        var pos = Position.start()
        for (uci in game.take(6)) { val m = Move.parseUci(uci)!!; pos = pos.play(m); repeat(2) { p.onFrame(r.render(pos, true, m)) } }
        repeat(4) { p.onFrame(r.render(Position.start())) }
        val change = events.last()
        assertTrue(change.speech, change.speech.startsWith("New game"))
        assertEquals(Position.start().placementFen(), p.position.placementFen())
    }

    @Test fun singleFrameGlitchIsNotAMove() {
        val r = RealisticRenderer()
        val events = ArrayList<CoachEvent>()
        val p = quietPipeline(events)
        p.calibrateFromStart(r.render(Position.start()))
        val e4 = Position.start().play(Move.parseUci("e2e4")!!)
        p.onFrame(r.render(e4))              // seen once (mid-animation): ignored
        repeat(3) { p.onFrame(r.render(Position.start())) }
        assertTrue(events.none { it is CoachEvent.MovePlayed })
    }

    @Test fun bestMoveButtonReadsLiveBoardAndFindsMate() {
        val r = RealisticRenderer()
        val events = ArrayList<CoachEvent>()
        val p = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.BOT_PRACTICE, bestMoveLimits = SearchLimits(depth = 3))) { events += it }
        p.calibrateFromStart(r.render(Position.start()))
        // The coach missed the opening moves; the button must still read the live board.
        val pos = Fen.parse("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4")
        val e = p.bestMoveNow(r.render(pos))
        assertTrue(e.speech, e is CoachEvent.Hint && e.speech.startsWith("Best move: Queen on h5 takes pawn on f7, checkmate. That is Qxf7#."))

        val narrate = CoachPipeline(MockEngine(), CoachSettings(mode = CoachMode.NARRATE_ONLY)) { }
        narrate.calibrateFromStart(r.render(Position.start()))
        assertTrue(narrate.bestMoveNow(r.render(pos)) is CoachEvent.Status)
    }

    @Test fun scanCatchesUpOnMissedMoves() {
        val r = RealisticRenderer()
        val events = ArrayList<CoachEvent>()
        val p = quietPipeline(events)
        p.calibrateFromStart(r.render(Position.start()))
        val pos = Position.start().play(Move.parseUci("e2e4")!!)
        p.scanNow(r.render(pos, true, Move.parseUci("e2e4")))
        assertEquals("e2e4", events.filterIsInstance<CoachEvent.MovePlayed>().single().record.move.uci())
        assertTrue(events.last().speech.contains("opponent's move"))
    }

    @Test fun readsAGameInProgressWithoutEverSeeingTheStart() {
        val positions = listOf(
            "r2q1rk1/pp2bppp/2n1pn2/2pp4/3P1B2/2PBPN2/PP1N1PPP/R2QK2R w KQ - 0 9",
            "8/5pk1/6p1/3R4/8/6P1/5PKP/r7 b - - 0 40",
            "r1b2rk1/2q1bppp/p2p1n2/np2p3/3PP3/5N1P/PPBN1PP1/R1BQR1K1 w - - 0 13",
        )
        for (theme in RealisticRenderer.THEMES.take(2)) for (whiteBottom in listOf(true, false)) for (fen in positions) {
            val pos = Fen.parse(fen)
            val p = quietPipeline(ArrayList())
            val r = p.calibrateFromAny(RealisticRenderer(theme).render(pos, whiteBottom))
            assertTrue("${theme.name}/$whiteBottom $fen: $r", r is CalibrationResult.Success)
            assertEquals("${theme.name}/$whiteBottom", pos.placementFen(), p.position.placementFen())
            assertEquals(whiteBottom, p.calibration!!.whiteAtBottom)
        }
    }

    @Test fun midGameStartThenKeepsTrackingMoves() {
        val r = RealisticRenderer()
        val events = ArrayList<CoachEvent>()
        val p = quietPipeline(events)
        var pos = Fen.parse("r1b2rk1/2q1bppp/p2p1n2/np2p3/3PP3/5N1P/PPBN1PP1/R1BQR1K1 w - - 0 13")
        assertTrue(p.calibrateFromAny(r.render(pos)) is CalibrationResult.Success)
        for (uci in listOf("d4d5", "c7c4", "b2b3", "c4c7", "c2d3", "a5b7")) {
            val m = Move.parseUci(uci)!!
            pos = pos.play(m)
            repeat(2) { p.onFrame(r.render(pos, true, m)) }
        }
        assertEquals(listOf("d4d5", "c7c4", "b2b3", "c4c7", "c2d3", "a5b7"), events.filterIsInstance<CoachEvent.MovePlayed>().map { it.record.move.uci() })
    }
}
