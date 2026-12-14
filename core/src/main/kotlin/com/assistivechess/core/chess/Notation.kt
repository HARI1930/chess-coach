package com.assistivechess.core.chess

import kotlin.math.abs

/** Standard algebraic notation plus a plain-English spoken form for text-to-speech. */
object Notation {

    fun san(pos: Position, move: Move): String {
        val p = pos[move.from] ?: return move.uci()
        val base = if (p.type == PieceType.KING && abs(Sq.file(move.to) - Sq.file(move.from)) == 2) {
            if (Sq.file(move.to) > Sq.file(move.from)) "O-O" else "O-O-O"
        } else {
            val capture = pos.isCapture(move)
            buildString {
                if (p.type == PieceType.PAWN) {
                    if (capture) append('a' + Sq.file(move.from)).append('x')
                    append(Sq.name(move.to))
                    move.promotion?.let { append('=').append(it.sanLetter) }
                } else {
                    append(p.type.sanLetter)
                    append(disambiguation(pos, move, p))
                    if (capture) append('x')
                    append(Sq.name(move.to))
                }
            }
        }
        val next = pos.applyUnchecked(move)
        return base + when {
            next.isCheckmate() -> "#"
            next.isInCheck() -> "+"
            else -> ""
        }
    }

    private fun disambiguation(pos: Position, move: Move, p: Piece): String {
        val others = pos.legalMoves().filter { it.to == move.to && it.from != move.from && pos[it.from] == p }
        if (others.isEmpty()) return ""
        val sameFile = others.any { Sq.file(it.from) == Sq.file(move.from) }
        val sameRank = others.any { Sq.rank(it.from) == Sq.rank(move.from) }
        return when {
            !sameFile -> ('a' + Sq.file(move.from)).toString()
            !sameRank -> (Sq.rank(move.from) + 1).toString()
            else -> Sq.name(move.from)
        }
    }

    /** e.g. "Knight from g1 to f3", "Bishop takes knight on f6, check", "Castles king side". */
    fun spoken(pos: Position, move: Move): String {
        val p = pos[move.from] ?: return move.uci()
        val next = pos.applyUnchecked(move)
        val main = if (p.type == PieceType.KING && abs(Sq.file(move.to) - Sq.file(move.from)) == 2) {
            if (Sq.file(move.to) > Sq.file(move.from)) "Castles king side" else "Castles queen side"
        } else {
            val captured = pos.capturedBy(move)
            val name = p.type.spoken.replaceFirstChar { it.uppercase() }
            buildString {
                if (captured != null) {
                    append("$name on ${Sq.name(move.from)} takes ${captured.type.spoken} on ${Sq.name(move.to)}")
                    if (pos[move.to] == null) append(", en passant")
                } else {
                    append("$name from ${Sq.name(move.from)} to ${Sq.name(move.to)}")
                }
                move.promotion?.let { append(", promotes to ${it.spoken}") }
            }
        }
        return main + when {
            next.isCheckmate() -> ", checkmate"
            next.isInCheck() -> ", check"
            else -> ""
        }
    }

    /** Accessible description of every piece, grouped by side. */
    fun describeBoard(pos: Position): String = buildString {
        for (side in listOf(Side.WHITE, Side.BLACK)) {
            append(side.spoken).append(": ")
            val parts = PieceType.entries.reversed().mapNotNull { type ->
                val squares = (0 until 64).filter { pos[it] == Piece(side, type) }.map { Sq.name(it) }
                when {
                    squares.isEmpty() -> null
                    squares.size == 1 -> "${type.spoken} on ${squares[0]}"
                    else -> "${type.spoken}s on ${squares.joinToString(", ")}"
                }
            }
            append(parts.joinToString("; ")).append(". ")
        }
        append(pos.sideToMove.spoken).append(" to move.")
        if (pos.isInCheck()) append(" ${pos.sideToMove.spoken} is in check.")
    }.trim()
}
