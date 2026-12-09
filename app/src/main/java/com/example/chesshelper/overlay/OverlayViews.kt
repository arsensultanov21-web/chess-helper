package com.example.chesshelper.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.example.chesshelper.vision.CalibRect
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Полноэкранный прозрачный слой, поверх которого рисуется подсказка:
 * подсветка клеток и стрелка лучшего хода.
 */
class HintOverlayView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private var fromRect: RectF? = null
    private var toRect: RectF? = null
    private var text: String = ""

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xD9000000.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 15f * density
    }

    fun setHint(f: RectF?, t: RectF?, hintText: String) {
        fromRect = f
        toRect = t
        text = hintText
        invalidate()
    }

    fun clearHint() {
        setHint(null, null, "")
    }

    override fun onDraw(canvas: Canvas) {
        val fr = fromRect
        val tr = toRect
        if (fr == null || tr == null) {
            if (text.isNotEmpty()) drawCard(canvas, text, width / 2f, 90f * density)
            return
        }
        fillPaint.color = 0x3360A5FA
        canvas.drawRoundRect(fr, 8f * density, 8f * density, fillPaint)
        fillPaint.color = 0x59FF7043
        canvas.drawRoundRect(tr, 8f * density, 8f * density, fillPaint)

        val fx = fr.centerX()
        val fy = fr.centerY()
        val tx = tr.centerX()
        val ty = tr.centerY()
        val dx = tx - fx
        val dy = ty - fy
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val ux = dx / len
        val uy = dy / len
        val head = 20f * density
        val ex = tx - ux * head
        val ey = ty - uy * head
        linePaint.color = 0xE6FF7043.toInt()
        linePaint.strokeWidth = 7f * density
        canvas.drawLine(fx, fy, ex, ey, linePaint)

        val px = -uy
        val py = ux
        val half = head * 0.55f
        val path = Path()
        path.moveTo(tx, ty)
        path.lineTo(tx - ux * head + px * half, ty - uy * head + py * half)
        path.lineTo(tx - ux * head - px * half, ty - uy * head - py * half)
        path.close()
        headPaint.color = 0xE6FF7043.toInt()
        canvas.drawPath(path, headPaint)

        if (text.isNotEmpty()) {
            val cardY = (tr.top - 26f * density).coerceAtLeast(40f * density)
            drawCard(canvas, text, tr.centerX(), cardY)
        }
    }

    private fun drawCard(canvas: Canvas, s: String, cx: Float, cy: Float) {
        val w = textPaint.measureText(s)
        val pad = 10f * density
        val h = textPaint.textSize + pad
        var x0 = cx - w / 2f - pad
        if (x0 < 8f) x0 = 8f
        var x1 = x0 + w + pad * 2f
        if (x1 > width - 8f) {
            x1 = width - 8f
            x0 = x1 - w - pad * 2f
        }
        val y0 = cy - h / 2f
        canvas.drawRoundRect(x0, y0, x1, y0 + h, 8f * density, 8f * density, cardPaint)
        canvas.drawText(s, x0 + pad, y0 + h - pad / 1.6f, textPaint)
    }
}

/**
 * Полноэкранный вид калибровки: перетаскиваемая рамка с 4 углами
 * и сеткой 8x8 для совмещения с доской.
 */
class CalibrationView(
    context: Context,
    private val onSave: (CalibRect) -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    private val density = context.resources.displayMetrics.density
    var l = 0.08f
    var t = 0.20f
    var r = 0.92f
    var b = 0.80f

    private var dragging = -1 // 0 TL, 1 TR, 2 BL, 3 BR, 4 — перемещение рамки
    private var downRawX = 0f
    private var downRawY = 0f
    private var startL = 0f
    private var startT = 0f
    private var startR = 0f
    private var startB = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setNorm(l: Float, t: Float, r: Float, b: Float) {
        this.l = l
        this.t = t
        this.r = r
        this.b = b
        invalidate()
    }

    fun commit() {
        onSave(CalibRect(l, t, r, b))
    }

    fun cancel() {
        onCancel()
    }

    private fun cornerPoints(): Array<Pair<Float, Float>> {
        val w = width.toFloat()
        val h = height.toFloat()
        return arrayOf(
            Pair(l * w, t * h),
            Pair(r * w, t * h),
            Pair(l * w, b * h),
            Pair(r * w, b * h)
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat()
        val h = height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startL = l
                startT = t
                startR = r
                startB = b
                dragging = -1
                val pts = cornerPoints()
                val tol = 48f * density
                var best = tol
                var idx = -1
                for (i in pts.indices) {
                    val d = hypot(
                        (event.x - pts[i].first).toDouble(),
                        (event.y - pts[i].second).toDouble()
                    ).toFloat()
                    if (d < best) {
                        best = d
                        idx = i
                    }
                }
                if (idx >= 0) {
                    dragging = idx
                } else if (event.x > l * w && event.x < r * w && event.y > t * h && event.y < b * h) {
                    dragging = 4
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - downRawX) / w
                val dy = (event.rawY - downRawY) / h
                when (dragging) {
                    0 -> {
                        l = (startL + dx).coerceIn(0f, r - 0.15f)
                        t = (startT + dy).coerceIn(0f, b - 0.15f)
                    }
                    1 -> {
                        r = (startR + dx).coerceIn(l + 0.15f, 1f)
                        t = (startT + dy).coerceIn(0f, b - 0.15f)
                    }
                    2 -> {
                        l = (startL + dx).coerceIn(0f, r - 0.15f)
                        b = (startB + dy).coerceIn(t + 0.15f, 1f)
                    }
                    3 -> {
                        r = (startR + dx).coerceIn(l + 0.15f, 1f)
                        b = (startB + dy).coerceIn(t + 0.15f, 1f)
                    }
                    4 -> {
                        val bw = startR - startL
                        val bh = startB - startT
                        val nl = (startL + dx).coerceIn(0f, 1f - bw)
                        val nt = (startT + dy).coerceIn(0f, 1f - bh)
                        l = nl
                        r = nl + bw
                        t = nt
                        b = nt + bh
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val x0 = l * w
        val y0 = t * h
        val x1 = r * w
        val y1 = b * h

        // затемнение вокруг рамки
        paint.style = Paint.Style.FILL
        paint.color = 0xB3000000.toInt()
        canvas.drawRect(0f, 0f, w, y0, paint)
        canvas.drawRect(0f, y1, w, h, paint)
        canvas.drawRect(0f, y0, x0, y1, paint)
        canvas.drawRect(x1, y0, w, y1, paint)

        // сетка 8x8
        paint.style = Paint.Style.STROKE
        paint.color = 0x80FFFFFF.toInt()
        paint.strokeWidth = maxOf(1f, density * 0.8f)
        val cw = (x1 - x0) / 8f
        val ch = (y1 - y0) / 8f
        for (i in 1 until 8) {
            canvas.drawLine(x0 + i * cw, y0, x0 + i * cw, y1, paint)
            canvas.drawLine(x0, y0 + i * ch, x1, y0 + i * ch, paint)
        }

        // рамка
        paint.color = 0xFF4CAF50.toInt()
        paint.strokeWidth = maxOf(2f, density * 1.5f)
        canvas.drawRect(x0, y0, x1, y1, paint)

        // угловые маркеры
        paint.style = Paint.Style.FILL
        for (p in cornerPoints()) {
            paint.color = 0xFF4CAF50.toInt()
            canvas.drawCircle(p.first, p.second, 9f * density, paint)
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(p.first, p.second, 4.5f * density, paint)
        }
    }
}
