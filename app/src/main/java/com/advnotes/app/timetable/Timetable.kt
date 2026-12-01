package com.advnotes.app.timetable

import android.content.Context
import com.advnotes.app.data.AppJson
import com.advnotes.app.tools.ToolStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The app's view of the Timetable tool's data (tooldata/timetable/storage.json, keys "tt" and "events",
 * written by tools/timetable in the tools repository). The tool owns the format; this mirrors it.
 */
object Timetable {
    const val TOOL_ID = "timetable"

    @Serializable data class Bell(val s: String = "", val e: String = "")
    @Serializable data class Lesson(val sub: String = "", val room: String = "", val teacher: String = "", val note: String = "", val off: Boolean = false)
    @Serializable data class Data(
        val bells: List<Bell> = emptyList(),
        val days: List<Int> = listOf(1, 2, 3, 4, 5),
        val grid: Map<String, List<Lesson?>> = emptyMap(),
        val first: Int = 1,
        /** One-day changes (the tool's "subs" key): date → lesson index → substitute lesson, or off = cancelled. */
        val subs: Map<String, Map<String, Lesson>> = emptyMap(),
    )
    @Serializable data class Event(
        val id: String,
        val type: String = "exam",
        val sub: String = "",
        val date: String,
        val p: Int? = null,
        val title: String = "",
        val notes: String = "",
        val done: Boolean = false,
    ) {
        val isHomework get() = type == "homework" || type == "project"
        val localDate: LocalDate? get() = runCatching { LocalDate.parse(date) }.getOrNull()
    }

    /** A lesson on a given day: [index] into the bells, start/end in minutes of the day. */
    data class Slot(val index: Int, val number: Int, val start: Int, val end: Int, val lesson: Lesson, val substitution: Boolean = false) {
        fun startTime(): LocalTime = LocalTime.of(start / 60 % 24, start % 60)
        fun endTime(): LocalTime = LocalTime.of(end / 60 % 24, end % 60)
    }

    private val SUBS = kotlinx.serialization.builtins.MapSerializer(String.serializer(),
        kotlinx.serialization.builtins.MapSerializer(String.serializer(), Lesson.serializer()))

    fun storage(ctx: Context) = ToolStorage.of(ctx, TOOL_ID)

    fun data(ctx: Context): Data? = storage(ctx).get("tt")?.let { runCatching { AppJson.decodeFromString(Data.serializer(), it) }.getOrNull() }
        ?.takeIf { d -> d.bells.isNotEmpty() && d.grid.values.any { l -> l.any { it != null && it.sub.isNotBlank() } } }
        ?.let { d ->
            val subs = storage(ctx).get("subs")?.let { runCatching { AppJson.decodeFromString(SUBS, it) }.getOrNull() }
            if (subs != null) d.copy(subs = subs) else d
        }

    fun events(ctx: Context): List<Event> = storage(ctx).get("events")?.let {
        runCatching { AppJson.decodeFromString(ListSerializer(Event.serializer()), it) }.getOrNull()
    }.orEmpty()

    fun saveEvents(ctx: Context, list: List<Event>) =
        storage(ctx).setFromApp("events", AppJson.encodeToString(ListSerializer(Event.serializer()), list))

    fun addEvent(ctx: Context, e: Event) = saveEvents(ctx, events(ctx).filter { it.id != e.id } + e)

    fun minutes(s: String): Int? = Regex("""^(\d{1,2}):(\d{2})""").find(s)?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }

    /** Lessons with a subject on [date], in order, with that day's substitutions applied (cancelled ones left out). */
    fun lessonsOn(d: Data, date: LocalDate): List<Slot> {
        val dow = date.dayOfWeek.value
        val row = if (dow in d.days) d.grid[dow.toString()].orEmpty() else emptyList()
        val subs = d.subs[date.toString()].orEmpty()
        return d.bells.mapIndexedNotNull { i, b ->
            val o = subs[i.toString()]
            if (o?.off == true) return@mapIndexedNotNull null
            val l = (o?.takeIf { it.sub.isNotBlank() } ?: row.getOrNull(i))?.takeIf { it.sub.isNotBlank() } ?: return@mapIndexedNotNull null
            val s = minutes(b.s) ?: return@mapIndexedNotNull null
            val e = minutes(b.e) ?: return@mapIndexedNotNull null
            Slot(i, i + d.first, s, e, l, substitution = o != null)
        }
    }

    /** What is going on at [at]. */
    data class Now(
        val current: Slot?,
        val next: Slot?,
        /** First lesson of the next school day when today is over (or free). */
        val nextDay: Pair<LocalDate, Slot>?,
        /** End of the last lesson today, if still ahead. */
        val freeAt: LocalTime?,
        val today: List<Slot>,
    )

    fun now(d: Data, at: LocalDateTime = LocalDateTime.now()): Now {
        val ls = lessonsOn(d, at.toLocalDate())
        val t = at.hour * 60 + at.minute
        val cur = ls.firstOrNull { t >= it.start && t < it.end }
        val next = ls.firstOrNull { it.start > t }
        val freeAt = ls.lastOrNull()?.takeIf { it.end > t }?.endTime()
        val nextDay = if (freeAt == null) (1..14).firstNotNullOfOrNull { k ->
            val day = at.toLocalDate().plusDays(k.toLong())
            lessonsOn(d, day).firstOrNull()?.let { day to it }
        } else null
        return Now(cur, next, nextDay, freeAt, ls)
    }

    /** Accent- and case-insensitive form for matching subjects to notebook titles ("Química" ~ "quimica"). */
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase().trim()

    fun subjects(d: Data): List<String> = d.grid.values.flatten().filterNotNull().map { it.sub.trim() }.filter { it.isNotEmpty() }
        .distinctBy { fold(it) }.sorted()

    /** The next lesson of [subject] strictly after [after] (a later day), within four weeks. */
    fun nextLessonOf(d: Data, subject: String, after: LocalDate): Pair<LocalDate, Slot>? = (1..28).firstNotNullOfOrNull { k ->
        val day = after.plusDays(k.toLong())
        lessonsOn(d, day).firstOrNull { fold(it.lesson.sub) == fold(subject) }?.let { day to it }
    }

    /** The lesson an event falls on: its own lesson, or the first lesson of its subject that day. */
    fun eventSlot(d: Data, e: Event): Slot? {
        val day = e.localDate ?: return null
        val ls = lessonsOn(d, day)
        e.p?.let { p -> ls.firstOrNull { it.index == p }?.let { return it } }
        return if (e.sub.isBlank()) null else ls.firstOrNull { fold(it.lesson.sub) == fold(e.sub) }
    }

    /** Emoji and English name of an event type (translated where shown). */
    fun typeInfo(type: String): Pair<String, String> = when (type) {
        "exam" -> "📝" to "Exam"; "test" -> "✏️" to "Test"; "quiz" -> "❓" to "Quiz"; "homework" -> "📚" to "Homework"
        "project" -> "🧩" to "Project"; "presentation" -> "🎤" to "Presentation"; else -> "📌" to "Other"
    }

    fun newEventId() = java.lang.Long.toString(System.currentTimeMillis(), 36) + (1000..9999).random()
}
