package com.lss.leetcode_streak_saver

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    companion object {
        private const val LC = "https://leetcode.com"
        private const val OK = "✅"; private const val WARN = "⚠️"; private const val BAD = "❌"; private const val WAIT = "⏳"
        private val GREEN = Color.parseColor("#2E7D32")
        private val AMBER = Color.parseColor("#E65100")
        private val RED = Color.parseColor("#C62828")
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs.get(this) }
    private val accent by lazy { MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.parseColor("#3F51B5")) }
    private val df = SimpleDateFormat("EEE, hh:mm a", Locale.getDefault())

    // live state
    private var busy = false
    private var busyLabel = ""
    private var fetching = false
    private var signedIn: Boolean? = null
    private var todayCount: Int? = null
    private var lastError: String? = null
    private var showFullLog = false

    // views
    private lateinit var userLine: TextView
    private lateinit var heroCard: MaterialCardView
    private lateinit var heroEmoji: TextView
    private lateinit var heroTitle: TextView
    private lateinit var heroLine1: TextView
    private lateinit var heroLine2: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var setupBox: LinearLayout
    private lateinit var logText: TextView
    private lateinit var logToggle: TextView
    private lateinit var footer: TextView

    // Background runs write to the log; when that happens, refresh the screen
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "log") { busy = false; fetchStatus() }
        render()
    }
    private val ticker = object : Runnable {
        override fun run() { render(); ui.postDelayed(this, 30_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notify.channels(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Scheduler.scheduleNext(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }

        // Header
        col.addView(text("Streak Saver", 28f, bold = true))
        userLine = text("", 14f, dim = true)
        col.addView(userLine, topMargin(2))

        // Status card
        heroEmoji = text("", 44f)
        heroTitle = text("", 22f, bold = true)
        heroLine1 = text("", 14f, dim = true)
        heroLine2 = text("", 14f, dim = true)
        progress = LinearProgressIndicator(this).apply { isIndeterminate = true; visibility = View.GONE }
        heroCard = card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heroEmoji)
            addView(heroTitle, topMargin(4))
            addView(heroLine1, topMargin(8))
            addView(heroLine2, topMargin(2))
            addView(progress, topMargin(12))
        })
        col.addView(heroCard, topMargin(20))

        // Main action
        val save = MaterialButton(this).apply {
            text = "Save streak now"
            textSize = 16f
            minHeight = dp(56)
            setOnClickListener { confirmSave() }
        }
        col.addView(save, topMargin(20))
        col.addView(text("Only submits if you haven't solved one today. Use it before sleeping or if your phone might die.",
            12f, dim = true).apply { gravity = Gravity.CENTER }, topMargin(6))

        // Secondary actions
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(outlined("Check now") { runAction(Mode.CHECK, "Checking LeetCode…") },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginEnd = dp(6) })
        row.addView(outlined("Test run") { runAction(Mode.DRY, "Test run (won't submit)…") },
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(6) })
        col.addView(row, topMargin(12))

        // Setup checklist
        col.addView(text("Setup", 18f, bold = true), topMargin(28))
        setupBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(card(setupBox), topMargin(8))

        // Activity log
        val logHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        logHeader.addView(text("Activity", 18f, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        logToggle = text("Show all", 14f, bold = true).apply {
            setTextColor(accent)
            setPadding(dp(12), dp(8), 0, dp(8))
            setOnClickListener { showFullLog = !showFullLog; render() }
        }
        logHeader.addView(logToggle)
        col.addView(logHeader, topMargin(24))
        logText = text("", 12f).apply { typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.15f) }
        col.addView(card(logText), topMargin(8))

        footer = text("", 12f, dim = true).apply { gravity = Gravity.CENTER }
        col.addView(footer, topMargin(16))

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(col) })
    }

    override fun onResume() {
        super.onResume()
        busy = false
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        ui.post(ticker)
        fetchStatus()
    }

    override fun onPause() {
        super.onPause()
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        ui.removeCallbacksAndMessages(null)
    }

    // ---------- actions ----------
    private fun runAction(mode: String, label: String) {
        busy = true
        busyLabel = label
        render()
        StreakService.start(this, mode)
        ui.postDelayed({ if (busy) { busy = false; render() } }, 120_000)
    }

    private fun confirmSave() {
        AlertDialog.Builder(this)
            .setTitle("Save today's streak?")
            .setMessage("If you haven't submitted anything today, this resubmits one of your old accepted solutions right now.")
            .setPositiveButton("Save it") { _, _ -> runAction(Mode.SUBMIT_NOW, "Saving your streak… (up to a minute)") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Quiet status check when the screen opens (no notification)
    private fun fetchStatus() {
        if (fetching) return
        val cm = CookieManager.getInstance()
        if (cm.getCookie(LC)?.contains("LEETCODE_SESSION=") != true) { signedIn = false; render(); return }
        fetching = true
        render()
        val ua = WebSettings.getDefaultUserAgent(this)
        val p = prefs
        Thread {
            val result = try { Result.success(LeetCode(WebViewJar(cm, p), ua).status()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                fetching = false
                result.onSuccess { s ->
                    signedIn = s.signedIn
                    todayCount = if (s.signedIn) s.today else null
                    lastError = null
                    if (s.signedIn) {
                        p.edit().putString("username", s.username).apply()
                        if (s.today > 0) p.edit().putLong("done_day", Day.startSec()).apply()
                    }
                }
                result.onFailure { lastError = it.message }
                render()
            }
        }.start()
    }

    // ---------- drawing ----------
    private fun render() {
        if (isFinishing || isDestroyed) return
        val now = System.currentTimeMillis()
        val left = Day.minutesLeft(now)
        val doneToday = prefs.getLong("done_day", -1) == Day.startSec(now) || (todayCount ?: 0) > 0
        val hasCookie = CookieManager.getInstance().getCookie(LC)?.contains("LEETCODE_SESSION=") == true
        val loggedIn = hasCookie && signedIn != false
        val user = prefs.getString("username", null)
        userLine.text = if (loggedIn && user != null) "Protecting @$user" else "Not connected to LeetCode"

        val resets = "Day resets in ${fmt(left)} (5:30 AM)"
        when {
            busy -> hero("⏳", busyLabel, "The result will show here and as a notification", "", AMBER)
            !loggedIn -> hero("🔒", "Logged out", "Tap here to log in to LeetCode", "Your streak isn't protected until you do", RED)
            doneToday -> hero("✅", "Safe for today",
                todayCount?.let { "$it submission(s) today" } ?: "Submission recorded today", resets, GREEN)
            left <= Config.AUTO_SUBMIT_MIN_LEFT -> hero("🚨", "Not saved yet!", "Auto-save should have run. Tap Save streak now", resets, RED)
            else -> hero("⏳", "Not submitted yet", "Auto-save at 4:00 AM if you don't solve one", resets, AMBER)
        }
        lastError?.let {
            if (!busy && loggedIn) { heroLine2.text = "Couldn't refresh: $it"; heroLine2.visibility = View.VISIBLE }
        }
        progress.visibility = if (busy || fetching) View.VISIBLE else View.GONE
        if (!loggedIn && !busy) heroCard.setOnClickListener { openLogin() } else heroCard.setOnClickListener(null)

        // Setup checklist
        setupBox.removeAllViews()
        val am = getSystemService(AlarmManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val nm = getSystemService(NotificationManager::class.java)
        val lastTick = prefs.getLong("last_tick", 0)
        setupRow(if (loggedIn) OK else BAD,
            if (loggedIn) "LeetCode login${user?.let { " (@$it)" } ?: ""}" else "Log in to LeetCode",
            if (loggedIn) "Re-login" else "Log in", always = true) { openLogin() }
        setupRow(if (nm.areNotificationsEnabled()) OK else BAD, "Notifications", "Allow") { openNotifSettings() }
        if (Build.VERSION.SDK_INT >= 31)
            setupRow(if (am.canScheduleExactAlarms()) OK else BAD, "Exact alarms (for 4:00 AM)", "Allow") {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        setupRow(if (pm.isIgnoringBatteryOptimizations(packageName)) OK else WARN, "Battery unrestricted", "Fix") { askBatteryExemption() }
        if (Build.VERSION.SDK_INT >= 30)
            setupRow(if (packageManager.isAutoRevokeWhitelisted) OK else WARN, "Don't pause if unused", "Fix") { openAutoRevoke() }
        setupRow(
            when {
                lastTick == 0L -> WAIT
                now - lastTick > Config.MISSED_RUN_HOURS * 3_600_000L -> BAD
                else -> OK
            },
            if (lastTick == 0L) "Background checks: waiting for the first one" else "Last background check: ${df.format(Date(lastTick))}",
            "Settings"
        ) { openAppSettings() }

        // Activity log
        val lines = (prefs.getString("log", "") ?: "").lines().filter { it.isNotBlank() }.reversed()
        logText.text = if (lines.isEmpty()) "Nothing yet." else (if (showFullLog) lines else lines.take(6)).joinToString("\n\n")
        logToggle.visibility = if (lines.size > 6) View.VISIBLE else View.GONE
        logToggle.text = if (showFullLog) "Show less" else "Show all"

        val next = prefs.getLong("next_alarm", 0)
        footer.text = if (next > 0) "Next background check: ${df.format(Date(next))}" else ""
    }

    private fun hero(emoji: String, title: String, l1: String, l2: String, color: Int) {
        heroEmoji.text = emoji
        heroTitle.text = title
        heroTitle.setTextColor(color)
        heroLine1.text = l1
        heroLine2.text = l2
        heroLine2.visibility = if (l2.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun setupRow(state: String, label: String, actionLabel: String, always: Boolean = false, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(text(state, 16f), LinearLayout.LayoutParams(dp(32), WRAP))
        row.addView(text(label, 15f), LinearLayout.LayoutParams(0, WRAP, 1f))
        if (always || state != OK) row.addView(text(actionLabel, 14f, bold = true).apply {
            setTextColor(accent)
            setPadding(dp(12), dp(8), 0, dp(8))
            setOnClickListener { action() }
        })
        setupBox.addView(row)
    }

    // ---------- small helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun topMargin(v: Int) = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(v) }

    private fun text(s: String, size: Float, bold: Boolean = false, dim: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (dim) alpha = 0.7f
    }

    private fun card(content: View) = MaterialCardView(this).apply {
        radius = dp(20).toFloat()
        cardElevation = 0f
        strokeWidth = dp(1)
        strokeColor = Color.parseColor("#33888888")
        setContentPadding(dp(18), dp(16), dp(18), dp(16))
        addView(content)
    }

    private fun outlined(label: String, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            setOnClickListener { onClick() }
        }

    private fun openLogin() = startActivity(Intent(this, LoginActivity::class.java))

    private fun openAppSettings() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))

    private fun openNotifSettings() = try {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    } catch (e: Exception) { openAppSettings() }

    private fun openAutoRevoke() = try {
        startActivity(Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, Uri.parse("package:$packageName")))
    } catch (e: Exception) { openAppSettings() }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() = try {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    } catch (e: Exception) {
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}
