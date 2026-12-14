package com.custom.rblxwatchdog

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var etPackages: EditText
    private lateinit var etPlaceId: EditText
    private lateinit var etPrivateLink: EditText
    private lateinit var etCheckInterval: EditText
    private lateinit var etAfkInterval: EditText
    private lateinit var etMinRam: EditText
    private lateinit var etTapCoords: EditText
    private lateinit var swPublicFallback: SwitchCompat
    private lateinit var swAutoBoot: SwitchCompat
    private lateinit var tvLogs: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        etPackages = findViewById(R.id.etPackages)
        etPlaceId = findViewById(R.id.etPlaceId)
        etPrivateLink = findViewById(R.id.etPrivateLink)
        etCheckInterval = findViewById(R.id.etCheckInterval)
        etAfkInterval = findViewById(R.id.etAfkInterval)
        etMinRam = findViewById(R.id.etMinRam)
        etTapCoords = findViewById(R.id.etTapCoords)
        swPublicFallback = findViewById(R.id.swPublicFallback)
        swAutoBoot = findViewById(R.id.swAutoBoot)
        tvLogs = findViewById(R.id.tvLogs)

        loadSettings()

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            requestNotifPermissionIfNeeded()
            saveSettings(wasRunning = true)
            ContextCompat.startForegroundService(this, Intent(this, WatchdogService::class.java))
            refreshUi()
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            saveSettings(wasRunning = false)
            stopService(Intent(this, WatchdogService::class.java))
            refreshUi()
        }

        findViewById<Button>(R.id.btnTestRoot).setOnClickListener {
            thread {
                val res = WatchdogService.runRootCommand("id").trim()
                val ok = res.contains("uid=0")
                WatchdogService.appendLog(if (ok) "Root OK: $res" else "ไม่พบสิทธิ์ Root ($res)")
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) "เชื่อมต่อ Root สำเร็จ" else "ไม่พบสิทธิ์ Root กรุณาเปิด Root ใน Redfinger",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        findViewById<Button>(R.id.btnClearLogs).setOnClickListener {
            WatchdogService.clearLogs()
            refreshUi()
        }
    }

    override fun onResume() {
        super.onResume()
        WatchdogService.onUpdateListener = { runOnUiThread { refreshUi() } }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        WatchdogService.onUpdateListener = null
    }

    private fun refreshUi() {
        if (WatchdogService.isRunning) {
            tvStatus.text = "สถานะ: กำลังทำงาน (พื้นหลัง)"
            tvStatus.setTextColor(Color.parseColor("#22C55E"))
        } else {
            tvStatus.text = "สถานะ: หยุดทำงาน"
            tvStatus.setTextColor(Color.parseColor("#EF4444"))
        }
        tvLogs.text = WatchdogService.getLogsText()
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        etPackages.setText(prefs.getString("packages", "com.roblox.client"))
        etPlaceId.setText(prefs.getString("place_id", "2753915549"))
        etPrivateLink.setText(prefs.getString("private_link", ""))
        etCheckInterval.setText(prefs.getInt("check_interval", 15).toString())
        etAfkInterval.setText(prefs.getInt("afk_interval", 600).toString())
        etMinRam.setText(prefs.getInt("min_ram_mb", 350).toString())
        etTapCoords.setText(prefs.getString("tap_coords", "500,500"))
        swPublicFallback.isChecked = prefs.getBoolean("public_fallback", true)
        swAutoBoot.isChecked = prefs.getBoolean("auto_boot", false)
    }

    private fun saveSettings(wasRunning: Boolean) {
        val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("packages", etPackages.text.toString().trim().ifEmpty { "com.roblox.client" })
            .putString("place_id", etPlaceId.text.toString().trim())
            .putString("private_link", etPrivateLink.text.toString().trim())
            .putInt("check_interval", etCheckInterval.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 15)
            .putInt("afk_interval", etAfkInterval.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 600)
            .putInt("min_ram_mb", etMinRam.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 350)
            .putString("tap_coords", etTapCoords.text.toString().trim().ifEmpty { "500,500" })
            .putBoolean("public_fallback", swPublicFallback.isChecked)
            .putBoolean("auto_boot", swAutoBoot.isChecked)
            .putBoolean("was_running", wasRunning)
            .apply()
    }

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }
}
