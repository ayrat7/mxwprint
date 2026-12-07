package com.example.mxwprint

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private fun uuid(s: String) = UUID.fromString("0000$s-0000-1000-8000-00805f9b34fb")
private val CTRL = uuid("ae01")   // команды
private val NOTIFY = uuid("ae02") // ответы принтера
private val DATA = uuid("ae03")   // данные картинки
private val CCCD = uuid("2902")

fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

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

class PrinterError(val code: Int) : Exception("printer error $code")
class PStatus(val battery: Int, val state: Int, val error: Int)

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class MxwPrinter(private val ctx: Context, private val log: (String) -> Unit) {
    var onDisconnected: (() -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var ctrl: BluetoothGattCharacteristic? = null
    private var data: BluetoothGattCharacteristic? = null
    private val events = Channel<String>(Channel.UNLIMITED)
    private val notes = Channel<ByteArray>(Channel.UNLIMITED)
    private val lock = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val discovering = AtomicBoolean(false)
    @Volatile private var alive = false
    @Volatile private var mtu = 23

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("gatt state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestMtu(247)
                // если MTU-колбэк не придёт, запускаем поиск сервисов сами
                main.postDelayed({ if (!discovering.getAndSet(true)) g.discoverServices() }, 1500)
            } else {
                events.trySend("disconnected")
                if (alive) { alive = false; onDisconnected?.invoke() }
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) {
            mtu = m; log("mtu=$m")
            if (!discovering.getAndSet(true)) g.discoverServices()
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.trySend("services") }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { events.trySend("desc") }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { log("<- " + hex(it)); notes.trySend(it) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) {
            log("<- " + hex(v)); notes.trySend(v)
        }
    }

    private suspend fun await(name: String, ms: Long) = withTimeout(ms) {
        while (true) {
            val e = events.receive()
            if (e == name) break
            if (e == "disconnected") error("disconnected")
        }
    }

    suspend fun connect(): Boolean {
        disconnect()
        val mgr = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = mgr.adapter
        if (adapter == null || !adapter.isEnabled) { log("Bluetooth off"); return false }
        val scanner = adapter.bluetoothLeScanner ?: return false
        val found = CompletableDeferred<BluetoothDevice>()
        val scanCb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val n = r.scanRecord?.deviceName ?: r.device.name ?: return
                if (n.startsWith("MXW", ignoreCase = true)) found.complete(r.device)
            }
            override fun onScanFailed(errorCode: Int) { log("scan failed $errorCode") }
        }
        scanner.startScan(scanCb)
        val dev = try { withTimeout(12000) { found.await() } } catch (e: Exception) { null }
        scanner.stopScan(scanCb)
        if (dev == null) { log("MXW not found"); return false }
        log("found ${dev.address}")

        discovering.set(false)
        while (events.tryReceive().isSuccess) { }
        gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        return try {
            await("services", 12000)
            val g = gatt ?: error("no gatt")
            g.services.forEach { s -> log("svc ${s.uuid} " + s.characteristics.joinToString { it.uuid.toString().substring(4, 8) }) }
            val svc = g.services.firstOrNull { it.getCharacteristic(CTRL) != null } ?: error("service AE30 not found")
            ctrl = svc.getCharacteristic(CTRL)
            data = svc.getCharacteristic(DATA)
            val n = svc.getCharacteristic(NOTIFY) ?: error("AE02 not found")
            g.setCharacteristicNotification(n, true)
            val d = n.getDescriptor(CCCD) ?: error("CCCD not found")
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
            await("desc", 5000)
            alive = true
            log("connected")
            true
        } catch (e: Exception) {
            log("connect error: ${e.message}")
            disconnect()
            false
        }
    }

    fun disconnect() {
        alive = false
        gatt?.let { it.disconnect(); it.close() }
        gatt = null; ctrl = null; data = null
    }

    private suspend fun write(c: BluetoothGattCharacteristic, bytes: ByteArray) {
        val g = gatt ?: error("not connected")
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        c.value = bytes
        var tries = 0
        while (!g.writeCharacteristic(c)) {
            if (++tries > 100) error("write failed")
            delay(10)
        }
        delay(10)
    }

    private fun drainNotes() { while (notes.tryReceive().isSuccess) { } }

    /** Ждёт уведомление с командой cmd и возвращает его payload. */
    private suspend fun waitNote(cmd: Int): ByteArray {
        while (true) {
            val d = notes.receive()
            if (d.size >= 7 && d[0] == 0x22.toByte() && d[1] == 0x21.toByte() && (d[2].toInt() and 0xFF) == cmd) {
                val len = (d[4].toInt() and 0xFF) or ((d[5].toInt() and 0xFF) shl 8)
                return d.copyOfRange(6, minOf(d.size, 6 + len))
            }
        }
    }

    private suspend fun queryStatus(): PStatus? {
        val c = ctrl ?: return null
        drainNotes()
        write(c, packet(0xA1, byteArrayOf(0)))
        val p = try { withTimeout(2500) { waitNote(0xA1) } } catch (e: TimeoutCancellationException) {
            log("status timeout"); return null
        }
        log("status payload: " + hex(p))
        if (p.size < 13) return null
        val flag = p[12].toInt() and 0xFF
        val err = when {
            flag == 0 -> 0
            p.size > 13 -> p[13].toInt() and 0xFF
            else -> 255
        }
        return PStatus(p[9].toInt() and 0xFF, p[6].toInt() and 0xFF, err)
    }

    /** Статус для фонового опроса; если идёт печать — пропускаем. */
    suspend fun status(): PStatus? {
        if (!lock.tryLock()) return null
        try { return queryStatus() } finally { lock.unlock() }
    }

    suspend fun print(rows: List<ByteArray>, intensity: Int, sendIntensity: Boolean, onProgress: (Float) -> Unit) {
        lock.withLock {
            val c = ctrl ?: error("not connected")
            val d = data ?: error("not connected")
            if (rows.size > 60000) error("too many lines")
            queryStatus()?.let { if (it.error != 0) log("pre-print status flag=${it.error} (ignored)") }
            if (sendIntensity) write(c, packet(0xA2, byteArrayOf(intensity.coerceIn(0, 100).toByte())))
            val n = rows.size
            write(c, packet(0xA9, byteArrayOf((n and 0xFF).toByte(), (n shr 8).toByte(), 0x30, 0x00)))
            val resp = withTimeout(5000) { waitNote(0xA9) }
            if (resp.isNotEmpty() && resp[0].toInt() == 1) throw PrinterError(-1)

            val all = ByteArray(n * ROW_BYTES)
            rows.forEachIndexed { i, r -> System.arraycopy(r, 0, all, i * ROW_BYTES, ROW_BYTES) }
            val chunk = minOf(180, mtu - 3).coerceAtLeast(20)
            var off = 0
            while (off < all.size) {
                val end = minOf(all.size, off + chunk)
                write(d, all.copyOfRange(off, end))
                off = end
                onProgress(0.95f * off / all.size)
            }
            write(c, packet(0xAD, byteArrayOf(0)))
            withTimeout(120000) { waitNote(0xAA) }
            onProgress(1f)
        }
    }
}
