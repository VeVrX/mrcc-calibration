package org.obdrift.garage.radar.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID

/**
 * ELM327 / STN over Bluetooth Classic serial port profile (SPP).
 * OBDLink MX, MX+ and LX, and most cheap "ELM327 Bluetooth" dongles.
 *
 * The adapter must be paired first in Android's Bluetooth settings
 * (OBDLink MX: press the adapter's Connect button to allow pairing).
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT first
class ClassicElmTransport(private val device: BluetoothDevice) : ElmTransport {

    private var socket: BluetoothSocket? = null
    private val lock = Mutex()

    override suspend fun connect(timeoutMs: Long): Unit = withContext(Dispatchers.IO) {
        val s = device.createRfcommSocketToServiceRecord(SPP)
        // Kept before it connects: [close] ends the attempt when the owner stops it or picks another adapter.
        socket = s
        try {
            s.connect() // blocking; fails on its own after the stack's page timeout
        } catch (e: IOException) {
            runCatching { s.close() }
            socket = null
            throw IOException("could not open serial link to ${device.address}: ${e.message}", e)
        }
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    @Volatile override var synced: Boolean = true
        private set

    override suspend fun send(cmd: String, timeoutMs: Long): List<String> = lock.withLock {
        withContext(Dispatchers.IO) {
            val s = socket ?: error("not connected")
            val input = s.inputStream
            while (input.available() > 0) input.read() // drop stale bytes
            s.outputStream.apply {
                write((cmd + "\r").toByteArray(Charsets.US_ASCII))
                flush()
            }
            val buf = ByteArrayOutputStream()
            synced = readToPrompt(input, timeoutMs, buf)
            elmLines(buf.toString(Charsets.US_ASCII.name()), cmd)
        }
    }

    override suspend fun resync(timeoutMs: Long): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            if (synced) return@withContext true
            val s = socket ?: return@withContext false
            val sink = ByteArrayOutputStream()
            if (!readToPrompt(s.inputStream, timeoutMs, sink)) {
                // Still busy: one carriage return interrupts it ("STOPPED", then the prompt).
                s.outputStream.apply { write('\r'.code); flush() }
                synced = readToPrompt(s.inputStream, INTERRUPT_WAIT_MS, sink)
                return@withContext synced
            }
            synced = true
            true
        }
    }

    /** Read into [buf] until the '>' prompt (true) or [timeoutMs] (false). */
    private fun readToPrompt(input: java.io.InputStream, timeoutMs: Long, buf: ByteArrayOutputStream): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (input.available() > 0) {
                val b = input.read()
                if (b < 0) return false
                if (b == '>'.code) return true
                buf.write(b)
            } else {
                Thread.sleep(5)
            }
        }
        return false
    }

    companion object {
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    }
}
