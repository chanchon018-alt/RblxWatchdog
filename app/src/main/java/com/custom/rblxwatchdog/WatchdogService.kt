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
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

data class SessionItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val packageName: String,
    val placeId: String,
    val privateLink: String,
    val tapX: Int = 500,
    val tapY: Int = 500,
    val enabled: Boolean = true
)

class WatchdogService : Service() {

    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val PREFS_NAME = "watchdog_prefs"
        private const val KEY_SESSIONS = "sessions_json"
        private const val CHANNEL_ID = "rblx_watchdog_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false

        val sessionStates = ConcurrentHashMap<String, String>()
        private val logLines = ArrayDeque<String>()
        var onUpdateListener: (() -> Unit)? = null

        fun loadSessions(context: Context): MutableList<SessionItem> {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_SESSIONS, null) ?: return mutableListOf()
            val result = mutableListOf<SessionItem>()
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    result.add(
                        SessionItem(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            name = obj.optString("name", "Session ${i + 1}"),
                            packageName = obj.optString("packageName", "com.roblox.client"),
                            placeId = obj.optString("placeId", ""),
                            privateLink = obj.optString("privateLink", ""),
                            tapX = obj.optInt("tapX", 500),
                            tapY = obj.optInt("tapY", 500),
                            enabled = obj.optBoolean("enabled", true)
                        )
                    )
                }
            } catch (_: Exception) {
            }
            return result
        }

        fun saveSessions(context: Context, list: List<SessionItem>) {
            val arr = JSONArray()
            for (s in list) {
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("packageName", s.packageName)
                    put("placeId", s.placeId)
                    put("privateLink", s.privateLink)
                    put("tapX", s.tapX)
                    put("tapY", s.tapY)
                    put("enabled", s.enabled)
                }
                arr.put(obj)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SESSIONS, arr.toString())
                .apply()
        }

        fun appendLog(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            synchronized(logLines) {
                logLines.addLast("[$time] $msg")
                while (logLines.size > 80) {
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
                return if (logLines.isEmpty()) "ยังไม่มีบันทึกการทำงาน..." else logLines.joinToString("\n")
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
        startForegroundSafe("กำลังเริ่มต้น Watchdog...")
        acquireWakeLock()

        if (!isRunning) {
            isRunning = true
            appendLog("=== เริ่มระบบ Watchdog v2.0 ===")
            onUpdateListener?.invoke()
            workerThread = thread(name = "RblxWatchdogLoop") { runLoop() }
        }
        return START_STICKY
    }

    private fun runLoop() {
        val failCounts = mutableMapOf<String, Int>()
        var lastAfkMs = System.currentTimeMillis()

        val disconnectRegex = Regex(
            "ErrorCode[=: ]*(266|267|277|278|279|292)|Connection lost|Disconnected from game|Failed to connect|Lost connection",
            RegexOption.IGNORE_CASE
        )

        while (isRunning) {
            try {
                val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val checkIntervalSec = prefs.getInt("check_interval", 20).coerceAtLeast(5)
                val afkIntervalSec = prefs.getInt("afk_interval", 600).coerceAtLeast(0)
                val minRamMb = prefs.getInt("min_ram_mb", 350).coerceAtLeast(0)
                val publicFallback = prefs.getBoolean("public_fallback", true)

                val allSessions = loadSessions(this)
                val activeSessions = allSessions.filter { it.enabled && it.packageName.isNotBlank() }

                for (s in allSessions) {
                    if (!s.enabled) sessionStates[s.id] = "Paused"
                }

                if (activeSessions.isEmpty()) {
                    updateNotification("ไม่มี Session ที่เปิดใช้งาน")
                    onUpdateListener?.invoke()
                    Thread.sleep(checkIntervalSec * 1000L)
                    continue
                }

                // 1. ตรวจสอบ RAM
                if (minRamMb > 0) {
                    val freeRam = getFreeRamMb()
                    if (freeRam in 1 until minRamMb) {
                        appendLog("RAM ว่าง ${freeRam}MB (< ${minRamMb}MB) -> เคลียร์แคช")
                        runRootCommand("am kill-all; sync; echo 3 > /proc/sys/vm/drop_caches")
                    }
                }

                // 2. ตรวจสอบ Logcat และโปรเซสของแต่ละ Session
                val recentLog = runRootCommand("logcat -d -t 150")
                val logLinesList = recentLog.lines()

                for (session in activeSessions) {
                    if (!isRunning) break

                    val pidRaw = runRootCommand("pidof ${session.packageName}").trim()
                    if (pidRaw.isEmpty()) {
                        sessionStates[session.id] = "Rejoining..."
                        appendLog("[${session.name}] ปิดตัวลง -> สั่ง Rejoin")
                        relaunchSession(session, publicFallback, failCounts)
                        continue
                    }

                    val pids = pidRaw.split(Regex("\\s+")).filter { it.isNotBlank() }
                    val disconnected = logLinesList.any { line ->
                        disconnectRegex.containsMatchIn(line) &&
                            (activeSessions.size == 1 || pids.any { p -> line.contains(p) })
                    }

                    if (disconnected) {
                        sessionStates[session.id] = "Rejoining..."
                        appendLog("[${session.name}] พบสัญญาณหลุด -> รีสตาร์ท")
                        relaunchSession(session, publicFallback, failCounts)
                        continue
                    }

                    failCounts[session.id] = 0
                    sessionStates[session.id] = "Running"
                }

                updateNotification("กำลังคุม ${activeSessions.size} session (ปกติ)")
                onUpdateListener?.invoke()

                // 3. Anti-AFK (แตะสุ่มพิกัดรอบจุดของ Session แรกที่เปิดอยู่)
                if (afkIntervalSec > 0) {
                    val now = System.currentTimeMillis()
                    if (now - lastAfkMs >= afkIntervalSec * 1000L) {
                        val target = activeSessions.first()
                        val rx = (target.tapX + Random.nextInt(-25, 26)).coerceAtLeast(10)
                        val ry = (target.tapY + Random.nextInt(-25, 26)).coerceAtLeast(10)
                        Thread.sleep(Random.nextLong(1000L, 2500L))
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

    private fun relaunchSession(
        session: SessionItem,
        publicFallback: Boolean,
        failCounts: MutableMap<String, Int>
    ) {
        val fails = failCounts.getOrDefault(session.id, 0)
        val usePrivate = session.privateLink.isNotBlank() && (!publicFallback || fails < 3)
        val targetUri = when {
            usePrivate -> session.privateLink
            session.placeId.isNotBlank() -> "roblox://experiences/start?placeId=${session.placeId}"
            else -> ""
        }

        if (targetUri.isBlank()) {
            sessionStates[session.id] = "Missing Place ID"
            appendLog("[${session.name}] ข้าม: ยังไม่ได้ใส่ Place ID หรือ VIP Link")
            return
        }

        updateNotification("กำลัง Rejoin: ${session.name}")
        onUpdateListener?.invoke()

        runRootCommand("am force-stop ${session.packageName}")
        Thread.sleep(2000L)
        runRootCommand("logcat -c")

        val safeUri = targetUri.replace("\"", "\\\"")
        runRootCommand("am start -a android.intent.action.VIEW -p ${session.packageName} -d \"$safeUri\"")
        failCounts[session.id] = fails + 1

        appendLog("[${session.name}] เปิด ${if (usePrivate) "VIP Link" else "Place ${session.placeId}"} รอโหลด 25 วิ")
        Thread.sleep(25_000L)
        sessionStates[session.id] = "Running"
        onUpdateListener?.invoke()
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
        sessionStates.clear()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        appendLog("=== หยุดระบบ Watchdog ===")
        onUpdateListener?.invoke()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
