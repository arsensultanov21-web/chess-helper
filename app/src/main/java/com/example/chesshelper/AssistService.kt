package com.example.chesshelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.chesshelper.engine.Chess
import com.example.chesshelper.engine.Position
import com.example.chesshelper.engine.SearchEngine
import com.example.chesshelper.engine.SearchResult
import com.example.chesshelper.engine.UciEngine
import com.example.chesshelper.overlay.CalibrationView
import com.example.chesshelper.overlay.HintOverlayView
import com.example.chesshelper.tracker.BoardTracker
import com.example.chesshelper.vision.BoardGeometry
import com.example.chesshelper.vision.CalibRect
import com.example.chesshelper.vision.SquareFeatures
import com.example.chesshelper.vision.Vision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class AssistService : Service() {

    companion object {
        const val ACTION_START = "com.example.chesshelper.action.START"
        const val ACTION_CAPTURE = "com.example.chesshelper.action.CAPTURE"
        const val ACTION_NEW_GAME = "com.example.chesshelper.action.NEW_GAME"
        const val ACTION_AUTO = "com.example.chesshelper.action.AUTO"
        const val ACTION_CALIBRATE = "com.example.chesshelper.action.CALIBRATE"
        const val ACTION_FLIP = "com.example.chesshelper.action.FLIP"
        const val ACTION_FEN = "com.example.chesshelper.action.FEN"
        const val ACTION_STOP = "com.example.chesshelper.action.STOP"
        const val ACTION_STATUS = "com.example.chesshelper.action.STATUS"

        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        const val EXTRA_FEN = "fen"
        const val EXTRA_ENABLED = "enabled"

        const val CHANNEL_ID = "assist_channel"
        const val NOTIF_ID = 1
        const val TAG = "ChessHelper"

        var running = false
    }

    private lateinit var prefs: SharedPreferences
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val captureLock = AtomicBoolean(false)

    private var wm: WindowManager? = null
    private var projection: MediaProjection? = null
    private var vdisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null

    private var screenW = 0
    private var screenH = 0
    private var density = 1f
    private var captureOrientation = Configuration.ORIENTATION_PORTRAIT
    private var stopped = false
    private var hintVisible = false
    private var calibOpen = false

    private val tracker = BoardTracker()
    private val localEngine = SearchEngine()
    private var uci: UciEngine? = null
    private var autoJob: Job? = null

    private var bubbleRoot: FrameLayout? = null
    private var bubblePanel: LinearLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var statusText: TextView? = null
    private var autoBtn: Button? = null
    private var sideBtn: Button? = null
    private var hintView: HintOverlayView? = null
    private var calibContainer: FrameLayout? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("chess_helper", Context.MODE_PRIVATE)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        tracker.whiteBottom = prefs.getBoolean("white_bottom", true)
        running = true
    }

    override fun onDestroy() {
        scope.cancel()
        running = false
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (projection != null) return START_NOT_STICKY
                startForegroundNotification()
                val rc = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }
                setupProjection(rc, data)
                buildOverlays()
                if (prefs.getBoolean("auto", false)) setAuto(true)
            }
            ACTION_CAPTURE -> scope.launch { captureAndAnalyze(true) }
            ACTION_NEW_GAME -> scope.launch { newGame() }
            ACTION_FEN -> scope.launch { applyFen(intent.getStringExtra(EXTRA_FEN) ?: "") }
            ACTION_AUTO -> setAuto(
                if (intent.hasExtra(EXTRA_ENABLED)) intent.getBooleanExtra(EXTRA_ENABLED, false) else null
            )
            ACTION_FLIP -> flipOrientation()
            ACTION_CALIBRATE -> showCalibration()
            ACTION_STOP -> stopEverything()
        }
        return START_NOT_STICKY
    }

    // ---------- Уведомление и проекция ----------

    private fun startForegroundNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Шахматный подсказчик", NotificationManager.IMPORTANCE_LOW)
        )
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pawn)
            .setContentTitle("Шахматный подсказчик работает")
            .setContentText("Используй плавающую кнопку на экране")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun setupProjection(resultCode: Int, data: Intent?) {
        if (data == null || resultCode != android.app.Activity.RESULT_OK) {
            toast("Нет разрешения на запись экрана")
            stopEverything()
            return
        }
        val metrics = resources.displayMetrics
        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
        density = metrics.density
        captureOrientation = resources.configuration.orientation
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            projection = mpm.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Log.e(TAG, "projection failed", e)
            toast("Не удалось получить доступ к экрану")
            stopEverything()
            return
        }
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopEverything() }
            }
        }, mainHandler)
        createDisplay()
    }

    private fun createDisplay() {
        try {
            reader?.close()
        } catch (_: Exception) {
        }
        reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 4)
        try {
            vdisplay?.release()
        } catch (_: Exception) {
        }
        vdisplay = projection?.createVirtualDisplay(
            "ChessHelperMirror",
            screenW, screenH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, null
        )
    }

    // ---------- Захват кадра ----------

    private suspend fun captureBitmap(): Bitmap? = withContext(Dispatchers.Default) {
        val metrics = resources.displayMetrics
        if (metrics.widthPixels != screenW || metrics.heightPixels != screenH) {
            screenW = metrics.widthPixels
            screenH = metrics.heightPixels
            withContext(Dispatchers.Main) { createDisplay() }
        }
        var bmp: Bitmap? = null
        for (attempt in 0 until 3) {
            val img: Image? = try {
                reader?.acquireLatestImage()
            } catch (e: Exception) {
                null
            }
            if (img != null) {
                bmp = imageToBitmap(img)
                img.close()
                if (bmp != null) break
            }
            delay(150)
        }
        bmp
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val w = image.width
            val h = image.height
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            if (pixelStride == 4 && rowStride == w * 4) {
                bmp.copyPixelsFromBuffer(buffer)
            } else {
                val bytes = ByteArray(rowStride * h)
                buffer.get(bytes, 0, bytes.size)
                val pixels = IntArray(w * h)
                for (y in 0 until h) {
                    val rowStart = y * rowStride
                    for (x in 0 until w) {
                        val o = rowStart + x * pixelStride
                        val r = bytes[o].toInt() and 0xFF
                        val g = bytes[o + 1].toInt() and 0xFF
                        val b = bytes[o + 2].toInt() and 0xFF
                        pixels[y * w + x] =
                            (-0x1000000) or (r shl 16) or (g shl 8) or b
                    }
                }
                bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            }
            bmp
        } catch (e: Exception) {
            Log.e(TAG, "imageToBitmap failed", e)
            null
        }
    }

    private fun analyzeBoard(bmp: Bitmap, geom: BoardGeometry): Array<SquareFeatures?>? {
        val out = arrayOfNulls<SquareFeatures>(64)
        for (d in 0 until 64) {
            val f = Vision.analyzeSquare(bmp, geom.squareRect(d))
            out[d] = f ?: return null
        }
        return out
    }

    // ---------- Основной сценарий ----------

    private suspend fun captureAndAnalyze(manual: Boolean) {
        if (!captureLock.compareAndSet(false, true)) return
        try {
            if (!tracker.ready) {
                if (manual) toast("Сначала нажми «Новая партия»")
                return
            }
            val calib = loadCalib()
            if (calib == null) {
                if (manual) {
                    toast("Сначала калибруй доску")
                    showCalibration()
                }
                return
            }
            if (resources.configuration.orientation != captureOrientation) {
                if (manual) toast("Поверни телефон так же, как при калибровке")
                return
            }
            val hadHint = hintVisible
            if (hadHint) {
                setHintVisible(false)
                delay(350)
            }
            val bmp = captureBitmap()
            if (hadHint) setHintVisible(true)
            if (bmp == null) {
                if (manual) toast("Не удалось сделать снимок экрана")
                return
            }
            val geom = BoardGeometry(screenW, screenH, calib)
            val features = withContext(Dispatchers.Default) { analyzeBoard(bmp, geom) }
            bmp.recycle()
            if (features == null) {
                if (manual) toast("Доска выходит за границы экрана — проверь калибровку")
                return
            }
            val res = withContext(Dispatchers.Default) { tracker.applyFrame(features, geom) }
            when (res.status) {
                "ok" -> computeHint(geom, res.description)
                "no_change" -> if (manual) toast("Изменений на доске не найдено")
                "no_match" -> {
                    updateStatus("Не удалось распознать ход — синхронизируй позицию («Новая партия» или FEN)")
                    if (manual) toast("Ход не распознан. Используй «Новая партия» или FEN")
                }
            }
        } finally {
            captureLock.set(false)
        }
    }

    private suspend fun newGame() {
        val calib = loadCalib()
        if (calib == null) {
            toast("Сначала калибруй доску")
            showCalibration()
            return
        }
        if (resources.configuration.orientation != captureOrientation) {
            toast("Поверни телефон так же, как при калибровке")
            return
        }
        val hadHint = hintVisible
        if (hadHint) {
            setHintVisible(false)
            delay(350)
        }
        val bmp = captureBitmap()
        if (hadHint) setHintVisible(true)
        if (bmp == null) {
            toast("Не удалось сделать снимок экрана")
            return
        }
        val geom = BoardGeometry(screenW, screenH, calib)
        val features = withContext(Dispatchers.Default) { analyzeBoard(bmp, geom) }
        bmp.recycle()
        if (features == null) {
            toast("Доска выходит за границы экрана — проверь калибровку")
            return
        }
        val ok = withContext(Dispatchers.Default) { tracker.resetToStart(features, tracker.whiteBottom) }
        if (!ok) {
            toast("Не удалось зафиксировать позицию")
            return
        }
        hintView?.clearHint()
        updateStatus("Новая партия. Ходят белые. После каждого хода жми «Ход сделан»")
        toast("Позиция зафиксирована")
    }

    private suspend fun applyFen(fen: String) {
        if (fen.isBlank()) {
            toast("FEN не задан")
            return
        }
        val calib = loadCalib()
        if (calib == null) {
            toast("Сначала калибруй доску")
            showCalibration()
            return
        }
        val testPos = Position()
        try {
            testPos.setFen(fen)
        } catch (e: Exception) {
            toast("Некорректный FEN")
            return
        }
        if (resources.configuration.orientation != captureOrientation) {
            toast("Поверни телефон так же, как при калибровке")
            return
        }
        val hadHint = hintVisible
        if (hadHint) {
            setHintVisible(false)
            delay(350)
        }
        val bmp = captureBitmap()
        if (hadHint) setHintVisible(true)
        if (bmp == null) {
            toast("Не удалось сделать снимок экрана")
            return
        }
        val geom = BoardGeometry(screenW, screenH, calib)
        val features = withContext(Dispatchers.Default) { analyzeBoard(bmp, geom) }
        bmp.recycle()
        if (features == null) {
            toast("Доска выходит за границы экрана — проверь калибровку")
            return
        }
        val ok = withContext(Dispatchers.Default) { tracker.resetToFen(features, fen, tracker.whiteBottom) }
        if (!ok) {
            toast("Не удалось зафиксировать позицию")
            return
        }
        hintView?.clearHint()
        val side = if (tracker.position.side == 1) "белые" else "чёрные"
        updateStatus("Позиция установлена. Ходят: $side")
        toast("Позиция установлена")
    }

    private suspend fun computeHint(geom: BoardGeometry, detectedDesc: String) {
        val pos = tracker.position
        val fen = pos.toFen()
        val engineMode = prefs.getString("engine", "local") ?: "local"
        val strength = prefs.getString("strength", "normal") ?: "normal"
        val timeMs = when (strength) {
            "fast" -> 900L
            "normal" -> 2200L
            else -> 5500L
        }
        val depth = when (strength) {
            "fast" -> 3
            "normal" -> 4
            else -> 6
        }

        var uciMove: String? = null
        if (engineMode == "stockfish") {
            var engine = uci
            if (engine == null || !engine.isReady()) {
                engine = UciEngine()
                if (engine.start(applicationContext)) {
                    uci = engine
                } else {
                    toast("Stockfish не найден — использую встроенный движок")
                    engine = null
                }
            }
            if (engine != null) uciMove = engine.bestMove(fen, timeMs)
        }

        var bestMoveInt = 0
        var moveDesc = ""
        var scoreText = ""
        if (uciMove != null) {
            val m = findMoveByUci(pos, uciMove)
            if (m != null) {
                bestMoveInt = m
                moveDesc = BoardTracker.describeMove(pos, m)
            }
        }
        if (moveDesc.isEmpty()) {
            val res: SearchResult? = withContext(Dispatchers.Default) {
                localEngine.search(fen, depth, timeMs)
            }
            if (res == null) {
                updateStatus("Партия окончена: мат или пат")
                hintView?.clearHint()
                return
            }
            bestMoveInt = res.move
            moveDesc = BoardTracker.describeMove(pos, res.move)
            scoreText = formatScore(res.scoreCp, pos.side == 1)
        }

        val sideText = if (pos.side == 1) "белые" else "чёрные"
        val text = "Ходят: $sideText. Лучший ход: $moveDesc" +
            (if (scoreText.isEmpty()) "" else "  [$scoreText]")
        val dFrom = BoardGeometry.displayIndexOfBoard(Chess.mFrom(bestMoveInt), tracker.whiteBottom)
        val dTo = BoardGeometry.displayIndexOfBoard(Chess.mTo(bestMoveInt), tracker.whiteBottom)
        hintView?.setHint(geom.squareRect(dFrom, 0.03f), geom.squareRect(dTo, 0.03f), text)
        updateStatus(text)
    }

    // ---------- Оверлеи ----------

    private fun overlayParams(touchable: Boolean, widthPx: Int, heightPx: Int): WindowManager.LayoutParams {
        var fl = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!touchable) fl = fl or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        fl = fl or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val p = WindowManager.LayoutParams(
            widthPx, heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            fl,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = 0
        p.y = 0
        return p
    }

    private fun buildOverlays() {
        hintView = HintOverlayView(this)
        try {
            wm?.addView(hintView, overlayParams(false, screenW, screenH))
        } catch (e: Exception) {
            Log.e(TAG, "hint overlay failed", e)
        }
        buildBubble()
        updateStatus("Помощник запущен. Нажми «Новая партия» в начале игры")
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun mkButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 13f
            isAllCaps = false
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onClick() }
        }

    private fun buildBubble() {
        val root = FrameLayout(this)
        val bubble = ImageView(this)
        bubble.setImageResource(R.drawable.ic_pawn)
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(0xE62962FF.toInt())
        bubble.background = bg
        bubble.setPadding(dp(12), dp(12), dp(12), dp(12))
        bubble.elevation = dp(4).toFloat()
        root.addView(bubble, FrameLayout.LayoutParams(dp(52), dp(52)))

        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        val panelBg = GradientDrawable()
        panelBg.cornerRadius = dp(12).toFloat()
        panelBg.setColor(0xEE14181D.toInt())
        panel.background = panelBg
        panel.setPadding(dp(12), dp(12), dp(12), dp(12))
        panel.visibility = View.GONE

        statusText = TextView(this)
        statusText!!.setTextColor(0xFFE8EAED.toInt())
        statusText!!.textSize = 13f
        panel.addView(statusText)

        panel.addView(mkButton("Ход сделан — подсказка") { scope.launch { captureAndAnalyze(true) } })
        panel.addView(mkButton("Новая партия") { scope.launch { newGame() } })
        autoBtn = mkButton("Авто-режим: выкл") { setAuto(null) }
        panel.addView(autoBtn)
        sideBtn = mkButton("Ориентация: белые снизу") { flipOrientation() }
        panel.addView(sideBtn)
        panel.addView(mkButton("Калибровка") { showCalibration() })
        panel.addView(mkButton("Остановить") { stopEverything() })

        root.addView(
            panel,
            FrameLayout.LayoutParams(dp(310), ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val params = overlayParams(true, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.x = dp(12)
        params.y = dp(180)
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bubble.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    params.x = startX + dx.toInt()
                    params.y = startY + dy.toInt()
                    try {
                        wm?.updateViewLayout(root, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        panel.visibility =
                            if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }
        try {
            wm?.addView(root, params)
        } catch (e: Exception) {
            Log.e(TAG, "bubble overlay failed", e)
        }
        bubbleRoot = root
        bubblePanel = panel
        bubbleParams = params
    }

    private fun showCalibration() {
        if (calibOpen || wm == null) return
        val container = FrameLayout(this)
        val view = CalibrationView(
            this,
            onSave = { saved ->
                storeCalib(saved)
                removeCalibration()
                toast("Калибровка сохранена")
                updateStatus("Калибровка сохранена. Теперь нажми «Новая партия»")
            },
            onCancel = { removeCalibration() }
        )
        loadCalib()?.let { view.setNorm(it.l, it.t, it.r, it.b) }

        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.gravity = Gravity.CENTER
        buttons.addView(mkButton("Сохранить") { view.commit() })
        buttons.addView(mkButton("Отмена") { view.cancel() })
        val blp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        blp.bottomMargin = dp(28)

        container.addView(
            view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        container.addView(buttons, blp)

        try {
            wm?.addView(container, overlayParams(true, screenW, screenH))
            calibContainer = container
            calibOpen = true
        } catch (e: Exception) {
            Log.e(TAG, "calibration overlay failed", e)
        }
    }

    private fun removeCalibration() {
        try {
            calibContainer?.let { wm?.removeView(it) }
        } catch (_: Exception) {
        }
        calibContainer = null
        calibOpen = false
    }

    private fun setHintVisible(visible: Boolean) {
        hintVisible = visible
        hintView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    private fun setAuto(enabled: Boolean?) {
        val on = enabled ?: !prefs.getBoolean("auto", false)
        prefs.edit().putBoolean("auto", on).apply()
        autoJob?.cancel()
        autoJob = null
        if (on) {
            autoJob = scope.launch {
                while (isActive && prefs.getBoolean("auto", false)) {
                    delay(1600)
                    if (tracker.ready && !calibOpen) captureAndAnalyze(false)
                }
            }
        }
        autoBtn?.text = if (on) "Авто-режим: вкл" else "Авто-режим: выкл"
        updateStatus(if (on) "Авто-режим включён: слежу за доской" else "Авто-режим выключен")
    }

    private fun flipOrientation() {
        tracker.whiteBottom = !tracker.whiteBottom
        prefs.edit().putBoolean("white_bottom", tracker.whiteBottom).apply()
        sideBtn?.text =
            if (tracker.whiteBottom) "Ориентация: белые снизу" else "Ориентация: чёрные снизу"
        updateStatus(
            if (tracker.whiteBottom) "Ориентация доски: белые снизу"
            else "Ориентация доски: чёрные снизу"
        )
    }

    // ---------- Утилиты ----------

    private fun loadCalib(): CalibRect? {
        if (!prefs.getBoolean("calib_saved", false)) return null
        val l = prefs.getFloat("calib_l", 0f)
        val t = prefs.getFloat("calib_t", 0f)
        val r = prefs.getFloat("calib_r", 1f)
        val b = prefs.getFloat("calib_b", 1f)
        return CalibRect(l, t, r, b)
    }

    private fun storeCalib(c: CalibRect) {
        prefs.edit()
            .putBoolean("calib_saved", true)
            .putFloat("calib_l", c.l)
            .putFloat("calib_t", c.t)
            .putFloat("calib_r", c.r)
            .putFloat("calib_b", c.b)
            .apply()
        captureOrientation = resources.configuration.orientation
    }

    private fun findMoveByUci(pos: Position, uciMove: String): Int? {
        if (uciMove.length < 4) return null
        val from = try {
            Chess.sqFromName(uciMove.substring(0, 2))
        } catch (_: Exception) {
            return null
        }
        val to = try {
            Chess.sqFromName(uciMove.substring(2, 4))
        } catch (_: Exception) {
            return null
        }
        val promo = if (uciMove.length >= 5) when (uciMove[4]) {
            'q' -> Chess.QUEEN
            'r' -> Chess.ROOK
            'b' -> Chess.BISHOP
            'n' -> Chess.KNIGHT
            else -> 0
        } else 0
        for (m in pos.generateLegalMoves()) {
            if (Chess.mFrom(m) == from && Chess.mTo(m) == to && Chess.mPromo(m) == promo) return m
        }
        return null
    }

    private fun formatScore(scoreCp: Int, moverIsWhite: Boolean): String {
        val whiteCp = if (moverIsWhite) scoreCp else -scoreCp
        return if (abs(whiteCp) > Chess.MATE - 1000) {
            val plies = Chess.MATE - abs(whiteCp)
            val mateIn = (plies + 1) / 2
            if (whiteCp > 0) "мат за $mateIn" else "мат за $mateIn (у соперника)"
        } else {
            String.format("%+.1f", whiteCp / 100.0)
        }
    }

    private fun updateStatus(msg: String) {
        mainHandler.post {
            statusText?.text = msg
        }
        sendBroadcast(
            Intent(ACTION_STATUS).setPackage(packageName).putExtra("text", msg)
        )
    }

    private fun toast(msg: String) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopEverything() {
        if (stopped) return
        stopped = true
        autoJob?.cancel()
        autoJob = null
        uci?.stop()
        uci = null
        removeCalibration()
        try {
            bubbleRoot?.let { wm?.removeView(it) }
        } catch (_: Exception) {
        }
        try {
            hintView?.let { wm?.removeView(it) }
        } catch (_: Exception) {
        }
        try {
            vdisplay?.release()
        } catch (_: Exception) {
        }
        vdisplay = null
        try {
            reader?.close()
        } catch (_: Exception) {
        }
        reader = null
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
