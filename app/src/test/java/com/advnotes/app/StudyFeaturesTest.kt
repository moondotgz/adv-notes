package com.advnotes.app

import android.graphics.RectF
import com.advnotes.app.editor.MathCheck
import com.advnotes.app.editor.graphCode
import com.advnotes.app.editor.graphPlacement
import com.advnotes.app.editor.jsonIn
import com.advnotes.app.model.Page
import com.advnotes.app.model.Stroke
import com.advnotes.app.timetable.Timetable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StudyFeaturesTest {
    private val L = { s: String -> Timetable.Lesson(s, "12") }
    // Mon 30 Nov 2026 is a Monday.
    private val tt = Timetable.Data(
        bells = listOf(Timetable.Bell("08:00", "08:45"), Timetable.Bell("08:55", "09:40"), Timetable.Bell("09:50", "10:35"), Timetable.Bell("10:55", "11:40")),
        days = listOf(1, 2, 3, 4, 5),
        grid = mapOf("1" to listOf(L("Matemática"), L("Física"), null, L("Química")), "3" to listOf(null, L("Física"))),
    )

    @Test fun nowDuringBreakAndLessons() {
        val inLesson = Timetable.now(tt, LocalDateTime.of(2026, 11, 30, 9, 0))
        assertEquals("Física", inLesson.current?.lesson?.sub)
        assertEquals(2, inLesson.current?.number)
        assertEquals("Química", inLesson.next?.lesson?.sub)        // the empty third lesson is skipped
        assertEquals("11:40", inLesson.freeAt.toString())

        val brk = Timetable.now(tt, LocalDateTime.of(2026, 11, 30, 8, 50))
        assertNull(brk.current); assertEquals("Física", brk.next?.lesson?.sub)

        val after = Timetable.now(tt, LocalDateTime.of(2026, 11, 30, 15, 0))
        assertNull(after.freeAt)
        assertEquals(LocalDate.of(2026, 12, 2), after.nextDay?.first)  // Tuesday is empty, Wednesday has Física
    }

    @Test fun nextLessonAndEventSlot() {
        val next = Timetable.nextLessonOf(tt, "fisica", LocalDate.of(2026, 11, 30))   // accents and case ignored
        assertEquals(LocalDate.of(2026, 12, 2), next?.first)
        val e = Timetable.Event("a", "exam", "Química", "2026-12-07")
        assertEquals(3, Timetable.eventSlot(tt, e)?.index)
        assertEquals(1, Timetable.eventSlot(tt, e.copy(p = 1))?.index)
    }

    @Test fun substitutionsChangeOnlyThatDay() {
        val d = tt.copy(subs = mapOf("2026-11-30" to mapOf(
            "1" to Timetable.Lesson("Biologia", "30", "Kowalska", note = "with 2B"),
            "3" to Timetable.Lesson(off = true),
        )))
        val mon = Timetable.lessonsOn(d, LocalDate.of(2026, 11, 30))
        assertEquals(listOf("Matemática", "Biologia"), mon.map { it.lesson.sub })   // Química cancelled
        assertTrue(mon[1].substitution)
        assertEquals("08:45", Timetable.now(d, LocalDateTime.of(2026, 11, 30, 8, 30)).let { Timetable.lessonsOn(d, LocalDate.of(2026, 11, 30))[0].endTime().toString() })
        assertEquals("09:40", Timetable.now(d, LocalDateTime.of(2026, 11, 30, 9, 0)).freeAt.toString())  // free earlier
        assertEquals(listOf("Matemática", "Física", "Química"), Timetable.lessonsOn(d, LocalDate.of(2026, 12, 7)).map { it.lesson.sub })
    }

    private fun line(id: String, x: Float, y: Float, w: Float = 60f, h: Float = 30f) =
        Stroke(id = id, color = 0, width = 3f, pts = floatArrayOf(x, y, 1f, x + w, y + h, 1f))

    @Test fun mathLinesAndBlock() {
        // Two strokes on line 1, one on line 2, one on line 3, then a far-away line 4.
        val page = Page(strokes = listOf(
            line("a", 100f, 100f), line("b", 180f, 105f), line("c", 100f, 150f), line("d", 100f, 200f), line("e", 100f, 600f),
        ))
        val lines = MathCheck.lines(page)
        assertEquals(4, lines.size)
        assertEquals(setOf("a", "b"), lines[0].strokes.map { it.id }.toSet())
        val block = MathCheck.block(lines, page.strokes.first { it.id == "d" })
        assertEquals(3, block.size)   // line 4 is too far below to belong to the same working
    }

    @Test fun jsonFromChattyAnswer() {
        val o = jsonIn("Sure! Here it is:\n```json\n{\"lines\": [{\"n\": 1, \"ok\": true}]}\n```")
        assertNotNull(o["lines"])
    }

    @Test fun graphGoesBesideTheSketch() {
        val r = graphPlacement(RectF(100f, 100f, 400f, 300f), RectF(0f, 0f, 1000f, 1414f))
        // The picture (60 % of the rect, centred) starts to the right of the sketch.
        assertTrue(r.centerX() - r.width() * 0.3f >= 400f)
    }

    /** Writes the generated plotting code so CI or a developer can run it with real matplotlib. */
    @Test fun graphCodeIsPython() {
        val code = graphCode("""{"functions":[{"expr":"x^2-3","label":"y = x² − 3"},{"expr":"1/(x-1)"}],"xmin":-4,"xmax":4,"points":[{"x":1.732,"y":0,"label":"√3"}]}""")
        assertTrue(code.contains("json.loads("))
        java.io.File(System.getProperty("java.io.tmpdir"), "advnotes_graph_test.py").writeText(code + "\nfig.savefig('advnotes_graph_test.png')\n")
    }
}
