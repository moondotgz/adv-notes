package com.advnotes.app.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.ai.ChatMessage
import com.advnotes.app.ai.DevLog
import com.advnotes.app.ai.VisionRequest
import com.advnotes.app.i18n.I18n
import com.advnotes.app.ink.InkCanvasView
import com.advnotes.app.ink.PageRender
import com.advnotes.app.model.InkKind
import com.advnotes.app.model.Notebook
import com.advnotes.app.model.PAGE_WIDTH
import com.advnotes.app.model.Page
import com.advnotes.app.model.Stroke
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream

/**
 * Checks handwritten math as you write. After a pause, the lines around the newest stroke (one
 * "block" of working) are numbered and sent to the AI, which checks each step (with Python when it
 * can) and the lines get a faint ✓ or ✗. Results are kept per line, so unchanged lines aren't re-sent.
 */
object MathCheck {
    /** A line of handwriting: its strokes and bounds in page units. */
    data class Line(val strokes: List<Stroke>, val bounds: RectF) {
        val key: String get() = strokes.map { it.id }.sorted().joinToString(",").hashCode().toString()
    }

    private fun bounds(s: Stroke): RectF {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until s.count) { val x = s.x(i); val y = s.y(i); if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y }
        val pad = s.width / 2
        return RectF(l - pad, t - pad, r + pad, b + pad)
    }

    /** Groups pen strokes into lines of writing, top to bottom. */
    fun lines(page: Page): List<Line> {
        val items = page.strokes.filter { it.kind == InkKind.PEN && it.count > 0 }.map { it to bounds(it) }
        if (items.isEmpty()) return emptyList()
        val heights = items.map { it.second.height() }.sorted()
        val typical = heights[heights.size / 2].coerceAtLeast(12f)
        val groups = ArrayList<Pair<MutableList<Stroke>, RectF>>()
        for ((s, b) in items.sortedBy { it.second.centerY() }) {
            // Tall strokes (brackets, long arrows) join the line their middle is in.
            val probe = if (b.height() > typical * 2.5f) RectF(b.left, b.centerY() - typical / 2, b.right, b.centerY() + typical / 2) else b
            val g = groups.lastOrNull { (_, gb) ->
                val overlap = minOf(gb.bottom, probe.bottom) - maxOf(gb.top, probe.top)
                overlap > 0.45f * minOf(gb.height(), probe.height()).coerceAtLeast(1f)
            }
            if (g != null) { g.first += s; g.second.union(b) } else groups += mutableListOf(s) to RectF(b)
        }
        return groups.map { (ss, b) -> Line(ss, b) }.sortedBy { it.bounds.top }
    }

    /** The block of lines around [latest]: neighbours closer than about 1.6 line heights that overlap it sideways. */
    fun block(all: List<Line>, latest: Stroke): List<Line> {
        val k = all.indexOfFirst { l -> l.strokes.any { it.id == latest.id } }
        if (k < 0) return emptyList()
        val h = all.map { it.bounds.height() }.sorted().let { it[it.size / 2] }.coerceAtLeast(12f)
        val out = ArrayDeque<Line>().apply { add(all[k]) }
        var left = all[k].bounds.left; var right = all[k].bounds.right
        fun joins(a: Line, b: Line) = (b.bounds.top - a.bounds.bottom) < 1.6f * h && minOf(right, b.bounds.right) > maxOf(left, b.bounds.left) - h
        var i = k - 1
        while (i >= 0 && out.size < 14 && joins(all[i], out.first())) { out.addFirst(all[i]); left = minOf(left, all[i].bounds.left); right = maxOf(right, all[i].bounds.right); i-- }
        i = k + 1
        while (i < all.size && out.size < 14 && joins(out.last(), all[i])) { out.addLast(all[i]); i++ }
        return out.toList()
    }

    /** The block cut out of the page with a blue number to the left of each line. */
    private fun image(nb: Notebook, page: Page, block: List<Line>): ByteArray {
        val scale = 1.4f
        val full = PageRender.bitmap(nb, page, scale)
        val r = RectF(block.first().bounds).apply { block.forEach { union(it.bounds) } }
        val pad = 14f
        val l = ((r.left - pad) * scale).toInt().coerceAtLeast(0); val t = ((r.top - pad) * scale).toInt().coerceAtLeast(0)
        val rr = ((r.right + pad) * scale).toInt().coerceAtMost(full.width); val bb = ((r.bottom + pad) * scale).toInt().coerceAtMost(full.height)
        val margin = 56
        val out = Bitmap.createBitmap((rr - l) + margin, bb - t, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(full, android.graphics.Rect(l, t, rr, bb), android.graphics.Rect(margin, 0, margin + rr - l, bb - t), null)
        full.recycle()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1C7ED6.toInt(); textSize = 26f; isFakeBoldText = true }
        block.forEachIndexed { i, line -> c.drawText("${i + 1}", 8f, (line.bounds.centerY() * scale - t) + 9f, p) }
        return ByteArrayOutputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it); out.recycle(); it.toByteArray() }
    }

    /** Result for one line: ok = true/false; null when it isn't a step that can be judged. */
    data class Verdict(val ok: Boolean?, val note: String)

    suspend fun check(nb: Notebook, page: Page, block: List<Line>): List<Verdict> {
        val app = AdvNotesApp.instance
        val png = image(nb, page, block)
        val prompt = "The image shows ${block.size} numbered line(s) of a student's handwritten math (blue numbers on the left). " +
            "For each line: transcribe it, then judge it. A line that rewrites, simplifies or solves the previous line is correct only if it " +
            "follows from it (same solutions / equal value). The first line of a problem, words, headings and drawings get ok = null. " +
            "A standalone calculation (like 12·7 = 84) is judged on its own. Check anything non-trivial with run_python (sympy) instead of " +
            "in your head. Ignore handwriting style and missing units. Reply with only JSON: {\"lines\": [{\"n\": 1, \"text\": transcription, " +
            "\"ok\": true|false|null, \"note\": for a wrong line, a hint of at most 8 words saying what went wrong, in ${I18n.name()}, else \"\"}]}."
        val tools = if (app.settings.state.value.pythonTool) com.advnotes.app.mcp.McpHub.pythonTools().filter { it.name == "run_python" } else emptyList()
        val answer = app.ai().complete(VisionRequest("You check students' math working carefully and briefly.", listOf(ChatMessage(true, prompt, listOf(png))), tools)) {}
        val lines = jsonIn(answer)["lines"]?.jsonArray.orEmpty()
        val out = MutableList(block.size) { Verdict(null, "") }
        for (e in lines) {
            val o = e.jsonObject
            val n = o["n"]?.jsonPrimitive?.intOrNull ?: continue
            if (n in 1..block.size) out[n - 1] = Verdict(o["ok"]?.jsonPrimitive?.booleanOrNull, o["note"]?.jsonPrimitive?.contentOrNull.orEmpty())
        }
        DevLog.add("mathcheck", "${block.size} lines: " + out.joinToString(" ") { when (it.ok) { true -> "✓"; false -> "✗"; null -> "·" } })
        return out
    }

    /** Marks for [page] from saved verdicts (line key → verdict), dropping lines that changed. */
    fun marks(page: Page, verdicts: Map<String, Verdict>): List<InkCanvasView.MathMark> = lines(page).mapNotNull { l ->
        val v = verdicts[l.key] ?: return@mapNotNull null
        val ok = v.ok ?: return@mapNotNull null
        InkCanvasView.MathMark((l.bounds.right + 14f).coerceAtMost(PAGE_WIDTH - 30f), l.bounds.centerY(), ok, v.note)
    }
}
