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

data class VdInstance(
    val sessionId: String,
    val virtualDisplay: VirtualDisplay,
    val displayId: Int,
    var width: Int,
    var height: Int,
    val dpi: Int,
    var bgReader: ImageReader,
    var currentSurface: Surface? = null
)

object VirtualDisplayManager {

    private val instances = ConcurrentHashMap<String, VdInstance>()
    private val drainThread = HandlerThread("VdImageDrain").apply { start() }
    private val drainHandler = Handler(drainThread.looper)

    private var multiDisplaySettingsApplied = false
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
        width: Int = 540,
        height: Int = 960,
        dpi: Int = 200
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
            oldSurface?.release()
            true
        } catch (e: Exception) {
            WatchdogService.appendLog("Attach Surface Err: ${e.message}")
            false
        }
    }

    @Synchronized
    fun detachSurface(sessionId: String) {
        val inst = instances[sessionId] ?: return
        val oldSurface = inst.currentSurface
        try {
            inst.virtualDisplay.surface = inst.bgReader.surface
        } catch (_: Exception) {
        }
        inst.currentSurface = null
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

        if (!multiDisplaySettingsApplied) {
            WatchdogService.runRootCommand(
                "settings put global force_resizable_activities 1; settings put global enable_freeform_support 1"
            )
            multiDisplaySettingsApplied = true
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

        val baseCmd = if (targetUri.isNotBlank()) {
            val safeUri = targetUri.replace("\"", "\\\"")
            "am start --user ${session.userId} --display $dispId -f 0x10008000 -a android.intent.action.VIEW -p ${session.packageName} -d \"$safeUri\""
        } else {
            val resolved = WatchdogService.runRootCommand(
                "cmd package resolve-activity --brief --user ${session.userId} ${session.packageName} | tail -n 1"
            ).trim()
            if (resolved.contains("/")) {
                "am start --user ${session.userId} --display $dispId -f 0x10008000 -n $resolved"
            } else {
                "am start --user ${session.userId} --display $dispId -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${session.packageName}"
            }
        }

        val out1 = WatchdogService.runRootCommand("$baseCmd --windowingMode 1")
        if (out1.contains("Unknown option", ignoreCase = true) || out1.contains("Error", ignoreCase = true)) {
            val out2 = WatchdogService.runRootCommand(baseCmd)
            WatchdogService.appendLog("VD #$dispId launch: ${out2.lines().firstOrNull().orEmpty()}")
        } else {
            WatchdogService.appendLog("VD #$dispId เปิด ${session.name} สำเร็จ")
        }

        WatchdogService.sessionStartTimes.putIfAbsent(session.id, System.currentTimeMillis())
        WatchdogService.sessionStates[session.id] = "Running"
        return dispId
    }

    // Persistent Root Shell เพื่อให้กดสัมผัสใน VirtualDisplay ตอบสนองไวขึ้น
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

