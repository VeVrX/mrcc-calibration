package org.obdrift.garage.radar

import kotlinx.coroutines.delay
import org.obdrift.garage.radar.link.ElmTransport

/**
 * A car that is not there, to look around the app and to test it. Its answers are the ones the
 * owner's Mazda gave on 2026-12-29, and it keeps that radar's rule: with a
 * deviated-axis code, a routine starts only within [windowMs] of the clear. [now] and [wait] let a test run without waiting.
 */
class DemoCar(
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
    private val windowMs: Long = 5000,
) : ElmTransport {
    var rpm = 0
    var speed = 0
    var volts = 12.2
    var targetInPlace = true
    var hardware = "GHP9-67Y1X-G"
    var software = "GHP9-67Y10---44"
    var faulty = true
    /** False: the radar refuses to list its codes. */
    var listsCodes = true
    val sent = mutableListOf<String>()

    private var clearedAt: Long? = null
    private var polls = 0
    private var routine = ""
    private var ecu = ""

    override suspend fun connect(timeoutMs: Long) = wait(600)
    override fun close() {}

    override suspend fun send(cmd: String, timeoutMs: Long): List<String> {
        sent += cmd
        wait(60)
        return when {
            cmd == "ATZ" || cmd == "ATI" -> listOf("ELM327 v1.4b")
            cmd == "STI" -> listOf("STN1151 v5.6.19")
            cmd.startsWith("ATSH") -> { ecu = cmd.drop(4); listOf("OK") }
            cmd.startsWith("AT") -> listOf("OK")
            cmd == "3E 80 0" -> emptyList()
            ecu == "7E0" -> when (cmd) {
                "010C" -> listOf("7E8 04 41 0C %02X %02X".format((rpm * 4) shr 8, (rpm * 4) and 0xFF))
                "010D" -> listOf("7E8 03 41 0D %02X".format(speed))
                else -> listOf("NO DATA")
            }
            else -> radar(cmd)
        }
    }

    private fun radar(cmd: String): List<String> = when (cmd) {
        "22F113" -> part("62 F1 13", hardware)
        "22F188" -> part("62 F1 88", software)
        "22D111" -> listOf("76C 04 62 D1 11 %02X".format((volts * 10).toInt()))
        "22DC74" -> listOf(if (targetInPlace) "76C 05 62 DC 74 00 32" else "76C 05 62 DC 74 0C CC")
        "22DC76", "22DC77" -> listOf("76C 04 62 DC ${cmd.takeLast(2)} 02")
        "1902FF" -> listOf(if (!listsCodes) "76C 03 7F 19 22" else if (faulty) "76C 07 59 02 CA 5A 67 78 8A" else "76C 03 59 02 CA")
        "14FFFFFF" -> { clearedAt = now(); listOf("76C 03 7F 14 78", "76C 01 54") }
        "1003", "1001" -> listOf("76C 06 50 ${cmd.takeLast(2)} 00 32 01 F4")
        "31013021", "3101202F" -> if (!faulty || clearedAt?.let { now() - it <= windowMs } == true) {
            polls = 0
            routine = cmd.drop(4)
            listOf("76C 05 71 01 ${spaced(routine)} 22")
        } else listOf("76C 03 7F 31 22")
        "31033021" -> when {
            routine != "3021" -> listOf("76C 03 7F 31 24")
            polls++ < 1 -> listOf("76C 03 7F 31 21")
            else -> listOf("76C 06 71 03 30 21 20 00")
        }
        "3103202F" -> when {
            routine != "202F" -> listOf("76C 03 7F 31 24")
            polls++ < (if (targetInPlace) 4 else 1) -> listOf("76C 03 7F 31 21")
            targetInPlace -> { faulty = false; listOf("76C 06 71 03 20 2F 20 00") }
            else -> listOf("76C 06 71 03 20 2F 21 07")
        }
        else -> listOf("76C 03 7F ${cmd.take(2)} 31")
    }

    private fun spaced(hex: String) = hex.chunked(2).joinToString(" ")

    /** A part number as the radar sends it: 24 characters filled with zeros, over four frames. */
    private fun part(head: String, value: String): List<String> {
        val b = head.split(" ") + value.padEnd(24, '\u0000').map { "%02X".format(it.code) }
        return listOf("76C 10 %02X ".format(b.size) + b.take(6).joinToString(" ")) +
            b.drop(6).chunked(7).mapIndexed { i, c -> "76C 2${i + 1} " + (c + List(7 - c.size) { "00" }).joinToString(" ") }
    }
}
