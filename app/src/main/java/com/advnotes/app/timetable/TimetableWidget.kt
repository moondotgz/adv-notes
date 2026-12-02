package com.advnotes.app.timetable

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.advnotes.app.MainActivity
import com.advnotes.app.R
import com.advnotes.app.i18n.tr
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Home-screen widget: the current (or next) lesson with a live countdown to the bell, when you're
 * free today and the next exam. It redraws at each lesson boundary (an inexact alarm), hourly from
 * [ReminderWorker], and whenever the timetable changes.
 */
class TimetableWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = refresh(ctx)
    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_TICK || intent.action == Intent.ACTION_TIME_CHANGED || intent.action == "android.intent.action.TIME_SET" || intent.action == Intent.ACTION_TIMEZONE_CHANGED) refresh(ctx)
    }

    companion object {
        private const val ACTION_TICK = "com.advnotes.app.TIMETABLE_TICK"

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, TimetableWidget::class.java))
            if (ids.isEmpty()) return
            val now = LocalDateTime.now()
            val (views, nextChange) = build(ctx, now)
            mgr.updateAppWidget(ids, views)
            val dayOn = Timetable.data(ctx)?.let { Timetable.now(it, now).freeAt } != null
            scheduleTick(ctx, nextChange, dayOn)
        }

        /**
         * Redraws at the next bell. The countdown is a Chronometer that would run past zero, so this has to be on
         * time: an exact alarm when Android allows it (USE_EXACT_ALARM / SCHEDULE_EXACT_ALARM), else a short window.
         * A second, relaxed alarm keeps "free in …" current while the school day is on.
         */
        private fun scheduleTick(ctx: Context, at: LocalDateTime, minuteRefresh: Boolean) {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            fun pi(code: Int) = PendingIntent.getBroadcast(ctx, code, Intent(ctx, TimetableWidget::class.java).setAction(ACTION_TICK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            runCatching {
                if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi(0))
                else am.setWindow(AlarmManager.RTC_WAKEUP, ms, 30_000, pi(0))
            }.onFailure { am.setWindow(AlarmManager.RTC, ms, 60_000, pi(0)) }
            if (minuteRefresh) am.setWindow(AlarmManager.RTC, System.currentTimeMillis() + 15 * 60_000L, 5 * 60_000L, pi(1))
            else am.cancel(pi(1))
        }

        private fun hm(d: Duration): String {
            val m = d.toMinutes().coerceAtLeast(0)
            return if (m >= 60) tr("{0} h {1} min", m / 60, m % 60) else tr("{0} min", m)
        }

        /** The widget's content at [at] and when it next needs redrawing. */
        fun build(ctx: Context, at: LocalDateTime): Pair<RemoteViews, LocalDateTime> {
            val v = RemoteViews(ctx.packageName, R.layout.widget_timetable)
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.w_root, open)
            val midnight = at.toLocalDate().plusDays(1).atStartOfDay().plusMinutes(1)
            val d = Timetable.data(ctx)
            if (d == null) {
                v.setTextViewText(R.id.w_label, tr("TIMETABLE"))
                v.setTextViewText(R.id.w_subject, tr("No timetable yet"))
                v.setTextViewText(R.id.w_info, tr("Add the Timetable tool from the store and fill in your week."))
                listOf(R.id.w_count, R.id.w_countLabel, R.id.w_free, R.id.w_exam).forEach { v.setViewVisibility(it, View.GONE) }
                return v to midnight
            }
            val n = Timetable.now(d, at)
            val today = at.toLocalDate()
            fun info(s: Timetable.Slot) = listOfNotNull(
                if (s.substitution) "↺ " + tr("substitution") else null,
                tr("Lesson {0}", s.number) + " · " + s.startTime() + "–" + s.endTime(),
                s.lesson.room.takeIf { it.isNotBlank() }?.let { tr("room {0}", it) },
                s.lesson.teacher.takeIf { s.substitution && it.isNotBlank() },
                s.lesson.note.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            fun countdown(to: LocalDateTime, label: String) {
                val left = Duration.between(at, to).toMillis()
                v.setViewVisibility(R.id.w_count, View.VISIBLE); v.setViewVisibility(R.id.w_countLabel, View.VISIBLE)
                v.setChronometer(R.id.w_count, SystemClock.elapsedRealtime() + left, null, true)
                v.setChronometerCountDown(R.id.w_count, true)
                v.setTextViewText(R.id.w_countLabel, label)
            }
            var change = midnight
            val cur = n.current
            val next = n.next
            when {
                cur != null -> {
                    v.setTextViewText(R.id.w_label, tr("NOW"))
                    v.setTextViewText(R.id.w_subject, cur.lesson.sub)
                    v.setTextViewText(R.id.w_info, info(cur))
                    val end = today.atTime(cur.endTime())
                    countdown(end, tr("until the bell ({0})", cur.endTime().toString()) + (next?.let { " · " + tr("next: {0}", it.lesson.sub) } ?: ""))
                    change = end
                }
                next != null -> {
                    val start = today.atTime(next.startTime())
                    val first = n.today.firstOrNull() == next
                    v.setTextViewText(R.id.w_label, if (first) tr("BEFORE SCHOOL") else tr("BREAK"))
                    v.setTextViewText(R.id.w_subject, tr("Next: {0}", next.lesson.sub))
                    v.setTextViewText(R.id.w_info, info(next))
                    if (Duration.between(at, start).toHours() < 12) countdown(start, (if (first) tr("until classes start") else tr("until the lesson starts")) + " (" + next.startTime() + ")")
                    else { v.setViewVisibility(R.id.w_count, View.GONE); v.setViewVisibility(R.id.w_countLabel, View.GONE) }
                    change = start
                }
                else -> {
                    v.setTextViewText(R.id.w_label, tr("FREE"))
                    v.setTextViewText(R.id.w_subject, if (n.today.isEmpty()) tr("No classes today 🎉") else tr("Done for today 🎉"))
                    val nd = n.nextDay
                    v.setTextViewText(R.id.w_info, nd?.let { (day, s) ->
                        val dayName = if (day == today.plusDays(1)) tr("Tomorrow")
                        else day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, appLocale())
                        tr("{0}: {1} at {2}", dayName, s.lesson.sub, s.startTime().toString())
                    } ?: "")
                    v.setViewVisibility(R.id.w_count, View.GONE); v.setViewVisibility(R.id.w_countLabel, View.GONE)
                }
            }
            val freeAt = n.freeAt
            v.setViewVisibility(R.id.w_free, if (freeAt != null) View.VISIBLE else View.GONE)
            if (freeAt != null) v.setTextViewText(R.id.w_free, tr("Free at {0} · in {1}", freeAt.toString(), hm(Duration.between(at, today.atTime(freeAt)))))

            val exam = Timetable.events(ctx).filter { !it.done && !it.isHomework && (it.localDate?.let { d -> !d.isBefore(today) } == true) }
                .minByOrNull { it.date }
            v.setViewVisibility(R.id.w_exam, if (exam != null) View.VISIBLE else View.GONE)
            if (exam != null) {
                val days = ChronoUnit.DAYS.between(today, exam.localDate!!)
                val whenTxt = when (days) { 0L -> tr("today"); 1L -> tr("tomorrow"); else -> tr("in {0} days", days) }
                v.setTextViewText(R.id.w_exam, Reminders.describe(d, exam).substringBefore(" (") + " · " + whenTxt)
            }
            return v to change.plusSeconds(1)
        }

    }
}
