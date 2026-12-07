package com.example.mxwprint

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** OCR на Tesseract. Языковые данные (rus, eng) качаются один раз при первом запуске. */
object Ocr {
    private fun dataDir(ctx: Context) = File(ctx.filesDir, "tessdata").apply { mkdirs() }

    fun hasData(ctx: Context) = listOf("rus", "eng").all { File(dataDir(ctx), "$it.traineddata").length() > 100_000 }

    suspend fun ensureData(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            for (lang in listOf("rus", "eng")) {
                val f = File(dataDir(ctx), "$lang.traineddata")
                if (f.length() > 100_000) continue
                val url = URL("https://github.com/tesseract-ocr/tessdata_fast/raw/main/$lang.traineddata")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.instanceFollowRedirects = true
                val tmp = File(f.path + ".tmp")
                conn.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                tmp.renameTo(f)
            }
            true
        } catch (e: Exception) { false }
    }

    suspend fun recognize(ctx: Context, bmp: Bitmap): String = withContext(Dispatchers.Default) {
        val api = TessBaseAPI()
        try {
            if (!api.init(ctx.filesDir.absolutePath, "rus+eng")) error("OCR init failed")
            api.setImage(bmp)
            api.getUTF8Text() ?: ""
        } finally {
            api.recycle()
        }
    }
}
