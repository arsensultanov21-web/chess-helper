package com.example.chesshelper.engine

/**
 * Базовые константы шахматной доски и кодирование ходов.
 *
 * Доска представлена в нотации 0x88: индекс клетки = ранг * 16 + файл.
 * Ранг 0 — первая горизонталь (белые), файл 0 — вертикаль "a".
 * Клетка валидна, если (index and 0x88) == 0.
 */
object Chess {
    const val PAWN = 1
    const val KNIGHT = 2
    const val BISHOP = 3
    const val ROOK = 4
    const val QUEEN = 5
    const val KING = 6

    // Флаги хода
    const val FLAG_CAPTURE = 1
    const val FLAG_EP = 2
    const val FLAG_CASTLE_K = 4
    const val FLAG_CASTLE_Q = 8
    const val FLAG_PROMO = 16
    const val FLAG_DOUBLE = 32

    const val A1 = 0x00
    const val B1 = 0x01
    const val C1 = 0x02
    const val D1 = 0x03
    const val E1 = 0x04
    const val F1 = 0x05
    const val G1 = 0x06
    const val H1 = 0x07
    const val A8 = 0x70
    const val B8 = 0x71
    const val C8 = 0x72
    const val D8 = 0x73
    const val E8 = 0x74
    const val F8 = 0x75
    const val G8 = 0x76
    const val H8 = 0x77

    const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    val KNIGHT_OFFSETS = intArrayOf(31, 33, 14, 18, -31, -33, -14, -18)
    val KING_OFFSETS = intArrayOf(1, -1, 16, -16, 15, 17, -15, -17)
    val BISHOP_OFFSETS = intArrayOf(15, 17, -15, -17)
    val ROOK_OFFSETS = intArrayOf(1, -1, 16, -16)

    // Права рокировки (битовые флаги)
    const val CASTLE_WK = 1
    const val CASTLE_WQ = 2
    const val CASTLE_BK = 4
    const val CASTLE_BQ = 8

    const val MATE = 900000
    const val INF = 1000000

    fun valid(sq: Int): Boolean = (sq and 0x88) == 0

    fun fileOf(sq: Int): Int = sq and 7
    fun rankOf(sq: Int): Int = sq shr 4

    fun sq(file: Int, rank: Int): Int = rank * 16 + file

    fun sqName(sq: Int): String = "${'a' + fileOf(sq)}${'1' + rankOf(sq)}"

    fun sqFromName(name: String): Int = sq(name[0] - 'a', name[1] - '1')

    fun pieceType(piece: Int): Int = if (piece < 0) -piece else piece

    fun pieceChar(piece: Int): Char = when (piece) {
        PAWN -> 'P'
        KNIGHT -> 'N'
        BISHOP -> 'B'
        ROOK -> 'R'
        QUEEN -> 'Q'
        KING -> 'K'
        -PAWN -> 'p'
        -KNIGHT -> 'n'
        -BISHOP -> 'b'
        -ROOK -> 'r'
        -QUEEN -> 'q'
        -KING -> 'k'
        else -> '.'
    }

    fun pieceFromChar(c: Char): Int = when (c) {
        'P' -> PAWN
        'N' -> KNIGHT
        'B' -> BISHOP
        'R' -> ROOK
        'Q' -> QUEEN
        'K' -> KING
        'p' -> -PAWN
        'n' -> -KNIGHT
        'b' -> -BISHOP
        'r' -> -ROOK
        'q' -> -QUEEN
        'k' -> -KING
        else -> 0
    }

    /**
     * Ход кодируется одним Int:
     * биты 0..7  — клетка "откуда",
     * биты 8..15 — клетка "куда",
     * биты 16..23 — тип фигуры превращения (0 = нет),
     * биты 24..31 — флаги.
     */
    fun encode(from: Int, to: Int, promo: Int = 0, flags: Int = 0): Int =
        from or (to shl 8) or (promo shl 16) or (flags shl 24)

    fun mFrom(m: Int): Int = m and 0xFF
    fun mTo(m: Int): Int = (m shr 8) and 0xFF
    fun mPromo(m: Int): Int = (m shr 16) and 0xFF
    fun mFlags(m: Int): Int = (m shr 24) and 0xFF
}

/**
 * Позиция: доска 0x88, сторона хода, права рокировки, взятие на проходе,
 * счётчик полуходов, стек отмены ходов для поиска.
 */
class Position {
    val board = IntArray(128)
    var side = 1               // 1 — ходят белые, -1 — чёрные
    var castling = 0           // биты CASTLE_*
    var ep = -1                // клетка взятия на проходе или -1
    var halfmove = 0
    var fullmove = 1
    var kingW = Chess.E1
    var kingB = Chess.E8

    private class Undo(
        val move: Int,
        val captured: Int,
        val capturedSq: Int,
        val castling: Int,
        val ep: Int,
        val halfmove: Int
    )

    private val undoStack = ArrayList<Undo>()

    fun reset() {
        setFen(Chess.START_FEN)
    }

    fun setFen(fen: String) {
        board.fill(0)
        undoStack.clear()
        val parts = fen.trim().split(Regex("\\s+"))
        require(parts.isNotEmpty()) { "Пустая FEN" }
        var rank = 7
        var file = 0
        for (ch in parts[0]) {
            when (ch) {
                '/' -> {
                    rank--
                    file = 0
                }
                in '1'..'8' -> file += ch - '0'
                else -> {
                    val p = Chess.pieceFromChar(ch)
                    if (p != 0 && rank >= 0 && rank < 8 && file >= 0 && file < 8) {
                        board[Chess.sq(file, rank)] = p
                        file++
                    }
                }
            }
        }
        side = if (parts.size > 1 && parts[1] == "w") 1 else -1
        castling = 0
        if (parts.size > 2 && parts[2] != "-") {
            if (parts[2].contains('K')) castling = castling or Chess.CASTLE_WK
            if (parts[2].contains('Q')) castling = castling or Chess.CASTLE_WQ
            if (parts[2].contains('k')) castling = castling or Chess.CASTLE_BK
            if (parts[2].contains('q')) castling = castling or Chess.CASTLE_BQ
        }
        ep = if (parts.size > 3 && parts[3] != "-") Chess.sqFromName(parts[3]) else -1
        halfmove = if (parts.size > 4) parts[4].toIntOrNull() ?: 0 else 0
        fullmove = if (parts.size > 5) parts[5].toIntOrNull() ?: 1 else 1
        kingW = Chess.E1
        kingB = Chess.E8
        for (s in 0 until 128) {
            if (!Chess.valid(s)) continue
            if (board[s] == Chess.KING) kingW = s
            if (board[s] == -Chess.KING) kingB = s
        }
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 7 downTo 0) {
            var empty = 0
            for (f in 0 until 8) {
                val p = board[Chess.sq(f, r)]
                if (p == 0) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(Chess.pieceChar(p))
                }
            }
            if (empty > 0) sb.append(empty)
            if (r > 0) sb.append('/')
        }
        sb.append(if (side == 1) " w " else " b ")
        var c = ""
        if (castling and Chess.CASTLE_WK != 0) c += "K"
        if (castling and Chess.CASTLE_WQ != 0) c += "Q"
        if (castling and Chess.CASTLE_BK != 0) c += "k"
        if (castling and Chess.CASTLE_BQ != 0) c += "q"
        sb.append(if (c.isEmpty()) "-" else c)
        sb.append(' ')
        sb.append(if (ep >= 0) Chess.sqName(ep) else "-")
        sb.append(' ')
        sb.append(halfmove)
        sb.append(' ')
        sb.append(fullmove)
        return sb.toString()
    }

    fun kingSquare(color: Int): Int = if (color == 1) kingW else kingB

    /** Атакует ли сторона [bySide] клетку [sq]. */
    fun isAttacked(sq: Int, bySide: Int): Boolean {
        // пешки
        if (bySide == 1) {
            var s = sq - 15
            if (Chess.valid(s) && board[s] == Chess.PAWN) return true
            s = sq - 17
            if (Chess.valid(s) && board[s] == Chess.PAWN) return true
        } else {
            var s = sq + 15
            if (Chess.valid(s) && board[s] == -Chess.PAWN) return true
            s = sq + 17
            if (Chess.valid(s) && board[s] == -Chess.PAWN) return true
        }
        // кони
        for (o in Chess.KNIGHT_OFFSETS) {
            val s = sq + o
            if (Chess.valid(s) && board[s] == bySide * Chess.KNIGHT) return true
        }
        // король
        for (o in Chess.KING_OFFSETS) {
            val s = sq + o
            if (Chess.valid(s) && board[s] == bySide * Chess.KING) return true
        }
        // диагональные слайдеры
        for (o in Chess.BISHOP_OFFSETS) {
            var s = sq + o
            while (Chess.valid(s)) {
                val p = board[s]
                if (p != 0) {
                    if (p == bySide * Chess.BISHOP || p == bySide * Chess.QUEEN) return true
                    break
                }
                s += o
            }
        }
        // вертикальные/горизонтальные слайдеры
        for (o in Chess.ROOK_OFFSETS) {
            var s = sq + o
            while (Chess.valid(s)) {
                val p = board[s]
                if (p != 0) {
                    if (p == bySide * Chess.ROOK || p == bySide * Chess.QUEEN) return true
                    break
                }
                s += o
            }
        }
        return false
    }

    fun inCheckFor(color: Int): Boolean = isAttacked(kingSquare(color), -color)

    /** Все легальные ходы текущей стороны. */
    fun generateLegalMoves(): IntArray {
        val pseudo = ArrayList<Int>(48)
        genPseudo(pseudo)
        val out = ArrayList<Int>(pseudo.size)
        for (m in pseudo) {
            makeMove(m)
            val mover = -side
            if (!inCheckFor(mover)) out.add(m)
            unmakeMove()
        }
        return out.toIntArray()
    }

    /** Клетки, которые визуально меняются при ходе (для распознавания по экрану). */
    fun moveTouchedSquares(m: Int): IntArray {
        val flags = Chess.mFlags(m)
        val from = Chess.mFrom(m)
        val to = Chess.mTo(m)
        val us = side
        val list = ArrayList<Int>(4)
        list.add(from)
        list.add(to)
        if (flags and Chess.FLAG_EP != 0) list.add(to - 16 * us)
        if (flags and Chess.FLAG_CASTLE_K != 0) {
            if (us == 1) {
                list.add(Chess.H1)
                list.add(Chess.F1)
            } else {
                list.add(Chess.H8)
                list.add(Chess.F8)
            }
        }
        if (flags and Chess.FLAG_CASTLE_Q != 0) {
            if (us == 1) {
                list.add(Chess.A1)
                list.add(Chess.D1)
            } else {
                list.add(Chess.A8)
                list.add(Chess.D8)
            }
        }
        return list.toIntArray()
    }

    private fun slide(s: Int, us: Int, offsets: IntArray, out: MutableList<Int>) {
        for (o in offsets) {
            var t = s + o
            while (Chess.valid(t)) {
                val tp = board[t]
                if (tp == 0) {
                    out.add(Chess.encode(s, t))
                } else {
                    if (tp * us < 0) out.add(Chess.encode(s, t))
                    break
                }
                t += o
            }
        }
    }

    private fun addPawnMove(from: Int, to: Int, us: Int, capture: Boolean, out: MutableList<Int>) {
        val promoRank = if (us == 1) 7 else 0
        if (Chess.rankOf(to) == promoRank) {
            val fl = if (capture) Chess.FLAG_PROMO or Chess.FLAG_CAPTURE else Chess.FLAG_PROMO
            out.add(Chess.encode(from, to, Chess.QUEEN, fl))
            out.add(Chess.encode(from, to, Chess.ROOK, fl))
            out.add(Chess.encode(from, to, Chess.BISHOP, fl))
            out.add(Chess.encode(from, to, Chess.KNIGHT, fl))
        } else {
            out.add(Chess.encode(from, to, 0, if (capture) Chess.FLAG_CAPTURE else 0))
        }
    }

    private fun genPawn(s: Int, us: Int, out: MutableList<Int>) {
        val dir = 16 * us
        val one = s + dir
        if (Chess.valid(one) && board[one] == 0) {
            addPawnMove(s, one, us, false, out)
            val startRank = if (us == 1) 1 else 6
            if (Chess.rankOf(s) == startRank) {
                val two = s + 2 * dir
                if (Chess.valid(two) && board[two] == 0) {
                    out.add(Chess.encode(s, two, 0, Chess.FLAG_DOUBLE))
                }
            }
        }
        val d1 = dir - 1
        val d2 = dir + 1
        // ход с взятием по диагонали
        val t1 = s + d1
        if (Chess.valid(t1)) {
            val tp = board[t1]
            if (tp != 0 && tp * us < 0) addPawnMove(s, t1, us, true, out)
            else if (t1 == ep) out.add(Chess.encode(s, t1, 0, Chess.FLAG_EP or Chess.FLAG_CAPTURE))
        }
        val t2 = s + d2
        if (Chess.valid(t2)) {
            val tp = board[t2]
            if (tp != 0 && tp * us < 0) addPawnMove(s, t2, us, true, out)
            else if (t2 == ep) out.add(Chess.encode(s, t2, 0, Chess.FLAG_EP or Chess.FLAG_CAPTURE))
        }
    }

    private fun genPseudo(out: MutableList<Int>) {
        val us = side
        for (r in 0 until 8) {
            for (f in 0 until 8) {
                val s = Chess.sq(f, r)
                val p = board[s]
                if (p == 0) continue
                if ((p > 0) != (us > 0)) continue
                when (Chess.pieceType(p)) {
                    Chess.PAWN -> genPawn(s, us, out)
                    Chess.KNIGHT -> {
                        for (o in Chess.KNIGHT_OFFSETS) {
                            val t = s + o
                            if (Chess.valid(t) && board[t] * us <= 0) out.add(Chess.encode(s, t))
                        }
                    }
                    Chess.BISHOP -> slide(s, us, Chess.BISHOP_OFFSETS, out)
                    Chess.ROOK -> slide(s, us, Chess.ROOK_OFFSETS, out)
                    Chess.QUEEN -> slide(s, us, Chess.KING_OFFSETS, out)
                    Chess.KING -> {
                        for (o in Chess.KING_OFFSETS) {
                            val t = s + o
                            if (Chess.valid(t) && board[t] * us <= 0) out.add(Chess.encode(s, t))
                        }
                        genCastles(us, out)
                    }
                }
            }
        }
    }

    private fun genCastles(us: Int, out: MutableList<Int>) {
        if (us == 1) {
            if (board[Chess.E1] != Chess.KING) return
            if ((castling and Chess.CASTLE_WK) != 0 &&
                board[Chess.F1] == 0 && board[Chess.G1] == 0 &&
                board[Chess.H1] == Chess.ROOK &&
                !isAttacked(Chess.E1, -1) && !isAttacked(Chess.F1, -1) && !isAttacked(Chess.G1, -1)
            ) {
                out.add(Chess.encode(Chess.E1, Chess.G1, 0, Chess.FLAG_CASTLE_K))
            }
            if ((castling and Chess.CASTLE_WQ) != 0 &&
                board[Chess.D1] == 0 && board[Chess.C1] == 0 && board[Chess.B1] == 0 &&
                board[Chess.A1] == Chess.ROOK &&
                !isAttacked(Chess.E1, -1) && !isAttacked(Chess.D1, -1) && !isAttacked(Chess.C1, -1)
            ) {
                out.add(Chess.encode(Chess.E1, Chess.C1, 0, Chess.FLAG_CASTLE_Q))
            }
        } else {
            if (board[Chess.E8] != -Chess.KING) return
            if ((castling and Chess.CASTLE_BK) != 0 &&
                board[Chess.F8] == 0 && board[Chess.G8] == 0 &&
                board[Chess.H8] == -Chess.ROOK &&
                !isAttacked(Chess.E8, 1) && !isAttacked(Chess.F8, 1) && !isAttacked(Chess.G8, 1)
            ) {
                out.add(Chess.encode(Chess.E8, Chess.G8, 0, Chess.FLAG_CASTLE_K))
            }
            if ((castling and Chess.CASTLE_BQ) != 0 &&
                board[Chess.D8] == 0 && board[Chess.C8] == 0 && board[Chess.B8] == 0 &&
                board[Chess.A8] == -Chess.ROOK &&
                !isAttacked(Chess.E8, 1) && !isAttacked(Chess.D8, 1) && !isAttacked(Chess.C8, 1)
            ) {
                out.add(Chess.encode(Chess.E8, Chess.C8, 0, Chess.FLAG_CASTLE_Q))
            }
        }
    }

    fun makeMove(m: Int) {
        val from = Chess.mFrom(m)
        val to = Chess.mTo(m)
        val flags = Chess.mFlags(m)
        val us = side
        val piece = board[from]
        val pt = Chess.pieceType(piece)
        val captured: Int
        val capturedSq: Int
        if (flags and Chess.FLAG_EP != 0) {
            capturedSq = to - 16 * us
            captured = board[capturedSq]
            board[capturedSq] = 0
        } else {
            capturedSq = to
            captured = board[to]
        }
        undoStack.add(Undo(m, captured, capturedSq, castling, ep, halfmove))
        board[from] = 0
        board[to] = if (flags and Chess.FLAG_PROMO != 0) us * Chess.mPromo(m) else piece
        if (flags and Chess.FLAG_CASTLE_K != 0) {
            if (us == 1) {
                board[Chess.F1] = board[Chess.H1]
                board[Chess.H1] = 0
            } else {
                board[Chess.F8] = board[Chess.H8]
                board[Chess.H8] = 0
            }
        }
        if (flags and Chess.FLAG_CASTLE_Q != 0) {
            if (us == 1) {
                board[Chess.D1] = board[Chess.A1]
                board[Chess.A1] = 0
            } else {
                board[Chess.D8] = board[Chess.A8]
                board[Chess.A8] = 0
            }
        }
        var c = castling
        if (from == Chess.E1 || to == Chess.E1) c = c and (Chess.CASTLE_WK or Chess.CASTLE_WQ).inv()
        if (from == Chess.H1 || to == Chess.H1) c = c and Chess.CASTLE_WK.inv()
        if (from == Chess.A1 || to == Chess.A1) c = c and Chess.CASTLE_WQ.inv()
        if (from == Chess.E8 || to == Chess.E8) c = c and (Chess.CASTLE_BK or Chess.CASTLE_BQ).inv()
        if (from == Chess.H8 || to == Chess.H8) c = c and Chess.CASTLE_BK.inv()
        if (from == Chess.A8 || to == Chess.A8) c = c and Chess.CASTLE_BQ.inv()
        castling = c
        ep = if (flags and Chess.FLAG_DOUBLE != 0) from + 16 * us else -1
        halfmove = if (pt == Chess.PAWN || captured != 0) 0 else halfmove + 1
        if (piece == Chess.KING) kingW = to
        if (piece == -Chess.KING) kingB = to
        if (us == -1) fullmove++
        side = -side
    }

    fun unmakeMove() {
        val u = undoStack.removeAt(undoStack.size - 1)
        side = -side
        val us = side
        val m = u.move
        val from = Chess.mFrom(m)
        val to = Chess.mTo(m)
        val flags = Chess.mFlags(m)
        val movedPiece = if (flags and Chess.FLAG_PROMO != 0) us * Chess.PAWN else board[to]
        board[to] = if (flags and Chess.FLAG_EP != 0) 0 else u.captured
        board[from] = movedPiece
        if (flags and Chess.FLAG_EP != 0) board[u.capturedSq] = u.captured
        if (flags and Chess.FLAG_CASTLE_K != 0) {
            if (us == 1) {
                board[Chess.H1] = board[Chess.F1]
                board[Chess.F1] = 0
            } else {
                board[Chess.H8] = board[Chess.F8]
                board[Chess.F8] = 0
            }
        }
        if (flags and Chess.FLAG_CASTLE_Q != 0) {
            if (us == 1) {
                board[Chess.A1] = board[Chess.D1]
                board[Chess.D1] = 0
            } else {
                board[Chess.A8] = board[Chess.D8]
                board[Chess.D8] = 0
            }
        }
        castling = u.castling
        ep = u.ep
        halfmove = u.halfmove
        if (movedPiece == Chess.KING) kingW = from
        if (movedPiece == -Chess.KING) kingB = from
        if (us == -1) fullmove--
    }
}
