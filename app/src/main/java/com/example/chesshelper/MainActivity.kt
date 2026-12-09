package com.example.chesshelper

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var prefs: SharedPreferences

    private val overlayLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            startFlow()
        }

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            requestProjection()
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                val svc = Intent(this, AssistService::class.java)
                    .setAction(AssistService.ACTION_START)
                    .putExtra(AssistService.EXTRA_RESULT_CODE, res.resultCode)
                    .putExtra(AssistService.EXTRA_DATA, res.data)
                ContextCompat.startForegroundService(this, svc)
                statusView.setText(R.string.status_running)
            } else {
                statusView.setText(R.string.status_no_projection)
            }
        }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val text = intent?.getStringExtra("text") ?: return
            statusView.text = text
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("chess_helper", Context.MODE_PRIVATE)
        statusView = findViewById(R.id.statusText)

        findViewById<View>(R.id.btnStart).setOnClickListener { startFlow() }
        findViewById<View>(R.id.btnCalibrate).setOnClickListener { sendToService(AssistService.ACTION_CALIBRATE) }
        findViewById<View>(R.id.btnNewGame).setOnClickListener { sendToService(AssistService.ACTION_NEW_GAME) }
        findViewById<View>(R.id.btnFen).setOnClickListener { showFenDialog() }

        findViewById<SwitchMaterial>(R.id.swAuto).setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("auto", checked).apply()
            if (AssistService.running) {
                val i = Intent(this, AssistService::class.java)
                    .setAction(AssistService.ACTION_AUTO)
                    .putExtra(AssistService.EXTRA_ENABLED, checked)
                startService(i)
            }
        }

        findViewById<RadioGroup>(R.id.rgEngine).setOnCheckedChangeListener { _, id ->
            val mode = if (id == R.id.rbEngineStockfish) "stockfish" else "local"
            prefs.edit().putString("engine", mode).apply()
        }
        findViewById<RadioGroup>(R.id.rgStrength).setOnCheckedChangeListener { _, id ->
            val s = when (id) {
                R.id.rbFast -> "fast"
                R.id.rbStrong -> "strong"
                else -> "normal"
            }
            prefs.edit().putString("strength", s).apply()
        }
    }

    override fun onResume() {
        super.onResume()

        val engine = prefs.getString("engine", "local")
        findViewById<RadioGroup>(R.id.rgEngine).check(
            if (engine == "stockfish") R.id.rbEngineStockfish else R.id.rbEngineLocal
        )
        val strength = prefs.getString("strength", "normal")
        findViewById<RadioGroup>(R.id.rgStrength).check(
            when (strength) {
                "fast" -> R.id.rbFast
                "strong" -> R.id.rbStrong
                else -> R.id.rbNormal
            }
        )
        findViewById<SwitchMaterial>(R.id.swAuto).isChecked = prefs.getBoolean("auto", false)

        val filter = IntentFilter(AssistService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(statusReceiver, filter)
        }
        if (AssistService.running) statusView.setText(R.string.status_running)
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
        }
    }

    private fun startFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.toast_overlay_needed, Toast.LENGTH_LONG).show()
            overlayLauncher.launch(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestProjection()
    }

    private fun requestProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun sendToService(action: String, fen: String? = null) {
        if (action != AssistService.ACTION_STOP && !AssistService.running) {
            Toast.makeText(this, R.string.toast_start_first, Toast.LENGTH_SHORT).show()
            return
        }
        val i = Intent(this, AssistService::class.java).setAction(action)
        if (fen != null) i.putExtra(AssistService.EXTRA_FEN, fen)
        startService(i)
    }

    private fun showFenDialog() {
        val input = EditText(this)
        input.hint = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        AlertDialog.Builder(this)
            .setTitle(R.string.fen_dialog_title)
            .setView(input)
            .setPositiveButton(R.string.apply) { _, _ ->
                val fen = input.text.toString().trim()
                if (fen.isNotEmpty()) sendToService(AssistService.ACTION_FEN, fen)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
