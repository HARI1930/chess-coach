package com.assistivechess.core.chess

enum class Side(val fenChar: Char, val spoken: String) {
    WHITE('w', "White"),
    BLACK('b', "Black");

    val opposite: Side get() = if (this == WHITE) BLACK else WHITE
}

enum class PieceType(val symbol: Char, val value: Int, val spoken: String) {
    PAWN('p', 100, "pawn"),
    KNIGHT('n', 320, "knight"),
    BISHOP('b', 330, "bishop"),
    ROOK('r', 500, "rook"),
    QUEEN('q', 900, "queen"),
    KING('k', 20000, "king");

    /** Letter used in algebraic notation ("" for pawns). */
    val sanLetter: String get() = if (this == PAWN) "" else symbol.uppercaseChar().toString()

    companion object {
        fun fromSymbol(c: Char): PieceType? = entries.firstOrNull { it.symbol == c.lowercaseChar() }
    }
}

data class Piece(val side: Side, val type: PieceType) {
    val fenChar: Char get() = if (side == Side.WHITE) type.symbol.uppercaseChar() else type.symbol
    val spoken: String get() = "${side.spoken.lowercase()} ${type.spoken}"

    companion object {
        fun fromFenChar(c: Char): Piece? {
            if (!c.isLetter()) return null
            val t = PieceType.fromSymbol(c) ?: return null
            return Piece(if (c.isUpperCase()) Side.WHITE else Side.BLACK, t)
        }
    }
}

/** Squares are 0..63 with a1 = 0, b1 = 1, ..., h8 = 63. */
object Sq {
    fun of(file: Int, rank: Int): Int = rank * 8 + file
    fun file(sq: Int): Int = sq and 7
    fun rank(sq: Int): Int = sq shr 3
    fun onBoard(file: Int, rank: Int): Boolean = file in 0..7 && rank in 0..7
    fun name(sq: Int): String = "${'a' + file(sq)}${rank(sq) + 1}"
    fun isLight(sq: Int): Boolean = (file(sq) + rank(sq)) % 2 == 1

    fun parse(s: String): Int? {
        if (s.length != 2) return null
        val f = s[0] - 'a'
        val r = s[1] - '1'
        return if (onBoard(f, r)) of(f, r) else null
    }
}

data class Move(val from: Int, val to: Int, val promotion: PieceType? = null) {
    fun uci(): String = Sq.name(from) + Sq.name(to) + (promotion?.symbol?.toString() ?: "")

    companion object {
        private val UCI = Regex("^[a-h][1-8][a-h][1-8][nbrq]?$")

        fun parseUci(s: String): Move? {
            if (!UCI.matches(s)) return null
            val from = Sq.parse(s.substring(0, 2)) ?: return null
            val to = Sq.parse(s.substring(2, 4)) ?: return null
            val promo = if (s.length == 5) PieceType.fromSymbol(s[4]) else null
            return Move(from, to, promo)
        }
    }
}

data class CastlingRights(val whiteKing: Boolean, val whiteQueen: Boolean, val blackKing: Boolean, val blackQueen: Boolean) {
    fun fen(): String {
        val s = buildString {
            if (whiteKing) append('K')
            if (whiteQueen) append('Q')
            if (blackKing) append('k')
            if (blackQueen) append('q')
        }
        return s.ifEmpty { "-" }
    }

    companion object {
        val ALL = CastlingRights(true, true, true, true)
        val NONE = CastlingRights(false, false, false, false)
    }
}
