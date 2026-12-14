package com.assistivechess.core

import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.FenResult
import com.assistivechess.core.chess.Position
import com.assistivechess.core.chess.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FenValidatorTest {

    private fun invalid(fen: String, expectFragment: String? = null) {
        val r = Fen.validate(fen)
        assertTrue("Expected invalid: $fen", r is FenResult.Invalid)
        if (expectFragment != null) {
            val errs = (r as FenResult.Invalid).errors.joinToString(" | ")
            assertTrue("Expected '$expectFragment' in: $errs", errs.contains(expectFragment, ignoreCase = true))
        }
    }

    @Test fun startPositionIsValidAndRoundTrips() {
        val r = Fen.validate(Position.START_FEN)
        assertTrue(r is FenResult.Valid)
        assertEquals(Position.START_FEN, (r as FenResult.Valid).position.toFen())
        assertEquals(Side.WHITE, r.position.sideToMove)
    }

    @Test fun complexValidPositions() {
        listOf(
            "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1",
            "rnbqkbnr/ppp1pppp/8/8/3pP3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 3",
            "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1",
            "4k3/8/8/8/8/8/8/4K3 b - - 99 150",
        ).forEach { assertTrue(it, Fen.isValid(it)) }
    }

    @Test fun rejectsStructuralProblems() {
        invalid("", "empty")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0", "6 fields")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1 1", "6 fields")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP w KQkq - 0 1", "8 ranks")
        invalid("rnbqkbnr/pppppppp/9/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        invalid("rnbqkbnr/pppppppp/44/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "two digits")
        invalid("rnbqkbnr/ppppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        invalid("rnbqkbnr/pppppppp/7/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "7 squares")
        invalid("rnbqkbnr/ppppxppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "not allowed")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR  w KQkq - 0 1", "one space")
        invalid(" rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "one space")
        invalid("r".repeat(101), "longer")
    }

    @Test fun rejectsCommandInjectionAndControlCharacters() {
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1\nquit", "not allowed")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1\r", "not allowed")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1;go", "not allowed")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR\tw KQkq - 0 1", "not allowed")
    }

    @Test fun rejectsIllegalMaterial() {
        invalid("rnbq1bnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQ - 0 1", "black must have exactly one king")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBKKBNR w kq - 0 1", "white must have exactly one king")
        invalid("rnbqkbnr/pppppppp/8/8/8/P7/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "more than 8 pawns")
        invalid("Pnbqkbnr/1ppppppp/8/8/8/8/PPPPPPP1/RNBQKBNR w KQk - 0 1", "first or eighth rank")
        invalid("4k3/8/8/8/8/8/QQQQQQQQ/QQ2K3 w - - 0 1", "promoted")
    }

    @Test fun rejectsBadSideCastlingAndEnPassant() {
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR B KQkq - 0 1", "side to move")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w QK - 0 1", "castling field")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KKQkq - 0 1", "castling field")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBN1 w KQkq - 0 1", "rook on h1")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQ1BNR w kq - 0 1", "white must have exactly one king")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq e4 0 1", "en passant field")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR b KQkq e3 0 1", "no white pawn")
        invalid("rnbqkbnr/ppp1pppp/8/8/3pP3/8/PPPP1PPP/RNBQKBNR w KQkq e3 0 3", "rank 6")
        invalid("rnbqkbnr/ppp1pppp/8/8/3pP3/8/PPPP1PPP/RNBQKBNR b KQkq e3 4 3", "halfmove clock must be 0")
    }

    @Test fun rejectsBadCounters() {
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 01 1", "halfmove")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 151 1", "above 150")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 0", "fullmove")
        invalid("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - -1 1")
    }

    @Test fun rejectsImpossibleCheckSituations() {
        invalid("8/8/8/3kK3/8/8/8/8 w - - 0 1", "next to each other")
        // Black king attacked by the rook while it is White's turn.
        invalid("7k/8/8/8/8/8/8/4K2R w - - 0 1", "in check but it is")
        // Triple check is impossible.
        invalid("4k3/8/5N2/1B6/8/8/8/4R1K1 b - - 0 1", "more than two")
    }

    @Test fun validPositionIsUsableForMoves() {
        val p = Fen.parse("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")
        assertEquals(48, p.legalMoves().size)
        assertFalse(p.isInCheck())
    }
}
