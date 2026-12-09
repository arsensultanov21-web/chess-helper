package com.example.chesshelper.engine

class SearchResult(val move: Int, val scoreCp: Int, val depth: Int, val mateIn: Int)

/**
 * Встроенный шахматный движок: negamax с альфа-бета отсечениями,
 * форсированный поиск взятий (quiescence), оценка материал + таблицы позиций.
 */
class SearchEngine(private val pos: Position = Position()) {

    private var deadline = 0L
    private var aborted = false

    companion object {
        private const val PAWN_V = 100
        private const val KNIGHT_V = 320
        private const val BISHOP_V = 330
        private const val ROOK_V = 500
        private const val QUEEN_V = 900

        // Таблицы позиций (visual order: первая строка = 8-я горизонталь, вид белых)
        private val PAWN_PST = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            50, 50, 50, 50, 50, 50, 50, 50,
            10, 10, 20, 30, 30, 20, 10, 10,
            5, 5, 10, 25, 25, 10, 5, 5,
            0, 0, 0, 20, 20, 0, 0, 0,
            5, -5, -10, 0, 0, -10, -5, 5,
            5, 10, 10, -20, -20, 10, 10, 5,
            0, 0, 0, 0, 0, 0, 0, 0
        )
        private val KNIGHT_PST = intArrayOf(
            -50, -40, -30, -30, -30, -30, -40, -50,
            -40, -20, 0, 0, 0, 0, -20, -40,
            -30, 0, 10, 15, 15, 10, 0, -30,
            -30, 5, 15, 20, 20, 15, 5, -30,
            -30, 0, 15, 20, 20, 15, 0, -30,
            -30, 5, 10, 15, 15, 10, 5, -30,
            -40, -20, 0, 5, 5, 0, -20, -40,
            -50, -40, -30, -30, -30, -30, -40, -50
        )
        private val BISHOP_PST = intArrayOf(
            -20, -10, -10, -10, -10, -10, -10, -20,
            -10, 0, 0, 0, 0, 0, 0, -10,
            -10, 0, 5, 10, 10, 5, 0, -10,
            -10, 5, 5, 10, 10, 5, 5, -10,
            -10, 0, 10, 10, 10, 10, 0, -10,
            -10, 10, 10, 10, 10, 10, 10, -10,
            -10, 5, 0, 0, 0, 0, 5, -10,
            -20, -10, -10, -10, -10, -10, -10, -20
        )
        private val ROOK_PST = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            5, 10, 10, 10, 10, 10, 10, 5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            0, 0, 0, 5, 5, 0, 0, 0
        )
        private val QUEEN_PST = intArrayOf(
            -20, -10, -10, -5, -5, -10, -10, -20,
            -10, 0, 0, 0, 0, 0, 0, -10,
            -10, 0, 5, 5, 5, 5, 0, -10,
            -5, 0, 5, 5, 5, 5, 0, -5,
            0, 0, 5, 5, 5, 5, 0, -5,
            -10, 5, 5, 5, 5, 5, 0, -10,
            -10, 0, 5, 0, 0, 0, 0, -10,
            -20, -10, -10, -5, -5, -10, -10, -20
        )
        private val KING_MID_PST = intArrayOf(
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -20, -30, -30, -40, -40, -30, -30, -20,
            -10, -20, -20, -20, -20, -20, -20, -10,
            20, 20, 0, 0, 0, 0, 20, 20,
            20, 30, 10, 0, 0, 10, 30, 20
        )
        private val KING_END_PST = intArrayOf(
            -50, -40, -30, -20, -20, -30, -40, -50,
            -30, -20, -10, 0, 0, -10, -20, -30,
            -30, -10, 20, 30, 30, 20, -10, -30,
            -30, -10, 30, 40, 40, 30, -10, -30,
            -30, -10, 30, 40, 40, 30, -10, -30,
            -30, -10, 20, 30, 30, 20, -10, -30,
            -30, -30, 0, 0, 0, 0, -30, -30,
            -50, -30, -30, -30, -30, -30, -30, -50
        )
    }

    /**
     * Поиск лучшего хода из позиции [fen].
     * [maxDepth] — максимальная глубина, [timeMs] — лимит времени.
     */
    fun search(fen: String, maxDepth: Int, timeMs: Long): SearchResult? {
        pos.setFen(fen)
        val rootMoves = pos.generateLegalMoves()
        if (rootMoves.isEmpty()) return null
        aborted = false
        deadline = System.currentTimeMillis() + timeMs
        val scores = HashMap<Int, Int>()
        var bestMove = rootMoves[0]
        var bestScore = 0
        var reached = 0
        var mateIn = 0
        for (depth in 1..maxDepth) {
            var alpha = -Chess.INF
            var iterBest = 0
            var iterScore = -Chess.INF
            val ordered = orderRoot(rootMoves, scores, bestMove)
            var completed = true
            for (m in ordered) {
                pos.makeMove(m)
                val sc = -negamax(depth - 1, -Chess.INF, -alpha, 1)
                pos.unmakeMove()
                if (aborted) {
                    completed = false
                    break
                }
                scores[m] = sc
                if (sc > iterScore) {
                    iterScore = sc
                    iterBest = m
                    if (sc > alpha) alpha = sc
                }
            }
            if (completed) {
                bestMove = iterBest
                bestScore = iterScore
                reached = depth
                if (iterScore > Chess.MATE - 1000) {
                    mateIn = (Chess.MATE - iterScore + 1) / 2
                    break
                }
            } else {
                break
            }
        }
        return SearchResult(bestMove, bestScore, reached, mateIn)
    }

    private fun orderRoot(moves: IntArray, scores: Map<Int, Int>, best: Int): List<Int> =
        moves.sortedByDescending { m ->
            if (m == best) Int.MAX_VALUE else (scores[m] ?: moveScoreHeuristic(m))
        }

    private fun moveScoreHeuristic(m: Int): Int {
        val flags = Chess.mFlags(m)
        return if (flags and Chess.FLAG_CAPTURE != 0) {
            val victim = pos.board[Chess.mTo(m)]
            val victimType = if (victim == 0) Chess.PAWN else Chess.pieceType(victim)
            1000 + victimType * 10 - Chess.pieceType(pos.board[Chess.mFrom(m)])
        } else 0
    }

    private fun negamax(depth: Int, alphaIn: Int, beta: Int, ply: Int): Int {
        if (System.currentTimeMillis() > deadline) {
            aborted = true
            return evaluate()
        }
        if (pos.halfmove >= 100) return 0
        if (depth <= 0) return quiesce(alphaIn, beta)

        val moves = pos.generateLegalMoves()
        if (moves.isEmpty()) {
            return if (pos.inCheckFor(pos.side)) -Chess.MATE + ply else 0
        }
        var alpha = alphaIn
        var best = -Chess.INF
        val ordered = moves.sortedByDescending { moveScoreHeuristic(it) }
        for (m in ordered) {
            pos.makeMove(m)
            val sc = -negamax(depth - 1, -beta, -alpha, ply + 1)
            pos.unmakeMove()
            if (aborted) return best
            if (sc > best) best = sc
            if (best > alpha) alpha = best
            if (alpha >= beta) break
        }
        return best
    }

    private fun quiesce(alphaIn: Int, beta: Int): Int {
        val stand = evaluate()
        if (stand >= beta) return stand
        var alpha = maxOf(alphaIn, stand)
        val caps = pos.generateLegalMoves().filter { m ->
            val f = Chess.mFlags(m)
            (f and Chess.FLAG_CAPTURE != 0) || (f and Chess.FLAG_PROMO != 0)
        }
        if (caps.isEmpty()) return alpha
        for (m in caps.sortedByDescending { moveScoreHeuristic(it) }) {
            pos.makeMove(m)
            val sc = -quiesce(-beta, -alpha)
            pos.unmakeMove()
            if (aborted) return alpha
            if (sc >= beta) return sc
            if (sc > alpha) alpha = sc
        }
        return alpha
    }

    /** Оценка позиции с точки зрения стороны, которая ходит. */
    private fun evaluate(): Int {
        // первый проход: материал без пешек и королей (для переключения таблиц короля)
        var npmW = 0
        var npmB = 0
        for (r in 0 until 8) {
            for (f in 0 until 8) {
                val p = pos.board[Chess.sq(f, r)]
                if (p == 0) continue
                val pt = Chess.pieceType(p)
                if (pt == Chess.KING || pt == Chess.PAWN) continue
                val v = when (pt) {
                    Chess.KNIGHT -> KNIGHT_V
                    Chess.BISHOP -> BISHOP_V
                    Chess.ROOK -> ROOK_V
                    else -> QUEEN_V
                }
                if (p > 0) npmW += v else npmB += v
            }
        }
        val endgame = (npmW + npmB) <= 2 * (ROOK_V + BISHOP_V)

        var score = 0
        for (r in 0 until 8) {
            for (f in 0 until 8) {
                val s = Chess.sq(f, r)
                val p = pos.board[s]
                if (p == 0) continue
                val pt = Chess.pieceType(p)
                val idx = if (p > 0) (7 - r) * 8 + f else r * 8 + f
                val v: Int = when (pt) {
                    Chess.PAWN -> PAWN_V + PAWN_PST[idx]
                    Chess.KNIGHT -> KNIGHT_V + KNIGHT_PST[idx]
                    Chess.BISHOP -> BISHOP_V + BISHOP_PST[idx]
                    Chess.ROOK -> ROOK_V + ROOK_PST[idx]
                    Chess.QUEEN -> QUEEN_V + QUEEN_PST[idx]
                    else -> (if (endgame) KING_END_PST[idx] else KING_MID_PST[idx])
                }
                score += if (p > 0) v else -v
            }
        }
        score += 10 // темп
        return if (pos.side == 1) score else -score
    }
}
