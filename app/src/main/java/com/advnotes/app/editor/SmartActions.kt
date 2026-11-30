package com.advnotes.app.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.ai.VisionRequest
import com.advnotes.app.data.AppJson
import com.advnotes.app.i18n.tr
import com.advnotes.app.python.PythonRuntime
import com.advnotes.app.timetable.Timetable
import com.advnotes.app.timetable.appLocale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private fun Bitmap.png(): ByteArray = ByteArrayOutputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }

/** The first {...} in an AI answer, tolerating code fences and chatter. */
internal fun jsonIn(text: String): JsonObject {
    val t = text.replace(Regex("```(?:json)?"), "")
    val a = t.indexOf('{'); val b = t.lastIndexOf('}')
    if (a < 0 || b <= a) throw IllegalStateException(tr("The AI did not return structured data. Try again."))
    return AppJson.parseToJsonElement(t.substring(a, b + 1)).jsonObject
}

private fun JsonObject.str(k: String) = this[k]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.trim().orEmpty()

// ---------- 3: handwritten homework → Timetable ----------

private data class HomeworkDraft(val type: String, val sub: String, val date: LocalDate, val title: String, val notes: String)

private suspend fun readHomework(img: Bitmap, notebookTitle: String): HomeworkDraft {
    val ctx = AdvNotesApp.instance
    val d = Timetable.data(ctx) ?: throw IllegalStateException(tr("Set up the Timetable tool first."))
    val today = LocalDate.now()
    val subjects = Timetable.subjects(d)
    val next = subjects.joinToString("; ") { s -> s + ": " + (Timetable.nextLessonOf(d, s, today)?.first?.toString() ?: "?") }
    val prompt = "This is handwriting from a student's notebook \"$notebookTitle\". It notes an assignment: homework, an exam, a test, " +
        "a project or similar. Today is $today (${today.dayOfWeek}). The student's subjects with the date of their next lesson: $next.\n" +
        "Reply with only JSON: {\"type\": one of exam|test|quiz|homework|project|presentation|other, \"subject\": one of the subjects " +
        "above (pick the closest; use the notebook title as a hint), \"date\": \"YYYY-MM-DD\" when it is due (a date or weekday written in " +
        "the note; otherwise the subject's next lesson), \"title\": short description in the note's language (e.g. \"ex. 4–7 p. 52\"), " +
        "\"notes\": anything else useful or \"\"}."
    val r = jsonIn(AdvNotesApp.instance.ai().complete(VisionRequest("You read handwritten school notes.", prompt, img.png())) {})
    val sub = r.str("subject").let { s -> subjects.firstOrNull { Timetable.fold(it) == Timetable.fold(s) } ?: s }
    val date = runCatching { LocalDate.parse(r.str("date")) }.getOrNull()?.takeIf { !it.isBefore(today) }
        ?: Timetable.nextLessonOf(d, sub, today)?.first ?: today.plusDays(1)
    val type = r.str("type").takeIf { it in listOf("exam", "test", "quiz", "homework", "project", "presentation", "other") } ?: "homework"
    return HomeworkDraft(type, sub, date, r.str("title"), r.str("notes"))
}

/** Lasso → "Add to timetable": the AI reads the note, the user checks it, it lands in the Timetable tool. */
@Composable
fun HomeworkDialog(img: Bitmap, notebookTitle: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var draft by remember { mutableStateOf<HomeworkDraft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(img) {
        try { draft = readHomework(img, notebookTitle) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: e.toString() }
    }
    val d = draft
    val fmt = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(appLocale()) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(tr("Add to timetable")) },
        text = {
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
                d == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp); Text(tr("Reading your note…"))
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("homework", "exam", "test", "quiz", "project", "presentation", "other").forEach { t ->
                            val (icon, name) = Timetable.typeInfo(t)
                            FilterChip(d.type == t, { draft = d.copy(type = t) }, label = { Text("$icon ${tr(name)}") })
                        }
                    }
                    val subs = remember { Timetable.data(ctx)?.let { Timetable.subjects(it) }.orEmpty() }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        subs.forEach { s -> FilterChip(Timetable.fold(s) == Timetable.fold(d.sub), {
                            val nd = Timetable.data(ctx)?.let { Timetable.nextLessonOf(it, s, LocalDate.now())?.first } ?: d.date
                            draft = d.copy(sub = s, date = nd)
                        }, label = { Text(s) }) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ draft = d.copy(date = d.date.minusDays(1)) }) { Text("‹") }
                        Text(d.date.format(fmt), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        TextButton({ draft = d.copy(date = d.date.plusDays(1)) }) { Text("›") }
                    }
                    OutlinedTextField(d.title, { draft = d.copy(title = it) }, Modifier.fillMaxWidth(), label = { Text(tr("Topic")) }, singleLine = true)
                    OutlinedTextField(d.notes, { draft = d.copy(notes = it) }, Modifier.fillMaxWidth(), label = { Text(tr("Notes (optional)")) })
                }
            }
        },
        confirmButton = {
            TextButton({
                val x = d ?: return@TextButton
                Timetable.addEvent(ctx, Timetable.Event(Timetable.newEventId(), x.type, x.sub, x.date.toString(), null, x.title, x.notes))
                Toast.makeText(ctx, tr("Added to your timetable"), Toast.LENGTH_SHORT).show()
                onDone()
            }, enabled = d != null) { Text(tr("Add")) }
        },
        dismissButton = { TextButton(onDone) { Text(tr("Cancel")) } },
    )
}

// ---------- 8: sketched graph → real graph ----------

/** Python that draws [spec] (from the AI) with numpy/sympy/matplotlib; the figure comes back as a PNG. */
internal fun graphCode(spec: String): String = """
import json, numpy as np, sympy as sp, matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt
plt.close('all')
spec = json.loads(${kotlinx.serialization.json.JsonPrimitive(spec)})
x = sp.symbols('x')
xmin, xmax = float(spec.get('xmin', -10)), float(spec.get('xmax', 10))
fig, ax = plt.subplots(figsize=(6, 4.5), dpi=160)
X = np.linspace(xmin, xmax, 1200)
ys = []
for f in spec.get('functions', []):
    e = sp.sympify(f['expr'].replace('^', '**'), locals={'x': x, 'e': sp.E, 'pi': sp.pi})
    Y = np.array(sp.lambdify(x, e, 'numpy')(X), dtype=float) * np.ones_like(X)
    Y[~np.isfinite(Y)] = np.nan
    jump = np.abs(np.diff(Y, prepend=Y[0]))
    finite = Y[np.isfinite(Y)]
    if finite.size: Y[jump > 20 * (np.nanpercentile(finite, 95) - np.nanpercentile(finite, 5) + 1e-9)] = np.nan
    ax.plot(X, Y, lw=2, label=f.get('label') or ('y = ' + sp.sstr(e)))
    ys.append(Y)
for p in spec.get('points', []):
    ax.plot([p['x']], [p['y']], 'o', color='k', ms=5)
    if p.get('label'): ax.annotate(p['label'], (p['x'], p['y']), textcoords='offset points', xytext=(6, 6), fontsize=10)
if 'ymin' in spec and 'ymax' in spec:
    ax.set_ylim(float(spec['ymin']), float(spec['ymax']))
elif ys:
    allv = np.concatenate([y[np.isfinite(y)] for y in ys]) if ys else np.array([0.0])
    if allv.size:
        lo, hi = np.percentile(allv, 2), np.percentile(allv, 98)
        pad = (hi - lo) * 0.1 + 1e-6
        ax.set_ylim(min(lo - pad, -1), max(hi + pad, 1))
ax.set_xlim(xmin, xmax)
ax.axhline(0, color='k', lw=0.9); ax.axvline(0, color='k', lw=0.9)
ax.grid(alpha=0.3)
ax.set_xlabel(spec.get('xlabel') or 'x'); ax.set_ylabel(spec.get('ylabel') or 'y')
if spec.get('title'): ax.set_title(spec['title'])
if len(spec.get('functions', [])) > 0: ax.legend(loc='best', fontsize=9)
fig.tight_layout()
""".trimIndent()

private suspend fun drawGraph(img: Bitmap, onStage: (String) -> Unit): Bitmap {
    onStage(tr("Reading your sketch…"))
    val prompt = "This is a hand-drawn graph from a student's notebook, usually with the function(s) written on it " +
        "(e.g. y = x² − 3). Work out what should be plotted. Reply with only JSON: {\"functions\": [{\"expr\": sympy expression in x " +
        "using ** for powers (e.g. \"x**2 - 3\", \"sin(x)\", \"exp(-x)\"), \"label\": as written, e.g. \"y = x² − 3\"}], \"xmin\": number, " +
        "\"xmax\": number, optional \"ymin\"/\"ymax\" when the sketch shows a range, optional \"points\": [{\"x\":..,\"y\":..,\"label\":..}] " +
        "for marked points (roots, vertex, intersections – compute them exactly), optional \"title\", \"xlabel\", \"ylabel\"}. " +
        "Choose an x range that shows the interesting features (roots, turning points, asymptotes)."
    val spec = jsonIn(AdvNotesApp.instance.ai().complete(VisionRequest("You turn sketched graphs into plot specifications.", prompt, img.png())) {})
    if (spec["functions"] == null && spec["points"] == null) throw IllegalStateException(tr("No function found in the sketch."))
    onStage(tr("Drawing the graph…"))
    val r = PythonRuntime.run(graphCode(spec.toString()))
    if (!r.ok) throw IllegalStateException(r.error?.lineSequence()?.lastOrNull { it.isNotBlank() } ?: tr("Python failed."))
    val png = r.images.lastOrNull() ?: throw IllegalStateException(tr("Python didn't draw anything."))
    return BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw IllegalStateException(tr("Python didn't draw anything."))
}

/** Where a graph made from a sketch at [sel] goes: to its right when there's room, otherwise below. */
internal fun graphPlacement(sel: RectF, page: RectF): RectF {
    val w = maxOf(sel.width(), 360f); val h = w * 0.75f
    val right = sel.right + 12f
    val target = if (right + w <= page.right) RectF(right, sel.top, right + w, sel.top + h)
    else RectF(sel.left, sel.bottom + 12f, sel.left + w, sel.bottom + 12f + h)
    // insertImage fits the picture into 60 % of the rect it is given, centred.
    val cx = target.centerX(); val cy = target.centerY()
    return RectF(cx - w / 1.2f, cy - h / 1.2f, cx + w / 1.2f, cy + h / 1.2f)
}

/** Lasso → "Make a graph": the AI reads the sketch, Python draws it, the picture goes next to the sketch. */
@Composable
fun GraphDialog(img: Bitmap, onResult: (Bitmap) -> Unit, onDone: () -> Unit) {
    var stage by remember { mutableStateOf(tr("Reading your sketch…")) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(img) {
        try {
            if (!AdvNotesApp.instance.settings.state.value.pythonTool) throw IllegalStateException(tr("Turn on Python in Settings → AI first."))
            onResult(drawGraph(img) { stage = it }); onDone()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: e.toString() }
    }
    val py by PythonRuntime.status.collectAsState()
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(tr("Make a graph")) },
        text = {
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Text(if (py is PythonRuntime.Status.Starting) (py as PythonRuntime.Status.Starting).message else stage)
            }
        },
        confirmButton = { TextButton(onDone) { Text(if (error != null) tr("Close") else tr("Cancel")) } },
    )
}
