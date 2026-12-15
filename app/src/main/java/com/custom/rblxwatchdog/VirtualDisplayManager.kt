package com.custom.rblxwatchdog

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.DataOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

data class VdInstance(
    val sessionId: String,
    val virtualDisplay: VirtualDisplay,
    val displayId: Int,
    var width: Int,
    var height: Int,
    val dpi: Int,
    var bgReader: ImageReader,
    var currentSurface: Surface? = null,
    var ownsCurrentSurface: Boolean = false,
    var currentTexture: SurfaceTexture? = null
)

object VirtualDisplayManager {

    private val instances = ConcurrentHashMap<String, VdInstance>()
    private val autoClickFlags = ConcurrentHashMap<String, Boolean>()
    private val drainThread = HandlerThread("VdImageDrain").apply { start() }
    private val drainHandler = Handler(drainThread.looper)

    private var displaySettingsApplied = false
    private var inputProc: Process? = null
    private var inputOs: DataOutputStream? = null

    fun isVirtualDisplayMode(context: Context): Boolean {
        val prefs = context.getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("virtual_display_mode", true)
    }

    fun getInstance(sessionId: String): VdInstance? = instances[sessionId]

    fun getDisplayId(sessionId: String): Int? = instances[sessionId]?.displayId

    private fun createBgReader(w: Int, h: Int): ImageReader {
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                try {
                    reader.acquireLatestImage()?.close()
                } catch (_: Exception) {
                }
            }, drainHandler)
        }
    }

    @Synchronized
    fun getOrCreate(
        context: Context,
        sessionId: String,
        width: Int = 0,
        height: Int = 0,
        dpi: Int = 320
    ): VdInstance? {
        instances[sessionId]?.let { return it }

        val dmRes = context.resources.displayMetrics
        val shortSide = min(dmRes.widthPixels, dmRes.heightPixels).coerceAtLeast(1)
        val longSide = max(dmRes.widthPixels, dmRes.heightPixels).coerceAtLeast(1)
        val calcW = if (width > 0) width else 720
        val calcH = if (height > 0) {
            height
        } else {
            ((((calcW.toFloat() * longSide) / shortSide) / 8f).roundToInt() * 8).coerceAtLeast(calcW)
        }

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val reader = createBgReader(calcW, calcH)
        val vdName = "RW_VD_${sessionId.take(6)}"

        val vd = try {
            dm.createVirtualDisplay(
                vdName,
                calcW,
                calcH,
                dpi,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
        } catch (_: Exception) {
            try {
                dm.createVirtualDisplay(
                    vdName,
                    calcW,
                    calcH,
                    dpi,
                    reader.surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                )
            } catch (_: Exception) {
                try {
                    dm.createVirtualDisplay(
                        vdName,
                        calcW,
                        calcH,
                        dpi,
                        reader.surface,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                    )
                } catch (e: Exception) {
                    reader.close()
                    WatchdogService.appendLog("สร้าง VirtualDisplay ไม่สำเร็จ: ${e.message}")
                    return null
                }
            }
        }

        val dispId = vd.display.displayId
        val inst = VdInstance(
            sessionId = sessionId,
            virtualDisplay = vd,
            displayId = dispId,
            width = calcW,
            height = calcH,
            dpi = dpi,
            bgReader = reader
        )
        instances[sessionId] = inst
        WatchdogService.appendLog("สร้าง VirtualDisplay #$dispId (${calcW}x$calcH)")

        thread { enableImeOnDisplay(dispId) }
        return inst
    }

    fun enableImeOnDisplay(dispId: Int) {
        WatchdogService.runRootCommand(
            "wm set-display-ime-policy $dispId 0 2>/dev/null; " +
                "wm set-display-ime-policy $dispId local 2>/dev/null; " +
                "settings put secure show_ime_with_hard_keyboard 1"
        )
    }

    // ค้นหา Task ID ของแอพเป้าหมายแล้วสั่งขยายเต็มกรอบ VirtualDisplay
    fun maximizeTaskOnDisplay(pkg: String, dispId: Int, width: Int, height: Int): List<Int> {
        val taskIds = LinkedHashSet<Int>()

        // 1) ค้นหาจาก am stack list (รองรับ Android 9-12)
        val stackOut = WatchdogService.runRootCommand("am stack list 2>/dev/null")
        val stackRegex = Regex("taskId=(\\d+):\\s*[^\\n]*${Regex.escape(pkg)}")
        for (m in stackRegex.findAll(stackOut)) {
            m.groupValues[1].toIntOrNull()?.let { taskIds.add(it) }
        }

        // 2) ค้นหาจาก dumpsys activity activities (รองรับ Android 10-15)
        val dumpOut = WatchdogService.runRootCommand(
            "dumpsys activity activities 2>/dev/null | grep -E 'Task\\{|TaskRecord\\{' | grep '$pkg'"
        )
        val dumpRegex = Regex("#(\\d+)\\b")
        for (m in dumpRegex.findAll(dumpOut)) {
            m.groupValues[1].toIntOrNull()?.let { taskIds.add(it) }
        }

        if (taskIds.isNotEmpty()) {
            val cmds = StringBuilder()
            for (tid in taskIds) {
                cmds.append("am task resizeable $tid 3 2>/dev/null; ")
                cmds.append("cmd activity task set-windowing-mode $tid 1 2>/dev/null; ")
                cmds.append("am task resize $tid 0 0 $width $height 2>/dev/null; ")
                cmds.append("cmd activity task resize $tid 0 0 $width $height 2>/dev/null; ")
            }
            WatchdogService.runRootCommand(cmds.toString())
            WatchdogService.appendLog("ขยายเต็มจอ VD #$dispId -> Task $taskIds (${width}x$height)")
        } else {
            WatchdogService.appendLog("ไม่พบ Task ID ของ $pkg สำหรับขยายจอ")
        }
        return taskIds.toList()
    }

    @Synchronized
    fun attachSurface(sessionId: String, surfaceTexture: SurfaceTexture): Boolean {
        val inst = instances[sessionId] ?: return false
        return try {
            surfaceTexture.setDefaultBufferSize(inst.width, inst.height)
            val newSurface = Surface(surfaceTexture)
            val oldSurface = inst.currentSurface
            val ownedOld = inst.ownsCurrentSurface
            inst.virtualDisplay.surface = newSurface
            inst.currentSurface = newSurface
            inst.ownsCurrentSurface = true
            inst.currentTexture = surfaceTexture
            if (ownedOld) oldSurface?.release()
            true
        } catch (e: Exception) {
            WatchdogService.appendLog("Attach Texture Err: ${e.message}")
            false
        }
    }

    @Synchronized
    fun attachDirectSurface(sessionId: String, surface: Surface): Boolean {
        val inst = instances[sessionId] ?: return false
        if (!surface.isValid) return false
        return try {
            val oldSurface = inst.currentSurface
            val ownedOld = inst.ownsCurrentSurface
            inst.virtualDisplay.surface = surface
            inst.currentSurface = surface
            inst.ownsCurrentSurface = false
            inst.currentTexture = null
            if (ownedOld && oldSurface !== surface) oldSurface?.release()
            true
        } catch (e: Exception) {
            WatchdogService.appendLog("Attach SurfaceView Err: ${e.message}")
            false
        }
    }

    @Synchronized
    fun detachSurface(sessionId: String, expectedTexture: SurfaceTexture? = null) {
        val inst = instances[sessionId] ?: return
        if (expectedTexture != null && inst.currentTexture !== expectedTexture) return
        val oldSurface = inst.currentSurface
        val ownedOld = inst.ownsCurrentSurface
        try {
            inst.virtualDisplay.surface = inst.bgReader.surface
        } catch (_: Exception) {
        }
        inst.currentSurface = null
        inst.ownsCurrentSurface = false
        inst.currentTexture = null
        if (ownedOld) {
            try {
                oldSurface?.release()
            } catch (_: Exception) {
            }
        }
    }

    @Synchronized
    fun detachDirectSurface(sessionId: String, expectedSurface: Surface) {
        val inst = instances[sessionId] ?: return
        if (inst.currentSurface !== expectedSurface) return
        try {
            inst.virtualDisplay.surface = inst.bgReader.surface
        } catch (_: Exception) {
        }
        inst.currentSurface = null
        inst.ownsCurrentSurface = false
        inst.currentTexture = null
    }

    @Synchronized
    fun toggleOrientation(sessionId: String, pkg: String? = null): Pair<Int, Int>? {
        val inst = instances[sessionId] ?: return null
        val newW = inst.height
        val newH = inst.width
        val oldReader = inst.bgReader
        val newReader = createBgReader(newW, newH)

        inst.width = newW
        inst.height = newH
        inst.bgReader = newReader

        try {
            inst.virtualDisplay.resize(newW, newH, inst.dpi)
            if (inst.currentSurface == null) {
                inst.virtualDisplay.surface = newReader.surface
            }
        } catch (e: Exception) {
            WatchdogService.appendLog("Resize VD Err: ${e.message}")
        }
        try {
            oldReader.close()
        } catch (_: Exception) {
        }
        thread {
            WatchdogService.runRootCommand("wm size reset -d ${inst.displayId} 2>/dev/null")
            enableImeOnDisplay(inst.displayId)
            if (!pkg.isNullOrBlank()) {
                Thread.sleep(400L)
                maximizeTaskOnDisplay(pkg, inst.displayId, newW, newH)
            }
        }
        return newW to newH
    }

    @Synchronized
    fun refreshDisplaySurface(sessionId: String, activeSurface: Surface?) {
        val inst = instances[sessionId] ?: return
        try {
            inst.virtualDisplay.surface = inst.bgReader.surface
            if (activeSurface != null && activeSurface.isValid) {
                inst.virtualDisplay.surface = activeSurface
                inst.currentSurface = activeSurface
                inst.ownsCurrentSurface = false
            }
        } catch (_: Exception) {
        }
        thread {
            injectKey(inst.displayId, 224)
        }
    }

    @Synchronized
    fun release(sessionId: String) {
        autoClickFlags.remove(sessionId)
        val inst = instances.remove(sessionId) ?: return
        try {
            inst.virtualDisplay.surface = null
            inst.virtualDisplay.release()
        } catch (_: Exception) {
        }
        if (inst.ownsCurrentSurface) {
            try {
                inst.currentSurface?.release()
            } catch (_: Exception) {
            }
        }
        try {
            inst.bgReader.close()
        } catch (_: Exception) {
        }
        WatchdogService.appendLog("ปิด VirtualDisplay #${inst.displayId}")
    }

    @Synchronized
    fun releaseAll() {
        val keys = instances.keys.toList()
        for (k in keys) {
            release(k)
        }
    }

    fun launchOnVirtualDisplay(
        context: Context,
        session: SessionItem,
        forceStopFirst: Boolean = true
    ): Int {
        val inst = getOrCreate(context, session.id) ?: return -1
        val dispId = inst.displayId

        if (!displaySettingsApplied) {
            WatchdogService.runRootCommand(
                "settings put global enable_freeform_support 0; " +
                    "settings put global force_desktop_mode_on_external_displays 0; " +
                    "settings put global force_resizable_activities 1; " +
                    "settings put secure show_ime_with_hard_keyboard 1"
            )
            displaySettingsApplied = true
        }
        enableImeOnDisplay(dispId)

        if (session.userId > 0) {
            WatchdogService.runRootCommand("am start-user ${session.userId}")
        }
        if (forceStopFirst) {
            WatchdogService.runRootCommand("am force-stop --user ${session.userId} ${session.packageName}")
            Thread.sleep(1200L)
        }

        val targetUri = when {
            session.privateLink.isNotBlank() -> session.privateLink
            session.placeId.isNotBlank() -> "roblox://experiences/start?placeId=${session.placeId}"
            else -> ""
        }

        val intentPart = if (targetUri.isNotBlank()) {
            val safeUri = targetUri.replace("\"", "\\\"")
            "-f 0x10008000 -a android.intent.action.VIEW -p ${session.packageName} -d \"$safeUri\""
        } else {
            val resolved = WatchdogService.runRootCommand(
                "cmd package resolve-activity --brief --user ${session.userId} ${session.packageName} | tail -n 1"
            ).trim()
            if (resolved.contains("/")) {
                "-f 0x10008000 -n $resolved"
            } else {
                "-f 0x10008000 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${session.packageName}"
            }
        }

        val cmdFull = "am start --user ${session.userId} --display $dispId --windowingMode 1 $intentPart"
        val out1 = WatchdogService.runRootCommand(cmdFull)
        if (out1.contains("Unknown option", ignoreCase = true) || out1.contains("Error", ignoreCase = true)) {
            val cmdFallback = "am start --user ${session.userId} --display $dispId $intentPart"
            val out2 = WatchdogService.runRootCommand(cmdFallback)
            WatchdogService.appendLog("VD #$dispId launch: ${out2.lines().firstOrNull().orEmpty()}")
        } else {
            WatchdogService.appendLog("VD #$dispId เปิด ${session.name} สำเร็จ")
        }

        // รอหน้าต่างขึ้นแล้วสั่งขยายเต็มกรอบจอเสมือนอัตโนมัติ (แก้กรอบเล็ก Freeform)
        thread {
            Thread.sleep(2200L)
            val cur = instances[session.id] ?: return@thread
            maximizeTaskOnDisplay(session.packageName, cur.displayId, cur.width, cur.height)
        }

        WatchdogService.sessionStartTimes.putIfAbsent(session.id, System.currentTimeMillis())
        WatchdogService.sessionStates[session.id] = "Running"
        return dispId
    }

    // ==================== AUTO CLICKER ====================

    fun isAutoClickerOn(sessionId: String): Boolean = autoClickFlags[sessionId] == true

    fun toggleAutoClicker(sessionId: String, intervalMs: Long = 2500L): Boolean {
        val next = !isAutoClickerOn(sessionId)
        autoClickFlags[sessionId] = next
        if (next) {
            thread(name = "VdAutoClick_$sessionId") {
                while (autoClickFlags[sessionId] == true) {
                    val inst = instances[sessionId] ?: break
                    val rx = (inst.width / 2 + Random.nextInt(-25, 26)).coerceIn(10, inst.width - 10)
                    val ry = (inst.height / 2 + Random.nextInt(-25, 26)).coerceIn(10, inst.height - 10)
                    injectTap(inst.displayId, rx, ry)
                    try {
                        Thread.sleep(intervalMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                autoClickFlags.remove(sessionId)
            }
        }
        return next
    }

    // ==================== FAST ROOT INPUT (พร้อมดึงโฟกัสคืนจอเสมือน) ====================

    @Synchronized
    private fun sendFastInput(cmd: String) {
        try {
            if (inputProc == null || !inputProc!!.isAlive || inputOs == null) {
                inputProc?.destroy()
                val proc = ProcessBuilder("su").redirectErrorStream(true).start()
                inputProc = proc
                inputOs = DataOutputStream(proc.outputStream)
                thread(isDaemon = true, name = "VdInputDrain") {
                    try {
                        val buf = ByteArray(1024)
                        val ins = proc.inputStream
                        while (ins.read(buf) != -1) {
                            // discard
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            inputOs!!.writeBytes("$cmd >/dev/null 2>&1\n")
            inputOs!!.flush()
        } catch (_: Exception) {
            try {
                inputProc?.destroy()
            } catch (_: Exception) {
            }
            inputProc = null
            inputOs = null
        }
    }

    fun injectTap(displayId: Int, x: Int, y: Int) {
        sendFastInput("input -d $displayId tap $x $y")
    }

    fun injectSwipe(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        sendFastInput("input -d $displayId swipe $x1 $y1 $x2 $y2 $durationMs")
    }

    fun injectKey(displayId: Int, keyCode: Int) {
        sendFastInput("input -d $displayId keyevent $keyCode")
    }

    // ดึงโฟกัสกลับไปจอเสมือนที่ขอบบนกลาง (จุดว่าง) แล้วค่อยส่ง Back / ESC
    fun injectFocusedKey(displayId: Int, vdWidth: Int, keyCode: Int) {
        sendFastInput("input -d $displayId tap ${vdWidth / 2} 2")
        Thread.sleep(140L)
        sendFastInput("input -d $displayId keyevent $keyCode")
    }

    // หลังปิดกล่องพิมพ์แล้ว: แตะกลับช่องกรอกเดิม -> รอโฟกัส -> พิมพ์ข้อความ
    fun injectTextAt(displayId: Int, x: Int, y: Int, rawText: String) {
        Thread.sleep(320L)
        sendFastInput("input -d $displayId tap $x $y")
        Thread.sleep(240L)
        val safe = rawText
            .replace(" ", "%s")
            .replace("'", "'\\''")
        sendFastInput("input -d $displayId text '$safe'")
    }

    // หลังปิดกล่องพิมพ์แล้ว: แตะกลับช่องกรอกเดิม -> ส่งทั้ง Ctrl+V และ KEYCODE_PASTE
    fun injectPasteAt(displayId: Int, x: Int, y: Int) {
        Thread.sleep(320L)
        sendFastInput("input -d $displayId tap $x $y")
        Thread.sleep(240L)
        sendFastInput("input -d $displayId keycombination 113 50")
        Thread.sleep(100L)
        sendFastInput("input -d $displayId keyevent 279")
    }

    // กดค้างที่ช่องกรอกเดิมเพื่อให้ปุ่ม 'วาง / Paste' ของ Android เด้งขึ้นมาในเกม (ใช้กับภาษาไทยได้ 100%)
    fun injectLongPressAt(displayId: Int, x: Int, y: Int) {
        Thread.sleep(320L)
        sendFastInput("input -d $displayId swipe $x $y $x $y 900")
    }
}
