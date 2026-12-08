package com.advnotes.app.ink

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.advnotes.app.model.AudioBox
import kotlin.math.max
import kotlin.math.min

/**
 * Draws an [AudioBox] as a player card: a round play/pause button, the title, a progress bar with
 * the position and the total length. The same drawing is used on the page (with live progress)
 * and in exports (static). All coordinates are in page units.
 */
object AudioCards {

    // Layout proportions of the card (fractions of its height).
    private const val PAD = 0.16f          // padding around the card
    private const val BTN_R = 0.30f        // play button radius
    private const val TITLE_SIZE = 0.21f
    private const val TIME_SIZE = 0.16f
    private const val TRACK_H = 0.09f
    private const val TRACK_TOP = 0.56f    // progress bar top, as a fraction of the height

    private const val ACCENT = 0xFF2D4BD8.toInt()
    private const val ICON = 0xFFFFFFFF.toInt()

    private val cardLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val cardDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2D33.toInt() }
    private val cardEdgeLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = 0x22000000 }
    private val cardEdgeDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = 0x33FFFFFF }
    private val shadow = Paint().apply { color = 0x22000000 }
    private val btn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ICON }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ICON; style = Paint.Style.STROKE; strokeWidth = 3f }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true }
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The whole card. */
    fun rect(b: AudioBox) = RectF(b.x, b.y, b.x + b.w, b.y + b.h)

    /** The round play/pause button (as a rect, for hit-testing). */
    fun playRect(b: AudioBox): RectF {
        val r = b.h * BTN_R
        val cx = b.x + b.h * PAD + r
        val cy = b.y + b.h / 2f
        return RectF(cx - r, cy - r, cx + r, cy + r)
    }

    /**
     * The progress bar's hit area: the bar itself, widened vertically so a tap near it seeks too.
     * Null when the clip has no known length (no bar is drawn).
     */
    fun trackHitRect(b: AudioBox): RectF? {
        if (b.durationMs <= 0) return null
        val r = trackRect(b) ?: return null
        val pad = b.h * PAD
        return RectF(r.left, b.y + b.h * 0.42f, r.right, b.y + b.h - pad * 0.5f)
    }

    /** The progress bar itself; null when the length is unknown. */
    private fun trackRect(b: AudioBox): RectF? {
        if (b.durationMs <= 0) return null
        val pad = b.h * PAD
        val timeW = b.h * TIME_SIZE * 4.6f          // room for "8:88:88" on the right
        val left = contentLeft(b)
        val right = b.x + b.w - pad - timeW
        if (right - left < b.h * 0.5f) return null   // card too narrow for a bar
        val top = b.y + b.h * TRACK_TOP
        return RectF(left, top, right, top + b.h * TRACK_H)
    }

    /** Where the title and the bar start (right of the play button). */
    private fun contentLeft(b: AudioBox) = b.x + b.h * PAD * 2f + b.h * BTN_R * 2f

    /**
     * Draws the card. [progress] is 0..1 of the clip, [playing] whether it is running (shows the
     * pause icon), [positionMs] the current position (shown when >= 0), [dark] for dark paper.
     */
    fun draw(canvas: Canvas, b: AudioBox, progress: Float = 0f, playing: Boolean = false, positionMs: Long = -1, dark: Boolean = false) {
        val r = rect(b)
        val radius = min(b.h * 0.18f, 16f)
        canvas.drawRoundRect(RectF(r.left + 2f, r.top + 3f, r.right + 2f, r.bottom + 3f), radius, radius, shadow)
        canvas.drawRoundRect(r, radius, radius, if (dark) cardDark else cardLight)
        canvas.drawRoundRect(RectF(r.left + 0.75f, r.top + 0.75f, r.right - 0.75f, r.bottom - 0.75f), radius, radius, if (dark) cardEdgeDark else cardEdgeLight)

        // Play / pause button.
        val pr = playRect(b)
        val cx = pr.centerX(); val cy = pr.centerY(); val rad = pr.height() / 2f
        canvas.drawCircle(cx, cy, rad, btn)
        val s = rad * 0.42f
        if (playing) {
            val bw = rad * 0.22f
            canvas.drawRect(cx - s * 0.9f - bw, cy - s, cx - s * 0.9f, cy + s, iconPaint)
            canvas.drawRect(cx + s * 0.9f, cy - s, cx + s * 0.9f + bw, cy + s, iconPaint)
        } else {
            val p = android.graphics.Path()
            p.moveTo(cx - s * 0.7f, cy - s)
            p.lineTo(cx + s * 1.05f, cy)
            p.lineTo(cx - s * 0.7f, cy + s)
            p.close()
            canvas.drawPath(p, iconPaint)
        }

        // Title.
        val left = contentLeft(b)
        val right = b.x + b.w - b.h * PAD
        titlePaint.textSize = b.h * TITLE_SIZE
        titlePaint.color = if (dark) 0xFFE6E6E6.toInt() else 0xFF1A1A1A.toInt()
        val title = b.title.ifBlank { "Audio" }
        var t = title
        val maxW = right - left
        if (titlePaint.measureText(t) > maxW) {
            while (t.length > 3 && titlePaint.measureText(t + "…") > maxW) t = t.dropLast(2)
            t += "…"
        }
        canvas.drawText(t, left, b.y + b.h * 0.38f, titlePaint)

        // Progress bar with the total length on its right and the position below it.
        val tr = trackRect(b) ?: return
        val pos = if (positionMs >= 0) positionMs else (progress.coerceIn(0f, 1f) * b.durationMs).toLong()
        timePaint.textSize = b.h * TIME_SIZE
        timePaint.color = if (dark) 0xFFB9BEC7.toInt() else 0xFF6B7280.toInt()
        val total = fmt(b.durationMs)
        canvas.drawText(total, right - timePaint.measureText(total), tr.centerY() - (timePaint.ascent() + timePaint.descent()) / 2f, timePaint)
        if (positionMs >= 0 || progress > 0f) canvas.drawText(fmt(pos), tr.left, tr.bottom + b.h * 0.20f, timePaint)

        trackPaint.color = if (dark) 0x44FFFFFF else 0x22808080
        canvas.drawRoundRect(tr, tr.height() / 2f, tr.height() / 2f, trackPaint)
        val frac = if (b.durationMs > 0) (pos.toFloat() / b.durationMs).coerceIn(0f, 1f) else 0f
        if (frac > 0f) {
            val fill = RectF(tr.left, tr.top, tr.left + tr.width() * frac, tr.bottom)
            canvas.drawRoundRect(fill, fill.height() / 2f, fill.height() / 2f, fillPaint)
        }
        // Thumb.
        thumbPaint.color = if (dark) 0xFF2A2D33.toInt() else 0xFFFFFFFF.toInt()
        val tx = tr.left + tr.width() * frac
        canvas.drawCircle(tx, tr.centerY(), tr.height() * 0.85f, fillPaint)
        canvas.drawCircle(tx, tr.centerY(), tr.height() * 0.85f, thumbPaint)
    }

    /** "m:ss" or "h:mm:ss". */
    fun fmt(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalS = ms / 1000
        val h = totalS / 3600; val m = (totalS % 3600) / 60; val s = totalS % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Where a tap at page x [x] falls on the track [track], as 0..1 (used for seeking). */
    fun fractionAt(track: RectF, x: Float): Float =
        if (track.width() <= 0f) 0f else min(max((x - track.left) / track.width(), 0f), 1f)
}
