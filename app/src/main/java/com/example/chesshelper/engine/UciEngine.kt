package com.example.chesshelper.engine

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Подключение к внешнему движку Stockfish по протоколу UCI.
 *
 * Бинарник ищется в двух местах:
 *  1) <nativeLibraryDir>/libstockfish.so — рекомендуемый способ: положи бинарник
 *     android-arm64 в app/src/main/jniLibs/arm64-v8a/libstockfish.so;
 *  2) <filesDir>/stockfish — скопированный вручную файл (может не запускаться
 *     на новых версиях Android из-за запрета exec в данных приложения).
 */
class UciEngine {

    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: OutputStreamWriter? = null

    fun start(context: Context): Boolean {
        stop()
        val candidates = ArrayList<String>()
        try {
            val dir = context.applicationInfo.nativeLibraryDir
            if (dir != null) candidates.add(File(dir, "libstockfish.so").absolutePath)
        } catch (_: Exception) {
        }
        candidates.add(File(context.filesDir, "stockfish").absolutePath)
        for (path in candidates) {
            val f = File(path)
            if (!f.exists()) continue
            try {
                val p = ProcessBuilder(path).redirectErrorStream(true).start()
                val r = BufferedReader(InputStreamReader(p.inputStream))
                val w = OutputStreamWriter(p.outputStream)
                w.write("uci\n")
                w.flush()
                val deadline = System.currentTimeMillis() + 4000
                var ok = false
                while (System.currentTimeMillis() < deadline) {
                    val line = r.readLine() ?: break
                    if (line.trim() == "uciok") {
                        ok = true
                        break
                    }
                }
                if (ok) {
                    process = p
                    reader = r
                    writer = w
                    return true
                }
                p.destroy()
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun isReady(): Boolean = process != null && writer != null && reader != null

    /** Возвращает лучший ход в UCI-нотации (например "e2e4" или "e7e9q"). */
    fun bestMove(fen: String, movetimeMs: Long): String? {
        val w = writer ?: return null
        val r = reader ?: return null
        return try {
            w.write("setoption name MultiPV value 1\n")
            w.write("position fen $fen\n")
            w.write("go movetime $movetimeMs\n")
            w.flush()
            var move: String? = null
            val deadline = System.currentTimeMillis() + movetimeMs + 10000
            while (System.currentTimeMillis() < deadline) {
                val line = r.readLine() ?: break
                if (line.startsWith("bestmove")) {
                    move = line.trim().split(Regex("\\s+")).getOrNull(1)
                    break
                }
            }
            move
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        try {
            writer?.write("quit\n")
            writer?.flush()
        } catch (_: Exception) {
        }
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
        reader = null
        writer = null
    }
}
