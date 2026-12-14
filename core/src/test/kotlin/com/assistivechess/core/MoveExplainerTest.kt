package com.assistivechess.core

import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Position
import com.assistivechess.core.engine.EngineResult
import com.assistivechess.core.engine.Evaluation
import com.assistivechess.core.engine.MockEngine
import com.assistivechess.core.explain.MoveExplainer
import com.assistivechess.core.explain.MoveQuality
import com.assistivechess.core.explain.Theme
import com.assistivechess.core.explain.Verbosity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveExplainerTest {
    private val explainer = MoveExplainer(Verbosity.DETAILED)

    private fun m(uci: String) = Move.parseUci(uci)!!
    private fun themes(fen: String, uci: String) = explainer.themesOf(Fen.parse(fen), m(uci)).map { it.theme }
    private fun result(best: String?, cp: Int, mate: Int? = null) =
        EngineResult(best?.let { m(it) }, if (mate != null) Evaluation.mate(mate) else Evaluation(cp), emptyList(), 10)

    @Test fun classificationThresholds() {
        assertEquals(MoveQuality.BEST, explainer.classify(0))
        assertEquals(MoveQuality.EXCELLENT, explainer.classify(25))
        assertEquals(MoveQuality.GOOD, explainer.classify(60))
        assertEquals(MoveQuality.INACCURACY, explainer.classify(120))
        assertEquals(MoveQuality.MISTAKE, explainer.classify(250))
        assertEquals(MoveQuality.BLUNDER, explainer.classify(600))
    }

    @Test fun detectsFreeCapture() {
        assertTrue(Theme.CAPTURE_FREE in themes("4k3/8/8/3n4/8/8/8/3RK3 w - - 0 1", "d1d5"))
    }

    @Test fun detectsHangingMovedPiece() {
        val t = explainer.themesOf(Fen.parse("4k3/8/8/4p3/8/8/8/3QK3 w - - 0 1"), m("d1d4"))
        val hit = t.first { it.theme == Theme.HANGS_MOVED_PIECE }
        assertTrue(hit.phrase.contains("queen on d4"))
        assertTrue(hit.phrase.contains("by the pawn"))
    }

    @Test fun detectsKnightForkWithCheck() {
        val t = themes("r3k3/8/8/3N4/8/8/8/4K3 w - - 0 1", "d5c7")
        assertTrue(Theme.CHECK in t)
        assertTrue(Theme.FORK in t)
    }

    @Test fun detectsCheckmateAndCastling() {
        assertTrue(Theme.CHECKMATE in themes("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4", "h5f7"))
        assertTrue(Theme.CASTLE in themes("r1bqk2r/pppp1ppp/2n2n2/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 6 5", "e1g1"))
    }

    @Test fun detectsDevelopmentAndCenter() {
        val start = Position.start()
        assertTrue(Theme.DEVELOPMENT in explainer.themesOf(start, m("g1f3")).map { it.theme })
        assertTrue(Theme.CENTER in explainer.themesOf(start, m("e2e4")).map { it.theme })
    }

    @Test fun detectsPieceLeftUnprotected() {
        // The knight on d4 guards the bishop on b5 against the rook; moving it away leaves the bishop en prise.
        val t = themes("1r4k1/8/8/1B6/3N4/8/8/4K3 w - - 0 1", "d4f5")
        assertTrue(t.toString(), Theme.LEAVES_PIECE_HANGING in t)
    }

    @Test fun bestMoveIsLabelledBest() {
        val e = explainer.explain(Position.start(), m("e2e4"), result("e2e4", 30), result("e7e5", 25))
        assertEquals(MoveQuality.BEST, e.quality)
        assertNull(e.betterMove)
        assertTrue(e.text.startsWith("White played pawn from e2 to e4."))
        assertTrue(e.text.contains("the best move"))
    }

    @Test fun blunderExplainsBetterMove() {
        val before = Fen.parse("4k3/8/8/3n4/8/4p3/8/3QK3 w - - 0 1")
        val e = explainer.explain(before, m("d1d4"), result("d1d5", 300), result("e8d7", -500))
        assertEquals(MoveQuality.BLUNDER, e.quality)
        assertEquals("Qxd5", e.betterMoveSan)
        assertTrue(e.text, e.text.contains("This is a blunder."))
        assertTrue(e.text, e.text.contains("A stronger move was Qxd5, which wins the knight on d5 for free"))
        assertTrue(e.text, e.text.contains("Black is winning"))
    }

    @Test fun allowingMateIsAlwaysABlunder() {
        val before = Fen.parse("r1bqkbnr/pppp1ppp/2n5/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 3 3")
        val e = explainer.explain(before, m("g8f6"), result("g7g6", 20), result("h5f7", 0, mate = 1))
        assertEquals(MoveQuality.BLUNDER, e.quality)
        assertTrue(e.themes.any { it.theme == Theme.ALLOWS_MATE })
        assertTrue(e.text, e.text.contains("allows White to force checkmate"))
    }

    @Test fun forcedMoveIsRecognised() {
        val before = Fen.parse("7k/8/8/8/8/8/6q1/7K w - - 0 1")
        val e = explainer.explain(before, m("h1g2"), result("h1g2", 0), result(null, 0))
        assertEquals(MoveQuality.FORCED, e.quality)
    }

    @Test fun briefModeIsShorterAndOmitsEvaluation() {
        val brief = MoveExplainer(Verbosity.BRIEF).explain(Position.start(), m("g1f3"), result("g1f3", 30), result("g8f6", 25))
        val detailed = explainer.explain(Position.start(), m("g1f3"), result("g1f3", 30), result("g8f6", 25))
        assertTrue(brief.text.length < detailed.text.length)
        assertFalse(brief.text.contains("equal"))
    }

    @Test fun narrateOnlyExplanationHasNoQuality() {
        val e = explainer.explain(Position.start(), m("d2d4"), null, null)
        assertNull(e.quality)
        assertFalse(e.text.contains("blunder"))
    }

    @Test fun hintsAreProgressive() {
        val pos = Fen.parse("4k3/8/8/3n4/8/8/8/3RK3 w - - 0 1")
        val r = result("d1d5", 300)
        val h1 = explainer.hint(pos, r, 1)
        val h2 = explainer.hint(pos, r, 2)
        assertTrue(h1, h1.contains("look at your rook on d1"))
        assertFalse(h1, h1.contains("Rxd5"))
        assertTrue(h2, h2.contains("Rxd5") && h2.contains("for free"))
    }

    @Test fun mockEngineFlagsScholarsMateBlunder() {
        val engine = MockEngine()
        val before = Fen.parse("r1bqkbnr/pppp1ppp/2n5/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 3 3")
        val move = m("g8f6")
        val e = explainer.explain(before, move, engine.analyze(before), engine.analyze(before.play(move)))
        assertEquals(MoveQuality.BLUNDER, e.quality)
        assertTrue(e.text, e.text.contains("force checkmate"))
    }
}
