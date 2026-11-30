package com.advnotes.app.timetable

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.MainActivity
import com.advnotes.app.R
import com.advnotes.app.i18n.tr
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * Timetable reminders: in the evening a notification lists tomorrow's exams and homework; in the
 * morning, today's. Runs hourly (WorkManager) and also keeps the home-screen widget fresh.
 */
class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        TimetableWidget.refresh(applicationContext)
        Reminders.check(applicationContext)
        return Result.success()
    }
}

object Reminders {
    private const val CHANNEL = "timetable"
    private const val WORK = "timetable-reminders"

    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<ReminderWorker>(1, TimeUnit.HOURS).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** "📝 Exam · Física: Kinematics (08:55)" */
    fun describe(d: Timetable.Data?, e: Timetable.Event): String {
        val (icon, name) = Timetable.typeInfo(e.type)
        val slot = d?.let { Timetable.eventSlot(it, e) }
        return "$icon ${tr(name)}" + (if (e.sub.isNotBlank()) " · ${e.sub}" else "") +
            (if (e.title.isNotBlank()) ": ${e.title}" else "") + (slot?.let { " (${it.startTime()})" } ?: "")
    }

    fun check(ctx: Context, now: LocalDateTime = LocalDateTime.now()) {
        if (!AdvNotesApp.instance.settings.state.value.examReminders || !canNotify(ctx)) return
        val prefs = ctx.getSharedPreferences("timetable_reminders", Context.MODE_PRIVATE)
        val d = Timetable.data(ctx)
        val events = Timetable.events(ctx).filter { !it.done }
        fun send(day: LocalDate, key: String, title: String, id: Int) {
            if (prefs.getBoolean(key, false)) return
            val list = events.filter { it.localDate == day }.sortedBy { e -> d?.let { Timetable.eventSlot(it, e)?.start } ?: 0 }
            if (list.isEmpty()) return
            prefs.edit().putBoolean(key, true).apply()
            notify(ctx, id, title, list.map { describe(d, it) })
        }
        val today = now.toLocalDate()
        if (now.hour >= 17) send(today.plusDays(1), "eve:${today.plusDays(1)}", tr("Tomorrow"), 1001)
        if (now.hour in 6..11) send(today, "morn:$today", tr("Today"), 1002)
    }

    private fun notify(ctx: Context, id: Int, title: String, lines: List<String>) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("Exams and homework"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.InboxStyle().also { s -> lines.forEach { s.addLine(it) } })
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(id, n) }
    }
}
