package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.kienhoang.dualsubreplay.MainActivity
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * The learning reminder is opt-in, inexact, non-networked and silent after a real practice.
 * It does not open or migrate the learning stores, and does not infer a check-in from an app open.
 */
internal object DailyPracticeReminder {
    private const val SETTINGS = "english_daily_practice_v1"
    private const val REQUEST = 8413
    private const val ALARM_ACTION = "com.kienhoang.dualsubreplay.DAILY_PRACTICE_REMINDER"
    private const val CHANNEL = "daily_practice_reminder"
    internal val earliest = LocalTime.of(8, 0)
    internal val latest = LocalTime.of(22, 0)

    private fun preferences(context: Context) = context.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
    fun enabled(context: Context): Boolean = preferences(context).getBoolean("reminder_enabled", false)
    fun time(context: Context): LocalTime {
        val minute = preferences(context).getInt("reminder_minute", 20 * 60).coerceIn(0, 1439)
        return LocalTime.of(minute / 60, minute % 60).takeIf(::allowedTime) ?: LocalTime.of(20, 0)
    }
    fun allowedTime(time: LocalTime): Boolean = time >= earliest && time <= latest

    fun nextTime(now: ZonedDateTime, time: LocalTime): ZonedDateTime {
        require(allowedTime(time))
        val sameDay = now.toLocalDate().atTime(time).atZone(now.zone)
        return if (sameDay.isAfter(now)) sameDay else now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
    }
    fun notificationsAllowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun availableChannel(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance !=
            NotificationManager.IMPORTANCE_NONE

    fun set(context: Context, enabled: Boolean, time: LocalTime): Boolean {
        require(allowedTime(time))
        if (enabled && (!notificationsAllowed(context) || !availableChannel(context))) return false
        preferences(context).edit().putBoolean("reminder_enabled", enabled)
            .putInt("reminder_minute", time.hour * 60 + time.minute).apply()
        if (enabled) {
            schedule(context)
        } else {
            context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context))
            context.getSystemService(NotificationManager::class.java).cancel(REQUEST)
        }
        return true
    }

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST, Intent(context, DailyPracticeReminderReceiver::class.java).setAction(ALARM_ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(context: Context) {
        if (!enabled(context)) return
        val next = nextTime(ZonedDateTime.now(), time(context))
        // No exact-alarm permission or always-running service. Android may delay this alarm.
        context.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), alarmIntent(context))
    }

    fun isAlarm(intent: Intent): Boolean = intent.action == ALARM_ACTION

    /** AtomicFile commits replace the base; read its last committed content without triggering store migration. */
    private fun listeningEvents(context: Context): List<JSONObject> {
        val base = File(context.filesDir, "offline-listening-state.json")
        val bak = File(base.path + ".bak")
        val source = when {
            bak.isFile -> bak
            base.isFile -> base
            File(base.path + ".new").exists() -> error("学习记录正在写入")
            else -> return emptyList()
        }
        val record = JSONObject(source.readText(Charsets.UTF_8))
        require(record.optInt("schema_version") == 1) { "学习记录版本不兼容" }
        val events = record.getJSONArray("events")
        return (0 until events.length()).map { events.getJSONObject(it) }
    }

    fun shouldNotify(context: Context, now: ZonedDateTime = ZonedDateTime.now()): Boolean {
        if (!enabled(context) || !notificationsAllowed(context) || !availableChannel(context) ||
            !allowedTime(now.toLocalTime())) return false
        val today = now.withZoneSameInstant(OverviewStats.learningZone).toLocalDate()
        if (preferences(context).getString("reminder_sent_date", null) == today.toString()) return false
        return try {
            val days = OverviewStats.daily(listeningEvents(context), today, 1)
                .withCore360CompletionEvidence(readCore360CompletionEvidence(context))
            val recording = DailyPronunciationActivity.read(context)
            DailyPracticeProgress.from(days, today, pronunciationIds = recording).todayPracticeCount == 0
        } catch (_: Exception) {
            // A broken or unreadable snapshot must not be treated as "no practice".
            false
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    fun sendIfNeeded(context: Context) {
        if (!shouldNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "每日英语练习", NotificationManager.IMPORTANCE_DEFAULT))
        if (!enabled(context) || !notificationsAllowed(context) || !availableChannel(context)) return
        val open = PendingIntent.getActivity(
            context, REQUEST, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("今天还没练英语")
            .setContentText("来练几个高频词，或读一句英语，完成真实打卡。")
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
        manager.notify(REQUEST, notification)
        preferences(context).edit().putString("reminder_sent_date", LocalDate.now(OverviewStats.learningZone).toString()).apply()
    }
}

class DailyPracticeReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!DailyPracticeReminder.enabled(context)) return
        val trigger = DailyPracticeReminder.isAlarm(intent)
        // Always restore the next alarm after reboot or clock change, even if today is already done.
        DailyPracticeReminder.schedule(context)
        if (!trigger) return
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try { DailyPracticeReminder.sendIfNeeded(app) }
            finally { pending.finish() }
        }.start()
    }
}
