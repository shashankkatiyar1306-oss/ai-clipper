package com.shashankapps.aiclipper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import androidx.media3.effect.BitmapOverlay

/**
 * Word-by-word animated captions drawn onto a full-frame transparent bitmap.
 * Two bitmaps are alternated so Media3 always sees a new bitmap when the caption changes.
 */
class CaptionOverlay(
    words: List<Word>,
    clipStartMs: Long,
    private val captionStyle: CaptionStyle,
    private val width: Int = 1080,
    private val height: Int = 1920,
) : BitmapOverlay() {

    private class Group(val startMs: Long, val endMs: Long, val words: List<Word>)

    private val groups: List<Group>
    private val bitmaps = arrayOf(
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888),
    )
    private var current = 0
    private var lastKey = Int.MIN_VALUE
    private var firstPts = -1L

    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bold
        textSize = if (captionStyle == CaptionStyle.BOLD) 86f else 58f
        color = Color.WHITE
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bold
        textSize = fill.textSize
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 14f
        strokeJoin = Paint.Join.ROUND
    }
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(185, 0, 0, 0) }
    private val highlight = Color.rgb(255, 214, 10)

    init {
        val rel = words.map { Word(it.startMs - clipStartMs, it.endMs - clipStartMs, it.text) }
        val maxWords = if (captionStyle == CaptionStyle.BOLD) 3 else 6
        val out = ArrayList<Group>()
        var cur = ArrayList<Word>()
        for ((i, w) in rel.withIndex()) {
            cur += w
            val next = rel.getOrNull(i + 1)
            val ends = w.text.trimEnd().lastOrNull()?.let { it in ".?!।," } == true
            val gap = if (next != null) next.startMs - w.endMs else 0L
            if (next == null || cur.size >= maxWords || ends || gap > 500) {
                out += Group(cur.first().startMs, cur.last().endMs, cur)
                cur = ArrayList()
            }
        }
        // Let each group stay on screen until the next one starts (up to 0.6 s extra).
        groups = out.mapIndexed { i, g ->
            val nextStart = out.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
            Group(g.startMs, minOf(nextStart, g.endMs + 600), g.words)
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        if (firstPts < 0) firstPts = presentationTimeUs
        val t = (presentationTimeUs - firstPts) / 1000
        val gi = groups.indexOfFirst { t >= it.startMs && t < it.endMs }
        val hi = if (gi >= 0) groups[gi].words.indexOfLast { it.startMs <= t }.coerceAtLeast(0) else -1
        val key = if (gi < 0) -1 else gi * 100 + hi
        if (key != lastKey) {
            lastKey = key
            current = 1 - current
            draw(bitmaps[current], if (gi >= 0) groups[gi] else null, hi)
        }
        return bitmaps[current]
    }

    private fun display(text: String): String {
        val t = text.trim().trimEnd(',', '.', '!', '।', ';', ':')
        return if (captionStyle == CaptionStyle.BOLD) t.uppercase() else t
    }

    private fun draw(bmp: Bitmap, group: Group?, hi: Int) {
        bmp.eraseColor(Color.TRANSPARENT)
        if (group == null) return
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val maxLineWidth = width * 0.86f
        val space = fill.measureText(" ")
        val tokens = group.words.map { display(it.text) }

        // Wrap words into lines
        val lines = ArrayList<MutableList<Int>>()
        var line = mutableListOf<Int>()
        var lineW = 0f
        for ((i, tok) in tokens.withIndex()) {
            val w = fill.measureText(tok)
            if (line.isNotEmpty() && lineW + space + w > maxLineWidth) {
                lines += line; line = mutableListOf(); lineW = 0f
            }
            lineW += (if (line.isEmpty()) 0f else space) + w
            line += i
        }
        if (line.isNotEmpty()) lines += line

        val lineHeight = fill.textSize * 1.22f
        val centerY = height * 0.70f
        var baseline = centerY - (lines.size - 1) * lineHeight / 2f + fill.textSize * 0.35f

        if (captionStyle == CaptionStyle.CLEAN) {
            val widest = lines.maxOf { l -> l.sumOf { fill.measureText(tokens[it]).toDouble() }.toFloat() + space * (l.size - 1) }
            val top = baseline - fill.textSize - 22f
            val bottom = baseline + (lines.size - 1) * lineHeight + 30f
            canvas.drawRoundRect(RectF((width - widest) / 2f - 34f, top, (width + widest) / 2f + 34f, bottom), 28f, 28f, box)
        }

        for (l in lines) {
            val total = l.sumOf { fill.measureText(tokens[it]).toDouble() }.toFloat() + space * (l.size - 1)
            var x = (width - total) / 2f
            for (i in l) {
                val tok = tokens[i]
                if (captionStyle == CaptionStyle.BOLD) {
                    canvas.drawText(tok, x, baseline, stroke)
                    fill.color = if (i == hi) highlight else Color.WHITE
                } else {
                    fill.color = Color.WHITE
                }
                canvas.drawText(tok, x, baseline, fill)
                x += fill.measureText(tok) + space
            }
            baseline += lineHeight
        }
    }
}
