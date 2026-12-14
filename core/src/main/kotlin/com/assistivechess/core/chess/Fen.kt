package com.assistivechess.core.chess

import kotlin.math.abs
import kotlin.math.max

sealed class FenResult {
    data class Valid(val position: Position) : FenResult()
    data class Invalid(val errors: List<String>) : FenResult()
}

/**
 * Strict FEN parser and validator.
 *
 * Every position sent to Stockfish passes through here first, and only the
 * re-serialised, canonical FEN of a valid [Position] is ever written to the
 * engine. That blocks malformed boards from vision errors and any attempt to
 * smuggle extra UCI commands (newlines, control characters) into the engine.
 */
object Fen {
    const val MAX_LENGTH = 100

    private val ALLOWED_CHARS = Regex("^[pnbrqkPNBRQK1-8/ wa-h0-9KQkq-]+$")
    private val RANK_CHARS = Regex("^[pnbrqkPNBRQK1-8]{1,8}$")
    private val CASTLING = Regex("^(-|K?Q?k?q?)$")
    private val EP = Regex("^(-|[a-h][36])$")
    private val HALFMOVE = Regex("^(0|[1-9][0-9]{0,2})$")
    private val FULLMOVE = Regex("^[1-9][0-9]{0,3}$")

    fun parse(fen: String): Position = when (val r = validate(fen)) {
        is FenResult.Valid -> r.position
        is FenResult.Invalid -> throw IllegalArgumentException("Invalid FEN: ${r.errors.joinToString("; ")}")
    }

    fun isValid(fen: String): Boolean = validate(fen) is FenResult.Valid

    fun validate(fen: String): FenResult {
        // ---- 1. Raw string checks (length, charset, exact field structure)
        if (fen.isEmpty()) return invalid("FEN is empty")
        if (fen.length > MAX_LENGTH) return invalid("FEN is longer than $MAX_LENGTH characters")
        if (!ALLOWED_CHARS.matches(fen)) return invalid("FEN contains characters that are not allowed (control characters, newlines or symbols)")
        if (fen.startsWith(" ") || fen.endsWith(" ") || fen.contains("  ")) return invalid("FEN fields must be separated by exactly one space")
        val fields = fen.split(' ')
        if (fields.size != 6) return invalid("FEN must have exactly 6 fields, found ${fields.size}")
        val (placement, side, castling, ep, half, full) = Fields(fields)

        val errors = mutableListOf<String>()

        // ---- 2. Piece placement
        val ranks = placement.split('/')
        if (ranks.size != 8) return invalid("Piece placement must have 8 ranks, found ${ranks.size}")
        val board = arrayOfNulls<Piece>(64)
        for ((i, rankText) in ranks.withIndex()) {
            val rank = 7 - i
            if (!RANK_CHARS.matches(rankText)) return invalid("Rank ${rank + 1} '$rankText' has invalid characters")
            var file = 0
            var prevDigit = false
            for (c in rankText) {
                if (c.isDigit()) {
                    if (prevDigit) return invalid("Rank ${rank + 1} has two digits in a row")
                    file += c - '0'
                    prevDigit = true
                } else {
                    if (file > 7) return invalid("Rank ${rank + 1} has more than 8 squares")
                    board[Sq.of(file, rank)] = Piece.fromFenChar(c)
                    file++
                    prevDigit = false
                }
                if (file > 8) return invalid("Rank ${rank + 1} has more than 8 squares")
            }
            if (file != 8) return invalid("Rank ${rank + 1} describes $file squares instead of 8")
        }

        // ---- 3. Material sanity
        for (s in Side.entries) {
            val pieces = board.filterNotNull().filter { it.side == s }
            val kings = pieces.count { it.type == PieceType.KING }
            if (kings != 1) errors += "${s.spoken} must have exactly one king (found $kings)"
            if (pieces.size > 16) errors += "${s.spoken} has more than 16 pieces"
            val pawns = pieces.count { it.type == PieceType.PAWN }
            if (pawns > 8) errors += "${s.spoken} has more than 8 pawns"
            val extra = max(0, pieces.count { it.type == PieceType.QUEEN } - 1) +
                max(0, pieces.count { it.type == PieceType.ROOK } - 2) +
                max(0, pieces.count { it.type == PieceType.BISHOP } - 2) +
                max(0, pieces.count { it.type == PieceType.KNIGHT } - 2)
            if (pawns + extra > 8) errors += "${s.spoken} has more promoted pieces than missing pawns"
        }
        for (f in 0..7) {
            if (board[Sq.of(f, 0)]?.type == PieceType.PAWN || board[Sq.of(f, 7)]?.type == PieceType.PAWN) {
                errors += "Pawns cannot stand on the first or eighth rank"
                break
            }
        }

        // ---- 4. Side to move
        val stm = when (side) {
            "w" -> Side.WHITE
            "b" -> Side.BLACK
            else -> { errors += "Side to move must be 'w' or 'b'"; Side.WHITE }
        }

        // ---- 5. Castling rights (syntax + consistency with king/rook squares)
        var rights = CastlingRights.NONE
        if (!CASTLING.matches(castling) || castling.isEmpty()) {
            errors += "Castling field '$castling' is not valid"
        } else if (castling != "-") {
            rights = CastlingRights('K' in castling, 'Q' in castling, 'k' in castling, 'q' in castling)
            val wk = Piece(Side.WHITE, PieceType.KING); val wr = Piece(Side.WHITE, PieceType.ROOK)
            val bk = Piece(Side.BLACK, PieceType.KING); val br = Piece(Side.BLACK, PieceType.ROOK)
            if ((rights.whiteKing || rights.whiteQueen) && board[4] != wk) errors += "White castling rights need the king on e1"
            if (rights.whiteKing && board[7] != wr) errors += "White king-side castling needs a rook on h1"
            if (rights.whiteQueen && board[0] != wr) errors += "White queen-side castling needs a rook on a1"
            if ((rights.blackKing || rights.blackQueen) && board[60] != bk) errors += "Black castling rights need the king on e8"
            if (rights.blackKing && board[63] != br) errors += "Black king-side castling needs a rook on h8"
            if (rights.blackQueen && board[56] != br) errors += "Black queen-side castling needs a rook on a8"
        }

        // ---- 6. En passant square
        var epSq: Int? = null
        if (!EP.matches(ep)) {
            errors += "En passant field '$ep' is not valid"
        } else if (ep != "-") {
            epSq = Sq.parse(ep)!!
            val f = Sq.file(epSq); val r = Sq.rank(epSq)
            if (stm == Side.WHITE) {
                if (r != 5) errors += "With White to move the en passant square must be on rank 6"
                else {
                    if (board[Sq.of(f, 4)] != Piece(Side.BLACK, PieceType.PAWN)) errors += "En passant square $ep has no black pawn in front of it"
                    if (board[epSq] != null || board[Sq.of(f, 6)] != null) errors += "En passant square $ep and the square behind it must be empty"
                }
            } else {
                if (r != 2) errors += "With Black to move the en passant square must be on rank 3"
                else {
                    if (board[Sq.of(f, 3)] != Piece(Side.WHITE, PieceType.PAWN)) errors += "En passant square $ep has no white pawn in front of it"
                    if (board[epSq] != null || board[Sq.of(f, 1)] != null) errors += "En passant square $ep and the square behind it must be empty"
                }
            }
        }

        // ---- 7. Move counters
        val halfmove = if (HALFMOVE.matches(half)) half.toInt() else { errors += "Halfmove clock '$half' is not valid"; 0 }
        if (halfmove > 150) errors += "Halfmove clock is above 150"
        if (epSq != null && halfmove != 0) errors += "Halfmove clock must be 0 right after a pawn double step"
        val fullmove = if (FULLMOVE.matches(full)) full.toInt() else { errors += "Fullmove number '$full' is not valid"; 1 }

        if (errors.isNotEmpty()) return FenResult.Invalid(errors)

        // ---- 8. Check rules (needs a structurally valid position)
        val pos = Position(board, stm, rights, epSq, halfmove, fullmove)
        val wKing = pos.kingSquare(Side.WHITE)!!
        val bKing = pos.kingSquare(Side.BLACK)!!
        if (abs(Sq.file(wKing) - Sq.file(bKing)) <= 1 && abs(Sq.rank(wKing) - Sq.rank(bKing)) <= 1) {
            errors += "The two kings cannot stand next to each other"
        }
        if (pos.isInCheck(stm.opposite)) errors += "${stm.opposite.spoken} is in check but it is ${stm.spoken}'s turn"
        val myKing = pos.kingSquare(stm)!!
        if (pos.attackersOf(myKing, stm.opposite).size > 2) errors += "${stm.spoken}'s king is attacked by more than two pieces"

        return if (errors.isEmpty()) FenResult.Valid(pos) else FenResult.Invalid(errors)
    }

    private fun invalid(msg: String) = FenResult.Invalid(listOf(msg))

    private class Fields(private val f: List<String>) {
        operator fun component1() = f[0]
        operator fun component2() = f[1]
        operator fun component3() = f[2]
        operator fun component4() = f[3]
        operator fun component5() = f[4]
        operator fun component6() = f[5]
    }
}
