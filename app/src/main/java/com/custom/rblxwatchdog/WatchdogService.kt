package com.custom.rblxwatchdog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.random.Random

data class SessionItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val packageName: String,
    val placeId: String,
    val privateLink: String,
    val tapX: Int = 500,
    val tapY: Int = 500,
    val userId: Int = 0,
    val enabled: Boolean = true
)

class WatchdogService : Service() {

    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var overlayRoot: LinearLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var isOverlayExpanded = false

    companion object {
        const val PREFS_NAME = "watchdog_prefs"
        private const val KEY_SESSIONS = "sessions_json"
        private const val CHANNEL_ID = "rblx_watchdog_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false

        @Volatile
        var activeFocusSessionId: String? = null

        val sessionStates = ConcurrentHashMap<String, String>()
        val sessionStartTimes = ConcurrentHashMap<String, Long>()
        private val logLines = ArrayDeque<String>()
        var onUpdateListener: (() -> Unit)? = null

        private var prevCpuTotal = 0L
        private var prevCpuIdle = 0L

        fun getThumbFile(context: Context, sessionId: String): File {
            return File(context.cacheDir, "thumb_$sessionId.png")
        }

        fun captureThumbnail(context: Context, sessionId: String) {
            val file = getThumbFile(context, sessionId)
            val path = file.absolutePath
            runRootCommand("screencap -p \"$path\" && chmod 644 \"$path\"")
        }

        fun formatUptime(startMs: Long): String {
            val sec = ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(0L)
            return when {
                sec < 60L -> "${sec}S"
                sec < 3600L -> "${sec / 60L}M"
                else -> "${sec / 3600L}H"
            }
        }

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
                            name = obj.optString("name", "Roblox #${i + 1}"),
                            packageName = obj.optString("packageName", "com.roblox.client"),
                            placeId = obj.optString("placeId", ""),
                            privateLink = obj.optString("privateLink", ""),
                            tapX = obj.optInt("tapX", 500),
                            tapY = obj.optInt("tapY", 500),
                            userId = obj.optInt("userId", 0),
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
                    put("userId", s.userId)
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
                while (logLines.size > 100) {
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
                process.waitFor(12, TimeUnit.SECONDS)
            } catch (e: Exception) {
                output.append("ERR: ").append(e.message)
            } finally {
                process?.destroy()
            }
            return output.toString()
        }

        fun getCpuAndRamSummary(): String {
            val raw = runRootCommand("head -n 1 /proc/stat; grep -iE 'MemTotal|MemAvailable' /proc/meminfo")
            var cpuPct = 0
            var totalKb = 0L
            var availKb = 0L

            for (line in raw.lines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("cpu ")) {
                    val nums = trimmed.split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                    if (nums.size >= 4) {
                        val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
                        val total = nums.sum()
                        val diffTotal = total - prevCpuTotal
                        val diffIdle = idle - prevCpuIdle
                        if (prevCpuTotal > 0L && diffTotal > 0L) {
                            cpuPct = (((diffTotal - diffIdle) * 100L) / diffTotal).toInt().coerceIn(0, 100)
                        }
                        prevCpuTotal = total
                        prevCpuIdle = idle
                    }
                } else if (trimmed.startsWith("MemTotal", true)) {
                    totalKb = Regex("\\d+").find(trimmed)?.value?.toLongOrNull() ?: 0L
                } else if (trimmed.startsWith("MemAvailable", true)) {
                    availKb = Regex("\\d+").find(trimmed)?.value?.toLongOrNull() ?: 0L
                }
            }

            val ramText = if (totalKb > 0L) {
                val usedGb = (totalKb - availKb) / 1048576.0
                val totalGb = totalKb / 1048576.0
                String.format(Locale.US, "%.1f/%.1fG", usedGb, totalGb)
            } else {
                "--"
            }
            return "CPU $cpuPct% · RAM $ramText"
        }

        fun bringSessionToFront(session: SessionItem) {
            activeFocusSessionId = session.id
            if (session.userId > 0) {
                runRootCommand("am start-user ${session.userId}")
            }
            val resolved = runRootCommand(
                "cmd package resolve-activity --brief --user ${session.userId} ${session.packageName} | tail -n 1"
            ).trim()

            if (resolved.contains("/")) {
                runRootCommand("am start --user ${session.userId} -n $resolved")
            } else if (session.placeId.isNotBlank()) {
                runRootCommand(
                    "am start --user ${session.userId} -a android.intent.action.VIEW -p ${session.packageName} -d \"roblox://experiences/start?placeId=${session.placeId}\""
                )
            } else {
                runRootCommand("monkey -p ${session.packageName} -c android.intent.category.LAUNCHER 1")
            }
            sessionStartTimes.putIfAbsent(session.id, System.currentTimeMillis())
            sessionStates[session.id] = "Running"
            appendLog("เปิดหน้าจอนอกแอพ: ${session.name}")
        }

        fun forceRestartSingleSession(context: Context, session: SessionItem) {
            activeFocusSessionId = session.id
            if (VirtualDisplayManager.isVirtualDisplayMode(context)) {
                VirtualDisplayManager.launchOnVirtualDisplay(context, session, forceStopFirst = true)
                onUpdateListener?.invoke()
                return
            }

            val targetUri = when {
                session.privateLink.isNotBlank() -> session.privateLink
                session.placeId.isNotBlank() -> "roblox://experiences/start?placeId=${session.placeId}"
                else -> ""
            }
            if (session.userId > 0) {
                runRootCommand("am start-user ${session.userId}")
            }
            runRootCommand("am force-stop --user ${session.userId} ${session.packageName}")
            Thread.sleep(1500L)
            if (targetUri.isNotBlank()) {
                val safeUri = targetUri.replace("\"", "\\\"")
                runRootCommand(
                    "am start --user ${session.userId} -a android.intent.action.VIEW -p ${session.packageName} -d \"$safeUri\""
                )
            } else {
                bringSessionToFront(session)
            }
            sessionStartTimes[session.id] = System.currentTimeMillis()
            sessionStates[session.id] = "Running"
            appendLog("สั่งรีสตาร์ททันที: ${session.name}")
            onUpdateListener?.invoke()
        }

        fun stopSingleSession(context: Context, session: SessionItem) {
            val updated = loadSessions(context).map {
                if (it.id == session.id) it.copy(enabled = false) else it
            }
            saveSessions(context, updated)
            sessionStates[session.id] = "Stopped"
            sessionStartTimes.remove(session.id)
            runRootCommand("am force-stop --user ${session.userId} ${session.packageName}")
            VirtualDisplayManager.release(session.id)
            appendLog("หยุด Session: ${session.name}")
        }

        fun setupMultiUsersForPackage(pkg: String, totalCount: Int): Pair<List<Int>, String> {
            val userIds = mutableListOf(0)
            val report = StringBuilder()
            val maxRaw = runRootCommand("pm get-max-users").trim()
            report.appendLine("ROM: $maxRaw")

            val existingRaw = runRootCommand("pm list users")
            val userRegex = Regex("UserInfo\\{(\\d+):")
            for (m in userRegex.findAll(existingRaw)) {
                val uid = m.groupValues[1].toIntOrNull() ?: continue
                if (uid > 0 && !userIds.contains(uid)) {
                    userIds.add(uid)
                }
            }

            var idx = 1
            while (userIds.size < totalCount) {
                val out = runRootCommand("pm create-user RblxSlot_$idx").trim()
                val match = Regex("id\\s+(\\d+)").find(out)
                if (match != null) {
                    val newUid = match.groupValues[1].toInt()
                    userIds.add(newUid)
                    report.appendLine("สร้าง User $newUid สำเร็จ")
                } else {
                    report.appendLine("สร้างเพิ่มไม่ได้: $out")
                    break
                }
                idx++
            }

            val finalIds = userIds.take(totalCount)
            for (uid in finalIds) {
                if (uid == 0) continue
                runRootCommand("am start-user $uid")
                val inst = runRootCommand("pm install-existing --user $uid $pkg").trim()
                report.appendLine("User $uid -> $inst")
            }
            return finalIds to report.toString().trim()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe("กำลังเริ่มต้น Watchdog v5.0...")
        acquireWakeLock()
        mainHandler.post { setupOverlayIfAllowed() }

        if (!isRunning) {
            isRunning = true
            appendLog("=== เริ่มระบบ Watchdog v5.0 ===")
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
                val vdMode = VirtualDisplayManager.isVirtualDisplayMode(this)

                val allSessions = loadSessions(this)
                val activeSessions = allSessions.filter { it.enabled && it.packageName.isNotBlank() }

                for (s in allSessions) {
                    if (!s.enabled) {
                        sessionStates[s.id] = "Stopped"
                        sessionStartTimes.remove(s.id)
                    }
                }

                if (activeSessions.isEmpty()) {
                    updateNotification("ไม่มี Session ที่เปิดอยู่")
                    onUpdateListener?.invoke()
                    Thread.sleep(checkIntervalSec * 1000L)
                    continue
                }

                if (activeFocusSessionId == null || activeSessions.none { it.id == activeFocusSessionId }) {
                    activeFocusSessionId = activeSessions.first().id
                }

                // 1. ตรวจสอบ RAM
                if (minRamMb > 0) {
                    val freeRam = getFreeRamMb()
                    if (freeRam in 1 until minRamMb) {
                        appendLog("RAM ว่าง ${freeRam}MB (< ${minRamMb}MB) -> เคลียร์แคช")
                        runRootCommand("am kill-all; sync; echo 3 > /proc/sys/vm/drop_caches")
                    }
                }

                // 2. เช็กโปรเซสและ Logcat
                val psOutput = runRootCommand("ps -A")
                val topFocusRaw = if (!vdMode) {
                    runRootCommand("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 3")
                } else {
                    ""
                }
                val recentLog = runRootCommand("logcat -d -t 150")
                val logLinesList = recentLog.lines()

                for (session in activeSessions) {
                    if (!isRunning) break

                    val pids = getPidsForSession(psOutput, session.packageName, session.userId)
                    if (pids.isEmpty()) {
                        sessionStates[session.id] = "Rejoining..."
                        appendLog("[${session.name}] ปิดตัวลง -> สั่ง Rejoin")
                        relaunchSession(session, publicFallback, vdMode, failCounts)
                        continue
                    }

                    val disconnected = logLinesList.any { line ->
                        disconnectRegex.containsMatchIn(line) &&
                            (activeSessions.size == 1 || pids.any { p -> line.contains(p) })
                    }

                    if (disconnected) {
                        sessionStates[session.id] = "Rejoining..."
                        appendLog("[${session.name}] พบสัญญาณหลุด -> รีสตาร์ท")
                        relaunchSession(session, publicFallback, vdMode, failCounts)
                        continue
                    }

                    failCounts[session.id] = 0
                    sessionStates[session.id] = "Running"
                    sessionStartTimes.putIfAbsent(session.id, System.currentTimeMillis())

                    if (!vdMode && topFocusRaw.contains(session.packageName) && !topFocusRaw.contains(packageName)) {
                        activeFocusSessionId = session.id
                        captureThumbnail(this, session.id)
                    }
                }

                updateNotification("กำลังคุม ${activeSessions.size} จอ (${if (vdMode) "VD" else "Normal"})")
                onUpdateListener?.invoke()
                mainHandler.post { if (isOverlayExpanded) renderOverlayContent() }

                // 3. Anti-AFK
                if (afkIntervalSec > 0) {
                    val now = System.currentTimeMillis()
                    if (now - lastAfkMs >= afkIntervalSec * 1000L) {
                        if (vdMode) {
                            for (session in activeSessions) {
                                val dispId = VirtualDisplayManager.getDisplayId(session.id) ?: continue
                                val inst = VirtualDisplayManager.getInstance(session.id) ?: continue
                                val rx = (inst.width / 2 + Random.nextInt(-30, 31)).coerceIn(10, inst.width - 10)
                                val ry = (inst.height / 2 + Random.nextInt(-30, 31)).coerceIn(10, inst.height - 10)
                                VirtualDisplayManager.injectTap(dispId, rx, ry)
                            }
                            appendLog("Anti-AFK (VD): แตะทุกจอที่เปิดอยู่")
                        } else {
                            val target = activeSessions.firstOrNull { it.id == activeFocusSessionId }
                                ?: activeSessions.first()
                            val rx = (target.tapX + Random.nextInt(-25, 26)).coerceAtLeast(10)
                            val ry = (target.tapY + Random.nextInt(-25, 26)).coerceAtLeast(10)
                            Thread.sleep(Random.nextLong(1000L, 2500L))
                            runRootCommand("input tap $rx $ry")
                            appendLog("Anti-AFK: แตะพิกัด ($rx, $ry)")
                        }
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

    private fun getPidsForSession(psOutput: String, pkg: String, userId: Int): List<String> {
        val matched = mutableListOf<String>()
        val userPrefix = "u${userId}_"
        for (line in psOutput.lines()) {
            val trimmed = line.trim()
            if (!trimmed.endsWith(pkg)) continue
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size < 2 || parts.last() != pkg) continue
            val userCol = parts[0]
            val pidCol = parts[1]
            if (userCol.startsWith(userPrefix) || (userId == 0 && !userCol.startsWith("u"))) {
                matched.add(pidCol)
            }
        }
        if (matched.isEmpty() && userId == 0) {
            val fallback = runRootCommand("pidof $pkg").trim()
            if (fallback.isNotEmpty()) {
                matched.addAll(fallback.split(Regex("\\s+")).filter { it.isNotBlank() })
            }
        }
        return matched
    }

    private fun relaunchSession(
        session: SessionItem,
        publicFallback: Boolean,
        vdMode: Boolean,
        failCounts: MutableMap<String, Int>
    ) {
        val fails = failCounts.getOrDefault(session.id, 0)
        val usePrivate = session.privateLink.isNotBlank() && (!publicFallback || fails < 3)
        val effectiveSession = if (usePrivate) session else session.copy(privateLink = "")

        updateNotification("กำลังเปิด: ${session.name}")
        onUpdateListener?.invoke()

        if (vdMode) {
            runRootCommand("logcat -c")
            VirtualDisplayManager.launchOnVirtualDisplay(this, effectiveSession, forceStopFirst = true)
            failCounts[session.id] = fails + 1
            activeFocusSessionId = session.id
            sessionStartTimes[session.id] = System.currentTimeMillis()
            Thread.sleep(25_000L)
            sessionStates[session.id] = "Running"
            onUpdateListener?.invoke()
            return
        }

        val targetUri = when {
            usePrivate -> session.privateLink
            session.placeId.isNotBlank() -> "roblox://experiences/start?placeId=${session.placeId}"
            else -> ""
        }

        if (session.userId > 0) {
            runRootCommand("am start-user ${session.userId}")
        }
        runRootCommand("am force-stop --user ${session.userId} ${session.packageName}")
        Thread.sleep(2000L)
        runRootCommand("logcat -c")

        if (targetUri.isNotBlank()) {
            val safeUri = targetUri.replace("\"", "\\\"")
            runRootCommand(
                "am start --user ${session.userId} -a android.intent.action.VIEW -p ${session.packageName} -d \"$safeUri\""
            )
            appendLog("[${session.name}] เปิด ${if (usePrivate) "VIP Link" else "Place ${session.placeId}"} รอโหลด 25 วิ")
        } else {
            bringSessionToFront(session)
            appendLog("[${session.name}] เปิดหน้าหลักเกม")
        }

        failCounts[session.id] = fails + 1
        activeFocusSessionId = session.id
        sessionStartTimes[session.id] = System.currentTimeMillis()

        Thread.sleep(25_000L)
        sessionStates[session.id] = "Running"
        captureThumbnail(this, session.id)
        onUpdateListener?.invoke()
    }

    // ==================== FLOATING OVERLAY SWITCHER ====================

    private fun setupOverlayIfAllowed() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("floating_overlay", true)
        if (!enabled || !Settings.canDrawOverlays(this)) {
            removeOverlay()
            return
        }
        if (overlayRoot != null) {
            renderOverlayContent()
            return
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 12
            y = 180
        }

        overlayRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        isOverlayExpanded = false
        renderOverlayContent()
        try {
            windowManager?.addView(overlayRoot, overlayParams)
        } catch (e: Exception) {
            appendLog("Overlay Err: ${e.message}")
            overlayRoot = null
        }
    }

    private fun renderOverlayContent() {
        val root = overlayRoot ?: return
        root.removeAllViews()

        if (!isOverlayExpanded) {
            val pill = TextView(this).apply {
                text = "RW"
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = makeRounded(Color.parseColor("#CC1D7BF2"), 22f, Color.parseColor("#FFFFFF"))
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnTouchListener(createDragTouchListener {
                    isOverlayExpanded = true
                    renderOverlayContent()
                })
            }
            root.addView(pill)
            return
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRounded(Color.parseColor("#E6141418"), 14f, Color.parseColor("#3F3F46"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnTouchListener(createDragTouchListener(null))
        }

        val tvTitle = TextView(this).apply {
            text = "Switcher"
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(4), 0, dp(12), 0)
        }

        val btnClose = TextView(this).apply {
            text = " ✕ "
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setOnClickListener {
                isOverlayExpanded = false
                renderOverlayContent()
            }
        }
        topBar.addView(tvTitle)
        topBar.addView(btnClose)
        panel.addView(topBar)

        val sessions = loadSessions(this).filter { it.enabled }
        val vdMode = VirtualDisplayManager.isVirtualDisplayMode(this)
        for ((index, session) in sessions.withIndex()) {
            val isFocused = session.id == activeFocusSessionId
            val state = sessionStates[session.id] ?: "Idle"
            val btn = TextView(this).apply {
                text = "${index + 1}. ${session.name} ($state)"
                setTextColor(Color.WHITE)
                textSize = 12f
                background = makeRounded(
                    if (isFocused) Color.parseColor("#1D7BF2") else Color.parseColor("#27272A"),
                    8f
                )
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
                setOnClickListener {
                    val prevId = activeFocusSessionId
                    activeFocusSessionId = session.id
                    isOverlayExpanded = false
                    renderOverlayContent()
                    if (vdMode) {
                        val i = Intent(this@WatchdogService, VirtualDisplayActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            putExtra("session_id", session.id)
                            putExtra("auto_launch", VirtualDisplayManager.getDisplayId(session.id) == null)
                        }
                        startActivity(i)
                    } else {
                        thread {
                            if (prevId != null && prevId != session.id) {
                                captureThumbnail(this@WatchdogService, prevId)
                            }
                            bringSessionToFront(session)
                        }
                    }
                }
            }
            panel.addView(btn)
        }

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        actionsRow.addView(makeOverlayBtn("Dashboard", "#3F3F46") {
            val curId = activeFocusSessionId
            isOverlayExpanded = false
            renderOverlayContent()
            thread {
                if (!vdMode && curId != null) {
                    captureThumbnail(this@WatchdogService, curId)
                }
                mainHandler.post {
                    val i = Intent(this@WatchdogService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(i)
                }
            }
        })

        actionsRow.addView(makeOverlayBtn("Restart", "#D97706") {
            val target = sessions.firstOrNull { it.id == activeFocusSessionId } ?: sessions.firstOrNull()
            isOverlayExpanded = false
            renderOverlayContent()
            if (target != null) {
                thread { forceRestartSingleSession(this@WatchdogService, target) }
            }
        })

        actionsRow.addView(makeOverlayBtn("Stop", "#DC2626") {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean("was_running", false).apply()
            stopSelf()
        })

        panel.addView(actionsRow)
        root.addView(panel)
    }

    private fun makeOverlayBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            background = makeRounded(Color.parseColor(colorHex), 8f)
            setPadding(dp(9), dp(7), dp(9), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(5) }
            setOnClickListener { onClick() }
        }
    }

    private fun createDragTouchListener(onTap: (() -> Unit)?): View.OnTouchListener {
        return object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val lp = overlayParams ?: return false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 10 || abs(dy) > 10) {
                            moved = true
                            lp.x = startX + dx
                            lp.y = startY + dy
                            try {
                                windowManager?.updateViewLayout(overlayRoot, lp)
                            } catch (_: Exception) {
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) onTap?.invoke()
                        return true
                    }
                }
                return false
            }
        }
    }

    private fun removeOverlay() {
        val root = overlayRoot ?: return
        try {
            windowManager?.removeView(root)
        } catch (_: Exception) {
        }
        overlayRoot = null
    }

    private fun makeRounded(fill: Int, radiusDp: Float, stroke: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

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
            .setContentTitle("Rblx Watchdog v5.0")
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
        sessionStartTimes.clear()
        VirtualDisplayManager.releaseAll()
        mainHandler.post { removeOverlay() }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        appendLog("=== หยุดระบบ Watchdog ===")
        onUpdateListener?.invoke()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
