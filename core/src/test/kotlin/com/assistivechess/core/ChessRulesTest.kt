package com.assistivechess.core

import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Notation
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import com.assistivechess.core.chess.Sq
import com.assistivechess.core.engine.Evaluation
import com.assistivechess.core.engine.MockEngine
import com.assistivechess.core.engine.UciParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessRulesTest {

    private fun perft(p: Position, depth: Int): Long =
        if (depth == 0) 1 else p.legalMoves().sumOf { perft(p.applyUnchecked(it), depth - 1) }

    // Reference counts from the Chess Programming Wiki "Perft Results" page.
    @Test fun perftStart() = assertEquals(8902L, perft(Position.start(), 3))
    @Test fun perftKiwipete() = assertEquals(2039L, perft(Fen.parse("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"), 2))
    @Test fun perftPosition3() = assertEquals(2812L, perft(Fen.parse("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1"), 3))
    @Test fun perftPosition4() = assertEquals(9467L, perft(Fen.parse("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1"), 3))

    @Test fun sanAndSpokenForms() {
        val p = Fen.parse("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4")
        val mate = Move.parseUci("h5f7")!!
        assertEquals("Qxf7#", Notation.san(p, mate))
        assertEquals("Queen on h5 takes pawn on f7, checkmate", Notation.spoken(p, mate))
        assertEquals("Nf3", Notation.san(Position.start(), Move.parseUci("g1f3")!!))
        // Disambiguation: two rooks can reach d1.
        val r = Fen.parse("4k3/8/8/8/8/8/8/R3K2R w - - 0 1")
        assertEquals("O-O", Notation.san(Fen.parse("4k3/8/8/8/8/8/8/R3K2R w KQ - 0 1"), Move.parseUci("e1g1")!!))
        val rooks = Fen.parse("4k3/8/8/8/8/8/8/R4RK1 w - - 0 1")
        assertEquals("Rad1", Notation.san(rooks, Move.parseUci("a1d1")!!))
        assertTrue(r.legalMoves().isNotEmpty())
    }

    @Test fun enPassantAndPromotion() {
        val ep = Fen.parse("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2")
        val m = Move.parseUci("e5d6")!!
        assertTrue(ep.isLegal(m))
        val after = ep.play(m)
        assertNull("captured pawn removed", after[Sq.parse("d5")!!])
        assertEquals("exd6", Notation.san(ep, m))
        val promo = Fen.parse("8/4P1k1/8/8/8/8/8/4K3 w - - 0 1")
        assertEquals(4, promo.legalMoves().count { it.from == 52 && it.to == 60 })
        assertEquals("e8=Q", Notation.san(promo, Move.parseUci("e7e8q")!!))
    }

    @Test fun uciInfoParsing() {
        val i = UciParser.parseInfo("info depth 18 seldepth 25 multipv 1 score cp -34 nodes 1000 nps 5000 pv e7e5 g1f3 b8c6")!!
        assertEquals(18, i.depth); assertEquals(-34, i.cp); assertEquals(listOf("e7e5", "g1f3", "b8c6"), i.pv)
        val mate = UciParser.parseInfo("info depth 5 score mate -2 pv e1e2")!!
        assertEquals(-2, mate.mate)
        assertNull(UciParser.parseInfo("info string NNUE evaluation enabled"))
        assertEquals("e2e4", UciParser.parseBestMove("bestmove e2e4 ponder e7e5"))
        assertEquals("", UciParser.parseBestMove("bestmove (none)"))
        assertNull(UciParser.parseBestMove("readyok"))
        // Illegal moves in a PV are cut off.
        assertEquals(1, UciParser.legalLine(Position.start(), listOf("e2e4", "e2e4")).size)
    }

    @Test fun evaluationPerspective() {
        assertEquals(-34, Evaluation.fromSideToMove(Side.WHITE, -34, null).whiteCp)
        assertEquals(34, Evaluation.fromSideToMove(Side.BLACK, -34, null).whiteCp)
        val m = Evaluation.fromSideToMove(Side.BLACK, null, 2)
        assertTrue(m.mateFor(Side.BLACK))
        assertEquals("Black can force checkmate in 2 moves", m.spoken())
    }

    @Test fun mockEngineFindsMateInOne() {
        val p = Fen.parse("r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4")
        val r = MockEngine().analyze(p)
        assertEquals("h5f7", r.bestMove!!.uci())
        assertEquals(1, r.evaluation.mateIn)
        assertTrue(r.evaluation.mateFor(Side.WHITE))
    }
}
