package com.custom.rblxwatchdog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

class WatchdogService : Service() {

    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val PREFS_NAME = "watchdog_prefs"
        private const val CHANNEL_ID = "rblx_watchdog_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false

        private val logLines = ArrayDeque<String>()
        var onUpdateListener: (() -> Unit)? = null

        fun appendLog(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            synchronized(logLines) {
                logLines.addLast("[$time] $msg")
                while (logLines.size > 60) {
                    logLines.removeFirst()
                }
            }
            onUpdateListener?.invoke()
        }

        fun clearLogs() {
            synchronized(logLines) { logLines.clear() }
            onUpdateListener?.invoke()
        }

        fun getLogsText(): String {
            synchronized(logLines) {
                return if (logLines.isEmpty()) "ยังไม่มีบันทึก..." else logLines.joinToString("\n")
            }
        }

        fun runRootCommand(cmd: String): String {
            val output = StringBuilder()
            var process: Process? = null
            try {
                process = ProcessBuilder("su").redirectErrorStream(true).start()
                DataOutputStream(process.outputStream).use { os ->
                    os.writeBytes("$cmd\nexit\n")
                    os.flush()
                }
                BufferedReader(InputStreamReader(process.inputStream)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        output.append(line).append('\n')
                    }
                }
                process.waitFor(10, TimeUnit.SECONDS)
            } catch (e: Exception) {
                output.append("ERR: ").append(e.message)
            } finally {
                process?.destroy()
            }
            return output.toString()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe("กำลังเริ่มต้นระบบเฝ้าดู...")
        acquireWakeLock()

        if (!isRunning) {
            isRunning = true
            appendLog("=== เริ่มการทำงาน Watchdog ===")
            onUpdateListener?.invoke()
            workerThread = thread(name = "RblxWatchdogLoop") { runLoop() }
        }
        return START_STICKY
    }

    private fun runLoop() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val packagesRaw = prefs.getString("packages", "com.roblox.client") ?: "com.roblox.client"
        val packages = packagesRaw.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
        val placeId = prefs.getString("place_id", "2753915549") ?: ""
        val privateLink = prefs.getString("private_link", "") ?: ""
        val checkIntervalSec = prefs.getInt("check_interval", 15).coerceAtLeast(5)
        val afkIntervalSec = prefs.getInt("afk_interval", 600).coerceAtLeast(0)
        val minRamMb = prefs.getInt("min_ram_mb", 350).coerceAtLeast(0)
        val publicFallback = prefs.getBoolean("public_fallback", true)

        val coords = (prefs.getString("tap_coords", "500,500") ?: "500,500").split(",")
        val baseX = coords.getOrNull(0)?.trim()?.toIntOrNull() ?: 500
        val baseY = coords.getOrNull(1)?.trim()?.toIntOrNull() ?: 500

        val failCounts = mutableMapOf<String, Int>()
        var lastAfkMs = System.currentTimeMillis()

        val disconnectRegex = Regex(
            "ErrorCode[=: ]*(266|267|277|278|279|292)|Connection lost|Disconnected from game|Failed to connect|Lost connection",
            RegexOption.IGNORE_CASE
        )

        while (isRunning) {
            try {
                // 1. ตรวจสอบ RAM คงเหลือ
                if (minRamMb > 0) {
                    val freeRam = getFreeRamMb()
                    if (freeRam in 1 until minRamMb) {
                        appendLog("RAM ว่างเหลือ ${freeRam}MB -> เคลียร์แคชพื้นหลัง")
                        runRootCommand("am kill-all; sync; echo 3 > /proc/sys/vm/drop_caches")
                    }
                }

                // 2. ตรวจสอบทีละ Package
                val recentLog = runRootCommand("logcat -d -t 150")
                val hasDisconnect = disconnectRegex.containsMatchIn(recentLog)

                for (pkg in packages) {
                    if (!isRunning) break

                    val pid = runRootCommand("pidof $pkg").trim()
                    if (pid.isEmpty()) {
                        appendLog("พบ $pkg ปิดตัวลง -> สั่ง Rejoin")
                        relaunchPackage(pkg, placeId, privateLink, publicFallback, failCounts)
                        continue
                    }

                    if (hasDisconnect) {
                        appendLog("พบสัญญาณ Disconnect ใน Log -> รีสตาร์ท $pkg")
                        relaunchPackage(pkg, placeId, privateLink, publicFallback, failCounts)
                        continue
                    }

                    failCounts[pkg] = 0
                }

                updateNotification("กำลังเฝ้าดู ${packages.size} แพ็กเกจ (ปกติ)")

                // 3. Anti-AFK สุ่มพิกัดและดีเลย์เล็กน้อย
                if (afkIntervalSec > 0) {
                    val now = System.currentTimeMillis()
                    if (now - lastAfkMs >= afkIntervalSec * 1000L) {
                        val rx = (baseX + Random.nextInt(-25, 26)).coerceAtLeast(10)
                        val ry = (baseY + Random.nextInt(-25, 26)).coerceAtLeast(10)
                        Thread.sleep(Random.nextLong(1000L, 3000L))
                        runRootCommand("input tap $rx $ry")
                        appendLog("Anti-AFK: แตะพิกัด ($rx, $ry)")
                        lastAfkMs = System.currentTimeMillis()
                    }
                }

                Thread.sleep(checkIntervalSec * 1000L)
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                appendLog("Error: ${e.message}")
                try {
                    Thread.sleep(5000L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun relaunchPackage(
        pkg: String,
        placeId: String,
        privateLink: String,
        publicFallback: Boolean,
        failCounts: MutableMap<String, Int>
    ) {
        val fails = failCounts.getOrDefault(pkg, 0)
        val usePrivate = privateLink.isNotBlank() && (!publicFallback || fails < 3)
        val targetUri = when {
            usePrivate -> privateLink
            placeId.isNotBlank() -> "roblox://experiences/start?placeId=$placeId"
            else -> ""
        }

        if (targetUri.isBlank()) {
            appendLog("ข้าม $pkg: ไม่ได้ตั้งค่า Place ID หรือ Private Link")
            return
        }

        updateNotification("กำลัง Rejoin: $pkg")
        runRootCommand("am force-stop $pkg")
        Thread.sleep(2000L)
        runRootCommand("logcat -c")

        val safeUri = targetUri.replace("\"", "\\\"")
        runRootCommand("am start -a android.intent.action.VIEW -p $pkg -d \"$safeUri\"")
        failCounts[pkg] = fails + 1

        appendLog("เปิด $pkg (${if (usePrivate) "VIP Link" else "Place $placeId"}) รอโหลด 25 วิ")
        Thread.sleep(25_000L)
    }

    private fun getFreeRamMb(): Int {
        val raw = runRootCommand("grep -i 'MemAvailable:' /proc/meminfo")
        val digits = Regex("\\d+").find(raw)?.value?.toLongOrNull() ?: return -1
        return (digits / 1024L).toInt()
    }

    private fun startForegroundSafe(statusText: String) {
        val notification = buildNotification(statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Rblx Watchdog Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Rblx Watchdog")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RblxWatchdog::CpuLock")
            wakeLock?.acquire()
        }
    }

    override fun onDestroy() {
        isRunning = false
        workerThread?.interrupt()
        workerThread = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        appendLog("=== หยุดการทำงาน Watchdog ===")
        onUpdateListener?.invoke()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
