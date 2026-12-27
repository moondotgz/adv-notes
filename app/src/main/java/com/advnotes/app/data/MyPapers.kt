package com.advnotes.app.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.advnotes.app.ink.Backgrounds
import com.advnotes.app.model.PAGE_WIDTH
import com.advnotes.app.model.PageBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** A paper the user added: a picture, or the first page of a PDF. */
data class MyPaper(val file: File, val label: String) {
    val pdfPage: Int get() = if (file.extension == "pdf") 0 else -1
    /** Name of the copy kept with each notebook that uses this paper. */
    val asset: String get() = "paper-${file.name}"
}

/**
 * The user's own papers, offered next to the built-in styles. A notebook gets its own copy of a paper
 * when it is used, so it syncs with the notebook and removing it here never changes any page. Files are
 * named after their content: adding the same paper twice, or on two devices, gives the same name.
 */
class MyPapers(private val context: Context, private val repo: NotebookRepository) {
    private val dir = File(context.filesDir, "papers").apply { mkdirs() }
    private val labels = context.getSharedPreferences("papers", Context.MODE_PRIVATE)
    private val _papers = MutableStateFlow(list())
    val papers: StateFlow<List<MyPaper>> = _papers

    private fun list(): List<MyPaper> = dir.listFiles { f -> !f.name.endsWith(".tmp") }.orEmpty()
        .sortedByDescending { it.lastModified() }.map { MyPaper(it, labels.getString(it.name, null) ?: it.nameWithoutExtension.take(8)) }

    /** The paper a page uses, if it is (still) in the list. */
    fun find(bg: PageBackground?): MyPaper? = bg?.takeIf { it.paper }?.let { b -> papers.value.firstOrNull { it.asset == b.asset } }

    /** Adds a picture or PDF. Returns null when the file can't be read as either. */
    suspend fun add(uri: Uri): MyPaper? = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("add", ".tmp", dir)
        try {
            context.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } } ?: return@withContext null
            val head = ByteArray(5).also { b -> tmp.inputStream().use { it.read(b) } }
            val pdf = String(head, Charsets.ISO_8859_1) == "%PDF-"
            if (runCatching { Backgrounds.render(tmp, if (pdf) 0 else -1, 64) }.getOrNull() == null) return@withContext null
            val f = File(dir, hash(tmp) + if (pdf) ".pdf" else ".img")
            if (!f.exists()) tmp.copyTo(f)
            name(uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }?.let { labels.edit().putString(f.name, it).apply() }
            _papers.value = list()
            papers.value.firstOrNull { it.file == f }
        } catch (e: java.io.IOException) {
            null
        } catch (e: SecurityException) {
            null
        } finally {
            tmp.delete()
        }
    }

    fun remove(p: MyPaper) {
        p.file.delete(); labels.edit().remove(p.file.name).apply()
        _papers.value = list()
    }

    /** Copies [p] into the notebook. Returns the background for its pages and the page height that fits the paper. */
    suspend fun useIn(notebookId: String, p: MyPaper): Pair<PageBackground, Float> = withContext(Dispatchers.IO) {
        val to = repo.assetFile(notebookId, p.asset)
        if (!to.exists()) {
            to.parentFile?.mkdirs()
            val tmp = File(to.path + ".tmp")
            p.file.copyTo(tmp, overwrite = true); tmp.renameTo(to)
        }
        val (w, h) = if (p.pdfPage >= 0) Backgrounds.pdfPageSizes(p.file).first() else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p.file.path, o); o.outWidth to o.outHeight
        }
        // Very long or flat pictures are repeated or cut off instead of making an unusable page.
        PageBackground(p.asset, p.pdfPage, paper = true) to (PAGE_WIDTH * h / w.coerceAtLeast(1)).coerceIn(PAGE_WIDTH * 0.5f, PAGE_WIDTH * 2f)
    }

    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().take(12).joinToString("") { "%02x".format(it) }
    }

    private fun name(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
}
