package org.obdrift.garage.radar.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException

/** ELM327 / STN behind a USB cable (OBDLink EX, ELS27…) on the phone's USB port, through an OTG adapter if needed. */
class UsbElmTransport(private val context: Context, private val driver: UsbSerialDriver) : ElmTransport {
    private val usb = context.getSystemService(UsbManager::class.java)
    private var port: UsbSerialPort? = null
    private val lock = Mutex()

    @Volatile override var synced = true
        private set

    override suspend fun connect(timeoutMs: Long) {
        if (!usb.hasPermission(driver.device) && !askPermission()) throw IOException("USB access not allowed")
        withContext(Dispatchers.IO) {
            val p = driver.ports.first()
            port = p
            try {
                p.open(usb.openDevice(driver.device) ?: throw IOException("the USB device did not open"))
                runCatching { p.dtr = true; p.rts = true }
                // The usual speed once more at the end: a cable just plugged in may still be starting.
                (SPEEDS + SPEEDS.first()).firstOrNull { answersAt(p, it) } ?: throw IOException("no ELM327 answer over USB")
            } catch (e: Exception) {
                close()
                throw if (e is IOException) e else IOException(e)
            }
        }
    }

    /**
     * The cable does not say its speed: the right one is where "ATI" gets a name and the prompt. Asked twice:
     * the first ends whatever another speed left half written. Never a bare carriage return, which makes an
     * ELM327 run its last command again, and that may have been a start of the calibration.
     */
    private fun answersAt(p: UsbSerialPort, baud: Int): Boolean {
        if (runCatching { p.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE) }.isFailure) return false
        for (waitMs in listOf(400L, 800L)) {
            p.write("ATI\r".toByteArray(), WRITE_MS)
            val buf = ByteArrayOutputStream()
            val prompt = readToPrompt(p, waitMs, buf)
            val text = buf.toString("US-ASCII").uppercase()
            if (prompt && listOf("ELM", "STN", "OBD", "ELS").any { it in text }) return true
        }
        return false
    }

    override suspend fun send(cmd: String, timeoutMs: Long): List<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            val p = port ?: throw IOException("not connected")
            readToPrompt(p, 5, ByteArrayOutputStream()) // drop stale bytes
            p.write((cmd + "\r").toByteArray(Charsets.US_ASCII), WRITE_MS)
            val buf = ByteArrayOutputStream()
            synced = readToPrompt(p, timeoutMs, buf)
            elmLines(buf.toString("US-ASCII"), cmd)
        }
    }

    override suspend fun resync(timeoutMs: Long): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            val p = port ?: return@withContext false
            if (!synced) synced = readToPrompt(p, timeoutMs, ByteArrayOutputStream())
            if (!synced) {
                p.write("\r".toByteArray(), WRITE_MS)
                synced = readToPrompt(p, INTERRUPT_WAIT_MS, ByteArrayOutputStream())
            }
            synced
        }
    }

    override fun close() {
        runCatching { port?.close() }
        port = null
    }

    /** Read into [buf] until the '>' prompt (true) or [timeoutMs] (false). A cable pulled out throws. */
    private fun readToPrompt(p: UsbSerialPort, timeoutMs: Long, buf: ByteArrayOutputStream): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        val b = ByteArray(maxOf(p.readEndpoint.maxPacketSize, 64))
        while (true) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return false
            val n = p.read(b, left.toInt().coerceIn(1, 200))
            for (i in 0 until n) if (b[i] == '>'.code.toByte()) return true else buf.write(b[i].toInt())
        }
    }

    private suspend fun askPermission(): Boolean {
        val answer = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { answer.complete(usb.hasPermission(driver.device)) }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            // Mutable: Android writes its answer in it. It names this app, so nobody else can get it.
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            usb.requestPermission(driver.device, PendingIntent.getBroadcast(context, 0, Intent(ACTION).setPackage(context.packageName), flags))
            return withTimeoutOrNull(60_000) { answer.await() } ?: false
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    companion object {
        private const val ACTION = "org.obdrift.garage.radar.USB_PERMISSION"
        private const val WRITE_MS = 1000
        private const val FTDI = 0x0403
        /** OBDLink's default first, then the usual ELM327 and ELS27 ones. */
        private val SPEEDS = listOf(115_200, 38_400, 500_000, 9_600, 2_000_000)

        fun plugged(context: Context): List<UsbSerialDriver> =
            context.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty().mapNotNull { d ->
                runCatching { UsbSerialProber.getDefaultProber().probeDevice(d) }.getOrNull()
                    // An FTDI chip with its maker's own product number.
                    ?: if (d.vendorId == FTDI) runCatching { FtdiSerialDriver(d) }.getOrNull() else null
            }
    }
}
