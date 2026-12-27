package com.advnotes.app.timetable

import com.advnotes.app.model.importedBackground
import com.advnotes.app.model.blankPageLike
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.i18n.I18n
import com.advnotes.app.i18n.tr
import com.advnotes.app.model.MM
import com.advnotes.app.model.Notebook
import com.advnotes.app.model.NotebookSummary
import com.advnotes.app.model.PAGE_WIDTH
import com.advnotes.app.model.Page
import com.advnotes.app.model.TextBox
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Remembers which notebook each subject goes in, and which lessons were already offered. */
object LessonLinks {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("lesson_links", Context.MODE_PRIVATE)
    fun notebookFor(ctx: Context, subject: String): String? = prefs(ctx).getString("nb_" + Timetable.fold(subject), null)
    fun link(ctx: Context, subject: String, notebookId: String) = prefs(ctx).edit().putString("nb_" + Timetable.fold(subject), notebookId).apply()
    fun asked(ctx: Context, key: String) = prefs(ctx).getString("asked", null) == key
    fun markAsked(ctx: Context, key: String) = prefs(ctx).edit().putString("asked", key).apply()

    /** The notebook for [subject]: the one chosen before, else one whose title matches the subject. */
    fun match(ctx: Context, subject: String, notebooks: List<NotebookSummary>): NotebookSummary? {
        notebookFor(ctx, subject)?.let { id -> notebooks.firstOrNull { it.id == id }?.let { return it } }
        val f = Timetable.fold(subject)
        if (f.isEmpty()) return null
        return notebooks.firstOrNull { Timetable.fold(it.title) == f }
            ?: notebooks.firstOrNull { val t = Timetable.fold(it.title); t.length >= 3 && (t.contains(f) || f.contains(t)) }
    }
}

fun appLocale(): Locale = Locale.forLanguageTag(I18n.tag())

/** "Física · 1 Dec 2026" */
fun datedTitle(subject: String, date: LocalDate = LocalDate.now()): String =
    subject + " · " + date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(appLocale()))

private fun titleBox(text: String) = TextBox(x = 12f * MM, y = 14f * MM, width = PAGE_WIDTH - 24f * MM, text = text, size = 30f)

/**
 * Adds a page titled with the subject and today's date at the end of the notebook (or titles the
 * last page if it is still empty) and makes it the page the notebook opens on.
 */
suspend fun startDatedPage(ctx: Context, notebookId: String, subject: String): Boolean {
    val app = AdvNotesApp.instance
    val nb = app.repo.load(notebookId) ?: return false
    val title = titleBox(datedTitle(subject))
    val last = nb.pages.lastOrNull()
    val empty = last != null && last.strokes.isEmpty() && last.texts.isEmpty() && last.images.isEmpty() && last.audios.isEmpty() && last.importedBackground == null
    val page: Page
    val pages = if (empty) { page = last!!.copy(texts = listOf(title)); nb.pages.dropLast(1) + page }
    else if (nb.lockPages) return false
    else { page = blankPageLike(last).copy(texts = listOf(title)); nb.pages + page }
    app.repo.save(nb.copy(pages = pages))
    ctx.getSharedPreferences("last_page", Context.MODE_PRIVATE).edit().putString(nb.id, page.id).apply()
    return true
}

private data class Offer(val key: String, val subject: String, val slot: Timetable.Slot, val startsIn: Int?)

/**
 * When the app comes to the front during a lesson (or up to 15 minutes before one), offers that
 * subject's notebook once per lesson. Turned off in Settings → Study.
 */
@Composable
fun LessonPrompt(notebooks: List<NotebookSummary>, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val app = AdvNotesApp.instance
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<Offer?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current

    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e != Lifecycle.Event.ON_RESUME || offer != null || !app.settings.state.value.lessonPrompt) return@LifecycleEventObserver
            val d = Timetable.data(ctx) ?: return@LifecycleEventObserver
            val at = LocalDateTime.now()
            val n = Timetable.now(d, at)
            val t = at.hour * 60 + at.minute
            val slot = n.current ?: n.next?.takeIf { it.start - t <= 15 } ?: return@LifecycleEventObserver
            val key = "${at.toLocalDate()}#${slot.index}"
            if (LessonLinks.asked(ctx, key)) return@LifecycleEventObserver
            LessonLinks.markAsked(ctx, key)
            offer = Offer(key, slot.lesson.sub.trim(), slot, if (n.current == null) slot.start - t else null)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val o = offer ?: return
    val match = remember(o, notebooks) { LessonLinks.match(ctx, o.subject, notebooks) }
    fun close() { offer = null; choosing = false }
    fun openDated(id: String) = scope.launch {
        if (!startDatedPage(ctx, id, o.subject)) Toast.makeText(ctx, tr("This notebook can't get new pages."), Toast.LENGTH_SHORT).show()
        close(); onOpen(id)
    }

    AlertDialog(
        onDismissRequest = { close() },
        title = { Text(if (o.startsIn == null) tr("{0} now", o.subject) else tr("{0} in {1} min", o.subject, o.startsIn)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    listOfNotNull(
                        if (o.slot.substitution) "↺ " + tr("substitution") else null,
                        tr("Lesson {0}", o.slot.number) + " · " + o.slot.startTime() + "–" + o.slot.endTime(),
                        o.slot.lesson.room.takeIf { it.isNotBlank() }?.let { tr("room {0}", it) },
                        o.slot.lesson.teacher.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (choosing) {
                    Text(tr("Which notebook is {0} in?", o.subject), style = MaterialTheme.typography.titleSmall)
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(notebooks, key = { it.id }) { nb ->
                            Text(nb.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    LessonLinks.link(ctx, o.subject, nb.id); openDated(nb.id)
                                }.padding(vertical = 12.dp))
                        }
                    }
                } else if (match != null) {
                    Button({ LessonLinks.link(ctx, o.subject, match.id); openDated(match.id) }, Modifier.fillMaxWidth()) {
                        Text(tr("New page in “{0}”", match.title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton({ LessonLinks.link(ctx, o.subject, match.id); close(); onOpen(match.id) }, Modifier.fillMaxWidth()) {
                        Text(tr("Continue where I left off"))
                    }
                    TextButton({ choosing = true }, Modifier.fillMaxWidth()) { Text(tr("Use another notebook")) }
                } else {
                    Button({
                        scope.launch {
                            val nb = app.repo.save(Notebook(title = o.subject, pages = listOf(Page(texts = listOf(titleBox(datedTitle(o.subject)))))))
                            LessonLinks.link(ctx, o.subject, nb.id); close(); onOpen(nb.id)
                        }
                    }, Modifier.fillMaxWidth()) { Text(tr("Create notebook “{0}”", o.subject)) }
                    if (notebooks.isNotEmpty()) FilledTonalButton({ choosing = true }, Modifier.fillMaxWidth()) { Text(tr("Choose a notebook")) }
                }
            }
        },
        confirmButton = { TextButton({ close() }) { Text(tr("Not now")) } },
        dismissButton = {
            TextButton({
                app.settings.update { it.copy(lessonPrompt = false) }
                Toast.makeText(ctx, tr("You can turn this back on in Settings → Study."), Toast.LENGTH_LONG).show()
                close()
            }) { Text(tr("Don't ask again")) }
        },
    )
}

/** Asks for the notification permission once, when there are exams or homework to remind about (Android 13+). */
@Composable
fun ReminderPermission() {
    if (android.os.Build.VERSION.SDK_INT < 33) return
    val ctx = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok -> if (ok) Reminders.check(ctx) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val prefs = ctx.getSharedPreferences("timetable_reminders", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_permission", false) || Reminders.canNotify(ctx)) return@LaunchedEffect
        if (!AdvNotesApp.instance.settings.state.value.examReminders || Timetable.events(ctx).none { !it.done }) return@LaunchedEffect
        prefs.edit().putBoolean("asked_permission", true).apply()
        launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
}
