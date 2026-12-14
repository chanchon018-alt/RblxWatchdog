package com.custom.rblxwatchdog

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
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

    private lateinit var btnStartAll: TextView
    private lateinit var btnAddTop: TextView
    private lateinit var btnNewSessionEmpty: TextView

    private lateinit var ivNavSessions: ImageView
    private lateinit var tvNavSessions: TextView
    private lateinit var ivNavSettings: ImageView
    private lateinit var tvNavSettings: TextView

    private lateinit var swAutoBoot: SwitchCompat
    private lateinit var tvConfigSummary: TextView
    private lateinit var tvRootSummary: TextView
    private lateinit var tvRootBadge: TextView

    private var currentTab = 0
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

        btnStartAll = findViewById(R.id.btnStartAll)
        btnAddTop = findViewById(R.id.btnAddTop)
        btnNewSessionEmpty = findViewById(R.id.btnNewSessionEmpty)

        ivNavSessions = findViewById(R.id.ivNavSessions)
        tvNavSessions = findViewById(R.id.tvNavSessions)
        ivNavSettings = findViewById(R.id.ivNavSettings)
        tvNavSettings = findViewById(R.id.tvNavSettings)

        swAutoBoot = findViewById(R.id.swAutoBoot)
        tvConfigSummary = findViewById(R.id.tvConfigSummary)
        tvRootSummary = findViewById(R.id.tvRootSummary)
        tvRootBadge = findViewById(R.id.tvRootBadge)
    }

    private fun applyDarkStyles() {
        val blue = Color.parseColor("#1D7BF2")
        val cardBg = Color.parseColor("#161619")
        val cardBorder = Color.parseColor("#26262B")

        findViewById<TextView>(R.id.ivEmptyBadge).background = roundedBg(blue, 18f)
        btnNewSessionEmpty.background = roundedBg(blue, 12f)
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

        btnStartAll.setOnClickListener {
            val prefs = getSharedPreferences(WatchdogService.PREFS_NAME, Context.MODE_PRIVATE)
            if (WatchdogService.isRunning) {
                prefs.edit().putBoolean("was_running", false).apply()
                stopService(Intent(this, WatchdogService::class.java))
            } else {
                requestNotifPermissionIfNeeded()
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

        findViewById<LinearLayout>(R.id.cardStatus).setOnClickListener {
            checkRootSilently(showToast = true)
        }
        findViewById<LinearLayout>(R.id.rowWatchdogConfig).setOnClickListener { showWatchdogConfigDialog() }
        findViewById<LinearLayout>(R.id.rowLiveLogs).setOnClickListener { showLogsDialog() }
        findViewById<LinearLayout>(R.id.rowDeviceInfo).setOnClickListener { showDeviceInfoDialog() }
    }

    private fun selectTab(index: Int) {
        currentTab = index
        tabSessions.visibility = if (index == 0) View.VISIBLE else View.GONE
        tabSettings.visibility = if (index == 1) View.VISIBLE else View.GONE

        val activeBlue = Color.parseColor("#1D7BF2")
        val inactiveGray = Color.parseColor("#71717A")

        ivNavSessions.setColorFilter(if (index == 0) activeBlue else inactiveGray)
        tvNavSessions.setTextColor(if (index == 0) Color.WHITE else inactiveGray)

        ivNavSettings.setColorFilter(if (index == 1) activeBlue else inactiveGray)
        tvNavSettings.setTextColor(if (index == 1) Color.WHITE else inactiveGray)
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

        renderSessionCards(sessions)
        refreshSettingsSummary()
    }

    private fun renderSessionCards(sessions: MutableList<SessionItem>) {
        llSessionList.removeAllViews()
        val cardBg = Color.parseColor("#161619")
        val cardBorder = Color.parseColor("#26262B")

        for (session in sessions) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(cardBg, 16f, cardBorder)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }

            // แถวบน: ชื่อ + สถานะ + สวิตช์เปิด/ปิด
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val titleCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvName = TextView(this).apply {
                text = session.name
                setTextColor(Color.WHITE)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            }

            val tvPkg = TextView(this).apply {
                text = session.packageName
                setTextColor(Color.parseColor("#8E8E93"))
                textSize = 12f
            }

            titleCol.addView(tvName)
            titleCol.addView(tvPkg)

            val swEnable = SwitchCompat(this).apply {
                isChecked = session.enabled
                setOnCheckedChangeListener { _, checked ->
                    val updated = WatchdogService.loadSessions(this@MainActivity).map {
                        if (it.id == session.id) it.copy(enabled = checked) else it
                    }
                    WatchdogService.saveSessions(this@MainActivity, updated)
                    refreshAll()
                }
            }

            topRow.addView(titleCol)
            topRow.addView(swEnable)
            card.addView(topRow)

            // รายละเอียดแมพ & สถานะ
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

            val targetDesc = when {
                session.privateLink.isNotBlank() -> "VIP Link"
                session.placeId.isNotBlank() -> "Place ID: ${session.placeId}"
                else -> "ยังไม่ได้ตั้งแมพ"
            }

            val infoRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            }

            val tvMeta = TextView(this).apply {
                text = "● $stateText  •  $targetDesc"
                setTextColor(Color.parseColor(stateColor))
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val btnEdit = TextView(this).apply {
                text = "Edit"
                setTextColor(Color.parseColor("#3B82F6"))
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener { showSessionEditorDialog(session) }
            }

            val btnDelete = TextView(this).apply {
                text = "Delete"
                setTextColor(Color.parseColor("#EF4444"))
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(10), dp(4), dp(4), dp(4))
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("ลบ Session นี้?")
                        .setMessage("ต้องการลบ \"${session.name}\" ออกจากรายการหรือไม่")
                        .setPositiveButton("ลบ") { _, _ ->
                            val remaining = WatchdogService.loadSessions(this@MainActivity)
                                .filterNot { it.id == session.id }
                            WatchdogService.saveSessions(this@MainActivity, remaining)
                            refreshAll()
                        }
                        .setNegativeButton("ยกเลิก", null)
                        .show()
                }
            }

            infoRow.addView(tvMeta)
            infoRow.addView(btnEdit)
            infoRow.addView(btnDelete)
            card.addView(infoRow)

            llSessionList.addView(card)
        }
    }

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

        val etName = addDialogInput(container, "ชื่อ Session", existing?.name ?: "Roblox 1")
        val etPkg = addDialogInput(container, "Package Name", existing?.packageName ?: "com.roblox.client")
        val etPlace = addDialogInput(
            container,
            "Place ID (แมพหลัก / สำรอง)",
            existing?.placeId ?: "2753915549",
            InputType.TYPE_CLASS_NUMBER
        )
        val etVip = addDialogInput(
            container,
            "Private / VIP Server Link (ไม่ใส่ได้)",
            existing?.privateLink ?: "",
            InputType.TYPE_TEXT_VARIATION_URI
        )
        val etCoords = addDialogInput(
            container,
            "พิกัดแตะกัน AFK (X,Y)",
            if (existing != null) "${existing.tapX},${existing.tapY}" else "500,500"
        )

        btnPickApp.setOnClickListener {
            showAppPickerDialog { pkg, label ->
                etPkg.setText(pkg)
                if (etName.text.isNullOrBlank() || etName.text.toString().startsWith("Roblox")) {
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
                val pkg = etPkg.text.toString().trim().ifEmpty { "com.roblox.client" }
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
                            tapY = ty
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

            // ดันแอพที่มีคำว่า roblox ขึ้นด้านบนสุด
            val sorted = pkgs.distinct().sortedWith(
                compareByDescending<String> { it.contains("roblox", ignoreCase = true) }
                    .thenBy { it }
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
                    Toast.makeText(this, "ไม่พบรายชื่อแอพ (กรุณาเช็กสิทธิ์ Root)", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val displayItems = labels.map { it.first }.toTypedArray()
                MaterialAlertDialogBuilder(this)
                    .setTitle("เลือกแอพเป้าหมาย")
                    .setItems(displayItems) { _, which ->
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

        val etCheck = addDialogInput(
            container,
            "เช็กสถานะทุก (วินาที)",
            prefs.getInt("check_interval", 20).toString(),
            InputType.TYPE_CLASS_NUMBER
        )
        val etAfk = addDialogInput(
            container,
            "แตะกัน AFK ทุก (วินาที, 0 = ปิด)",
            prefs.getInt("afk_interval", 600).toString(),
            InputType.TYPE_CLASS_NUMBER
        )
        val etRam = addDialogInput(
            container,
            "เกณฑ์เคลียร์ RAM ว่างต่ำกว่า (MB, 0 = ปิด)",
            prefs.getInt("min_ram_mb", 350).toString(),
            InputType.TYPE_CLASS_NUMBER
        )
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
            val memRaw = WatchdogService.runRootCommand("grep -iE 'MemTotal|MemAvailable' /proc/meminfo")
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
            val info = buildString {
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("CPU ABI: $abi")
                appendLine("Root: ${if (idOut.contains("uid=0")) "Granted (uid=0)" else "Not available"}")
                appendLine()
                appendLine("Memory:")
                append(memRaw.ifBlank { "Unavailable" })
            }
            runOnUiThread {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Device info")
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
