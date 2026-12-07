package com.example.mxwprint

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.UUID

// ============================================================
//  Принтер MXW01 (BLE). Протокол восстановлен по открытым
//  реверс-проектам — НЕ проверен на железе. Если печать идёт
//  зеркально/негативом — поменяйте LSB_FIRST / INVERT ниже.
// ============================================================

private const val WIDTH = 384          // точек в строке
private const val LSB_FIRST = true     // порядок битов в байте
private const val INVERT = false       // инверсия чёрного/белого

private fun uuid(s: String) = UUID.fromString("0000$s-0000-1000-8000-00805f9b34fb")
private val CTRL = uuid("ae01")   // команды (write)
private val NOTIFY = uuid("ae02") // ответы (notify)
private val DATA = uuid("ae03")   // данные картинки (write)
private val CCCD = uuid("2902")

private fun crc8(d: ByteArray): Byte {
    var c = 0
    for (b in d) {
        c = c xor (b.toInt() and 0xFF)
        repeat(8) { c = if (c and 0x80 != 0) (c shl 1) xor 0x07 else c shl 1; c = c and 0xFF }
    }
    return c.toByte()
}

private fun packet(cmd: Int, payload: ByteArray): ByteArray =
    byteArrayOf(0x22, 0x21, cmd.toByte(), 0, (payload.size and 0xFF).toByte(), (payload.size shr 8).toByte()) +
        payload + byteArrayOf(crc8(payload), 0xFF.toByte())

@SuppressLint("MissingPermission")
class MxwPrinter(private val ctx: Context) {
    private var gatt: BluetoothGatt? = null
    private var ctrl: BluetoothGattCharacteristic? = null
    private var data: BluetoothGattCharacteristic? = null
    private val events = Channel<String>(Channel.UNLIMITED)   // служебные события GATT
    private val notes = Channel<ByteArray>(Channel.UNLIMITED) // уведомления принтера
    private var mtu = 23

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, s: Int, n: Int) {
            if (n == BluetoothProfile.STATE_CONNECTED) g.requestMtu(247)
            else events.trySend("disconnected")
        }
        override fun onMtuChanged(g: BluetoothGatt, m: Int, s: Int) { mtu = m; g.discoverServices() }
        override fun onServicesDiscovered(g: BluetoothGatt, s: Int) { events.trySend("services") }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, s: Int) { events.trySend("desc") }
        @Deprecated("old API") override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { notes.trySend(it) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) {
            notes.trySend(v)
        }
    }

    private suspend fun await(name: String, ms: Long = 8000) =
        withTimeout(ms) { while (events.receive() != name) { } }

    /** Ищет MXW01 и подключается. Закройте оригинальное приложение — оно держит соединение. */
    suspend fun connect(): Boolean {
        val mgr = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val found = CompletableDeferred<BluetoothDevice>()
        val scanner = mgr.adapter.bluetoothLeScanner
        val scanCb = object : ScanCallback() {
            override fun onScanResult(t: Int, r: ScanResult) {
                if (r.device.name?.startsWith("MXW01") == true) found.complete(r.device)
            }
        }
        scanner.startScan(scanCb)
        val dev = try { withTimeout(10000) { found.await() } } catch (e: Exception) { null }
        scanner.stopScan(scanCb)
        dev ?: return false
        gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        return try {
            await("services")
            val svc = gatt!!.services.first { it.characteristics.any { c -> c.uuid == CTRL } }
            ctrl = svc.getCharacteristic(CTRL); data = svc.getCharacteristic(DATA)
            val n = svc.getCharacteristic(NOTIFY)
            gatt!!.setCharacteristicNotification(n, true)
            val d = n.getDescriptor(CCCD)
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt!!.writeDescriptor(d)
            await("desc")
            true
        } catch (e: Exception) { false }
    }

    fun disconnect() { gatt?.close(); gatt = null }

    private suspend fun write(c: BluetoothGattCharacteristic, bytes: ByteArray) {
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        c.value = bytes
        gatt!!.writeCharacteristic(c)
        delay(12)
    }

    private suspend fun waitNote(cmd: Int, ms: Long) = withTimeout(ms) {
        while (true) { val p = notes.receive(); if (p.size > 2 && (p[2].toInt() and 0xFF) == cmd) break }
    }

    /** rows — строки по WIDTH/8 байт. intensity 0..100 */
    suspend fun print(rows: List<ByteArray>, intensity: Int) {
        val c = ctrl ?: error("Не подключено"); val d = data ?: error("Не подключено")
        write(c, packet(0xA2, byteArrayOf(intensity.coerceIn(0, 100).toByte())))
        write(c, packet(0xA9, byteArrayOf((rows.size and 0xFF).toByte(), (rows.size shr 8).toByte(), 0x30, 0x00)))
        waitNote(0xA9, 5000)
        val all = rows.fold(ByteArray(0)) { a, b -> a + b }
        val chunk = (mtu - 3).coerceAtLeast(20)
        all.toList().chunked(chunk).forEach { write(d, it.toByteArray()) }
        write(c, packet(0xAD, byteArrayOf(0x00)))
        waitNote(0xAA, 60000) // печать завершена
    }
}

// ---------------- Обработка изображения ----------------

/** Масштаб до 384 px + дизеринг Флойда–Стейнберга → строки по 48 байт */
fun bitmapToRows(src: Bitmap): List<ByteArray> {
    val h = (src.height * WIDTH.toFloat() / src.width).toInt().coerceAtLeast(1)
    val bmp = Bitmap.createScaledBitmap(src, WIDTH, h, true)
    val g = Array(h) { y -> FloatArray(WIDTH) { x ->
        val p = bmp.getPixel(x, y)
        val a = Color.alpha(p) / 255f
        (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) * a + 255f * (1 - a)
    } }
    for (y in 0 until h) for (x in 0 until WIDTH) {
        val old = g[y][x]; val new = if (old < 128) 0f else 255f; val e = old - new
        g[y][x] = new
        if (x + 1 < WIDTH) g[y][x + 1] += e * 7 / 16
        if (y + 1 < h) {
            if (x > 0) g[y + 1][x - 1] += e * 3 / 16
            g[y + 1][x] += e * 5 / 16
            if (x + 1 < WIDTH) g[y + 1][x + 1] += e * 1 / 16
        }
    }
    return List(h) { y ->
        ByteArray(WIDTH / 8) { bi ->
            var v = 0
            for (k in 0 until 8) {
                var black = g[y][bi * 8 + k] < 128
                if (INVERT) black = !black
                if (black) v = v or (if (LSB_FIRST) 1 shl k else 0x80 shr k)
            }
            v.toByte()
        }
    }
}

fun renderText(text: String, sizePx: Float): Bitmap {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sizePx }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, WIDTH)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
    val bmp = Bitmap.createBitmap(WIDTH, layout.height + 16, Bitmap.Config.ARGB_8888)
    Canvas(bmp).apply { drawColor(Color.WHITE); translate(0f, 8f); layout.draw(this) }
    return bmp
}

// ---------------- Интерфейс ----------------

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface { App() } } }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val printer = remember { MxwPrinter(ctx) }
    var status by remember { mutableStateOf("Не подключено") }
    var connected by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var intensity by remember { mutableFloatStateOf(60f) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { image = ctx.contentResolver.openInputStream(it).use { s -> BitmapFactory.decodeStream(s) } }
    }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scope.launch {
            status = "Поиск принтера…"
            connected = printer.connect()
            status = if (connected) "Подключено: MXW01" else "Принтер не найден. Включите его и закройте Fun Print"
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Мини-принтер MXW01", style = MaterialTheme.typography.headlineSmall)
        Text(status)
        Button(onClick = {
            perms.launch(
                if (Build.VERSION.SDK_INT >= 31)
                    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            )
        }) { Text(if (connected) "Подключиться заново" else "Подключить принтер") }

        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Текст для печати") })
        OutlinedButton(onClick = { pick.launch("image/*") }) { Text("Выбрать изображение") }
        image?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 240.dp))
        }
        Text("Плотность печати: ${intensity.toInt()}")
        Slider(intensity, { intensity = it }, valueRange = 1f..100f)

        Button(
            enabled = connected && !busy && (text.isNotBlank() || image != null),
            onClick = {
                scope.launch {
                    busy = true; status = "Печать…"
                    try {
                        val rows = withContext(Dispatchers.Default) {
                            val parts = mutableListOf<Bitmap>()
                            if (text.isNotBlank()) parts += renderText(text, 36f)
                            image?.let { parts += it }
                            parts.flatMap { bitmapToRows(it) }
                        }
                        printer.print(rows, intensity.toInt())
                        status = "Готово"
                    } catch (e: Exception) { status = "Ошибка печати: ${e.message}" }
                    busy = false
                }
            }
        ) { Text("Печать") }
    }
}
