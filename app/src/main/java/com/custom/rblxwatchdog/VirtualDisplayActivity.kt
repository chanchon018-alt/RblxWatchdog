package com.custom.rblxwatchdog

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread
import kotlin.math.hypot

class VirtualDisplayActivity : AppCompatActivity() {

    private lateinit var session: SessionItem
    private lateinit var tvHeaderTitle: TextView
    private lateinit var tvStatusOverlay: TextView
    private lateinit var previewContainer: FrameLayout
    private lateinit var textureView: TextureView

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

        buildUi()
        setupTextureAndTouch()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // แถบควบคุมด้านบน (Dashboard / Rotate / Text / Back / Rejoin / Diag)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#141417"))
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        topBar.addView(makeBarBtn("← Dashboard", "#27272A") { finish() })

        tvHeaderTitle = TextView(this).apply {
            text = session.name
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            setPadding(dp(8), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(tvHeaderTitle)

        topBar.addView(makeBarBtn("⟳", "#27272A") { rotateVirtualDisplay() })
        topBar.addView(makeBarBtn("⌨", "#27272A") { showSendTextDialog() })
        topBar.addView(makeBarBtn("◁", "#27272A") {
            val dispId = VirtualDisplayManager.getDisplayId(session.id) ?: return@makeBarBtn
            thread { VirtualDisplayManager.injectKey(dispId, 4) }
        })
        topBar.addView(makeBarBtn("↻", "#D97706") {
            Toast.makeText(this, "กำลังเปิดเข้า VirtualDisplay ใหม่...", Toast.LENGTH_SHORT).show()
            launchSessionInsideVd(forceStopFirst = true)
        })
        topBar.addView(makeBarBtn("?", "#1D7BF2") { showDiagnosticDialog() })

        root.addView(topBar)

        // พื้นที่แสดงหน้าจอเกมจาก VirtualDisplay
        previewContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        textureView = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        previewContainer.addView(textureView)

        tvStatusOverlay = TextView(this).apply {
            text = "กำลังเชื่อมต่อ VirtualDisplay..."
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        previewContainer.addView(tvStatusOverlay)

        root.addView(previewContainer)
        setContentView(root)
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
                tvHeaderTitle.text = "${session.name} (VD #${inst.displayId})"
                VirtualDisplayManager.attachSurface(session.id, surface)
                updateTextureAspectRatio(inst.width, inst.height)

                if (autoLaunch && !launchedOnce) {
                    launchedOnce = true
                    launchSessionInsideVd(forceStopFirst = true)
                } else {
                    tvStatusOverlay.visibility = android.view.View.GONE
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                VirtualDisplayManager.detachSurface(session.id)
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (tvStatusOverlay.visibility == android.view.View.VISIBLE) {
                    tvStatusOverlay.visibility = android.view.View.GONE
                }
            }
        }

        var downX = 0f
        var downY = 0f
        var downTime = 0L

        textureView.setOnTouchListener { v, event ->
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
        tvStatusOverlay.text = "กำลังเปิด ${session.packageName} ลงใน VirtualDisplay..."
        tvStatusOverlay.visibility = android.view.View.VISIBLE
        thread {
            val dispId = VirtualDisplayManager.launchOnVirtualDisplay(
                this@VirtualDisplayActivity,
                session,
                forceStopFirst = forceStopFirst
            )
            runOnUiThread {
                if (dispId >= 0) {
                    tvHeaderTitle.text = "${session.name} (VD #$dispId)"
                    tvStatusOverlay.text = "สั่งเปิดลง VD #$dispId แล้ว (รอภาพเกมขึ้น)\nหากจอดำเกิน 10 วิ แตะปุ่ม ? ด้านบนเพื่อเช็ก"
                } else {
                    tvStatusOverlay.text = "สร้าง VirtualDisplay ล้มเหลว"
                }
            }
        }
    }

    private fun rotateVirtualDisplay() {
        val newSize = VirtualDisplayManager.toggleOrientation(session.id) ?: return
        val st = textureView.surfaceTexture
        if (st != null) {
            VirtualDisplayManager.attachSurface(session.id, st)
        }
        updateTextureAspectRatio(newSize.first, newSize.second)
        Toast.makeText(this, "สลับขนาดเป็น ${newSize.first}x${newSize.second}", Toast.LENGTH_SHORT).show()
    }

    private fun updateTextureAspectRatio(vdW: Int, vdH: Int) {
        previewContainer.post {
            val cw = previewContainer.width
            val ch = previewContainer.height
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

    private fun showSendTextDialog() {
        val dispId = VirtualDisplayManager.getDisplayId(session.id) ?: return
        val et = EditText(this).apply {
            hint = "พิมพ์ข้อความที่จะส่งเข้าช่องกรอก (ภาษาอังกฤษ/ตัวเลข)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#71717A"))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("ส่งข้อความเข้า VD #$dispId")
            .setView(et)
            .setPositiveButton("ส่ง") { _, _ ->
                val txt = et.text.toString()
                if (txt.isNotEmpty()) {
                    thread { VirtualDisplayManager.injectText(dispId, txt) }
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showDiagnosticDialog() {
        val inst = VirtualDisplayManager.getInstance(session.id)
        Toast.makeText(this, "กำลังตรวจสอบสถานะ Display...", Toast.LENGTH_SHORT).show()
        thread {
            val dispDump = WatchdogService.runRootCommand(
                "dumpsys window displays | grep -E 'Display:|mCurrentFocus|mFocusedApp' | head -n 16"
            ).trim()
            val psOut = WatchdogService.runRootCommand("pidof ${session.packageName}").trim()
            val msg = buildString {
                appendLine("Session: ${session.name}")
                appendLine("Package: ${session.packageName}")
                appendLine("Target VD: #${inst?.displayId ?: -1} (${inst?.width}x${inst?.height})")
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

    private fun makeBarBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colorHex))
                cornerRadius = dp(7).toFloat()
            }
            setPadding(dp(9), dp(6), dp(9), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(5) }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
