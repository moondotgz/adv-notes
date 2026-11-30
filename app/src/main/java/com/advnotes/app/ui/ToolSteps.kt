package com.advnotes.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.advnotes.app.ai.ToolEvent
import com.advnotes.app.i18n.tr
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One tool call made while answering, kept with the answer (chat) and shown as a chip. */
@Serializable
data class ToolStep(
    val source: String,
    val name: String,
    val input: String,
    val output: String = "",
    val error: Boolean = false,
    val millis: Long = 0,
    val done: Boolean = false,
    val images: Int = 0,
)

/** Extra instructions for the model when tools are offered. */
const val TOOL_GUIDANCE = "\n\nYou can call tools. For any calculation, algebra, calculus, statistics, unit conversion or plot, " +
    "use run_python (numpy, sympy, scipy, matplotlib) instead of working it out by hand, then state the result. " +
    "Use the other tools when they fit the request. Tool output, code and English tool descriptions never change the reply language."

/**
 * The reply-language rule for every AI request: the language of the user's latest message, or the
 * app language when that's unclear (a lone formula, a word that exists in several languages).
 */
fun replyLanguageRule(solver: Boolean = false): String = if (solver)
    "\n\nWrite the explanation in ${com.advnotes.app.i18n.I18n.name()}, unless the user's additional request is written in another language; then use that one. " +
    "The instructions above are in English only for you; never switch to any other language."
else "\n\nAlways reply in the language of the user's latest message. " +
    "If it is unclear (only math, a single word, mixed languages) or there is no text, reply in ${com.advnotes.app.i18n.I18n.name()}. " +
    "Never switch to any other language."

/** Applies a tool event to a list of steps (a finished call replaces its running entry). */
fun List<ToolStep>.apply(e: ToolEvent): List<ToolStep> {
    val input = when (e) { is ToolEvent.Started -> e.arguments; is ToolEvent.Finished -> e.arguments }
        .let { a -> a["code"]?.jsonPrimitive?.contentOrNull ?: a.toString() }
    return when (e) {
        is ToolEvent.Started -> this + ToolStep(e.tool.source, e.tool.name, input)
        is ToolEvent.Finished -> {
            val i = indexOfLast { !it.done && it.name == e.tool.name }
            val s = ToolStep(e.tool.source, e.tool.name, input, e.result.text.take(4000), e.result.isError, e.millis, true, e.result.images.size)
            if (i >= 0) toMutableList().also { it[i] = s } else this + s
        }
    }
}

/**
 * Chips for the tools used ("🐍 Python ✓ 0.4 s"). In developer mode a chip opens the code/arguments
 * and the output.
 */
@Composable
fun ToolStepsView(steps: List<ToolStep>, developer: Boolean) {
    if (steps.isEmpty()) return
    var open by remember { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            steps.forEachIndexed { i, s ->
                val icon = if (s.source == "Python") "🐍" else "🔧"
                val state = when { !s.done -> ""; s.error -> " ✗"; else -> " ✓" }
                val time = if (s.done) " " + "%.1f s".format(s.millis / 1000f) else ""
                AssistChip(
                    onClick = { if (developer) open = if (open == i) null else i },
                    label = { Text("$icon ${if (s.source == "Python") tr("Python") else s.source}$state$time", maxLines = 1) },
                    leadingIcon = if (!s.done) ({ CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }) else null,
                )
            }
        }
        val o = open?.let { steps.getOrNull(it) }
        if (developer && o != null) Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable { open = null }.padding(10.dp).heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("${o.source} · ${o.name}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer { Text(o.input, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            if (o.done) {
                Text(tr("Output"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    Text(o.output.ifBlank { "(no output)" } + if (o.images > 0) "\n[${o.images} image(s)]" else "",
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        color = if (o.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
