package com.advnotes.app.search

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.i18n.tr
import com.advnotes.app.ui.SwitchRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opens [notebookId] at [pageId] (the editor opens notebooks on their remembered page). */
fun openAtPage(ctx: Context, notebookId: String, pageId: String, onOpen: (String) -> Unit) {
    ctx.getSharedPreferences("last_page", Context.MODE_PRIVATE).edit().putString(notebookId, pageId).apply()
    onOpen(notebookId)
}

/** Page matches for the library search box, below the notebooks that match by title. */
@Composable
fun PageSearchResults(query: String, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val settings by AdvNotesApp.instance.settings.state.collectAsState()
    var hits by remember { mutableStateOf<List<SearchIndex.Hit>>(emptyList()) }
    LaunchedEffect(query) {
        delay(250)
        hits = SearchIndex.search(query)
    }
    if (query.trim().length < 2) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hits.isNotEmpty()) Text(tr("In pages"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (h in hits) Surface(
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().clickable { openAtPage(ctx, h.notebookId, h.pageId, onOpen) },
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(h.notebookTitle + " · " + tr("page {0}", h.pageIndex + 1) + if (h.handwriting) " · ✍" else "",
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(h.snippet, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!settings.searchIndex && settings.aiEnabled) Text(
            tr("Handwriting isn't searched yet. Turn on “Search handwriting” in Settings → Study to let the AI read your pages."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Settings → Study: the switch, how many pages are readable, and index/clear buttons. */
@Composable
fun StudySearchSettings() {
    val app = AdvNotesApp.instance
    val ctx = LocalContext.current
    val s by app.settings.state.collectAsState()
    val status by SearchIndex.status.collectAsState()
    val scope = rememberCoroutineScope()
    var counts by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(status, s.searchIndex) { counts = SearchIndex.counts() }
    SwitchRow(tr("Search handwriting"), tr("The AI reads your pages so the library search finds handwriting and imported PDFs. Each page is read once and again only after it changes; it uses your AI provider."), s.searchIndex) { v ->
        app.settings.update { it.copy(searchIndex = v) }
        if (v) SearchIndex.indexSoon(ctx, 0)
    }
    if (!s.searchIndex) return
    Column(Modifier.padding(start = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (val st = status) {
            is SearchIndex.Status.Running -> {
                Text(tr("Reading page {0} of {1}…", st.done + 1, st.total), style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { st.done / st.total.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth())
            }
            is SearchIndex.Status.Failed -> Text(tr("Stopped: {0}", st.message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            SearchIndex.Status.Idle -> counts?.let { (done, total) ->
                Text(tr("{0} of {1} pages with handwriting are searchable.", done, total), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton({ scope.launch { SearchIndex.indexChanged(limit = 500); counts = SearchIndex.counts() } },
                enabled = status !is SearchIndex.Status.Running) { Text(tr("Read new pages now")) }
            TextButton({ scope.launch { SearchIndex.clear(); counts = SearchIndex.counts() } }) { Text(tr("Clear")) }
        }
    }
}
