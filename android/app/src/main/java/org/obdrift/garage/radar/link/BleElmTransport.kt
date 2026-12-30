package org.obdrift.garage.radar.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/** Line-oriented link to an ELM327-compatible adapter. */
interface ElmTransport {
    suspend fun connect(timeoutMs: Long = 20_000)

    /** Send one command, wait for the '>' prompt, return non-empty response lines. */
    suspend fun send(cmd: String, timeoutMs: Long = 2000): List<String>

    /**
     * False when the last [send] stopped waiting before the adapter's '>' prompt: the
     * adapter may still be working on it (a protocol search, a K-line bus init), and
     * any byte written now would interrupt it ("STOPPED") and lose the new command.
     */
    val synced: Boolean get() = true

    /**
     * Back to the adapter's prompt after a [send] that timed out: wait up to [timeoutMs]
     * for the late prompt (its answer is dropped), else interrupt the command with one
     * carriage return and wait for "STOPPED" and the prompt. False if the adapter never
     * comes back (the link is then closed and opened again).
     */
    suspend fun resync(timeoutMs: Long): Boolean = true

    fun close()
}

/** Wait after the interrupting carriage return of a [ElmTransport.resync] for the prompt. */
internal const val INTERRUPT_WAIT_MS = 1_500L

/** "SEARCHING...", "BUS INIT: ...OK" (with or without dots and spaces): progress, not an answer. */
private val PROGRESS = Regex("""^(SEARCHING\.*|BUS INIT:?[\s.]*OK)$""")

/** Split raw adapter output (up to the '>' prompt) into response lines. */
internal fun elmLines(text: String, cmd: String): List<String> =
    text.replace(">", "")
        .split('\r', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != cmd && !PROGRESS.matches(it.uppercase()) }

/**
 * ELM327 over BLE "UART" (cheap clones, vLinker, OBDLink CX...). Finds a
 * notify + write characteristic pair, preferring known adapter UUIDs.
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT first
class BleElmTransport(private val context: Context, private val device: BluetoothDevice) : ElmTransport {

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val rx = StringBuilder()
    @Volatile private var prompt = CompletableDeferred<Unit>()
    private val ready = CompletableDeferred<Unit>()
    private val lock = Mutex()
    /** Why the link is gone, once it was up: Android says it here only, writes to a dead link just go nowhere. */
    @Volatile private var lost: String? = null

    @Volatile var serviceUuid: String? = null
        private set
    @Volatile var matchedKnown: Boolean = false
        private set

    override suspend fun connect(timeoutMs: Long) {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        var ok = false
        try {
            // Never withTimeout: its exception is a cancellation, which ends the caller's retry loop
            // without a word (2026-12-28: "Connecting" for hours, every trigger ignored, a drive lost).
            ok = withTimeoutOrNull(timeoutMs) { ready.await() } != null
            if (!ok) throw IOException("no answer from ${device.address} over Bluetooth LE in ${timeoutMs / 1000} s")
        } finally {
            if (!ok) close()
        }
    }

    private fun checkLink() {
        lost?.let { throw IOException("the Bluetooth link to ${device.address} was lost ($it)") }
    }

    override fun close() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    override suspend fun send(cmd: String, timeoutMs: Long): List<String> = lock.withLock {
        val ch = writeChar ?: error("not connected")
        synchronized(rx) {
            rx.setLength(0)
            prompt = CompletableDeferred()
        }
        checkLink()
        write(ch, (cmd + "\r").toByteArray(Charsets.US_ASCII))
        synced = withTimeoutOrNull(timeoutMs) { prompt.await() } != null
        checkLink()
        elmLines(synchronized(rx) { rx.toString() }, cmd)
    }

    @Volatile override var synced: Boolean = true
        private set

    override suspend fun resync(timeoutMs: Long): Boolean = lock.withLock {
        checkLink()
        if (synced) return@withLock true
        val ch = writeChar ?: return@withLock false
        if (withTimeoutOrNull(timeoutMs) { prompt.await() } == null) {
            // Still busy: one carriage return interrupts it ("STOPPED", then the prompt).
            synchronized(rx) {
                rx.setLength(0)
                prompt = CompletableDeferred()
            }
            write(ch, "\r".toByteArray(Charsets.US_ASCII))
            synced = withTimeoutOrNull(INTERRUPT_WAIT_MS) { prompt.await() } != null
            checkLink()
            return@withLock synced
        }
        checkLink()
        synced = true
        true
    }

    private fun write(ch: BluetoothGattCharacteristic, bytes: ByteArray) {
        val g = gatt ?: error("not connected")
        val type = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        // Commands are short (< 20 bytes), so one write fits the default MTU.
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(ch, bytes, type)
        } else {
            @Suppress("DEPRECATION")
            run {
                ch.writeType = type
                ch.value = bytes
                g.writeCharacteristic(ch)
            }
        }
    }

    private fun onData(bytes: ByteArray) {
        synchronized(rx) {
            rx.append(String(bytes, Charsets.US_ASCII))
            if (rx.indexOf(">") >= 0) prompt.complete(Unit)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> g.discoverServices()
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (!ready.isCompleted) ready.completeExceptionally(IOException("disconnected ($status)"))
                    lost = "status $status"
                    prompt.complete(Unit)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val pair = pickCharacteristics(g)
            if (pair == null) {
                ready.completeExceptionally(IllegalStateException("no UART-like BLE service found"))
                return
            }
            val (notify, write) = pair
            writeChar = write
            g.setCharacteristicNotification(notify, true)
            val cccd = notify.getDescriptor(CCCD)
            if (cccd == null) {
                ready.complete(Unit)
                return
            }
            val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, value)
            } else {
                @Suppress("DEPRECATION")
                run {
                    cccd.value = value
                    g.writeDescriptor(cccd)
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid == CCCD) ready.complete(Unit)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onData(value)
        }

        @Deprecated("Called below API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                onData(c.value ?: return)
            }
        }
    }

    private fun pickCharacteristics(g: BluetoothGatt): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? =
        choose(g).also { chosen ->
            serviceUuid = chosen?.notify?.service?.uuid?.toString()
            matchedKnown = chosen?.known == true
        }?.let { it.notify to it.write }

    private data class Chosen(
        val notify: BluetoothGattCharacteristic,
        val write: BluetoothGattCharacteristic,
        val known: Boolean,
    )

    private fun choose(g: BluetoothGatt): Chosen? {
        // Known adapters first
        for ((svc, notifyId, writeId) in KNOWN) {
            val s = g.getService(svc) ?: continue
            val n = s.getCharacteristic(notifyId) ?: continue
            val w = s.getCharacteristic(writeId) ?: continue
            return Chosen(n, w, known = true)
        }
        // Generic: any non-standard service with notify + write
        for (s in g.services) {
            if (s.uuid.toString().startsWith("0000180")) continue // GAP/GATT/device info/battery
            val n = s.characteristics.firstOrNull { it.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 }
            val w = s.characteristics.firstOrNull {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            }
            if (n != null && w != null) {
                Log.i(TAG, "using generic BLE service ${s.uuid}")
                return Chosen(n, w, known = false)
            }
        }
        return null
    }

    companion object {
        private const val TAG = "BleElm"
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private fun u16(x: String) = UUID.fromString("0000$x-0000-1000-8000-00805f9b34fb")
        private val VLINKER = UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2")
        private val VLINKER_CH = UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f")
        private val KNOWN = listOf(
            Triple(VLINKER, VLINKER_CH, VLINKER_CH),
            Triple(u16("fff0"), u16("fff1"), u16("fff2")),
            Triple(u16("ffe0"), u16("ffe1"), u16("ffe1")),
        )
    }
}
