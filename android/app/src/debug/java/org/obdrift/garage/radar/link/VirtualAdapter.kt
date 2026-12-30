package org.obdrift.garage.radar.link

import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.obdrift.garage.radar.Adapter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Debug builds only: the virtual adapter named by the intent (tools/virtual_radar.py), "10.0.2.2:35000" from the emulator. */
internal fun virtualAdapter(i: Intent): Adapter? = i.getStringExtra("virtual")?.let { Adapter(it, Adapter.Kind.VIRTUAL) }

/** Buttons on the first page: the two cars as seen from the emulator. */
internal val virtualCars = listOf("Virtual car, reflector in place" to 35000, "Virtual car, no reflector" to 35001)
    .map { (label, port) -> label to Adapter("10.0.2.2:$port", Adapter.Kind.VIRTUAL) }

internal fun virtualLink(address: String): ElmTransport = TcpElmTransport(address.substringBefore(':'), address.substringAfter(':').toInt())

/** An ELM327 over TCP, from OBDrift. */
private class TcpElmTransport(private val host: String, private val port: Int) : ElmTransport {

    private var socket: Socket? = null
    private val lock = Mutex()

    override suspend fun connect(timeoutMs: Long): Unit = withContext(Dispatchers.IO) {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
            s.tcpNoDelay = true
        } catch (e: IOException) {
            runCatching { s.close() }
            throw IOException("could not reach the virtual adapter at $host:$port: ${e.message}", e)
        }
        socket = s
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
            val input = s.getInputStream()
            while (input.available() > 0) input.read() // drop stale bytes
            s.getOutputStream().apply {
                write((cmd + "\r").toByteArray(Charsets.US_ASCII))
                flush()
            }
            val buf = ByteArrayOutputStream()
            synced = readToPrompt(s, timeoutMs, buf)
            elmLines(buf.toString(Charsets.US_ASCII.name()), cmd)
        }
    }

    override suspend fun resync(timeoutMs: Long): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            if (synced) return@withContext true
            val s = socket ?: return@withContext false
            val sink = ByteArrayOutputStream()
            if (!readToPrompt(s, timeoutMs, sink)) {
                // Still busy: one carriage return interrupts it ("STOPPED", then the prompt).
                s.getOutputStream().apply { write('\r'.code); flush() }
                synced = readToPrompt(s, INTERRUPT_WAIT_MS, sink)
                return@withContext synced
            }
            synced = true
            true
        }
    }

    /** Read into [buf] until the '>' prompt (true) or [timeoutMs] (false). */
    private fun readToPrompt(s: Socket, timeoutMs: Long, buf: ByteArrayOutputStream): Boolean {
        val input = s.getInputStream()
        val deadline = System.currentTimeMillis() + timeoutMs
        s.soTimeout = READ_SLICE_MS
        while (System.currentTimeMillis() < deadline) {
            val b = try {
                input.read()
            } catch (_: SocketTimeoutException) {
                continue
            }
            if (b < 0) throw IOException("the virtual adapter closed the link")
            if (b == '>'.code) return true
            buf.write(b)
        }
        return false
    }

    private companion object {
        /** Each blocking read waits at most this long, so the command's own timeout holds. */
        const val READ_SLICE_MS = 20
    }
}
