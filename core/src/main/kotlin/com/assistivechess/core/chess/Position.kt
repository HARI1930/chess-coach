package com.assistivechess.core.chess

import kotlin.math.abs

/**
 * Immutable chess position with full legal move generation
 * (castling, en passant, promotion, check rules).
 */
class Position(
    squares: Array<Piece?>,
    val sideToMove: Side,
    val castling: CastlingRights,
    val epSquare: Int?,
    val halfmoveClock: Int,
    val fullmoveNumber: Int,
) {
    private val board: Array<Piece?> = squares.copyOf()

    init {
        require(board.size == 64) { "Board must have 64 squares" }
    }

    operator fun get(sq: Int): Piece? = board[sq]

    fun placement(): Array<Piece?> = board.copyOf()

    fun samePlacement(grid: Array<Piece?>): Boolean {
        if (grid.size != 64) return false
        for (i in 0 until 64) if (board[i] != grid[i]) return false
        return true
    }

    fun squaresOf(side: Side): List<Int> = (0 until 64).filter { board[it]?.side == side }

    fun kingSquare(side: Side): Int? = (0 until 64).firstOrNull { board[it] == Piece(side, PieceType.KING) }

    // ---------------------------------------------------------------- attacks

    /** Squares (origin) of pieces of [by] that attack [sq]. */
    fun attackersOf(sq: Int, by: Side): List<Int> {
        val result = ArrayList<Int>(4)
        val f = Sq.file(sq)
        val r = Sq.rank(sq)
        val pawnRank = if (by == Side.WHITE) r - 1 else r + 1
        for (df in PAWN_FILES) {
            val ff = f + df
            if (Sq.onBoard(ff, pawnRank)) {
                val s = Sq.of(ff, pawnRank)
                if (board[s] == Piece(by, PieceType.PAWN)) result.add(s)
            }
        }
        for (d in KNIGHT_DELTAS) {
            val ff = f + d[0]; val rr = r + d[1]
            if (Sq.onBoard(ff, rr)) {
                val s = Sq.of(ff, rr)
                if (board[s] == Piece(by, PieceType.KNIGHT)) result.add(s)
            }
        }
        for (d in KING_DELTAS) {
            val ff = f + d[0]; val rr = r + d[1]
            if (Sq.onBoard(ff, rr)) {
                val s = Sq.of(ff, rr)
                if (board[s] == Piece(by, PieceType.KING)) result.add(s)
            }
        }
        slideAttackers(f, r, by, ROOK_DIRS, PieceType.ROOK, result)
        slideAttackers(f, r, by, BISHOP_DIRS, PieceType.BISHOP, result)
        return result
    }

    private fun slideAttackers(f: Int, r: Int, by: Side, dirs: Array<IntArray>, slider: PieceType, out: MutableList<Int>) {
        for (d in dirs) {
            var ff = f + d[0]; var rr = r + d[1]
            while (Sq.onBoard(ff, rr)) {
                val p = board[Sq.of(ff, rr)]
                if (p != null) {
                    if (p.side == by && (p.type == slider || p.type == PieceType.QUEEN)) out.add(Sq.of(ff, rr))
                    break
                }
                ff += d[0]; rr += d[1]
            }
        }
    }

    fun isSquareAttacked(sq: Int, by: Side): Boolean = attackersOf(sq, by).isNotEmpty()

    fun isInCheck(side: Side = sideToMove): Boolean {
        val k = kingSquare(side) ?: return false
        return isSquareAttacked(k, side.opposite)
    }

    /** Squares attacked by the piece standing on [sq] (empty if no piece). */
    fun attacksFrom(sq: Int): List<Int> {
        val p = board[sq] ?: return emptyList()
        val f = Sq.file(sq); val r = Sq.rank(sq)
        val out = ArrayList<Int>()
        when (p.type) {
            PieceType.PAWN -> {
                val rr = if (p.side == Side.WHITE) r + 1 else r - 1
                for (df in PAWN_FILES) if (Sq.onBoard(f + df, rr)) out.add(Sq.of(f + df, rr))
            }
            PieceType.KNIGHT -> jumps(f, r, KNIGHT_DELTAS, out)
            PieceType.KING -> jumps(f, r, KING_DELTAS, out)
            PieceType.BISHOP -> slides(f, r, BISHOP_DIRS, out)
            PieceType.ROOK -> slides(f, r, ROOK_DIRS, out)
            PieceType.QUEEN -> { slides(f, r, BISHOP_DIRS, out); slides(f, r, ROOK_DIRS, out) }
        }
        return out
    }

    private fun jumps(f: Int, r: Int, deltas: Array<IntArray>, out: MutableList<Int>) {
        for (d in deltas) if (Sq.onBoard(f + d[0], r + d[1])) out.add(Sq.of(f + d[0], r + d[1]))
    }

    private fun slides(f: Int, r: Int, dirs: Array<IntArray>, out: MutableList<Int>) {
        for (d in dirs) {
            var ff = f + d[0]; var rr = r + d[1]
            while (Sq.onBoard(ff, rr)) {
                val s = Sq.of(ff, rr)
                out.add(s)
                if (board[s] != null) break
                ff += d[0]; rr += d[1]
            }
        }
    }

    // ---------------------------------------------------------------- move generation

    fun pseudoLegalMoves(): List<Move> {
        val moves = ArrayList<Move>(48)
        val us = sideToMove
        for (sq in 0 until 64) {
            val p = board[sq] ?: continue
            if (p.side != us) continue
            val f = Sq.file(sq); val r = Sq.rank(sq)
            when (p.type) {
                PieceType.PAWN -> pawnMoves(sq, f, r, us, moves)
                PieceType.KNIGHT -> stepMoves(sq, f, r, KNIGHT_DELTAS, us, moves)
                PieceType.KING -> stepMoves(sq, f, r, KING_DELTAS, us, moves)
                PieceType.BISHOP -> slideMoves(sq, f, r, BISHOP_DIRS, us, moves)
                PieceType.ROOK -> slideMoves(sq, f, r, ROOK_DIRS, us, moves)
                PieceType.QUEEN -> { slideMoves(sq, f, r, BISHOP_DIRS, us, moves); slideMoves(sq, f, r, ROOK_DIRS, us, moves) }
            }
        }
        castlingMoves(us, moves)
        return moves
    }

    private fun pawnMoves(sq: Int, f: Int, r: Int, us: Side, out: MutableList<Move>) {
        val dir = if (us == Side.WHITE) 1 else -1
        val startRank = if (us == Side.WHITE) 1 else 6
        val oneR = r + dir
        if (Sq.onBoard(f, oneR) && board[Sq.of(f, oneR)] == null) {
            addPawn(sq, Sq.of(f, oneR), out)
            val twoR = r + 2 * dir
            if (r == startRank && board[Sq.of(f, twoR)] == null) out.add(Move(sq, Sq.of(f, twoR)))
        }
        for (df in PAWN_FILES) {
            val ff = f + df
            if (!Sq.onBoard(ff, oneR)) continue
            val t = Sq.of(ff, oneR)
            val target = board[t]
            if (target != null && target.side != us) addPawn(sq, t, out)
            else if (target == null && t == epSquare) out.add(Move(sq, t))
        }
    }

    private fun addPawn(from: Int, to: Int, out: MutableList<Move>) {
        val rank = Sq.rank(to)
        if (rank == 0 || rank == 7) {
            for (t in PROMOTIONS) out.add(Move(from, to, t))
        } else out.add(Move(from, to))
    }

    private fun stepMoves(sq: Int, f: Int, r: Int, deltas: Array<IntArray>, us: Side, out: MutableList<Move>) {
        for (d in deltas) {
            val ff = f + d[0]; val rr = r + d[1]
            if (!Sq.onBoard(ff, rr)) continue
            val t = Sq.of(ff, rr)
            val target = board[t]
            if (target == null || target.side != us) out.add(Move(sq, t))
        }
    }

    private fun slideMoves(sq: Int, f: Int, r: Int, dirs: Array<IntArray>, us: Side, out: MutableList<Move>) {
        for (d in dirs) {
            var ff = f + d[0]; var rr = r + d[1]
            while (Sq.onBoard(ff, rr)) {
                val t = Sq.of(ff, rr)
                val target = board[t]
                if (target == null) out.add(Move(sq, t))
                else {
                    if (target.side != us) out.add(Move(sq, t))
                    break
                }
                ff += d[0]; rr += d[1]
            }
        }
    }

    private fun castlingMoves(us: Side, out: MutableList<Move>) {
        val them = us.opposite
        val base = if (us == Side.WHITE) 0 else 56
        val king = base + 4
        if (board[king] != Piece(us, PieceType.KING)) return
        val kingSide = if (us == Side.WHITE) castling.whiteKing else castling.blackKing
        val queenSide = if (us == Side.WHITE) castling.whiteQueen else castling.blackQueen
        if (!kingSide && !queenSide) return
        if (isSquareAttacked(king, them)) return
        val rook = Piece(us, PieceType.ROOK)
        if (kingSide && board[base + 7] == rook && board[base + 5] == null && board[base + 6] == null &&
            !isSquareAttacked(base + 5, them) && !isSquareAttacked(base + 6, them)
        ) out.add(Move(king, base + 6))
        if (queenSide && board[base] == rook && board[base + 1] == null && board[base + 2] == null && board[base + 3] == null &&
            !isSquareAttacked(base + 3, them) && !isSquareAttacked(base + 2, them)
        ) out.add(Move(king, base + 2))
    }

    fun legalMoves(): List<Move> = pseudoLegalMoves().filter { !applyUnchecked(it).isInCheck(sideToMove) }

    fun isLegal(move: Move): Boolean = move in legalMoves()

    /** Plays a move after verifying it is legal. */
    fun play(move: Move): Position {
        require(isLegal(move)) { "Illegal move ${move.uci()} in ${toFen()}" }
        return applyUnchecked(move)
    }

    /** Applies a pseudo-legal move without checking legality. */
    fun applyUnchecked(move: Move): Position {
        val b = board.copyOf()
        val p = b[move.from] ?: error("No piece on ${Sq.name(move.from)}")
        val captured = b[move.to]
        var half = halfmoveClock + 1
        var newEp: Int? = null
        b[move.from] = null
        if (p.type == PieceType.PAWN) {
            half = 0
            if (move.to == epSquare && captured == null && Sq.file(move.from) != Sq.file(move.to)) {
                b[Sq.of(Sq.file(move.to), Sq.rank(move.from))] = null
            }
            if (abs(Sq.rank(move.to) - Sq.rank(move.from)) == 2) {
                newEp = Sq.of(Sq.file(move.from), (Sq.rank(move.from) + Sq.rank(move.to)) / 2)
            }
        }
        if (captured != null) half = 0
        b[move.to] = if (p.type == PieceType.PAWN && move.promotion != null) Piece(p.side, move.promotion) else p

        if (p.type == PieceType.KING && abs(Sq.file(move.to) - Sq.file(move.from)) == 2) {
            val base = if (p.side == Side.WHITE) 0 else 56
            if (move.to == base + 6) { b[base + 5] = b[base + 7]; b[base + 7] = null }
            if (move.to == base + 2) { b[base + 3] = b[base]; b[base] = null }
        }

        var wk = castling.whiteKing; var wq = castling.whiteQueen
        var bk = castling.blackKing; var bq = castling.blackQueen
        if (p.type == PieceType.KING) {
            if (p.side == Side.WHITE) { wk = false; wq = false } else { bk = false; bq = false }
        }
        for (s in intArrayOf(move.from, move.to)) {
            when (s) {
                0 -> wq = false
                7 -> wk = false
                56 -> bq = false
                63 -> bk = false
            }
        }
        val full = if (sideToMove == Side.BLACK) fullmoveNumber + 1 else fullmoveNumber
        return Position(b, sideToMove.opposite, CastlingRights(wk, wq, bk, bq), newEp, half, full)
    }

    fun isCapture(move: Move): Boolean {
        val p = board[move.from] ?: return false
        if (board[move.to] != null) return true
        return p.type == PieceType.PAWN && move.to == epSquare && Sq.file(move.from) != Sq.file(move.to)
    }

    /** Piece captured by [move], including en passant. */
    fun capturedBy(move: Move): Piece? {
        board[move.to]?.let { return it }
        val p = board[move.from] ?: return null
        return if (isCapture(move) && p.type == PieceType.PAWN) Piece(p.side.opposite, PieceType.PAWN) else null
    }

    fun isCheckmate(): Boolean = isInCheck() && legalMoves().isEmpty()
    fun isStalemate(): Boolean = !isInCheck() && legalMoves().isEmpty()

    fun isInsufficientMaterial(): Boolean {
        val others = board.filterNotNull().filter { it.type != PieceType.KING }
        if (others.isEmpty()) return true
        return others.size == 1 && (others[0].type == PieceType.KNIGHT || others[0].type == PieceType.BISHOP)
    }

    // ---------------------------------------------------------------- FEN

    fun placementFen(): String = buildString {
        for (rank in 7 downTo 0) {
            var empty = 0
            for (file in 0..7) {
                val p = board[Sq.of(file, rank)]
                if (p == null) empty++ else {
                    if (empty > 0) { append(empty); empty = 0 }
                    append(p.fenChar)
                }
            }
            if (empty > 0) append(empty)
            if (rank > 0) append('/')
        }
    }

    fun toFen(): String =
        "${placementFen()} ${sideToMove.fenChar} ${castling.fen()} ${epSquare?.let { Sq.name(it) } ?: "-"} $halfmoveClock $fullmoveNumber"

    /** FEN without move clocks; used as a cache key for evaluations. */
    fun key(): String = "${placementFen()} ${sideToMove.fenChar} ${castling.fen()} ${epSquare?.let { Sq.name(it) } ?: "-"}"

    override fun toString(): String = toFen()

    companion object {
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        fun start(): Position = Fen.parse(START_FEN)

        private val PAWN_FILES = intArrayOf(-1, 1)
        private val PROMOTIONS = arrayOf(PieceType.QUEEN, PieceType.ROOK, PieceType.BISHOP, PieceType.KNIGHT)
        private val KNIGHT_DELTAS = arrayOf(
            intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(2, -1), intArrayOf(1, -2),
            intArrayOf(-1, -2), intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, 2),
        )
        private val KING_DELTAS = arrayOf(
            intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(0, 1), intArrayOf(-1, 1),
            intArrayOf(-1, 0), intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1),
        )
        private val ROOK_DIRS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        private val BISHOP_DIRS = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
    }
}
