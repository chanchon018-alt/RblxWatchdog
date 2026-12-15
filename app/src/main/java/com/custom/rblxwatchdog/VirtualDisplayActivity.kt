package com.custom.rblxwatchdog

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot

class VirtualDisplayActivity : AppCompatActivity() {

    private lateinit var session: SessionItem
    private lateinit var rootFrame: FrameLayout
    private lateinit var textureView: TextureView
    private lateinit var tvStatusOverlay: TextView
    private lateinit var sideHandle: TextView
    private lateinit var menuCard: LinearLayout
    private lateinit var tvAutoClickRow: TextView

    private var autoLaunch = false
    private var launchedOnce = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sessionId = intent.getStringExtra("session_id")
        autoLaunch = intent.getBooleanExtra("auto_launch", false)
        val found = WatchdogService.loadSessions(this).firstOrNull { it.id == sessionId }
        if (found == null) {
            Toast.makeText(this, "ไม่พบข้อมูล Session", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        session = found

        // ล็อกแนวหน้าจอให้ตรงกับ VirtualDisplay (ไม่ให้หมุนตะแคงเอง)
        val existingInst = VirtualDisplayManager.getInstance(session.id)
        requestedOrientation = if (existingInst != null && existingInst.width > existingInst.height) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        enterImmersiveFullscreen()
        buildUi()
        setupTextureAndTouch()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveFullscreen()
    }

    @Suppress("DEPRECATION")
    private fun enterImmersiveFullscreen() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN
            )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        // หน้าจอเกมเต็มจอ
        textureView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        rootFrame.addView(textureView)

        // ข้อความสถานะตอนกำลังโหลด
        tvStatusOverlay = TextView(this).apply {
            text = "กำลังเปิด ${session.name}..."
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        rootFrame.addView(tvStatusOverlay)

        // ปุ่มแถบข้างซ้าย (⋮) เลื่อนขึ้นลงได้เหมือน Kumonai
        val handleLp = FrameLayout.LayoutParams(dp(28), dp(54), Gravity.START or Gravity.TOP).apply {
            topMargin = dp(260)
        }
        sideHandle = TextView(this).apply {
            text = "⋮"
            setTextColor(Color.parseColor("#E4E4E7"))
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC1A1A1E"))
                cornerRadii = floatArrayOf(
                    0f, 0f,
                    dp(12).toFloat(), dp(12).toFloat(),
                    dp(12).toFloat(), dp(12).toFloat(),
                    0f, 0f
                )
                setStroke(dp(1), Color.parseColor("#3F3F46"))
            }
            layoutParams = handleLp
        }

        var handleStartY = 0
        var touchStartY = 0f
        var handleMoved = false
        sideHandle.setOnTouchListener { v, event ->
            val lp = v.layoutParams as FrameLayout.LayoutParams
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    handleStartY = lp.topMargin
                    touchStartY = event.rawY
                    handleMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dy) > 10) {
                        handleMoved = true
                        val maxTop = (rootFrame.height - v.height - dp(20)).coerceAtLeast(dp(40))
                        lp.topMargin = (handleStartY + dy).coerceIn(dp(40), maxTop)
                        v.layoutParams = lp
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!handleMoved) toggleSideMenu()
                    true
                }
                else -> false
            }
        }
        rootFrame.addView(sideHandle)

        // การ์ดเมนูลอยด้านข้าง (สไตล์เดียวกับภาพตัวอย่าง)
        menuCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F018181B"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#2E2E34"))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            elevation = dp(8).toFloat()
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                dp(215),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            ).apply {
                marginStart = dp(34)
            }
        }

        menuCard.addView(makeMenuRow("⊞   Dashboard", "#FFFFFF") {
            hideSideMenu()
            finish()
        })

        menuCard.addView(makeMenuRow("⟳   Rotate screen", "#FFFFFF") {
            hideSideMenu()
            rotateVirtualDisplay()
        })

        tvAutoClickRow = makeMenuRow("◎   Auto clicker", "#FFFFFF") {
            val isOn = VirtualDisplayManager.toggleAutoClicker(session.id)
            updateAutoClickerLabel()
            Toast.makeText(
                this,
                if (isOn) "เปิด Auto clicker แล้ว" else "ปิด Auto clicker แล้ว",
                Toast.LENGTH_SHORT
            ).show()
            hideSideMenu()
        }
        menuCard.addView(tvAutoClickRow)

        menuCard.addView(makeMenuRow("⌨   Type / Back", "#FFFFFF") {
            hideSideMenu()
            showInputToolsDialog()
        })

        menuCard.addView(makeMenuRow("↻   Restart", "#FFFFFF") {
            hideSideMenu()
            Toast.makeText(this, "กำลังเปิด ${session.name} ใหม่...", Toast.LENGTH_SHORT).show()
            launchSessionInsideVd(forceStopFirst = true)
        })

        // เส้นคั่นก่อนปุ่ม Stop
        menuCard.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#2A2A30"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
                marginStart = dp(10)
                marginEnd = dp(10)
            }
        })

        menuCard.addView(makeMenuRow("■   Stop", "#EF4444") {
            hideSideMenu()
            thread {
                WatchdogService.stopSingleSession(this@VirtualDisplayActivity, session)
                runOnUiThread { finish() }
            }
        })

        menuCard.addView(makeMenuRow("?   Diagnostic", "#8E8E93") {
            hideSideMenu()
            showDiagnosticDialog()
        })

        rootFrame.addView(menuCard)
        updateAutoClickerLabel()
        setContentView(rootFrame)
    }

    private fun makeMenuRow(textLabel: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = textLabel
            setTextColor(Color.parseColor(colorHex))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
    }

    private fun toggleSideMenu() {
        updateAutoClickerLabel()
        menuCard.visibility = if (menuCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun hideSideMenu() {
        menuCard.visibility = View.GONE
    }

    private fun updateAutoClickerLabel() {
        val on = VirtualDisplayManager.isAutoClickerOn(session.id)
        tvAutoClickRow.text = if (on) "◎   Auto clicker (ON)" else "◎   Auto clicker"
        tvAutoClickRow.setTextColor(Color.parseColor(if (on) "#4ADE80" else "#FFFFFF"))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTextureAndTouch() {
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                val inst = VirtualDisplayManager.getOrCreate(this@VirtualDisplayActivity, session.id)
                if (inst == null) {
                    tvStatusOverlay.text = "ไม่สามารถสร้าง VirtualDisplay บนรอมนี้ได้"
                    return
                }
                VirtualDisplayManager.attachSurface(session.id, surface)
                updateTextureAspectRatio(inst.width, inst.height)

                if (autoLaunch && !launchedOnce) {
                    launchedOnce = true
                    launchSessionInsideVd(forceStopFirst = true)
                } else {
                    tvStatusOverlay.visibility = View.GONE
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                VirtualDisplayManager.detachSurface(session.id, surface)
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (tvStatusOverlay.visibility == View.VISIBLE) {
                    tvStatusOverlay.visibility = View.GONE
                }
            }
        }

        var downX = 0f
        var downY = 0f
        var downTime = 0L

        textureView.setOnTouchListener { v, event ->
            if (menuCard.visibility == View.VISIBLE) {
                hideSideMenu()
                return@setOnTouchListener true
            }

            val inst = VirtualDisplayManager.getInstance(session.id) ?: return@setOnTouchListener false
            if (v.width <= 0 || v.height <= 0) return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val upX = event.x
                    val upY = event.y
                    val vx1 = ((downX / v.width) * inst.width).toInt().coerceIn(0, inst.width - 1)
                    val vy1 = ((downY / v.height) * inst.height).toInt().coerceIn(0, inst.height - 1)
                    val vx2 = ((upX / v.width) * inst.width).toInt().coerceIn(0, inst.width - 1)
                    val vy2 = ((upY / v.height) * inst.height).toInt().coerceIn(0, inst.height - 1)
                    val dist = hypot((upX - downX).toDouble(), (upY - downY).toDouble())
                    val dur = (System.currentTimeMillis() - downTime).coerceIn(80L, 1000L)

                    thread {
                        if (dist < 25.0) {
                            VirtualDisplayManager.injectTap(inst.displayId, vx2, vy2)
                        } else {
                            VirtualDisplayManager.injectSwipe(inst.displayId, vx1, vy1, vx2, vy2, dur)
                        }
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun launchSessionInsideVd(forceStopFirst: Boolean) {
        tvStatusOverlay.text = "กำลังเปิด ${session.name} แบบเต็มจอ..."
        tvStatusOverlay.visibility = View.VISIBLE
        thread {
            val dispId = VirtualDisplayManager.launchOnVirtualDisplay(
                this@VirtualDisplayActivity,
                session,
                forceStopFirst = forceStopFirst
            )
            runOnUiThread {
                if (dispId < 0) {
                    tvStatusOverlay.text = "สร้าง VirtualDisplay ล้มเหลว"
                }
            }
        }
    }

    private fun rotateVirtualDisplay() {
        val newSize = VirtualDisplayManager.toggleOrientation(session.id) ?: return
        val isLand = newSize.first > newSize.second
        requestedOrientation = if (isLand) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        val st = textureView.surfaceTexture
        if (st != null) {
            VirtualDisplayManager.attachSurface(session.id, st)
        }
        rootFrame.postDelayed({ updateTextureAspectRatio(newSize.first, newSize.second) }, 150L)
        Toast.makeText(
            this,
            if (isLand) "สลับเป็นแนวนอน (${newSize.first}x${newSize.second})" else "สลับเป็นแนวตั้ง (${newSize.first}x${newSize.second})",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateTextureAspectRatio(vdW: Int, vdH: Int) {
        rootFrame.post {
            val cw = rootFrame.width
            val ch = rootFrame.height
            if (cw <= 0 || ch <= 0 || vdW <= 0 || vdH <= 0) return@post

            val containerRatio = cw.toFloat() / ch.toFloat()
            val vdRatio = vdW.toFloat() / vdH.toFloat()

            val targetW: Int
            val targetH: Int
            if (containerRatio > vdRatio) {
                targetH = ch
                targetW = (ch * vdRatio).toInt()
            } else {
                targetW = cw
                targetH = (cw / vdRatio).toInt()
            }

            textureView.layoutParams = FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)
            textureView.requestLayout()
        }
    }

    private fun showInputToolsDialog() {
        val dispId = VirtualDisplayManager.getDisplayId(session.id) ?: return
        val et = EditText(this).apply {
            hint = "พิมพ์ข้อความ (อังกฤษ/ตัวเลข) เพื่อส่งเข้าช่องกรอก"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#71717A"))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("พิมพ์ข้อความ / ปุ่ม Back (VD #$dispId)")
            .setView(et)
            .setPositiveButton("ส่งข้อความ") { _, _ ->
                val txt = et.text.toString()
                if (txt.isNotEmpty()) {
                    thread { VirtualDisplayManager.injectText(dispId, txt) }
                }
            }
            .setNeutralButton("กดปุ่ม Back") { _, _ ->
                thread { VirtualDisplayManager.injectKey(dispId, 4) }
            }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun showDiagnosticDialog() {
        val inst = VirtualDisplayManager.getInstance(session.id)
        Toast.makeText(this, "กำลังตรวจสอบสถานะ Display...", Toast.LENGTH_SHORT).show()
        thread {
            val dispDump = WatchdogService.runRootCommand(
                "dumpsys window displays | grep -E 'Display:|mCurrentFocus|mFocusedApp' | head -n 16"
            ).trim()
            val freeformVal = WatchdogService.runRootCommand("settings get global enable_freeform_support").trim()
            val psOut = WatchdogService.runRootCommand("pidof ${session.packageName}").trim()
            val msg = buildString {
                appendLine("Session: ${session.name}")
                appendLine("Package: ${session.packageName}")
                appendLine("Target VD: #${inst?.displayId ?: -1} (${inst?.width}x${inst?.height})")
                appendLine("Freeform Setting: $freeformVal")
                appendLine("Process PID: ${psOut.ifBlank { "ยังไม่รัน" }}")
                appendLine()
                appendLine("=== Window Displays ===")
                append(dispDump.ifBlank { "อ่านค่าไม่ได้" })
            }
            runOnUiThread {
                MaterialAlertDialogBuilder(this)
                    .setTitle("VirtualDisplay Diagnostic")
                    .setMessage(msg)
                    .setPositiveButton("ปิด", null)
                    .show()
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
