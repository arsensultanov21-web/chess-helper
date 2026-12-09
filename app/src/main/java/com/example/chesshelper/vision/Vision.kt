package com.example.chesshelper.vision

import android.graphics.Bitmap
import android.graphics.RectF
import com.example.chesshelper.engine.Chess

/** Калибровочный прямоугольник доски в нормированных координатах экрана (0..1). */
data class CalibRect(val l: Float, val t: Float, val r: Float, val b: Float)

/**
 * Геометрия доски: перевод калибровочного прямоугольника в клетки
 * и сопоставление индексов клеток на экране с шахматными координатами.
 */
class BoardGeometry(screenW: Int, screenH: Int, calib: CalibRect) {
    val rect = RectF(
        calib.l * screenW,
        calib.t * screenH,
        calib.r * screenW,
        calib.b * screenH
    )
    val cellW = rect.width() / 8f
    val cellH = rect.height() / 8f

    /**
     * Клетка (для анализа) с отступом от краёв, чтобы не захватывать
     * рамки доски и подписи координат.
     */
    fun squareRect(displayIndex: Int, inset: Float = 0.12f): RectF {
        val row = displayIndex / 8
        val col = displayIndex % 8
        val x0 = rect.left + col * cellW
        val y0 = rect.top + row * cellH
        val ix = cellW * inset
        val iy = cellH * inset
        return RectF(x0 + ix, y0 + iy, x0 + cellW - ix, y0 + cellH - iy)
    }

    fun squareCenter(displayIndex: Int): Pair<Float, Float> {
        val row = displayIndex / 8
        val col = displayIndex % 8
        return Pair(rect.left + (col + 0.5f) * cellW, rect.top + (row + 0.5f) * cellH)
    }

    companion object {
        /**
         * Индекс клетки на экране (0 = левый верхний угол) -> шахматная клетка 0x88.
         * [whiteBottom] = true, если снизу белые (стандартная ориентация).
         */
        fun boardSquareOf(displayIndex: Int, whiteBottom: Boolean): Int {
            val row = displayIndex / 8
            val col = displayIndex % 8
            val file = if (whiteBottom) col else 7 - col
            val rankFromBottom = if (whiteBottom) 7 - row else row
            return Chess.sq(file, rankFromBottom)
        }

        /** Шахматная клетка 0x88 -> индекс клетки на экране. */
        fun displayIndexOfBoard(boardSq: Int, whiteBottom: Boolean): Int {
            val file = Chess.fileOf(boardSq)
            val rank = Chess.rankOf(boardSq)
            val col = if (whiteBottom) file else 7 - file
            val row = if (whiteBottom) 7 - rank else rank
            return row * 8 + col
        }
    }
}

/** Признаки одной клетки экрана. */
class SquareFeatures(
    val pattern: FloatArray,   // 64 нормированных средних 8x8 блоков (в единицах яркости /32)
    val edge: Float,           // средняя энергия границ (плотность контуров)
    val brightRatio: Float,    // доля пикселей заметно светлее фона
    val darkRatio: Float       // доля пикселей заметно темнее фона
) {
    companion object {
        const val GW = 32
        const val GH = 32

        fun distance(a: SquareFeatures, b: SquareFeatures): Float {
            var s = 0f
            for (i in 0 until 64) {
                val d = a.pattern[i] - b.pattern[i]
                s += if (d < 0) -d else d
            }
            return s / 64f
        }
    }
}

/** Анализ клеток доски на скриншоте. */
object Vision {

    /**
     * Анализ одной клетки: фигура создаёт контуры (edge) и пятна светлого/тёмного
     * относительно фона клетки; пустая клетка однородна.
     */
    fun analyzeSquare(src: Bitmap, rect: RectF): SquareFeatures? {
        val x = rect.left.toInt().coerceIn(0, src.width - 2)
        val y = rect.top.toInt().coerceIn(0, src.height - 2)
        val w = rect.width().toInt().coerceAtMost(src.width - x)
        val h = rect.height().toInt().coerceAtMost(src.height - y)
        if (w < 8 || h < 8) return null
        val crop = Bitmap.createBitmap(src, x, y, w, h)
        val scaled = Bitmap.createScaledBitmap(crop, SquareFeatures.GW, SquareFeatures.GH, true)
        if (scaled != crop) crop.recycle()
        val px = IntArray(SquareFeatures.GW * SquareFeatures.GH)
        scaled.getPixels(px, 0, SquareFeatures.GW, 0, 0, SquareFeatures.GW, SquareFeatures.GH)
        scaled.recycle()

        val gray = IntArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000
        }

        // фон = медиана
        val sorted = gray.copyOf()
        sorted.sort()
        val bg = sorted[sorted.size / 2]

        var bright = 0
        var dark = 0
        for (v in gray) {
            if (v - bg > 28) bright++
            else if (bg - v > 28) dark++
        }

        // энергия границ
        var edgeSum = 0L
        for (yy in 0 until SquareFeatures.GH - 1) {
            for (xx in 0 until SquareFeatures.GW - 1) {
                val i = yy * SquareFeatures.GW + xx
                val d1 = gray[i] - gray[i + 1]
                val d2 = gray[i] - gray[i + SquareFeatures.GW]
                edgeSum += (if (d1 < 0) -d1 else d1).toLong() + (if (d2 < 0) -d2 else d2).toLong()
            }
        }
        val edge = edgeSum / (((SquareFeatures.GW - 1) * (SquareFeatures.GH - 1)).toFloat())

        // шаблон 8x8 из средних значений блоков
        val means = FloatArray(64)
        for (by in 0 until 8) {
            for (bx in 0 until 8) {
                var s = 0
                for (yy in 0 until 4) {
                    for (xx in 0 until 4) {
                        s += gray[(by * 4 + yy) * SquareFeatures.GW + (bx * 4 + xx)]
                    }
                }
                means[by * 8 + bx] = s / 16f
            }
        }
        var mean = 0f
        for (v in means) mean += v
        mean /= 64f
        val pattern = FloatArray(64)
        for (i in 0 until 64) {
            var v = (means[i] - mean) / 32f
            if (v > 2.5f) v = 2.5f
            if (v < -2.5f) v = -2.5f
            pattern[i] = v
        }

        val n = px.size.toFloat()
        return SquareFeatures(pattern, edge, bright / n, dark / n)
    }
}
