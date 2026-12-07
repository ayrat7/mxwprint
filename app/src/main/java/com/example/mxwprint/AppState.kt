package com.example.mxwprint

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class AppState(private val ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = ctx.getSharedPreferences("mxw", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())

    val toast = ToastState()
    val logs = mutableStateListOf<String>()
    private val printer = MxwPrinter(ctx) { line ->
        ui.post { logs.add(line); if (logs.size > 300) logs.removeAt(0) }
    }

    // навигация и состояние принтера
    var tab by mutableIntStateOf(0)
    var connected by mutableStateOf(false)
    var connecting by mutableStateOf(false)
    var battery by mutableIntStateOf(-1)
    var printing by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)

    // содержимое
    var text by mutableStateOf("")
    var fontSize by mutableFloatStateOf(32f)
    var image by mutableStateOf<Bitmap?>(null)
    var doc by mutableStateOf<LoadedDoc?>(null)
    var docLoading by mutableStateOf(false)
    var from by mutableStateOf("1")
    var to by mutableStateOf("1")
    var ocrBusy by mutableStateOf(false)

    // настройки
    var intensity by mutableFloatStateOf(prefs.getFloat("intensity", 60f))
    var sendIntensity by mutableStateOf(prefs.getBoolean("sendInt", true))
    var rotate by mutableStateOf(prefs.getBoolean("rotate", false))

    private var lastErr = 0
    private var lowWarned = false

    init {
        L.lang = prefs.getString("lang", null) ?: if (Locale.getDefault().language == "ru") "ru" else "en"
        printer.onDisconnected = {
            scope.launch {
                connected = false; battery = -1
                toast.show(tr("Принтер отключился", "Printer disconnected"),
                    tr("Возможно, он выключился или далеко", "It may be off or out of range"), ToastKind.WARN)
            }
        }
        // фоновый опрос: бумага, заряд, перегрев
        scope.launch {
            while (true) {
                delay(10000)
                if (connected && !printing) refreshStatus()
            }
        }
    }

    fun save() {
        prefs.edit().putFloat("intensity", intensity).putBoolean("sendInt", sendIntensity)
            .putBoolean("rotate", rotate).putString("lang", L.lang).apply()
    }

    fun errText(code: Int) = when (code) {
        1 -> tr("Закончилась бумага", "Out of paper")
        2 -> tr("Открыта крышка", "Cover is open")
        3 -> tr("Принтер перегрелся", "Printer is overheated")
        4 -> tr("Низкий заряд батареи", "Low battery")
        -1 -> tr("Принтер отклонил задание", "Printer rejected the job")
        else -> tr("Ошибка принтера (код $code)", "Printer error (code $code)")
    }

    fun connect() {
        if (connecting) return
        scope.launch {
            connecting = true
            val ok = printer.connect()
            connecting = false
            connected = ok
            if (ok) {
                toast.show(tr("Принтер подключён", "Printer connected"), "MXW01", ToastKind.OK)
                refreshStatus()
            } else {
                toast.show(tr("Не удалось подключиться", "Could not connect"),
                    tr("Включите принтер и закройте Fun Print", "Turn the printer on and close Fun Print"), ToastKind.ERROR)
            }
        }
    }

    fun disconnect() { printer.disconnect(); connected = false; battery = -1 }

    fun checkStatus() {
        if (!connected) { toast.show(tr("Принтер не подключён", "Printer not connected"), kind = ToastKind.WARN); return }
        scope.launch {
            val st = printer.status()
            if (st == null) toast.show(tr("Принтер не отвечает", "Printer not responding"), kind = ToastKind.WARN)
            else { handleStatus(st); toast.show(tr("Заряд: ${st.battery}%", "Battery: ${st.battery}%"), kind = ToastKind.INFO) }
        }
    }

    private suspend fun refreshStatus() {
        val st = printer.status() ?: return
        handleStatus(st)
    }

    private fun handleStatus(st: PStatus) {
        battery = st.battery
        if (st.error != 0 && st.error != lastErr) {
            toast.show(errText(st.error), tr("Проверьте принтер", "Check the printer"), ToastKind.ERROR)
        }
        lastErr = st.error
        if (st.battery in 1..20 && !lowWarned) {
            lowWarned = true
            toast.show(tr("Мало заряда", "Low battery"), "${st.battery}%", ToastKind.WARN)
        }
        if (st.battery > 25) lowWarned = false
    }

    private fun printRows(build: () -> List<ByteArray>) {
        if (!connected) {
            toast.show(tr("Сначала подключите принтер", "Connect the printer first"), kind = ToastKind.WARN)
            tab = 0; return
        }
        if (printing) return
        scope.launch {
            printing = true; progress = 0f
            try {
                var rows = withContext(Dispatchers.Default) { build() }
                if (rows.isEmpty()) error(tr("Нечего печатать", "Nothing to print"))
                if (rotate) rows = rotateRows(rows)
                rows = rows + blankRows(40)
                printer.print(rows, intensity.toInt(), sendIntensity) { progress = it }
                toast.show(tr("Готово", "Done"), tr("Печать завершена", "Printing finished"), ToastKind.OK)
            } catch (e: PrinterError) {
                toast.show(errText(e.code), kind = ToastKind.ERROR)
            } catch (e: TimeoutCancellationException) {
                toast.show(tr("Принтер не отвечает", "Printer not responding"),
                    tr("Смотрите журнал на вкладке «Принтер»", "See the log on the Printer tab"), ToastKind.ERROR)
            } catch (e: Exception) {
                logs.add("print error: ${e.message}")
                toast.show(tr("Ошибка печати", "Print error"), e.message ?: "", ToastKind.ERROR)
            }
            printing = false
        }
    }

    fun printText() {
        if (text.isBlank()) { toast.show(tr("Введите текст", "Enter some text"), kind = ToastKind.WARN); return }
        val t = text; val f = fontSize
        printRows { renderTextRows(t, f) }
    }

    fun printImage() {
        val b = image ?: return
        printRows { bitmapToRows(b) }
    }

    fun printDoc() {
        val d = doc ?: return
        val a = from.toIntOrNull() ?: 1
        val b = to.toIntOrNull() ?: d.pages
        val f = fontSize
        printRows { docRows(ctx, d, a, b, f) }
    }

    fun openImage(uri: Uri) {
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { try { decodeBitmap(ctx, uri) } catch (e: Exception) { null } }
            if (bmp == null) toast.show(tr("Не удалось открыть картинку", "Could not open the image"), kind = ToastKind.ERROR)
            else image = bmp
        }
    }

    fun openDoc(uri: Uri) {
        scope.launch {
            docLoading = true
            val d = try { loadDoc(ctx, uri) } catch (e: Exception) { null }
            docLoading = false
            if (d == null) {
                toast.show(tr("Не удалось открыть файл", "Could not open the file"), kind = ToastKind.ERROR)
            } else {
                doc = d; from = "1"; to = d.pages.toString()
            }
        }
    }

    fun runOcr() {
        val b = image ?: return
        if (ocrBusy) return
        scope.launch {
            ocrBusy = true
            try {
                if (!Ocr.hasData(ctx)) {
                    toast.show(tr("Загружаю языки для OCR", "Downloading OCR languages"),
                        tr("Один раз, около 8 МБ", "One time, about 8 MB"), ToastKind.INFO)
                }
                if (!Ocr.ensureData(ctx)) {
                    toast.show(tr("Не удалось скачать данные OCR", "Could not download OCR data"),
                        tr("Нужен интернет", "Internet is required"), ToastKind.ERROR)
                } else {
                    val txt = Ocr.recognize(ctx, b).trim()
                    if (txt.isBlank()) {
                        toast.show(tr("Текст не найден", "No text found"), kind = ToastKind.WARN)
                    } else {
                        text = txt; tab = 2
                        toast.show(tr("Текст распознан", "Text recognized"), tr("Можно править и печатать", "You can edit and print it"), ToastKind.OK)
                    }
                }
            } catch (e: Throwable) {
                toast.show(tr("Ошибка OCR", "OCR error"), e.message ?: "", ToastKind.ERROR)
            }
            ocrBusy = false
        }
    }
}
