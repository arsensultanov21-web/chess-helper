package com.example.chesshelper.tracker

import com.example.chesshelper.engine.Chess
import com.example.chesshelper.engine.Position
import com.example.chesshelper.vision.BoardGeometry
import com.example.chesshelper.vision.SquareFeatures

data class PieceState(val occupied: Boolean, val isWhite: Boolean)

data class TrackResult(
    val move: Int,
    val description: String,
    val status: String,      // "ok" | "no_change" | "no_match" | "not_ready"
    val changedCount: Int
)

/**
 * Трекер позиции: сравнивает текущий скриншот доски с предыдущим,
 * находит изменившиеся клетки и сопоставляет их с легальными ходами
 * текущей позиции. Так позиция отслеживается без распознавания
 * типов фигур: достаточно знать начальную позицию (или FEN).
 */
class BoardTracker(val position: Position = Position()) {

    var ready = false
    var whiteBottom = true

    private val lastFeatures = arrayOfNulls<SquareFeatures>(64)
    private val lastStates = arrayOfNulls<PieceState>(64)
    private var edgeThreshold = 8f

    /** Сброс в начальную позицию с фиксацией текущего изображения доски. */
    fun resetToStart(features: Array<SquareFeatures?>, whiteBottom: Boolean): Boolean =
        initFromKnownPosition(features, whiteBottom) {
            position.setFen(Chess.START_FEN)
        }

    /** Сброс в произвольную позицию по FEN. */
    fun resetToFen(features: Array<SquareFeatures?>, fen: String, whiteBottom: Boolean): Boolean =
        initFromKnownPosition(features, whiteBottom) {
            position.setFen(fen)
        }

    private fun initFromKnownPosition(
        features: Array<SquareFeatures?>,
        whiteBottom: Boolean,
        setup: () -> Unit
    ): Boolean {
        for (d in 0 until 64) {
            if (features[d] == null) return false
        }
        setup()
        this.whiteBottom = whiteBottom
        val emptyEdges = ArrayList<Float>()
        for (d in 0 until 64) {
            val f = features[d]!!
            lastFeatures[d] = f
            val boardSq = BoardGeometry.boardSquareOf(d, whiteBottom)
            val piece = position.board[boardSq]
            lastStates[d] = PieceState(piece != 0, piece > 0)
            if (piece == 0) emptyEdges.add(f.edge)
        }
        emptyEdges.sort()
        val median = if (emptyEdges.isEmpty()) 4f else emptyEdges[emptyEdges.size / 2]
        edgeThreshold = (median * 2f + 4f).coerceIn(5f, 16f)
        ready = true
        return true
    }

    /**
     * Обработка нового кадра: поиск изменившихся клеток и сопоставление с ходом.
     * При успехе применяет ход к позиции и возвращает его описание.
     */
    fun applyFrame(features: Array<SquareFeatures?>, geometry: BoardGeometry): TrackResult {
        if (!ready) return TrackResult(0, "", "not_ready", 0)

        // 1. Ищем изменившиеся клетки
        val changed = ArrayList<Int>()
        val afterStates = HashMap<Int, PieceState>()
        for (d in 0 until 64) {
            val a = lastFeatures[d] ?: continue
            val b = features[d] ?: continue
            val dist = SquareFeatures.distance(a, b)
            val colorDelta = Math.abs(a.brightRatio - b.brightRatio) +
                Math.abs(a.darkRatio - b.darkRatio)
            val edgeDelta = Math.abs(a.edge - b.edge)
            if (dist <= 0.06f && colorDelta <= 0.18f && edgeDelta <= 10f) continue

            val before = lastStates[d] ?: continue
            val afterOcc = b.edge >= edgeThreshold
            val afterWhite = b.brightRatio > b.darkRatio
            // квадрат с фигурой того же цвета, который почти не изменился — шум
            if (before.occupied && afterOcc && before.isWhite == afterWhite && dist < 0.15f) continue

            changed.add(d)
            afterStates[d] = PieceState(afterOcc, afterWhite)
        }
        if (changed.size < 2 || changed.size > 8) {
            // одиночное изменение — шум (например, анимация подсветки);
            // слишком много изменений — смена экрана или анимация хода
            for (d in 0 until 64) lastFeatures[d] = features[d]
            return TrackResult(0, "", "no_change", changed.size)
        }

        // 2. Клетки, где фигура исчезла и клетки, где фигура появилась
        val fromDisplay = ArrayList<Int>()
        val toDisplay = ArrayList<Int>()
        for (d in changed) {
            val before = lastStates[d] ?: continue
            val after = afterStates[d] ?: continue
            if (before.occupied && !after.occupied) fromDisplay.add(d)
            if (after.occupied) toDisplay.add(d)
        }
        val fromBoard = fromDisplay.map { BoardGeometry.boardSquareOf(it, whiteBottom) }.toSet()
        val toBoard = toDisplay.map { BoardGeometry.boardSquareOf(it, whiteBottom) }.toSet()
        val changedBoard = changed.map { BoardGeometry.boardSquareOf(it, whiteBottom) }.toSet()

        // 3. Точное сопоставление с легальными ходами
        val legal = position.generateLegalMoves()
        var exact: Int? = null
        var fallback: Int? = null
        var fallbackOverlap = -1
        for (m in legal) {
            val touched = position.moveTouchedSquares(m).toSet()
            if (touched == changedBoard) {
                val promo = Chess.mPromo(m)
                val better = exact == null ||
                    (promo == Chess.QUEEN && Chess.mPromo(exact!!) != Chess.QUEEN)
                if (better) exact = m
            } else if (changedBoard.containsAll(touched) &&
                Chess.mFrom(m) in fromBoard && Chess.mTo(m) in toBoard
            ) {
                if (touched.size > fallbackOverlap) {
                    fallbackOverlap = touched.size
                    fallback = m
                }
            }
        }
        val chosen = exact ?: fallback
        if (chosen == null) {
            return TrackResult(0, "", "no_match", changed.size)
        }

        // 4. Описание хода (до применения), применение и обновление эталона
        val desc = describeMove(position, chosen)
        position.makeMove(chosen)
        for (d in 0 until 64) {
            lastFeatures[d] = features[d]
            lastStates[d] = afterStates[d] ?: lastStates[d]
        }
        return TrackResult(chosen, desc, "ok", changed.size)
    }

    companion object {
        /** Человекочитаемое описание хода в текущей позиции (до его применения). */
        fun describeMove(pos: Position, m: Int): String {
            val flags = Chess.mFlags(m)
            if (flags and Chess.FLAG_CASTLE_K != 0) return "рокировка 0-0"
            if (flags and Chess.FLAG_CASTLE_Q != 0) return "длинная рокировка 0-0-0"
            val from = Chess.mFrom(m)
            val to = Chess.mTo(m)
            val piece = pos.board[from]
            val name = when (Chess.pieceType(piece)) {
                Chess.KING -> "Король"
                Chess.QUEEN -> "Ферзь"
                Chess.ROOK -> "Ладья"
                Chess.BISHOP -> "Слон"
                Chess.KNIGHT -> "Конь"
                else -> "Пешка"
            }
            val sb = StringBuilder()
            sb.append(name).append(": ").append(Chess.sqName(from))
                .append(" → ").append(Chess.sqName(to))
            if (flags and Chess.FLAG_EP != 0) sb.append(" (взятие на проходе)")
            else if (flags and Chess.FLAG_CAPTURE != 0) sb.append(" (взятие)")
            if (flags and Chess.FLAG_PROMO != 0) {
                val p = when (Chess.mPromo(m)) {
                    Chess.QUEEN -> "ферзь"
                    Chess.ROOK -> "ладья"
                    Chess.BISHOP -> "слон"
                    Chess.KNIGHT -> "конь"
                    else -> ""
                }
                sb.append(" = ").append(p)
            }
            return sb.toString()
        }
    }
}
