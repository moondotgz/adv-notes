package com.advnotes.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.data.AppJson
import com.advnotes.app.data.MyPaper
import com.advnotes.app.editor.EditorViewModel
import com.advnotes.app.editor.EditorViewModel.PaperScope
import com.advnotes.app.ink.StrokeRenderer
import com.advnotes.app.model.*
import com.advnotes.app.search.SearchIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CustomPaperTest {
    private val app get() = AdvNotesApp.instance

    private fun picture(name: String, color: Int, w: Int = 100, h: Int = 150): Uri {
        val f = File(app.cacheDir, name)
        f.outputStream().use { o -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, o) }
        return Uri.fromFile(f)
    }

    private fun addPaper(name: String = "Rei.png", color: Int = Color.RED): MyPaper = runBlocking { app.papers.add(picture(name, color))!! }

    private fun waitFor(what: String, ok: () -> Boolean) {
        repeat(200) { shadowOf(android.os.Looper.getMainLooper()).idle(); if (ok()) return; Thread.sleep(10) }
        fail("Timed out: $what")
    }

    private fun open(nb: Notebook): EditorViewModel {
        runBlocking { app.repo.save(nb) }
        return EditorViewModel(app).also { vm -> vm.open(nb.id); waitFor("open") { vm.ui.value.notebook != null } }
    }

    private val ink = Stroke(color = Color.BLACK, width = 2f, pts = floatArrayOf(10f, 1300f, 1f, 50f, 1300f, 1f))

    @Test fun addingTheSamePictureTwiceKeepsOne() = runBlocking {
        val a = addPaper(); val b = addPaper()
        assertEquals(a, b)
        assertEquals("Rei", a.label)
        assertEquals(1, app.papers.papers.value.size)
        val bad = File(app.cacheDir, "bad.pdf").apply { writeText("not a paper") }
        assertNull(app.papers.add(Uri.fromFile(bad)))
        assertEquals("nothing left behind", 1, File(app.filesDir, "papers").list()!!.size)
    }

    @Test fun appliesToEveryPageButImportedOnesAndNewPagesKeepIt() {
        val imported = Page(height = 700f, background = PageBackground("doc.pdf", 3))
        val written = Page(strokes = listOf(ink))
        val vm = open(Notebook(title = "n", pages = listOf(Page(), imported, written)))
        val p = addPaper()
        vm.setPaper(p, PaperScope.ALL)
        waitFor("paper") { vm.currentPage?.background != null }
        val pages = vm.ui.value.notebook!!.pages
        assertEquals(PageBackground(p.asset, -1, paper = true), pages[0].background)
        assertEquals("a blank page takes the paper's shape", 1500f, pages[0].height, 0.5f)
        assertEquals(imported, pages[1])
        assertEquals("a written page keeps its height", PAGE_HEIGHT, pages[2].height, 0f)
        assertTrue(app.repo.assetFile(vm.ui.value.notebook!!.id, p.asset).exists())
        assertTrue("synced with the notebook", p.asset in vm.ui.value.notebook!!.assetNames())

        vm.addPage()
        assertEquals(pages[0].background, vm.currentPage!!.background)
        assertEquals(1500f, vm.currentPage!!.height, 0.5f)

        vm.setPaper(PaperStyle.GRID, PaperScope.ALL)
        val back = vm.ui.value.notebook!!
        assertEquals(PaperStyle.GRID, back.paper)
        assertNull(back.pages[0].background)
        assertEquals(PAGE_HEIGHT, back.pages[0].height, 0f)
        assertEquals(imported.background, back.pages[2].background)
    }

    @Test fun scopesOnlyTouchTheirPages() {
        val vm = open(Notebook(title = "n", pages = List(3) { Page() }))
        vm.goTo(1)
        vm.setPaper(addPaper(), PaperScope.THIS_PAGE)
        waitFor("this page") { vm.currentPage?.background != null }
        assertEquals(listOf(false, true, false), vm.ui.value.notebook!!.pages.map { it.background != null })
        vm.setPaper(addPaper("b.png", Color.BLUE), PaperScope.FROM_HERE)
        waitFor("from here") { vm.ui.value.notebook!!.pages[2].background != null }
        assertEquals(listOf(false, true, true), vm.ui.value.notebook!!.pages.map { it.background != null })
    }

    @Test fun removingAPaperLeavesPagesAlone() = runBlocking {
        val p = addPaper()
        val (bg, _) = app.papers.useIn("nb1", p)
        assertEquals(p, app.papers.find(bg))
        app.papers.remove(p)
        assertNull(app.papers.find(bg))
        assertTrue(app.repo.assetFile("nb1", bg.asset).exists())
    }

    @Test fun blankPaperIsNotReadByTheAiAndImportedPagesAreNotReadAgain() {
        val own = Page(background = PageBackground("paper-x.img", paper = true))
        assertFalse(SearchIndex.needsReading(own))
        assertEquals(SearchIndex.fingerprint(Page()), SearchIndex.fingerprint(own))
        val bg = PageBackground("doc.pdf", 3)
        assertTrue(SearchIndex.needsReading(Page(background = bg)))
        // What versions before custom paper stored for this page.
        val before = java.lang.Long.toString(17L * 31 + ("doc.pdf".hashCode() * 31 + 3), 36)
        assertEquals(before, SearchIndex.fingerprint(Page(background = bg)))
    }

    @Test fun notebooksFromBeforeStillLoad() {
        val old = """{"id":"p","background":{"asset":"a.pdf","pdfPage":2}}"""
        assertEquals(PageBackground("a.pdf", 2), AppJson.decodeFromString(Page.serializer(), old).importedBackground)
    }

    @Test fun paperOfAnotherShapeIsRepeatedNotStretched() {
        // 100x50 paper, red on top and blue below, on a page twice as long as the paper.
        val paper = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED); for (y in 25 until 50) for (x in 0 until 100) setPixel(x, y, Color.BLUE) }
        fun colors(own: Boolean): List<Int> {
            val out = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            val c = Canvas(out).apply { scale(0.1f, 0.1f) }
            StrokeRenderer(1f).drawPage(c, Page(height = 1000f, background = PageBackground("a", paper = own)), PaperStyle.PLAIN, PaperColor.WHITE, background = paper)
            return listOf(12, 37, 62, 87).map { out.getPixel(50, it) }
        }
        assertEquals(listOf(Color.RED, Color.BLUE, Color.RED, Color.BLUE), colors(own = true))
        assertEquals(listOf(Color.RED, Color.RED, Color.BLUE, Color.BLUE), colors(own = false))
    }
}
