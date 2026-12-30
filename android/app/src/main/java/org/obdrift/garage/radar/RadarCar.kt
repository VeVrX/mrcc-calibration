package org.obdrift.garage.radar

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.obdrift.garage.radar.link.ElmTransport
import java.io.IOException

/** The radar's two service routines. */
enum class Routine(val id: String) { INITIALISE("3021"), AIM("202F") }

/**
 * [STANDARD]: 15 s of rest, then the start, as the maker's tool does. [DIRECT]: the radar's codes are
 * cleared and the routine started at once, for a radar that refuses the standard way.
 */
enum class Mode { STANDARD, DIRECT }

/** What a computer said to one request. */
sealed interface Answer {
    class Positive(val data: ByteArray) : Answer {
        fun u8(i: Int): Int? = data.getOrNull(i)?.let { it.toInt() and 0xFF }
        fun s8(i: Int): Int? = data.getOrNull(i)?.toInt()
        fun u16(i: Int): Int? = u8(i)?.let { hi -> u8(i + 1)?.let { (hi shl 8) or it } }
    }
    data class Refused(val nrc: Int) : Answer
    data object Silent : Answer
}

/**
 * [hardware] and [software]: the part numbers given at 764. Mazda's bulletins (01-016/14) call GHP9-67Y1X the
 * vehicle control module's, not the radar sensor's (GHP9-67XA1); the end of the second (---44) is its calibration.
 * [codes] null: the radar did not list them, which is not "no codes".
 * [stored]: those of them only kept in memory, not failing now. After the calibration of 2026-12-29 the radar still
 * held C1A67-54 so (status 08); the fault itself, C1A67-78, had status 8A.
 */
data class Radar(val hardware: String?, val software: String?, val codes: List<String>?, val stored: Set<String> = emptySet()) {
    /**
     * A Mazda radar: its part numbers read xxxx-67Yxx. Other makers use the same address (764) for
     * their own radar, and nothing may be written to those.
     */
    val isMazda: Boolean get() = listOfNotNull(hardware, software).any { MAZDA_RADAR.containsMatchIn(it) }
    /** The one module a full calibration was seen passing on (2026-12-29). */
    val isProven: Boolean get() = hardware?.startsWith("GHP9-67Y1X") == true
    /** Mazda's update against C1A67-78 on long drives is in: bulletin 01-016/14 checks it by the 44 at the end,
     * and says that later versions hold the earlier ones. */
    val hasUpdate: Boolean get() = (software?.let { UPDATED.find(it) }?.groupValues?.get(1)?.toIntOrNull() ?: 0) >= 44
    val axisFault: Boolean get() = codes.orEmpty().any { it.startsWith("C1A67") && it !in stored }

    private companion object {
        val MAZDA_RADAR = Regex("^[A-Z0-9]{4}-67Y")
        val UPDATED = Regex("^GHP9-67Y10-+(\\d+)$")
    }
}

/** null: the car did not say. */
data class Conditions(val rpm: Int?, val speedKmh: Int?, val volts: Double?) {
    enum class Block { MOVING, ENGINE_ON, UNKNOWN, LOW_BATTERY }

    /** Unknown is a no. The voltage limits are ours, not Mazda's: the calibration passed at 12.2 V. */
    val block: Block? get() = when {
        speedKmh != null && speedKmh > 0 -> Block.MOVING
        rpm != null && rpm > 0 -> Block.ENGINE_ON
        speedKmh == null || rpm == null || volts == null -> Block.UNKNOWN
        volts < 11.5 -> Block.LOW_BATTERY
        else -> null
    }
    val weakBattery: Boolean get() = volts != null && volts < 12.0
}

/** [metres] null: the radar sees nothing. Angles in degrees. */
data class Target(val metres: Double?, val rawAngle: Double?, val correctedAngle: Double?)

sealed interface Outcome {
    data object Passed : Outcome
    /** The routine ran and ended with the radar's own [code]. */
    data class Failed(val code: Int) : Outcome
    /** The radar would not start it. */
    data class Refused(val nrc: Int) : Outcome
    data class Blocked(val why: Conditions.Block) : Outcome
    data object WrongRadar : Outcome
    /** Started, but no result came: nobody can say how it ended. */
    data object NoResult : Outcome
    /** No usable answer before the start. */
    data object NoAnswer : Outcome
}

/** The adapter lacks a command the procedure needs (cheap ELM327 clones). */
class UnfitAdapter(val command: String) : IOException("the adapter refused $command")

/**
 * Another app is talking to the same adapter: Android lets two apps share one Bluetooth LE link, and each gets
 * the other's answers (seen 2026-12-30 with OBDrift open). Nothing may be started like that.
 */
class SharedAdapter(val command: String) : IOException("another app is using the adapter (answer to $command)")

/**
 * The radar of a Mazda (764, answers on 76C, CAN 500 kbit/s) behind an ELM327 adapter.
 *
 * The radar starts its aiming routine only shortly after its codes were cleared. The deviated-axis
 * code comes back within 1.5 s, and tools that wait 15 s before starting are refused (7F 31 22). So
 * [Mode.DIRECT] sends clear, session and start back to back. Seen on the owner's car: accepted up to
 * 3.1 s after the clear, refused 33 s after it.
 *
 * [ask] sends only what [ALLOWED] lists; there is no free command.
 */
class RadarCar(
    private val elm: ElmTransport,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val log: (String) -> Unit,
) {

    private var selected: String? = null

    suspend fun open() {
        at("ATZ", 5000)
        at("ATE0"); at("ATI"); at("STI"); at("ATL0")
        must("ATS1"); must("ATH1")
        at("ATAL")
        must("ATCAF1"); must("ATSP6")
        at("ATST96")
    }

    suspend fun radar(): Radar? {
        select(RADAR)
        val hw = text("22F113")
        val sw = text("22F188")
        val codes = codes()
        if (hw == null && sw == null && codes == null) return null
        return Radar(hw, sw, codes?.map { it.first }, codes.orEmpty().filterNot { it.second }.map { it.first }.toSet())
    }

    /** Each code, and whether it is active: failing now or in this ignition cycle, or lighting the warning lamp. */
    private suspend fun codes(): List<Pair<String, Boolean>>? {
        select(RADAR)
        val a = ask("1902FF", 3000) as? Answer.Positive ?: return null
        if (a.data.size < 3) return null
        return (3..a.data.size - 4 step 4).map { i -> dtc(a.u8(i)!!, a.u8(i + 1)!!, a.u8(i + 2)!!) to (a.u8(i + 3)!! and 0x83 != 0) }
    }

    suspend fun conditions(): Conditions {
        select(ENGINE)
        val rpm = (ask("010C") as? Answer.Positive)?.u16(2)?.let { it / 4 }
        val speed = (ask("010D") as? Answer.Positive)?.u8(2)
        select(RADAR)
        val volts = (ask("22D111") as? Answer.Positive)?.u8(3)?.let { it / 10.0 }
        return Conditions(rpm, speed, volts)
    }

    suspend fun target(): Target {
        select(RADAR)
        val d = (ask("22DC74") as? Answer.Positive)?.u16(3)
        val raw = (ask("22DC76") as? Answer.Positive)?.s8(3)
        val cor = (ask("22DC77") as? Answer.Positive)?.s8(3)
        return Target(d?.takeIf { it != NO_TARGET }?.let { it / 10.0 }, raw?.let { it / 10.0 }, cor?.let { it / 10.0 })
    }

    /**
     * Runs [routine]. Radar and conditions are read again just before; in [Mode.DIRECT] nothing comes between the
     * clear and the start. [onWait]: seconds of rest left (standard mode). [onStart]: the routine is running.
     */
    suspend fun run(routine: Routine, mode: Mode, onWait: (Int) -> Unit = {}, onStart: () -> Unit = {}): Outcome {
        log("$routine, $mode")
        if (mode == Mode.STANDARD) for (s in REST_S downTo 1) {
            onWait(s)
            pause(1000)
        }
        val radar = radar() ?: return Outcome.NoAnswer
        if (!radar.isMazda) return Outcome.WrongRadar
        log("codes before: ${radar.codes?.ifEmpty { listOf("none") }?.joinToString() ?: "not read"}")
        conditions().block?.let { return Outcome.Blocked(it) }

        select(RADAR)
        if (mode == Mode.DIRECT) when (val a = ask("14FFFFFF", 5000)) {
            is Answer.Refused -> if (a.nrc != PENDING) return Outcome.Refused(a.nrc)
            Answer.Silent -> return Outcome.NoAnswer
            is Answer.Positive -> Unit
        }
        try {
            when (val a = ask("1003", 2500)) {
                is Answer.Refused -> return Outcome.Refused(a.nrc)
                Answer.Silent -> return Outcome.NoAnswer
                is Answer.Positive -> Unit
            }
            when (val a = ask("3101${routine.id}", 4000)) {
                is Answer.Refused -> if (a.nrc != PENDING) return Outcome.Refused(a.nrc)
                // It may have started: only its result can tell.
                Answer.Silent -> Unit
                is Answer.Positive -> Unit
            }
            onStart()
            return result(routine)
        } finally {
            withContext(NonCancellable) { runCatching { ask("1001", 1500) } }
        }
    }

    private suspend fun result(routine: Routine): Outcome {
        repeat(POLLS) {
            when (val a = ask("3103${routine.id}", 4000)) {
                is Answer.Positive -> {
                    val state = a.u8(4)
                    val code = a.u8(5)
                    if (state == DONE && code == 0) return Outcome.Passed
                    if ((state == DONE || state == ENDED_BADLY) && code != null) return Outcome.Failed(code)
                }
                is Answer.Refused -> if (a.nrc != BUSY && a.nrc != PENDING) return Outcome.NoResult
                Answer.Silent -> Unit
            }
            // The session closes after 5 s without a word: one "still here" in the middle of the wait.
            pause(2000)
            at("3E 80 0")
            pause(2000)
        }
        return Outcome.NoResult
    }

    // --- The adapter

    private suspend fun select(to: Pair<String, String>) {
        if (selected == to.first) return
        selected = null
        must("ATSH${to.first}")
        must("ATCRA${to.second}")
        at("ATFCSH${to.first}"); at("ATFCSD300000"); at("ATFCSM1")
        selected = to.first
    }

    private suspend fun text(request: String): String? =
        (ask(request) as? Answer.Positive)?.data?.drop(3)?.map { it.toInt().toChar() }
            ?.filter { it in ' '..'~' }?.joinToString("")?.trim()?.ifEmpty { null }

    private suspend fun ask(request: String, timeoutMs: Long = 2000): Answer {
        require(request in ALLOWED) { "not an allowed request: $request" }
        val rx = if (selected == ENGINE.first) ENGINE.second else RADAR.second
        return parse(exchange(request, timeoutMs), rx, request)
    }

    private suspend fun at(cmd: String, timeoutMs: Long = 1500): List<String> = exchange(cmd, timeoutMs).also {
        // A setting gets one short answer. More, an interruption or a car's frame was meant for somebody else.
        if (cmd.startsWith("AT") && cmd !in listOf("ATZ", "ATI", "ATE0") &&
            (it.size > 1 || it.any { l -> l != "OK" && l != "?" })) throw SharedAdapter(cmd)
    }

    private suspend fun must(cmd: String) {
        if (at(cmd).none { it.uppercase().contains("OK") }) throw UnfitAdapter(cmd)
    }

    private suspend fun exchange(cmd: String, timeoutMs: Long): List<String> {
        if (!elm.synced && !elm.resync(3000)) throw IOException("the adapter stopped answering")
        log("> $cmd")
        return elm.send(cmd, timeoutMs).also { log("< " + it.joinToString(" | ")) }
    }

    companion object {
        val RADAR = "764" to "76C"
        val ENGINE = "7E0" to "7E8"

        /** Reads, then the requests of the two routines. 14FFFFFF is the only one that erases, the radar's own codes. */
        val ALLOWED = setOf(
            "010C", "010D", "22F113", "22F188", "22D111", "22DC74", "22DC76", "22DC77", "1902FF",
            "14FFFFFF", "1003", "31013021", "31033021", "3101202F", "3103202F", "1001",
        )
        private const val NO_TARGET = 0x0CCC
        private const val DONE = 0x20
        private const val ENDED_BADLY = 0x21
        private const val BUSY = 0x21
        private const val PENDING = 0x78
        private const val POLLS = 15
        private const val REST_S = 15

        /** "5A 67 78" is C1A67-78. */
        fun dtc(a: Int, b: Int, type: Int): String =
            "PCBU"[a shr 6].toString() + "%d%X%02X-%02X".format((a shr 4) and 3, a and 0xF, b, type)

        /** The last whole answer to [request] from [rx], among the adapter's [lines] ("76C 05 71 01 20 2F 22"). */
        fun parse(lines: List<String>, rx: String, request: String): Answer {
            val service = request.take(2).toInt(16)
            var last: Answer = Answer.Silent
            var long: ByteArray? = null
            var have = 0
            var next = 1
            fun take(p: ByteArray) {
                if (p.isEmpty()) return
                val sid = p[0].toInt() and 0xFF
                if (sid == 0x7F && p.size >= 3 && (p[1].toInt() and 0xFF) == service) last = Answer.Refused(p[2].toInt() and 0xFF)
                // The answer repeats the identifier asked: a late answer to another question is not this one's.
                else if (sid == service + 0x40 && echoes(p, request)) last = Answer.Positive(p)
            }
            for (line in lines) {
                val t = line.trim().uppercase().split(Regex("\\s+"))
                if (t.size < 2 || t[0] != rx) continue
                val b = t.drop(1).map { x -> x.takeIf { it.length == 2 }?.toIntOrNull(16)?.toByte() ?: return@map null }
                if (b.any { it == null }) continue
                val f = b.filterNotNull().toByteArray()
                val head = f[0].toInt() and 0xFF
                when (head shr 4) {
                    0 -> if (f.size > head && head > 0) take(f.copyOfRange(1, 1 + head))
                    1 -> if (f.size >= 2) {
                        val p = ByteArray(((head and 0xF) shl 8) or (f[1].toInt() and 0xFF))
                        have = minOf(f.size - 2, p.size)
                        f.copyInto(p, 0, 2, 2 + have)
                        long = p; next = 1
                    }
                    2 -> long?.let { p ->
                        // A lost piece loses the whole answer.
                        if (head and 0xF != next) { long = null; return@let }
                        next = (next + 1) and 0xF
                        val n = minOf(f.size - 1, p.size - have)
                        f.copyInto(p, have, 1, 1 + n)
                        have += n
                        if (have == p.size) { take(p); long = null }
                    }
                }
            }
            return last
        }

        private fun echoes(p: ByteArray, request: String): Boolean {
            val n = when (request.take(2)) { "22" -> 2; "31" -> 3; "01", "10", "19" -> 1; else -> 0 }
            return p.size > n && (1..n).all { (p[it].toInt() and 0xFF) == request.substring(it * 2, it * 2 + 2).toInt(16) }
        }
    }
}
