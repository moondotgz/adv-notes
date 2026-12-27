package com.advnotes.app.search

import com.advnotes.app.model.importedBackground
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.ai.DevLog
import com.advnotes.app.ai.VisionRequest
import com.advnotes.app.data.AppJson
import com.advnotes.app.data.ProviderType
import com.advnotes.app.model.Notebook
import com.advnotes.app.model.Page
import com.advnotes.app.timetable.Timetable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Search across notebooks. Typed text (text boxes, titles) is always searchable; handwriting and
 * imported pages become searchable once the AI has read them ("Search handwriting" in Settings).
 * The AI's transcription of each page is kept with a fingerprint of the page, so a page is only
 * read again after it changes.
 */
object SearchIndex {
    @Serializable data class Entry(val nb: String, val hash: String, val text: String)
    data class Hit(val notebookId: String, val notebookTitle: String, val pageIndex: Int, val pageId: String, val snippet: String, val handwriting: Boolean)

    sealed interface Status {
        data object Idle : Status
        data class Running(val done: Int, val total: Int) : Status
        data class Failed(val message: String) : Status
    }
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    private val app get() = AdvNotesApp.instance
    private val file get() = File(app.filesDir, "search_index.json")
    private val ser = MapSerializer(String.serializer(), Entry.serializer())
    private val lock = Mutex()
    @Volatile private var cache: MutableMap<String, Entry>? = null

    private fun entries(): MutableMap<String, Entry> = cache ?: runCatching {
        AppJson.decodeFromString(ser, file.readText()).toMutableMap()
    }.getOrDefault(mutableMapOf()).also { cache = it }

    private fun persist() {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(AppJson.encodeToString(ser, entries()))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    /** The AI's transcription of a page, if it has been read. */
    fun textFor(pageId: String): String? = runCatching { entries()[pageId]?.text }.getOrNull()

    /** Pages worth reading with the AI: ink, pictures or an imported page. */
    fun needsReading(p: Page) = p.strokes.isNotEmpty() || p.images.isNotEmpty() || p.importedBackground != null

    fun fingerprint(p: Page): String {
        var h = 17L
        for (s in p.strokes) h = h * 31 + s.id.hashCode() * 7 + s.count
        for (i in p.images) h = h * 31 + i.id.hashCode() + i.asset.hashCode()
        // Spelled out so the value stays what it was before backgrounds had more fields; otherwise every imported
        // page would be sent to the AI again. The user's own paper has no text worth reading.
        h = h * 31 + (p.importedBackground?.let { it.asset.hashCode() * 31 + it.pdfPage } ?: 0)
        return java.lang.Long.toString(h, 36)
    }

    suspend fun counts(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val nbs = app.repo.loadAll().filter { it.trashedAt == null }
        val pages = nbs.flatMap { it.pages }.filter { needsReading(it) }
        val e = lock.withLock { entries() }
        pages.count { e[it.id]?.hash == fingerprint(it) } to pages.size
    }

    suspend fun clear() = lock.withLock { cache = mutableMapOf(); withContext(Dispatchers.IO) { file.delete() } }

    private const val PROMPT = "Transcribe every piece of handwritten and printed text on this notebook page, in reading order, " +
        "as plain text. Write math in plain linear form (x^2 + 3x = 0, sqrt(2), integral of ...). For drawings, diagrams and " +
        "graphs add a few keywords in [brackets]. Keep the original language. Reply with only the transcription; reply with " +
        "nothing if the page is blank."

    /** Reads up to [limit] changed pages with the AI. Returns how many were read. */
    suspend fun indexChanged(limit: Int = 60): Int {
        if (!app.settings.state.value.searchIndex || !app.settings.state.value.aiEnabled) return 0
        val nbs = withContext(Dispatchers.IO) { app.repo.loadAll() }.filter { it.trashedAt == null }.sortedByDescending { it.updatedAt }
        val e0 = lock.withLock { entries() }
        val todo = nbs.flatMap { nb -> nb.pages.filter { needsReading(it) && e0[it.id]?.hash != fingerprint(it) }.map { nb to it } }.take(limit)
        // Forget pages that no longer exist.
        val alive = nbs.flatMap { nb -> nb.pages.map { it.id } }.toHashSet()
        lock.withLock { if (entries().keys.retainAll(alive)) withContext(Dispatchers.IO) { persist() } }
        if (todo.isEmpty()) { _status.value = Status.Idle; return 0 }
        val ai = app.ai()
        var done = 0
        try {
            for ((nb, p) in todo) {
                _status.value = Status.Running(done, todo.size)
                val img = withContext(Dispatchers.Default) { com.advnotes.app.ink.PageRender.jpeg(nb, p) }
                val text = ai.complete(VisionRequest("You transcribe notebook pages for a search index.", PROMPT, img)) {}.trim()
                lock.withLock {
                    entries()[p.id] = Entry(nb.id, fingerprint(p), text)
                    withContext(Dispatchers.IO) { persist() }
                }
                done++
            }
            _status.value = Status.Idle
        } catch (e: kotlinx.coroutines.CancellationException) { _status.value = Status.Idle; throw e } catch (e: Exception) {
            DevLog.add("search", "indexing stopped: ${e.message}")
            _status.value = Status.Failed(e.message ?: e.toString())
        }
        return done
    }

    private fun snippet(text: String, at: Int, len: Int): String {
        val flat = text.replace(Regex("\\s+"), " ")
        val a = (at - 40).coerceAtLeast(0)
        val b = (at + len + 60).coerceAtMost(flat.length)
        return (if (a > 0) "…" else "") + flat.substring(a, b).trim() + (if (b < flat.length) "…" else "")
    }

    /** Pages whose typed text or AI transcription contains [query] (accents and case ignored). */
    suspend fun search(query: String, max: Int = 50): List<Hit> = withContext(Dispatchers.Default) {
        val q = Timetable.fold(query)
        if (q.length < 2) return@withContext emptyList()
        val nbs = app.repo.loadAll().filter { it.trashedAt == null }.sortedByDescending { it.updatedAt }
        val e = lock.withLock { HashMap(entries()) }
        val out = ArrayList<Hit>()
        for (nb in nbs) for ((i, p) in nb.pages.withIndex()) {
            if (out.size >= max) return@withContext out
            val typed = p.texts.joinToString("\n") { it.text }
            // Folding keeps the length of plain letters, so an index into the folded text is close enough for the snippet.
            val ft = Timetable.fold(typed).indexOf(q)
            if (ft >= 0) { out += Hit(nb.id, nb.title, i, p.id, snippet(typed, ft, q.length), false); continue }
            val hw = e[p.id]?.text ?: continue
            val fh = Timetable.fold(hw).indexOf(q)
            if (fh >= 0) out += Hit(nb.id, nb.title, i, p.id, snippet(hw, fh, q.length), true)
        }
        out
    }

    /** Reads changed pages in the background soon (after leaving a notebook, or from Settings). */
    fun indexSoon(ctx: Context, delaySeconds: Long = 30) {
        val s = AdvNotesApp.instance.settings.state.value
        if (!s.searchIndex || !s.aiEnabled) return
        val net = if (s.provider == ProviderType.LOCAL) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED
        val req = OneTimeWorkRequestBuilder<SearchIndexWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(net).build())
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("search-index", ExistingWorkPolicy.REPLACE, req)
    }
}

class SearchIndexWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        SearchIndex.indexChanged()
        return Result.success()
    }
}
