package com.example.mxwprint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream

enum class Kind { PDF, TEXT, IMAGE }

class LoadedDoc(
    val name: String,
    val kind: Kind,
    val uri: Uri,
    val pages: Int = 1,
    val text: String? = null,
    val bitmap: Bitmap? = null,
)

fun decodeBitmap(ctx: Context, uri: Uri, maxSide: Int = 2400): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / sample > maxSide) sample *= 2
    val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) } ?: return null
    val orientation = try {
        ctx.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (e: Exception) { ExifInterface.ORIENTATION_NORMAL }
    val deg = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (deg == 0f) return bmp
    val m = Matrix().apply { postRotate(deg) }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
}

private fun queryName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (i >= 0 && c.moveToFirst()) c.getString(i) else null
    } ?: "file"

private fun xmlToText(xml: String): String = xml
    .replace("</w:p>", "\n").replace("</text:p>", "\n").replace("</text:h>", "\n")
    .replace("<w:tab/>", "\t").replace("<w:br/>", "\n")
    .replace(Regex("<[^>]+>"), "")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
    .replace("&apos;", "'").replace("&amp;", "&")

private fun zipEntryText(ctx: Context, uri: Uri, entry: String): String {
    ctx.contentResolver.openInputStream(uri)?.use { ins ->
        ZipInputStream(ins).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (e.name == entry) return xmlToText(z.readBytes().toString(Charsets.UTF_8))
                e = z.nextEntry
            }
        }
    }
    return ""
}

suspend fun loadDoc(ctx: Context, uri: Uri): LoadedDoc? = withContext(Dispatchers.IO) {
    val name = queryName(ctx, uri)
    val mime = ctx.contentResolver.getType(uri) ?: ""
    val ext = name.substringAfterLast('.', "").lowercase()
    when {
        mime == "application/pdf" || ext == "pdf" -> {
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext null
            pfd.use { PdfRenderer(it).use { r -> LoadedDoc(name, Kind.PDF, uri, pages = r.pageCount) } }
        }
        mime.startsWith("image/") -> decodeBitmap(ctx, uri)?.let { LoadedDoc(name, Kind.IMAGE, uri, bitmap = it) }
        ext == "docx" || mime.contains("wordprocessingml") ->
            LoadedDoc(name, Kind.TEXT, uri, text = zipEntryText(ctx, uri, "word/document.xml"))
        ext == "odt" || mime.contains("opendocument.text") ->
            LoadedDoc(name, Kind.TEXT, uri, text = zipEntryText(ctx, uri, "content.xml"))
        else -> {
            val t = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            t?.let { LoadedDoc(name, Kind.TEXT, uri, text = it) }
        }
    }
}

/** Превращает документ (или диапазон страниц PDF) в строки для печати. */
fun docRows(ctx: Context, doc: LoadedDoc, from: Int, to: Int, fontSize: Float): List<ByteArray> =
    when (doc.kind) {
        Kind.TEXT -> renderTextRows(doc.text ?: "", fontSize)
        Kind.IMAGE -> bitmapToRows(doc.bitmap!!)
        Kind.PDF -> {
            val rows = ArrayList<ByteArray>()
            val pfd = ctx.contentResolver.openFileDescriptor(doc.uri, "r") ?: error("open failed")
            pfd.use {
                PdfRenderer(it).use { r ->
                    val a = from.coerceIn(1, r.pageCount)
                    val b = to.coerceIn(a, r.pageCount)
                    for (i in (a - 1) until b) {
                        r.openPage(i).use { page ->
                            val w = WIDTH * 2
                            val h = (w * page.height / page.width.toFloat()).toInt().coerceAtLeast(1)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            rows += bitmapToRows(bmp)
                            bmp.recycle()
                        }
                        rows += blankRows(16)
                    }
                }
            }
            rows
        }
    }
