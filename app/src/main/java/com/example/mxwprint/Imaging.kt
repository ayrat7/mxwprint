package com.example.mxwprint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextPaint

const val WIDTH = 384
const val ROW_BYTES = WIDTH / 8

fun blankRows(n: Int): List<ByteArray> = List(n) { ByteArray(ROW_BYTES) }

/** Масштаб до 384 px + дизеринг Флойда–Стейнберга. Чёрный = бит 1, младший бит = левый пиксель. */
fun bitmapToRows(src: Bitmap): List<ByteArray> {
    val h = (src.height * WIDTH.toFloat() / src.width).toInt().coerceAtLeast(1)
    val bmp = Bitmap.createScaledBitmap(src, WIDTH, h, true)
    val px = IntArray(WIDTH * h)
    bmp.getPixels(px, 0, WIDTH, 0, 0, WIDTH, h)
    val g = FloatArray(WIDTH * h) { i ->
        val p = px[i]
        val a = Color.alpha(p) / 255f
        (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) * a + 255f * (1 - a)
    }
    for (y in 0 until h) for (x in 0 until WIDTH) {
        val i = y * WIDTH + x
        val old = g[i]
        val new = if (old < 128f) 0f else 255f
        val e = old - new
        g[i] = new
        if (x + 1 < WIDTH) g[i + 1] += e * 7f / 16f
        if (y + 1 < h) {
            if (x > 0) g[i + WIDTH - 1] += e * 3f / 16f
            g[i + WIDTH] += e * 5f / 16f
            if (x + 1 < WIDTH) g[i + WIDTH + 1] += e * 1f / 16f
        }
    }
    return List(h) { y ->
        ByteArray(ROW_BYTES) { bi ->
            var v = 0
            for (k in 0 until 8) if (g[y * WIDTH + bi * 8 + k] < 128f) v = v or (1 shl k)
            v.toByte()
        }
    }
}

/** Рендер длинного текста кусками по ~1500 px, чтобы не раздувать память. */
fun renderTextRows(text: String, sizePx: Float): List<ByteArray> {
    val margin = 8
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sizePx }
    val t = text.ifEmpty { " " }
    val layout = StaticLayout.Builder.obtain(t, 0, t.length, paint, WIDTH - margin * 2).build()
    val rows = ArrayList<ByteArray>()
    var line = 0
    while (line < layout.lineCount) {
        val top = layout.getLineTop(line)
        var end = line
        while (end < layout.lineCount && layout.getLineBottom(end) - top <= 1500) end++
        if (end == line) end = line + 1
        val h = layout.getLineBottom(end - 1) - top
        val bmp = Bitmap.createBitmap(WIDTH, h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        c.translate(margin.toFloat(), -top.toFloat())
        layout.draw(c)
        rows += bitmapToRows(bmp)
        bmp.recycle()
        line = end
    }
    return rows
}

/** Поворот задания на 180° (если печатает вверх ногами). */
fun rotateRows(rows: List<ByteArray>): List<ByteArray> = rows.asReversed().map { r ->
    ByteArray(ROW_BYTES) { i ->
        (Integer.reverse(r[ROW_BYTES - 1 - i].toInt() and 0xFF) ushr 24).toByte()
    }
}
