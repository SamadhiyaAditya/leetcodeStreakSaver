package com.lss.leetcode_streak_saver

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.UserManager
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebSettings
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

// All times = minutes before the LeetCode day ends (00:00 UTC = 5:30 AM IST)
object Config {
    const val AUTO_SUBMIT_MIN_LEFT = 90                          // 4:00 AM IST
    val REMIND_MIN_LEFT = listOf(480, 240, 120)                  // 9:30 PM, 1:30 AM, 3:30 AM IST
    val HEALTH_MIN_LEFT = listOf(1260, 840)                      // 8:30 AM, 3:30 PM IST
    val BATTERY_WATCH_MIN_LEFT = (120..600 step 30).toList()     // every 30 min, 7:30 PM → 3:30 AM
    const val LOW_BATTERY_PCT = 15
    const val SESSION_WARN_DAYS = 3.0
    const val MISSED_RUN_HOURS = 9
}

object Mode {
    const val AUTO = "auto"; const val CHECK = "check"; const val DRY = "dry"; const val SUBMIT_NOW = "submit"
}

object Day {
    fun startSec(now: Long = System.currentTimeMillis()) = now / 1000 / 86400 * 86400
    fun minutesLeft(now: Long = System.currentTimeMillis()) = (startSec(now) + 86400 - now / 1000) / 60
    fun year(now: Long = System.currentTimeMillis()) = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).year
}

fun fmt(min: Long) = "${min / 60}h ${min % 60}m"

object Prefs {
    // Device-protected storage: readable even after a reboot, before you unlock the phone
    fun get(ctx: Context): SharedPreferences =
        ctx.createDeviceProtectedStorageContext().getSharedPreferences("lss", Context.MODE_PRIVATE)
}

fun log(ctx: Context, line: String) {
    val p = Prefs.get(ctx)
    val stamp = SimpleDateFormat("dd MMM hh:mm a", Locale.getDefault()).format(Date())
    val lines = (p.getString("log", "") ?: "").lines().filter { it.isNotBlank() }.takeLast(59) + "$stamp  $line"
    p.edit().putString("log", lines.joinToString("\n")).apply()
}

object Battery {
    fun pct(ctx: Context) = ctx.getSystemService(BatteryManager::class.java)
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    fun isLowAndDraining(ctx: Context): Boolean {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        return !bm.isCharging && bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 1..Config.LOW_BATTERY_PCT
    }
}

// ---------------- notifications ----------------
object Notify {
    const val WORKING_ID = 1
    private const val ALERTS = "alerts"
    private const val WORK = "work"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ALERTS, "Streak alerts", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(WORK, "Background checks", NotificationManager.IMPORTANCE_MIN))
    }

    fun working(ctx: Context): Notification {
        channels(ctx)
        return Notification.Builder(ctx, WORK)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Checking LeetCode…")
            .build()
    }

    fun alert(ctx: Context, title: String, text: String, openLogin: Boolean = false) {
        log(ctx, "$title: $text")
        channels(ctx)
        val target = Intent(ctx, if (openLogin) LoginActivity::class.java else MainActivity::class.java)
        val pi = PendingIntent.getActivity(ctx, if (openLogin) 2 else 1, target,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java)
            .notify((System.currentTimeMillis() % 1_000_000).toInt() + 100, n)
    }
}

// ---------------- scheduling ----------------
object Scheduler {
    const val ACTION_TICK = "lss.streaksaver.TICK"
    private const val DAY_MS = 86_400_000L

    fun scheduleNext(ctx: Context, soonMs: Long? = null) {
        val now = System.currentTimeMillis()
        val dayStart = Day.startSec(now) * 1000
        val events = (Config.HEALTH_MIN_LEFT + Config.REMIND_MIN_LEFT +
                Config.BATTERY_WATCH_MIN_LEFT + Config.AUTO_SUBMIT_MIN_LEFT).distinct()
        var (at, minLeft) = listOf(dayStart, dayStart + DAY_MS)
            .flatMap { start -> events.map { m -> (start + DAY_MS - m * 60_000L) to m } }
            .filter { it.first > now + 30_000 }
            .minBy { it.first }
        if (soonMs != null && now + soonMs < at) { at = now + soonMs; minLeft = -1 }

        val am = ctx.getSystemService(AlarmManager::class.java)
        val tick = PendingIntent.getBroadcast(ctx, 0,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_TICK).putExtra("minLeft", minLeft),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val exactOk = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        when {
            // 4:00 AM uses the alarm-clock mechanism: always pulls the phone out of deep sleep
            minLeft == Config.AUTO_SUBMIT_MIN_LEFT && exactOk -> {
                val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), tick)
            }
            exactOk -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tick)
            else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tick)
        }
        Prefs.get(ctx).edit().putLong("next_alarm", at).apply()
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Scheduler.ACTION_TICK) {
            // Boot (even before unlock), app update, or clock change: catch-up in 1 min, then normal schedule
            Scheduler.scheduleNext(ctx, soonMs = 60_000L)
            return
        }
        val p = Prefs.get(ctx)
        val now = System.currentTimeMillis()
        val last = p.getLong("last_tick", 0)
        if (last > 0 && now - last > Config.MISSED_RUN_HOURS * 3_600_000L)
            Notify.alert(ctx, "Streak Saver was paused",
                "No background check for ${(now - last) / 3_600_000}h (phone off, or Android stopped the app). Check battery/autostart settings.")
        p.edit().putLong("last_tick", now).apply()

        Scheduler.scheduleNext(ctx)                      // keep the chain alive first
        val minLeft = intent.getIntExtra("minLeft", -1)
        val fullCheck = minLeft == -1 || minLeft == Config.AUTO_SUBMIT_MIN_LEFT ||
                minLeft in Config.HEALTH_MIN_LEFT || minLeft in Config.REMIND_MIN_LEFT
        val notDoneToday = p.getLong("done_day", -1) != Day.startSec(now)
        if (fullCheck || (notDoneToday && Battery.isLowAndDraining(ctx))) StreakService.start(ctx, Mode.AUTO)
        // otherwise: a battery-watch tick with a healthy battery, nothing to do (no network used)
    }
}

// ---------------- background runner ----------------
class StreakService : Service() {
    companion object {
        private val running = AtomicBoolean(false)
        private const val FALLBACK_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        fun start(ctx: Context, mode: String) {
            try {
                ctx.startForegroundService(Intent(ctx, StreakService::class.java).putExtra("mode", mode))
            } catch (e: Exception) {
                Notify.alert(ctx, "Streak Saver couldn't run",
                    "Android blocked the background run (${e.javaClass.simpleName}). Open the app and tap Check now.")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = Notify.working(this)
        if (Build.VERSION.SDK_INT >= 29) startForeground(Notify.WORKING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(Notify.WORKING_ID, n)
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY

        val mode = intent?.getStringExtra("mode") ?: Mode.AUTO
        val p = Prefs.get(this)
        val unlocked = getSystemService(UserManager::class.java).isUserUnlocked
        val jar: Jar
        val ua: String
        if (unlocked) {
            jar = WebViewJar(CookieManager.getInstance(), p)
            ua = WebSettings.getDefaultUserAgent(this)
            p.edit().putString("ua", ua).apply()
        } else {
            jar = BackupJar(p)                           // rebooted, not unlocked yet: use saved session copy
            ua = p.getString("ua", null) ?: FALLBACK_UA
        }
        val wl = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lss:run").apply { acquire(5 * 60_000L) }

        Thread {
            try {
                if (!unlocked && jar.header().isBlank())
                    log(this, "Phone locked after reboot and no saved session yet. Waiting for unlock.")
                else
                    Runner(this, LeetCode(jar, ua)).run(mode)
            } catch (t: Throwable) {
                Notify.alert(this, "Streak Saver crashed", t.toString())
            } finally {
                if (wl.isHeld) wl.release()
                running.set(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
        return START_NOT_STICKY
    }
}

class Runner(private val ctx: Context, private val lc: LeetCode) {
    fun run(mode: String) {
        val p = Prefs.get(ctx)
        val now = System.currentTimeMillis()
        val dayKey = Day.startSec(now)
        val left = Day.minutesLeft(now)

        lc.sessionDaysLeft()?.let { d ->
            if (d < Config.SESSION_WARN_DAYS && now - p.getLong("last_warn", 0) > 12 * 3_600_000L) {
                Notify.alert(ctx, "LeetCode session expiring",
                    "Expires in %.1f days. Tap to log in again.".format(d), openLogin = true)
                p.edit().putLong("last_warn", now).apply()
            }
        }

        if (mode == Mode.AUTO && p.getLong("done_day", -1) == dayKey) {
            log(ctx, "Already submitted today, skipping"); return
        }

        try {
            val s = lc.status()
            val user = s.username
            if (!s.signedIn || user == null) {
                Notify.alert(ctx, "Logged out of LeetCode",
                    "Tap to log in again. Until then your streak isn't protected.", openLogin = true)
                return
            }
            p.edit().putString("username", user).apply()

            if (mode == Mode.DRY) {
                Notify.alert(ctx, "Test run OK", lc.autoSubmit(user, dryRun = true)); return
            }
            if (s.today > 0) {
                p.edit().putLong("done_day", dayKey).apply()
                if (mode == Mode.CHECK || mode == Mode.SUBMIT_NOW)
                    Notify.alert(ctx, "Streak safe ✅", "${s.today} submission(s) today, nothing to do. ${fmt(left)} left.")
                else log(ctx, "OK: ${s.today} submission(s) today")
                return
            }
            if (mode == Mode.SUBMIT_NOW) {
                val msg = lc.autoSubmit(user, dryRun = false)
                p.edit().putLong("done_day", dayKey).apply()
                Notify.alert(ctx, "Streak saved 🛟", msg); return
            }

            val lowBattery = left <= Config.BATTERY_WATCH_MIN_LEFT.max() && Battery.isLowAndDraining(ctx)
            when {
                mode == Mode.CHECK ->
                    Notify.alert(ctx, "No submission yet", "${fmt(left)} left today. Auto-submit at 4:00 AM if you don't.")
                left <= Config.AUTO_SUBMIT_MIN_LEFT || lowBattery -> {
                    val msg = lc.autoSubmit(user, dryRun = false)
                    p.edit().putLong("done_day", dayKey).apply()
                    val why = if (left > Config.AUTO_SUBMIT_MIN_LEFT)
                        " Battery was at ${Battery.pct(ctx)}%, so it saved early in case the phone dies." else ""
                    Notify.alert(ctx, "Streak saved 🛟", msg + why)
                }
                left <= Config.REMIND_MIN_LEFT.max() ->
                    Notify.alert(ctx, "No LeetCode submission today", "${fmt(left)} left (day ends 5:30 AM). Auto-submit at 4:00 AM.")
                else -> log(ctx, "Health check OK, no submission yet today")
            }
        } catch (e: Exception) {
            val retry = mode == Mode.AUTO && left <= Config.AUTO_SUBMIT_MIN_LEFT && left > 15
            if (retry) Scheduler.scheduleNext(ctx, soonMs = 10 * 60_000L)
            Notify.alert(ctx, if (e is Blocked) "Streak Saver BLOCKED" else "Streak Saver error",
                "${e.message}. " + if (retry) "Retrying in 10 min (${fmt(left)} left)." else "${fmt(left)} left. Submit manually if needed.")
        }
    }
}

// ---------------- cookie storage ----------------
interface Jar {
    fun header(): String
    fun store(setCookie: String)
    fun flush()
}

/** Normal mode: the login made in the app's browser. Also keeps a backup copy for locked-after-reboot runs. */
class WebViewJar(private val cm: CookieManager, private val p: SharedPreferences) : Jar {
    private val url = "https://leetcode.com"
    override fun header() = cm.getCookie(url) ?: ""
    override fun store(setCookie: String) { cm.setCookie(url, setCookie) }
    override fun flush() { cm.flush(); p.edit().putString("cookie_backup", header()).apply() }
}

/** Locked-after-reboot mode: the browser's storage isn't available yet, so use the saved copy. */
class BackupJar(private val p: SharedPreferences) : Jar {
    private val map = LinkedHashMap<String, String>().apply {
        (p.getString("cookie_backup", "") ?: "").split(";").map { it.trim() }.filter { "=" in it }
            .forEach { put(it.substringBefore("="), it.substringAfter("=")) }
    }
    override fun header() = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    override fun store(setCookie: String) {
        val nv = setCookie.substringBefore(";").trim()
        if ("=" in nv) map[nv.substringBefore("=")] = nv.substringAfter("=")
    }
    override fun flush() { p.edit().putString("cookie_backup", header()).apply() }
}

// ---------------- LeetCode client ----------------
class Blocked(msg: String) : IOException(msg)

class LeetCode(private val jar: Jar, private val ua: String) {
    private val base = "https://leetcode.com"

    data class Status(val signedIn: Boolean, val username: String?, val today: Int)

    private fun cookie(name: String) = jar.header().split(";").map { it.trim() }
        .firstOrNull { it.startsWith("$name=") }?.substringAfter("=")

    private fun request(path: String, body: String? = null, referer: String = "$base/"): String {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", ua)
        c.setRequestProperty("Cookie", jar.header())
        c.setRequestProperty("Referer", referer)
        c.setRequestProperty("Origin", base)
        c.setRequestProperty("x-csrftoken", cookie("csrftoken") ?: "")
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        c.headerFields.filterKeys { it != null && it.equals("Set-Cookie", true) }
            .values.flatten().forEach { jar.store(it) }   // keep refreshed cookies
        jar.flush()
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        if ((code == 403 || code == 429 || code == 503) &&
            (text.contains("cloudflare", true) || text.contains("just a moment", true)))
            throw Blocked("Cloudflare blocked the request (HTTP $code)")
        if (code >= 400) throw IOException("HTTP $code on $path: ${text.take(150)}")
        return text
    }

    private fun gql(query: String, vars: JSONObject = JSONObject()): JSONObject {
        val res = JSONObject(request("/graphql/", JSONObject().put("query", query).put("variables", vars).toString()))
        if (res.has("errors") && !res.isNull("errors")) throw IOException("GraphQL: ${res.get("errors").toString().take(300)}")
        return res.getJSONObject("data")
    }

    fun status(): Status {
        if (cookie("LEETCODE_SESSION") == null) return Status(false, null, 0)
        val us = gql("query { userStatus { isSignedIn username } }").getJSONObject("userStatus")
        if (!us.getBoolean("isSignedIn")) return Status(false, null, 0)
        val username = us.getString("username")
        val calStr = gql(
            "query(\$username:String!,\$year:Int){ matchedUser(username:\$username){ userCalendar(year:\$year){ submissionCalendar } } }",
            JSONObject().put("username", username).put("year", Day.year())
        ).getJSONObject("matchedUser").getJSONObject("userCalendar").optString("submissionCalendar", "{}")
        val cal = JSONObject(calStr.ifBlank { "{}" })
        val start = Day.startSec()
        var today = 0
        cal.keys().forEach { k -> if (k.toLong() >= start) today += cal.getInt(k) }
        return Status(true, username, today)
    }

    private fun submissionDetails(id: String): JSONObject {
        val q = "query(\$id:%s){ submissionDetails(submissionId:\$id){ code lang { name } question { questionId titleSlug } } }"
        var last: Exception? = null
        for ((type, value) in listOf<Pair<String, Any>>("Int!" to id.toLong(), "ID!" to id)) {
            try {
                return gql(q.format(type), JSONObject().put("id", value)).getJSONObject("submissionDetails")
            } catch (e: Blocked) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("submissionDetails failed")
    }

    fun autoSubmit(username: String, dryRun: Boolean): String {
        val subs = gql(
            "query(\$username:String!,\$limit:Int!){ recentAcSubmissionList(username:\$username, limit:\$limit){ id title titleSlug } }",
            JSONObject().put("username", username).put("limit", 20)
        ).getJSONArray("recentAcSubmissionList")
        if (subs.length() == 0) throw IOException("No accepted submissions to reuse")

        val errors = mutableListOf<String>()
        for (s in (0 until subs.length()).map { subs.getJSONObject(it) }.shuffled().take(3)) {
            val title = s.getString("title")
            try {
                val d = submissionDetails(s.getString("id"))
                val lang = d.getJSONObject("lang").getString("name")
                val q = d.getJSONObject("question")
                val slug = q.getString("titleSlug")
                if (dryRun) return "Would resubmit \"$title\" ($lang). Nothing was submitted."

                val page = "$base/problems/$slug/"
                runCatching { request("/problems/$slug/", referer = "$base/problemset/") }  // open the problem like a person
                Thread.sleep(Random.nextLong(5_000, 20_000))
                val body = JSONObject().put("lang", lang).put("question_id", q.getString("questionId"))
                    .put("typed_code", d.getString("code"))
                val sid = JSONObject(request("/problems/$slug/submit/", body.toString(), referer = page)).getLong("submission_id")

                repeat(30) {
                    Thread.sleep(2000)
                    val c = JSONObject(request("/submissions/detail/$sid/check/", referer = page))
                    if (c.optString("state") == "SUCCESS") return "Resubmitted \"$title\": ${c.optString("status_msg", "done")}"
                }
                return "Resubmitted \"$title\" (result still pending)"
            } catch (e: Blocked) {
                throw e
            } catch (e: Exception) {
                errors += "$title: ${e.message}"
            }
        }
        throw IOException(errors.joinToString(" | "))
    }

    /** Best effort: LEETCODE_SESSION is a JWT; try to read when it expires. */
    fun sessionDaysLeft(): Double? {
        return try {
            val tok = cookie("LEETCODE_SESSION")?.trim('"') ?: return null
            var part = tok.split(".")[1]
            part += "=".repeat((4 - part.length % 4) % 4)
            val p = JSONObject(String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_WRAP)))
            val raw = when {
                p.has("expired_time_") -> p.getDouble("expired_time_")
                p.has("refreshed_at") && p.has("_session_expiry") -> p.getDouble("refreshed_at") + p.getDouble("_session_expiry")
                else -> return null
            }
            val exp = if (raw > 1e11) raw / 1000 else raw
            (exp - System.currentTimeMillis() / 1000.0) / 86400
        } catch (e: Exception) {
            null
        }
    }
}
