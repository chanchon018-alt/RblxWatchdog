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
        width: Int = 720,
        height: Int = 1280,
        dpi: Int = 320
    ): VdInstance? {
        instances[sessionId]?.let { return it }

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val reader = createBgReader(width, height)
        val vdName = "RW_VD_${sessionId.take(6)}"

        val vd = try {
            dm.createVirtualDisplay(
                vdName,
                width,
                height,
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
                    width,
                    height,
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

        val dispId = vd.display.displayId
        val inst = VdInstance(
            sessionId = sessionId,
            virtualDisplay = vd,
            displayId = dispId,
            width = width,
            height = height,
            dpi = dpi,
            bgReader = reader
        )
        instances[sessionId] = inst
        WatchdogService.appendLog("สร้าง VirtualDisplay #$dispId (${width}x$height)")
        return inst
    }

    @Synchronized
    fun attachSurface(sessionId: String, surfaceTexture: SurfaceTexture): Boolean {
        val inst = instances[sessionId] ?: return false
        return try {
            surfaceTexture.setDefaultBufferSize(inst.width, inst.height)
            val newSurface = Surface(surfaceTexture)
            val oldSurface = inst.currentSurface
            inst.virtualDisplay.surface = newSurface
            inst.currentSurface = newSurface
            inst.currentTexture = surfaceTexture
            oldSurface?.release()
            true
        } catch (e: Exception) {
            WatchdogService.appendLog("Attach Surface Err: ${e.message}")
            false
        }
    }

    @Synchronized
    fun detachSurface(sessionId: String, expectedTexture: SurfaceTexture? = null) {
        val inst = instances[sessionId] ?: return
        // ป้องกันหน้าจอเก่าที่เพิ่งปิดมาถอด Surface ของหน้าจอใหม่ที่เพิ่งสลับเข้าไป
        if (expectedTexture != null && inst.currentTexture !== expectedTexture) {
            return
        }
        val oldSurface = inst.currentSurface
        try {
            inst.virtualDisplay.surface = inst.bgReader.surface
        } catch (_: Exception) {
        }
        inst.currentSurface = null
        inst.currentTexture = null
        try {
            oldSurface?.release()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun toggleOrientation(sessionId: String): Pair<Int, Int>? {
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
        return newW to newH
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
        try {
            inst.currentSurface?.release()
        } catch (_: Exception) {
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

        // ปิดโหมด Freeform และ Desktop Mode บนจอรอง เพื่อไม่ให้เด้งเป็นหน้าต่างลอยมีหัวแถบ
        if (!displaySettingsApplied) {
            WatchdogService.runRootCommand(
                "settings put global enable_freeform_support 0; " +
                    "settings put global force_desktop_mode_on_external_displays 0; " +
                    "settings put global force_resizable_activities 1"
            )
            displaySettingsApplied = true
        }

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

        // วาง --windowingMode 1 (Fullscreen) ไว้ก่อนพารามิเตอร์ Intent เสมอ
        val cmdFull = "am start --user ${session.userId} --display $dispId --windowingMode 1 $intentPart"
        val out1 = WatchdogService.runRootCommand(cmdFull)
        if (out1.contains("Unknown option", ignoreCase = true) || out1.contains("Error", ignoreCase = true)) {
            val cmdFallback = "am start --user ${session.userId} --display $dispId $intentPart"
            val out2 = WatchdogService.runRootCommand(cmdFallback)
            WatchdogService.appendLog("VD #$dispId launch: ${out2.lines().firstOrNull().orEmpty()}")
        } else {
            WatchdogService.appendLog("VD #$dispId เปิดเต็มจอ ${session.name} สำเร็จ")
        }

        WatchdogService.sessionStartTimes.putIfAbsent(session.id, System.currentTimeMillis())
        WatchdogService.sessionStates[session.id] = "Running"
        return dispId
    }

    // ==================== AUTO CLICKER ภายใน VirtualDisplay ====================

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

    // Persistent Root Shell เพื่อให้สัมผัสใน VirtualDisplay ตอบสนองไวขึ้น
    @Synchronized
    private fun sendFastInput(cmd: String) {
        try {
            if (inputProc == null || !inputProc!!.isAlive || inputOs == null) {
                inputProc?.destroy()
                inputProc = ProcessBuilder("su").redirectErrorStream(true).start()
                inputOs = DataOutputStream(inputProc!!.outputStream)
            }
            inputOs!!.writeBytes("$cmd\n")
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

    fun injectText(displayId: Int, rawText: String) {
        val escaped = rawText.replace(" ", "%s").replace("\"", "\\\"")
        sendFastInput("input -d $displayId text \"$escaped\"")
    }
}
