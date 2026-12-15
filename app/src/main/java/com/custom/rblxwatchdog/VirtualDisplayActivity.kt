package com.custom.rblxwatchdog

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot

class VirtualDisplayActivity : AppCompatActivity() {

    private lateinit var session: SessionItem
    private lateinit var rootFrame: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var tvStatusOverlay: TextView
    private lateinit var sideRail: LinearLayout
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

        val existingInst = VirtualDisplayManager.getInstance(session.id)
        requestedOrientation = if (existingInst != null && existingInst.width > existingInst.height) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        // ดักปุ่ม Back ของมือถือ/Redfinger ให้ส่งปุ่มย้อนกลับเข้าไปในเกมแทนการปิดหน้า
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::menuCard.isInitialized && menuCard.visibility == View.VISIBLE) {
                    hideSideMenu()
                    return
                }
                val dispId = VirtualDisplayManager.getDisplayId(session.id)
                if (dispId != null) {
                    thread { VirtualDisplayManager.injectKey(dispId, 4) }
                } else {
                    finish()
                }
            }
        })

        enterImmersiveFullscreen()
        buildUi()
        setupSurfaceAndTouch()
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

        // ใช้ SurfaceView เพื่อแก้ปัญหาจอดำตอนเข้าแมพ 3D ของ Roblox/Noka
        surfaceView = SurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        rootFrame.addView(surfaceView)

        // อัปเดตสัดส่วนและพิกัดสัมผัสทุกครั้งที่หน้าจอเปลี่ยนขนาด (เช่น หลังซ่อนแถบนำทางหรือหมุนจอ)
        rootFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val inst = VirtualDisplayManager.getInstance(session.id) ?: return@addOnLayoutChangeListener
            updateSurfaceAspectRatio(inst.width, inst.height)
        }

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

        // แถบปุ่มด่วนขอบซ้าย (⋮ เมนู / ◁ ย้อนกลับในเกม / ⌨ พิมพ์-วางข้อความ) เลื่อนขึ้นลงได้
        val railLp = FrameLayout.LayoutParams(
            dp(32),
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.TOP
        ).apply {
            topMargin = dp(200)
        }
        sideRail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC18181B"))
                cornerRadii = floatArrayOf(
                    0f, 0f,
                    dp(12).toFloat(), dp(12).toFloat(),
                    dp(12).toFloat(), dp(12).toFloat(),
                    0f, 0f
                )
                setStroke(dp(1), Color.parseColor("#3F3F46"))
            }
            setPadding(0, dp(4), 0, dp(4))
            layoutParams = railLp
        }

        val btnHandleMenu = makeRailButton("⋮", 19f)
        val btnRailBack = makeRailButton("◁", 15f)
        val btnRailKb = makeRailButton("⌨", 15f)

        attachDragOrClick(btnHandleMenu) { toggleSideMenu() }
        attachDragOrClick(btnRailBack) {
            val dispId = VirtualDisplayManager.getDisplayId(session.id) ?: return@attachDragOrClick
            thread { VirtualDisplayManager.injectKey(dispId, 4) }
        }
        attachDragOrClick(btnRailKb) {
            hideSideMenu()
            showInputToolsDialog()
        }

        sideRail.addView(btnHandleMenu)
        sideRail.addView(makeRailDivider())
        sideRail.addView(btnRailBack)
        sideRail.addView(makeRailDivider())
        sideRail.addView(btnRailKb)
        rootFrame.addView(sideRail)

        // การ์ดเมนูลอยด้านข้าง
        menuCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F218181B"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#2E2E34"))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            elevation = dp(8).toFloat()
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                dp(230),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            ).apply {
                marginStart = dp(38)
            }
        }

        menuCard.addView(makeMenuRow("⊞   Dashboard (กลับหน้าหลัก)", "#FFFFFF") {
            hideSideMenu()
            finish()
        })

        menuCard.addView(makeMenuRow("⟳   สลับแนวนอน / แนวตั้ง", "#FFFFFF") {
            hideSideMenu()
            rotateVirtualDisplay()
        })

        menuCard.addView(makeMenuRow("⚡   แก้จอดำ (รีเฟรชจอ)", "#38BDF8") {
            hideSideMenu()
            fixBlackScreen()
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

        menuCard.addView(makeMenuRow("↻   Restart", "#FFFFFF") {
            hideSideMenu()
            Toast.makeText(this, "กำลังเปิด ${session.name} ใหม่...", Toast.LENGTH_SHORT).show()
            launchSessionInsideVd(forceStopFirst = true)
        })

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

    private fun makeRailButton(symbol: String, textSp: Float): TextView {
        return TextView(this).apply {
            text = symbol
            setTextColor(Color.parseColor("#E4E4E7"))
            textSize = textSp
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(38)
            )
        }
    }

    private fun makeRailDivider(): View {
        return View(this).apply {
            setBackgroundColor(Color.parseColor("#2E2E34"))
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(1))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragOrClick(view: View, onClick: () -> Unit) {
        var railStartY = 0
        var touchStartY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            val lp = sideRail.layoutParams as FrameLayout.LayoutParams
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    railStartY = lp.topMargin
                    touchStartY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dy) > dp(8)) {
                        moved = true
                        val maxTop = (rootFrame.height - sideRail.height - dp(20)).coerceAtLeast(dp(30))
                        lp.topMargin = (railStartY + dy).coerceIn(dp(30), maxTop)
                        sideRail.layoutParams = lp
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick()
                    true
                }
                else -> false
            }
        }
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
    private fun setupSurfaceAndTouch() {
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val inst = VirtualDisplayManager.getOrCreate(this@VirtualDisplayActivity, session.id)
                if (inst == null) {
                    tvStatusOverlay.text = "ไม่สามารถสร้าง VirtualDisplay บนรอมนี้ได้"
                    return
                }
                holder.setFixedSize(inst.width, inst.height)
                VirtualDisplayManager.attachDirectSurface(session.id, holder.surface)
                updateSurfaceAspectRatio(inst.width, inst.height)

                if (autoLaunch && !launchedOnce) {
                    launchedOnce = true
                    launchSessionInsideVd(forceStopFirst = true)
                } else {
                    tvStatusOverlay.visibility = View.GONE
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                val inst = VirtualDisplayManager.getInstance(session.id) ?: return
                VirtualDisplayManager.attachDirectSurface(session.id, holder.surface)
                updateSurfaceAspectRatio(inst.width, inst.height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                VirtualDisplayManager.detachDirectSurface(session.id, holder.surface)
            }
        })

        var downX = 0f
        var downY = 0f
        var downTime = 0L
        val tapSlopPx = dp(12).toDouble()

        surfaceView.setOnTouchListener { v, event ->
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
                    val dur = (System.currentTimeMillis() - downTime).coerceIn(80L, 1200L)

                    thread {
                        if (dist < tapSlopPx) {
                            // ใช้พิกัดที่นิ้วกดลง (vx1, vy1) แทนจุดยกนิ้วเพื่อความแม่นยำ
                            VirtualDisplayManager.injectTap(inst.displayId, vx1, vy1)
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
                } else {
                    rootFrame.postDelayed({ tvStatusOverlay.visibility = View.GONE }, 2500L)
                }
            }
        }
    }

    private fun fixBlackScreen() {
        val inst = VirtualDisplayManager.getInstance(session.id) ?: return
        Toast.makeText(this, "กำลังรีเฟรชจอและปรับแนวนอนให้เกม...", Toast.LENGTH_SHORT).show()

        // ถ้าตอนนี้เป็นแนวตั้ง ให้สลับเป็นแนวนอนให้ตรงกับตอนเข้าแมพ Roblox
        if (inst.width < inst.height) {
            rotateVirtualDisplay()
        } else {
            surfaceView.holder.setFixedSize(inst.width, inst.height)
            VirtualDisplayManager.refreshDisplaySurface(session.id, surfaceView.holder.surface)
        }

        // เช็กเผื่อ Activity ของเกมเด้งหนีไปอยู่หน้าจอหลัก (Display 0) แล้วดึงกลับมา
        thread {
            val focus0 = WatchdogService.runRootCommand(
                "dumpsys window displays | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4"
            )
            if (focus0.contains(session.packageName) && !focus0.contains("displayId=${inst.displayId}")) {
                VirtualDisplayManager.launchOnVirtualDisplay(
                    this@VirtualDisplayActivity,
                    session,
                    forceStopFirst = false
                )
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

        surfaceView.holder.setFixedSize(newSize.first, newSize.second)
        VirtualDisplayManager.refreshDisplaySurface(session.id, surfaceView.holder.surface)
        rootFrame.postDelayed({ updateSurfaceAspectRatio(newSize.first, newSize.second) }, 180L)
        Toast.makeText(
            this,
            if (isLand) "แนวนอน (${newSize.first}x${newSize.second})" else "แนวตั้ง (${newSize.first}x${newSize.second})",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateSurfaceAspectRatio(vdW: Int, vdH: Int) {
        val cw = rootFrame.width
        val ch = rootFrame.height
        if (cw <= 0 || ch <= 0 || vdW <= 0 || vdH <= 0) return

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

        val curLp = surfaceView.layoutParams as? FrameLayout.LayoutParams
        if (curLp == null || curLp.width != targetW || curLp.height != targetH) {
            surfaceView.layoutParams = FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)
        }
    }

    private fun showInputToolsDialog() {
        val dispId = VirtualDisplayManager.getDisplayId(session.id) ?: return
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }

        val et = EditText(this).apply {
            hint = "พิมพ์ข้อความที่นี่ (แตะช่องกรอกในเกมก่อนแล้วค่อยกดส่ง)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#71717A"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        container.addView(et)

        // ปุ่มลัด Enter / ลบ / วางจากคลิปบอร์ด
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }

        row.addView(makeSmallToolBtn("วาง (รองรับไทย)", "#1D7BF2") {
            val txt = et.text.toString()
            if (txt.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("rw_input", txt))
            }
            thread {
                Thread.sleep(150L)
                VirtualDisplayManager.injectPaste(dispId)
            }
            Toast.makeText(this, "ส่งคำสั่งวาง (Paste) เข้าช่องกรอกแล้ว", Toast.LENGTH_SHORT).show()
        })

        row.addView(makeSmallToolBtn("⌫ ลบ", "#3F3F46") {
            thread { VirtualDisplayManager.injectKey(dispId, 67) }
        })

        row.addView(makeSmallToolBtn("↵ Enter", "#16A34A") {
            thread { VirtualDisplayManager.injectKey(dispId, 66) }
        })

        container.addView(row)

        MaterialAlertDialogBuilder(this)
            .setTitle("แป้นพิมพ์ช่วยพิมพ์ (VD #$dispId)")
            .setView(container)
            .setPositiveButton("ส่ง (อังกฤษ/เลข)") { _, _ ->
                val txt = et.text.toString()
                if (txt.isNotEmpty()) {
                    thread { VirtualDisplayManager.injectText(dispId, txt) }
                }
            }
            .setNegativeButton("ปิด", null)
            .show()
    }

    private fun makeSmallToolBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colorHex))
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showDiagnosticDialog() {
        val inst = VirtualDisplayManager.getInstance(session.id)
        Toast.makeText(this, "กำลังตรวจสอบสถานะ Display...", Toast.LENGTH_SHORT).show()
        thread {
            val dispDump = WatchdogService.runRootCommand(
                "dumpsys window displays | grep -E 'Display:|mCurrentFocus|mFocusedApp|mLastOrientation' | head -n 18"
            ).trim()
            val imePolicy = WatchdogService.runRootCommand(
                "wm get-display-ime-policy ${inst?.displayId ?: 0} 2>/dev/null"
            ).trim()
            val psOut = WatchdogService.runRootCommand("pidof ${session.packageName}").trim()
            val msg = buildString {
                appendLine("Session: ${session.name}")
                appendLine("Package: ${session.packageName}")
                appendLine("Target VD: #${inst?.displayId ?: -1} (${inst?.width}x${inst?.height})")
                appendLine("IME Policy: ${imePolicy.ifBlank { "default" }}")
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
