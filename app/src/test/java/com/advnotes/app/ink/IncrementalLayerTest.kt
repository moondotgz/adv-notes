package com.advnotes.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import com.advnotes.app.model.Page
import com.advnotes.app.model.Stroke
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Appending pen strokes draws them onto the cached layer; the result must match a full re-render. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class IncrementalLayerTest {
    private fun stroke(y: Float) = Stroke(color = 0xFF1A1A1A.toInt(), width = 3f,
        pts = FloatArray(30) { i -> when (i % 3) { 0 -> 100f + i * 12f; 1 -> y + (i % 7) * 4f; else -> 0.6f } })

    private fun view(): InkCanvasView {
        val v = InkCanvasView(RuntimeEnvironment.getApplication())
        v.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 800, 1200)
        return v
    }
    private fun shot(v: InkCanvasView) = Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    @Test fun appendedStrokesMatchFullRender() {
        val a = stroke(200f); val b = stroke(400f); val c = stroke(600f)
        val inc = view()
        inc.page = Page(strokes = listOf(a)); shot(inc)
        inc.page = inc.page.copy(strokes = inc.page.strokes + b); shot(inc)
        inc.page = inc.page.copy(strokes = inc.page.strokes + c)
        val got = shot(inc)
        val full = view()
        full.page = Page(strokes = listOf(a, b, c))
        val want = shot(full)
        var diff = 0
        for (y in 0 until 1200) for (x in 0 until 800) if (got.getPixel(x, y) != want.getPixel(x, y)) diff++
        assertTrue("$diff pixels differ", diff == 0)
        // and something was actually drawn
        var ink = 0
        for (y in 0 until 1200) for (x in 0 until 800) if (got.getPixel(x, y) == 0xFF1A1A1A.toInt()) ink++
        assertTrue("no ink", ink > 50)
    }
}
