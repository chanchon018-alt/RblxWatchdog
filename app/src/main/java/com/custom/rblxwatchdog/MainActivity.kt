package com.custom.rblxwatchdog

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var tabSessions: LinearLayout
    private lateinit var tabSettings: ScrollView
    private lateinit var emptyState: LinearLayout
    private lateinit var scrollSessions: ScrollView
    private lateinit var llSessionList: LinearLayout
    private lateinit var headerButtons: LinearLayout

    private lateinit var tvRamBadge: TextView
    private lateinit var btnStartAll: TextView
    private lateinit var btnBatchTop: TextView
    private lateinit var btnAddTop: TextView
    private lateinit var btnBatchEmpty: TextView
    private lateinit var btnNewSessionEmpty: TextView

    private lateinit var ivNavSessions: ImageView
    private lateinit var tvNavSessions: TextView
    private lateinit var ivNavSettings: ImageView
    private lateinit var tvNavSettings: TextView

    private lateinit var swAutoBoot: SwitchCompat
    private lateinit var swFloatingOverlay: SwitchCompat
    private lateinit var tvConfigSummary: TextView
    private lateinit var tvRootSummary: TextView
    private lateinit var tvRootBadge: TextView

    private var rootCheckedOk: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        applyDarkStyles()
        setupListeners()
        selectTab(0)
        checkRootSilently()
    }

    override fun onResume() {
        super.onResume()
        WatchdogService.onUpdateListener = { runOnUiThread { refreshAll() } }
        refreshAll()
        refreshRamHeader()
    }

    override fun onPause() {
        super.onPause()
        WatchdogService.onUpdateListener = null
    }

    private fun bindViews() {
        tabSessions = findViewById(R.id.tabSessions)
        tabSettings = findViewById(R.id.tabSettings)
        emptyState = findViewById(R.id.emptyState)
        scrollSessions = findViewById(R.id.scrollSessions)
        llSessionList = findViewById(R.id.llSessionList)
        headerButtons = findViewById(R.id.headerButtons)

        tvRamBadge = findViewById(R.id.tvRamBadge)
        btnStartAll = findViewById(R.id.btnStartAll)
        btnBatchTop = findViewById(R.id.btnBatchTop)
        btnAddTop = findViewById(R.id.btnAddTop)
        btnBatchEmpty = findViewById(R.id.btnBatchEmpty)
        btnNewSessionEmpty = findViewById(R.id.btnNewSessionEmpty)

        ivNavSessions = findViewById(R.id.ivNavSessions)
        tvNavSessions = findViewById(R.id.tvNavSessions)
        ivNavSettings = findViewById(R.id.ivNavSettings)
        tvNavSettings = findViewById(R.id.tvNavSettings)

        swAutoBoot = findViewById(R.id.swAutoBoot)
        swFloatingOverlay = findViewById(R.id.swFloatingOverlay)
        tvConfigSummary = findViewById(R.id.tvConfigSummary)
        tvRootSummary = findViewById(R.id.tvRootSummary)
        tvRootBadge = findViewById(R.id.tvRootBadge)
    }

    private fun applyDarkStyles() {
        val blue = Color.parseColor("#1D7BF2")
        val indigo = Color.parseColor("#4F46E5")
        val cardBg = Color.parseColor("#161619")
        val cardBorder = Color.parseColor("#26262B")

        findViewById<TextView>(R.id.ivEmptyBadge).background = roundedBg(blue, 18f)
        btnBatchEmpty.background = roundedBg(blue, 12f)
        btnNewSessionEmpty.background = roundedBg(Color.parseColor("#27272A"), 12f, cardBorder)
        btnBatchTop.background = roundedBg(indigo, 10f)
        btnAddTop.background = roundedBg(blue, 10f)

        findViewById<TextView>(R.id.ivAvatarBadge).background = roundedBg(Color.parseColor("#27272A"), 23f, cardBorder)
        findViewById<LinearLayout>(R.id.cardStatus).background = roundedBg(cardBg, 16f, cardBorder)
        findViewById<LinearLayout>(R.id.cardSessionsSettings).background = roundedBg(cardBg, 16f, cardBorder)
        findViewById<LinearLayout>(R.id.cardAppSettings).background = roundedBg(cardBg, 16f, cardBorder)
        tvRootBadge.background = roundedBg(Color.parseColor("#172554"), 20f)
    }

    private fun setupListeners() {
        findViewById<LinearLayout>(R.id.llNavSessions).setOnClickListener { selectTab(0) }
        findViewById<LinearLayout>(R.id.llNavSettings).setOnClickListener { selectTab(1) }

        btnNewSessionEmpty.setOnClickListener { showSessionEditorDialog(null) }
        btnAddTop.setOnClickListener { showSessionEditorDialog(null) }
        btnBatchEmpty.setOnClickListener { showBatchCreateDialog() }
        btnBatchTop.setOnClickListener { showBatchCreateDialog() }

        btnStartAll.setOnClickListener {
            val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
            if (WatchdogService.isRunning) {
                prefs.edit().putBoolean("was_running", false).apply()
                stopService(Intent(this, WatchdogService::class.java))
            } else {
                requestNotifPermissionIfNeeded()
                if (prefs.getBoolean("floating_overlay", true) && !Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "กรุณาอนุญาต 'แสดงทับแอพอื่น' เพื่อใช้ปุ่มลอยสลับจอ", Toast.LENGTH_LONG).show()
                    requestOverlayPermission()
                }
                prefs.edit().putBoolean("was_running", true).apply()
                ContextCompat.startForegroundService(this, Intent(this, WatchdogService::class.java))
            }
            refreshAll()
        }

        val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        swAutoBoot.isChecked = prefs.getBoolean("auto_boot", false)
        swAutoBoot.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("auto_boot", isChecked).apply()
        }

        swFloatingOverlay.isChecked = prefs.getBoolean("floating_overlay", true)
        swFloatingOverlay.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("floating_overlay", isChecked).apply()
            if (isChecked && !Settings.canDrawOverlays(this)) {
                requestOverlayPermission()
            }
        }

        findViewById<LinearLayout>(R.id.cardStatus).setOnClickListener { checkRootSilently(showToast = true) }
        findViewById<LinearLayout>(R.id.rowWatchdogConfig).setOnClickListener { showWatchdogConfigDialog() }
        findViewById<LinearLayout>(R.id.rowLiveLogs).setOnClickListener { showLogsDialog() }
        findViewById<LinearLayout>(R.id.rowDeviceInfo).setOnClickListener { showDeviceInfoDialog() }
    }

    private fun selectTab(index: Int) {
        tabSessions.visibility = if (index == 0) View.VISIBLE else View.GONE
        tabSettings.visibility = if (index == 1) View.VISIBLE else View.GONE

        val activeBlue = Color.parseColor("#1D7BF2")
        val inactiveGray = Color.parseColor("#71717A")

        ivNavSessions.setColorFilter(if (index == 0) activeBlue else inactiveGray)
        tvNavSessions.setTextColor(if (index == 0) Color.WHITE else inactiveGray)

        ivNavSettings.setColorFilter(if (index == 1) activeBlue else inactiveGray)
        tvNavSettings.setTextColor(if (index == 1) Color.WHITE else inactiveGray)
    }

    private fun refreshRamHeader() {
        thread {
            val summary = WatchdogService.getRamUsageSummary()
            runOnUiThread { tvRamBadge.text = summary }
        }
    }

    private fun refreshAll() {
        val sessions = WatchdogService.loadSessions(this)
        val hasSessions = sessions.isNotEmpty()

        emptyState.visibility = if (hasSessions) View.GONE else View.VISIBLE
        scrollSessions.visibility = if (hasSessions) View.VISIBLE else View.GONE
        headerButtons.visibility = if (hasSessions) View.VISIBLE else View.GONE

        if (WatchdogService.isRunning) {
            btnStartAll.text = "Stop all"
            btnStartAll.background = roundedBg(Color.parseColor("#DC2626"), 10f)
        } else {
            btnStartAll.text = "Start all"
            btnStartAll.background = roundedBg(Color.parseColor("#16A34A"), 10f)
        }

        renderSessionGrid(sessions)
        refreshSettingsSummary()
    }

    private fun renderSessionGrid(sessions: MutableList<SessionItem>) {
        llSessionList.removeAllViews()
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cols = if (isLandscape) 3 else 2

        var idx = 0
        while (idx < sessions.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            for (c in 0 until cols) {
                if (idx < sessions.size) {
                    val card = createGridCard(sessions[idx], isLastInRow = (c == cols - 1))
                    row.addView(card)
                    idx++
                } else {
                    val spacer = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    }
                    row.addView(spacer)
                }
            }
            llSessionList.addView(row)
        }
    }

    private fun createGridCard(session: SessionItem, isLastInRow: Boolean): LinearLayout {
        val cardBg = Color.parseColor("#161619")
        val cardBorder = Color.parseColor("#26262B")

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cardBg, 14f, cardBorder)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (!isLastInRow) marginEnd = dp(10)
            }
        }

        // Top Row: Name + Switch
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvName = TextView(this).apply {
            text = session.name
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val swEnable = SwitchCompat(this).apply {
            isChecked = session.enabled
            scaleX = 0.85f
            scaleY = 0.85f
            setOnCheckedChangeListener { _, checked ->
                val updated = WatchdogService.loadSessions(this@MainActivity).map {
                    if (it.id == session.id) it.copy(enabled = checked) else it
                }
                WatchdogService.saveSessions(this@MainActivity, updated)
                refreshAll()
            }
        }
        topRow.addView(tvName)
        topRow.addView(swEnable)
        card.addView(topRow)

        // Package + User ID
        val userTag = if (session.userId > 0) " [U${session.userId}]" else ""
        val tvPkg = TextView(this).apply {
            text = "${session.packageName}$userTag"
            setTextColor(Color.parseColor("#8E8E93"))
            textSize = 11f
            maxLines = 1
        }
        card.addView(tvPkg)

        // Status Box (สไตล์พรีวิวการ์ด)
        val stateText = when {
            !session.enabled -> "Paused"
            !WatchdogService.isRunning -> "Stopped"
            else -> WatchdogService.sessionStates[session.id] ?: "Watching..."
        }
        val stateColor = when (stateText) {
            "Running" -> "#22C55E"
            "Rejoining..." -> "#F59E0B"
            else -> "#71717A"
        }
        val mapInfo = when {
            session.privateLink.isNotBlank() -> "VIP Link"
            session.placeId.isNotBlank() -> "Place: ${session.placeId}"
            else -> "ยังไม่ตั้งแมพ"
        }

        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor("#0D0D10"), 10f, Color.parseColor("#222226"))
            setPadding(dp(8), dp(14), dp(8), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
            setOnClickListener {
                Toast.makeText(this@MainActivity, "กำลังสลับไป ${session.name}...", Toast.LENGTH_SHORT).show()
                thread { WatchdogService.bringSessionToFront(session) }
            }
        }

        statusBox.addView(TextView(this).apply {
            text = "● $stateText"
            setTextColor(Color.parseColor(stateColor))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        statusBox.addView(TextView(this).apply {
            text = mapInfo
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) }
        })
        card.addView(statusBox)

        // Action Row: Open / Restart / Edit / Del
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        actionRow.addView(makeSmallBtn("Open", "#1D7BF2") {
            thread { WatchdogService.bringSessionToFront(session) }
        })
        actionRow.addView(makeSmallBtn("Rejoin", "#D97706") {
            Toast.makeText(this, "สั่งรีสตาร์ท ${session.name}", Toast.LENGTH_SHORT).show()
            thread { WatchdogService.forceRestartSingleSession(session) }
        })
        actionRow.addView(makeSmallBtn("Edit", "#3F3F46") {
            showSessionEditorDialog(session)
        })

        val btnDel = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#EF4444"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), dp(4), dp(2), dp(4))
            setOnClickListener {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("ลบ ${session.name}?")
                    .setPositiveButton("ลบ") { _, _ ->
                        val rem = WatchdogService.loadSessions(this@MainActivity)
                            .filterNot { it.id == session.id }
                        WatchdogService.saveSessions(this@MainActivity, rem)
                        refreshAll()
                    }
                    .setNegativeButton("ยกเลิก", null)
                    .show()
            }
        }
        actionRow.addView(btnDel)
        card.addView(actionRow)

        return card
    }

    private fun makeSmallBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor(colorHex), 7f)
            setPadding(dp(6), dp(5), dp(6), dp(5))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    // ==================== BATCH CREATE (เพิ่มรวดเดียว 5 จอ) ====================

    private fun showBatchCreateDialog() {
        val options = arrayOf(
            "1. สแกนตัว Noka / Roblox แยกแพ็กเกจทั้งหมดในเครื่อง (แนะนำ)",
            "2. ใช้ Noka ตัวเดียวสร้าง 5 จอ (ทดลอง Android Multi-User)",
            "3. สร้าง 5 การ์ดเรียงแพ็กเกจเอง (เช่น free.noka0 ถึง free.noka4)"
        )

        MaterialAlertDialogBuilder(this)
            .setTitle("เพิ่มหลายจอพร้อมกัน")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> autoScanClonedPackages()
                    1 -> showSingleAppMultiUserDialog()
                    2 -> showManualSequentialDialog()
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun autoScanClonedPackages() {
        Toast.makeText(this, "กำลังสแกนหา Noka / Roblox ในเครื่อง...", Toast.LENGTH_SHORT).show()
        thread {
            val out = WatchdogService.runRootCommand("pm list packages -3")
            val found = out.lines()
                .map { it.trim().removePrefix("package:") }
                .filter {
                    it.contains("noka", ignoreCase = true) ||
                        it.contains("roblox", ignoreCase = true) ||
                        it.contains("arceus", ignoreCase = true) ||
                        it.contains("codex", ignoreCase = true) ||
                        it.contains("delta", ignoreCase = true)
                }
                .distinct()
                .sorted()

            runOnUiThread {
                if (found.isEmpty()) {
                    Toast.makeText(this, "ไม่พบแพ็กเกจ Noka หรือ Roblox ในเครื่อง", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                promptPlaceIdAndAddPackages(found)
            }
        }
    }

    private fun promptPlaceIdAndAddPackages(pkgs: List<String>) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val etPlace = addDialogInput(container, "Place ID ที่จะใช้ร่วมกันทั้ง ${pkgs.size} จอ", "2753915549", InputType.TYPE_CLASS_NUMBER)
        val etVip = addDialogInput(container, "VIP / Private Link (ไม่ใส่ได้)", "", InputType.TYPE_TEXT_VARIATION_URI)

        MaterialAlertDialogBuilder(this)
            .setTitle("พบทั้งหมด ${pkgs.size} แพ็กเกจ")
            .setMessage(pkgs.joinToString("\n"))
            .setView(container)
            .setPositiveButton("สร้างทั้งหมด ${pkgs.size} จอ") { _, _ ->
                val list = WatchdogService.loadSessions(this)
                val placeId = etPlace.text.toString().trim()
                val vip = etVip.text.toString().trim()
                pkgs.forEachIndexed { i, pkg ->
                    if (list.none { it.packageName == pkg && it.userId == 0 }) {
                        list.add(
                            SessionItem(
                                name = "Noka ${i + 1}",
                                packageName = pkg,
                                placeId = placeId,
                                privateLink = vip,
                                userId = 0,
                                enabled = true
                            )
                        )
                    }
                }
                WatchdogService.saveSessions(this, list)
                refreshAll()
                Toast.makeText(this, "เพิ่มครบ ${pkgs.size} จอเรียบร้อย", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showSingleAppMultiUserDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val etPkg = addDialogInput(container, "Package Name ตัวหลักที่จะใช้แยกจอ", "free.noka0")
        val etCount = addDialogInput(container, "จำนวนจอ (เช่น 5)", "5", InputType.TYPE_CLASS_NUMBER)
        val etPlace = addDialogInput(container, "Place ID", "2753915549", InputType.TYPE_CLASS_NUMBER)

        MaterialAlertDialogBuilder(this)
            .setTitle("ทดลองใช้ 1 แอพแยกหลายจอ (Multi-User)")
            .setView(container)
            .setPositiveButton("เริ่มสร้าง Multi-User") { _, _ ->
                val pkg = etPkg.text.toString().trim().ifEmpty { "free.noka0" }
                val count = (etCount.text.toString().toIntOrNull() ?: 5).coerceIn(2, 10)
                val placeId = etPlace.text.toString().trim()

                Toast.makeText(this, "กำลังสั่ง Root สร้าง User ใหม่...", Toast.LENGTH_SHORT).show()
                thread {
                    val (userIds, report) = WatchdogService.setupMultiUsersForPackage(pkg, count)
                    runOnUiThread {
                        val list = WatchdogService.loadSessions(this)
                        userIds.forEachIndexed { idx, uid ->
                            if (list.none { it.packageName == pkg && it.userId == uid }) {
                                list.add(
                                    SessionItem(
                                        name = "Noka #${idx + 1}",
                                        packageName = pkg,
                                        placeId = placeId,
                                        privateLink = "",
                                        userId = uid,
                                        enabled = true
                                    )
                                )
                            }
                        }
                        WatchdogService.saveSessions(this, list)
                        refreshAll()

                        val title = if (userIds.size >= count) {
                            "สร้างสำเร็จครบ ${userIds.size} จอ!"
                        } else {
                            "รอมสร้างได้แค่ ${userIds.size} จอ (Redfinger ล็อก Multi-User)"
                        }
                        MaterialAlertDialogBuilder(this)
                            .setTitle(title)
                            .setMessage("$report\n\nหากรอมล็อก Multi-User แนะนำให้ลงไฟล์ Noka ตัวโคลนแยกแพ็กเกจ (noka0–noka4) แล้วใช้โหมดสแกนแทนครับ")
                            .setPositiveButton("รับทราบ", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showManualSequentialDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val etPrefix = addDialogInput(container, "ชื่อนำหน้า Package (ระบบจะต่อเลข 0,1,2...)", "free.noka")
        val etCount = addDialogInput(container, "จำนวนจอที่ต้องการสร้าง", "5", InputType.TYPE_CLASS_NUMBER)
        val etPlace = addDialogInput(container, "Place ID", "2753915549", InputType.TYPE_CLASS_NUMBER)

        MaterialAlertDialogBuilder(this)
            .setTitle("สร้างการ์ดเรียงแพ็กเกจ")
            .setView(container)
            .setPositiveButton("สร้างเลย") { _, _ ->
                val prefix = etPrefix.text.toString().trim().ifEmpty { "free.noka" }
                val count = (etCount.text.toString().toIntOrNull() ?: 5).coerceIn(1, 15)
                val placeId = etPlace.text.toString().trim()
                val list = WatchdogService.loadSessions(this)
                for (i in 0 until count) {
                    val pkg = "$prefix$i"
                    if (list.none { it.packageName == pkg && it.userId == 0 }) {
                        list.add(
                            SessionItem(
                                name = "Noka ${i + 1}",
                                packageName = pkg,
                                placeId = placeId,
                                privateLink = "",
                                userId = 0,
                                enabled = true
                            )
                        )
                    }
                }
                WatchdogService.saveSessions(this, list)
                refreshAll()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    // ==================== SINGLE SESSION EDITOR ====================

    private fun showSessionEditorDialog(existing: SessionItem?) {
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        scroll.addView(container)

        val btnPickApp = TextView(this).apply {
            text = "เลือกแอพจากในเครื่อง (Pick installed app)"
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor("#1D7BF2"), 10f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        container.addView(btnPickApp)

        val etName = addDialogInput(container, "ชื่อ Session", existing?.name ?: "Noka 1")
        val etPkg = addDialogInput(container, "Package Name", existing?.packageName ?: "free.noka0")
        val etUserId = addDialogInput(container, "Android User ID (ปกติใส่ 0)", (existing?.userId ?: 0).toString(), InputType.TYPE_CLASS_NUMBER)
        val etPlace = addDialogInput(container, "Place ID (แมพหลัก / สำรอง)", existing?.placeId ?: "2753915549", InputType.TYPE_CLASS_NUMBER)
        val etVip = addDialogInput(container, "Private / VIP Server Link (ไม่ใส่ได้)", existing?.privateLink ?: "", InputType.TYPE_TEXT_VARIATION_URI)
        val etCoords = addDialogInput(container, "พิกัดแตะกัน AFK (X,Y)", if (existing != null) "${existing.tapX},${existing.tapY}" else "500,500")

        btnPickApp.setOnClickListener {
            showAppPickerDialog { pkg, label ->
                etPkg.setText(pkg)
                if (etName.text.isNullOrBlank() || etName.text.toString().startsWith("Noka")) {
                    etName.setText(label)
                }
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "New session" else "Edit session")
            .setView(scroll)
            .setPositiveButton("บันทึก") { _, _ ->
                val coords = etCoords.text.toString().split(",")
                val tx = coords.getOrNull(0)?.trim()?.toIntOrNull() ?: 500
                val ty = coords.getOrNull(1)?.trim()?.toIntOrNull() ?: 500
                val pkg = etPkg.text.toString().trim().ifEmpty { "free.noka0" }
                val uid = etUserId.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0
                val name = etName.text.toString().trim().ifEmpty { pkg }

                val list = WatchdogService.loadSessions(this)
                if (existing == null) {
                    list.add(
                        SessionItem(
                            name = name,
                            packageName = pkg,
                            placeId = etPlace.text.toString().trim(),
                            privateLink = etVip.text.toString().trim(),
                            tapX = tx,
                            tapY = ty,
                            userId = uid,
                            enabled = true
                        )
                    )
                } else {
                    val idx = list.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) {
                        list[idx] = existing.copy(
                            name = name,
                            packageName = pkg,
                            placeId = etPlace.text.toString().trim(),
                            privateLink = etVip.text.toString().trim(),
                            tapX = tx,
                            tapY = ty,
                            userId = uid
                        )
                    }
                }
                WatchdogService.saveSessions(this, list)
                refreshAll()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showAppPickerDialog(onPicked: (pkg: String, label: String) -> Unit) {
        Toast.makeText(this, "กำลังโหลดรายชื่อแอพ...", Toast.LENGTH_SHORT).show()
        thread {
            val rootOut = WatchdogService.runRootCommand("pm list packages -3")
            val pkgs = rootOut.lines()
                .map { it.trim() }
                .filter { it.startsWith("package:") }
                .map { it.removePrefix("package:") }
                .toMutableList()

            if (pkgs.isEmpty()) {
                try {
                    packageManager.getInstalledApplications(0).forEach { pkgs.add(it.packageName) }
                } catch (_: Exception) {
                }
            }

            val sorted = pkgs.distinct().sortedWith(
                compareByDescending<String> {
                    it.contains("noka", ignoreCase = true) || it.contains("roblox", ignoreCase = true)
                }.thenBy { it }
            )

            val labels = sorted.map { pkg ->
                val appLabel = try {
                    val info = packageManager.getApplicationInfo(pkg, 0)
                    packageManager.getApplicationLabel(info).toString()
                } catch (_: Exception) {
                    pkg.substringAfterLast('.')
                }
                "$appLabel\n$pkg" to appLabel
            }

            runOnUiThread {
                if (sorted.isEmpty()) {
                    Toast.makeText(this, "ไม่พบรายชื่อแอพ", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle("เลือกแอพเป้าหมาย")
                    .setItems(labels.map { it.first }.toTypedArray()) { _, which ->
                        onPicked(sorted[which], labels[which].second)
                    }
                    .setNegativeButton("ปิด", null)
                    .show()
            }
        }
    }

    private fun showWatchdogConfigDialog() {
        val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }

        val etCheck = addDialogInput(container, "เช็กสถานะทุก (วินาที)", prefs.getInt("check_interval", 20).toString(), InputType.TYPE_CLASS_NUMBER)
        val etAfk = addDialogInput(container, "แตะกัน AFK ทุก (วินาที, 0 = ปิด)", prefs.getInt("afk_interval", 600).toString(), InputType.TYPE_CLASS_NUMBER)
        val etRam = addDialogInput(container, "เกณฑ์เคลียร์ RAM ว่างต่ำกว่า (MB, 0 = ปิด)", prefs.getInt("min_ram_mb", 350).toString(), InputType.TYPE_CLASS_NUMBER)
        val swFallback = SwitchCompat(this).apply {
            text = "สลับเข้า Public Place ID หาก VIP ล้มเหลว 3 ครั้ง"
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("public_fallback", true)
            setPadding(0, dp(8), 0, dp(8))
        }
        container.addView(swFallback)

        MaterialAlertDialogBuilder(this)
            .setTitle("Watchdog & RAM limits")
            .setView(container)
            .setPositiveButton("บันทึก") { _, _ ->
                prefs.edit()
                    .putInt("check_interval", etCheck.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 20)
                    .putInt("afk_interval", etAfk.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 600)
                    .putInt("min_ram_mb", etRam.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 350)
                    .putBoolean("public_fallback", swFallback.isChecked)
                    .apply()
                refreshSettingsSummary()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun showLogsDialog() {
        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            text = WatchdogService.getLogsText()
            setTextColor(Color.parseColor("#4ADE80"))
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        scroll.addView(tv)

        MaterialAlertDialogBuilder(this)
            .setTitle("Live logs")
            .setView(scroll)
            .setNeutralButton("ล้าง Log") { _, _ -> WatchdogService.clearLogs() }
            .setPositiveButton("ปิด", null)
            .show()
    }

    private fun showDeviceInfoDialog() {
        thread {
            val idOut = WatchdogService.runRootCommand("id").trim()
            val maxUsers = WatchdogService.runRootCommand("pm get-max-users").trim()
            val usersList = WatchdogService.runRootCommand("pm list users").trim()
            val memRaw = WatchdogService.runRootCommand("grep -iE 'MemTotal|MemAvailable' /proc/meminfo").trim()
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
            val info = buildString {
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("CPU ABI: $abi")
                appendLine("Root: ${if (idOut.contains("uid=0")) "Granted (uid=0)" else "Not available"}")
                appendLine("Overlay Permission: ${if (Settings.canDrawOverlays(this@MainActivity)) "Granted" else "Not granted"}")
                appendLine()
                appendLine("Multi-User Check:")
                appendLine(maxUsers.ifBlank { "Unavailable" })
                appendLine(usersList.ifBlank { "" })
                appendLine()
                appendLine("Memory:")
                append(memRaw.ifBlank { "Unavailable" })
            }
            runOnUiThread {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Device info & Multi-User")
                    .setMessage(info)
                    .setPositiveButton("ปิด", null)
                    .show()
            }
        }
    }

    private fun checkRootSilently(showToast: Boolean = false) {
        thread {
            val res = WatchdogService.runRootCommand("id").trim()
            val ok = res.contains("uid=0")
            rootCheckedOk = ok
            runOnUiThread {
                refreshSettingsSummary()
                if (showToast) {
                    Toast.makeText(
                        this,
                        if (ok) "Root พร้อมใช้งาน (uid=0)" else "ไม่พบสิทธิ์ Root",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun refreshSettingsSummary() {
        val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
        val c = prefs.getInt("check_interval", 20)
        val a = prefs.getInt("afk_interval", 600)
        val r = prefs.getInt("min_ram_mb", 350)
        tvConfigSummary.text = "เช็กทุก $c วิ • กัน AFK $a วิ • RAM $r MB"

        when (rootCheckedOk) {
            true -> {
                tvRootSummary.text = if (WatchdogService.isRunning) "Service: Running • Root OK" else "Service: Stopped • Root OK"
                tvRootBadge.text = "Root OK"
                tvRootBadge.setTextColor(Color.parseColor("#4ADE80"))
                tvRootBadge.background = roundedBg(Color.parseColor("#14532D"), 20f)
            }
            false -> {
                tvRootSummary.text = "ไม่พบสิทธิ์ Root (แตะเพื่อเช็กใหม่)"
                tvRootBadge.text = "No Root"
                tvRootBadge.setTextColor(Color.parseColor("#F87171"))
                tvRootBadge.background = roundedBg(Color.parseColor("#450A0A"), 20f)
            }
            null -> {
                tvRootSummary.text = "กำลังตรวจสอบสิทธิ์ Root..."
                tvRootBadge.text = "Check"
            }
        }
    }

    private fun addDialogInput(
        parent: LinearLayout,
        label: String,
        initialValue: String,
        inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 12f
        }
        val et = EditText(this).apply {
            setText(initialValue)
            setTextColor(Color.WHITE)
            inputType = inputTypeFlags
            background = roundedBg(Color.parseColor("#27272A"), 8f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(10)
            }
        }
        parent.addView(tv)
        parent.addView(et)
        return et
    }

    private fun roundedBg(fillColor: Int, radiusDp: Float, strokeColor: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun requestOverlayPermission() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
        }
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
