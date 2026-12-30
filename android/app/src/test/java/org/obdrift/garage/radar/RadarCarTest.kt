package org.obdrift.garage.radar

import org.obdrift.garage.radar.link.ElmTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarCarTest {
    private var clock = 0L
    private val log = mutableListOf<String>()
    private fun car(windowMs: Long = 5000) = DemoCar(wait = { clock += it }, now = { clock }, windowMs = windowMs)
    private fun writes(c: DemoCar) = c.sent.filter { it == "14FFFFFF" || it == "1003" || it.startsWith("3101") }
    private fun radarCar(c: DemoCar) = RadarCar(c, pause = { clock += it }) { log += it }
    private fun run(c: DemoCar, routine: Routine = Routine.AIM, mode: Mode = Mode.DIRECT) =
        runBlocking { radarCar(c).run { open(); run(routine, mode) } }

    @Test fun passesWithTheTargetInPlace() {
        val c = car()
        assertEquals(Outcome.Passed, run(c))
        val i = c.sent.indexOf("14FFFFFF")
        assertEquals("nothing between the clear and the start", listOf("14FFFFFF", "1003", "3101202F"), c.sent.subList(i, i + 3))
        assertEquals("back to the normal session", "1001", c.sent.last())
    }

    @Test fun initialises() {
        val c = car().apply { targetInPlace = false }
        assertEquals(Outcome.Passed, run(c, Routine.INITIALISE))
        assertEquals(listOf("14FFFFFF", "1003", "31013021"), writes(c))
    }

    @Test fun theStandardWayRestsAndErasesNothing() {
        val c = car().apply { faulty = false }
        val rest = mutableListOf<Int>()
        assertEquals(Outcome.Passed, runBlocking { radarCar(c).run { open(); run(Routine.AIM, Mode.STANDARD, onWait = { rest += it }) } })
        assertEquals((15 downTo 1).toList(), rest)
        assertEquals(listOf("1003", "3101202F"), writes(c))
    }

    @Test fun theStandardWayIsRefusedWithADeviatedAxis() =
        assertEquals(Outcome.Refused(0x22), run(car(), mode = Mode.STANDARD))

    @Test fun noTargetIsCode7() = assertEquals(Outcome.Failed(7), run(car().apply { targetInPlace = false }))

    @Test fun aClosedWindowIsARefusal() = assertEquals(Outcome.Refused(0x22), run(car(windowMs = 10)))

    @Test fun nothingIsWrittenWhenTheCarIsNotReady() {
        fun blocked(why: Conditions.Block, set: DemoCar.() -> Unit) {
            for (r in Routine.entries) for (m in Mode.entries) {
                val c = car().apply(set)
                assertEquals(Outcome.Blocked(why), run(c, r, m))
                assertEquals(emptyList<String>(), writes(c))
            }
        }
        blocked(Conditions.Block.MOVING) { speed = 5 }
        blocked(Conditions.Block.ENGINE_ON) { rpm = 800 }
        blocked(Conditions.Block.LOW_BATTERY) { volts = 11.2 }
    }

    @Test fun nothingIsWrittenToAnotherMakersRadar() {
        val c = car().apply { hardware = "DS7T-9G768-AA"; software = "DS7T-14F397-AB" }
        assertEquals(Outcome.WrongRadar, run(c))
        assertEquals(emptyList<String>(), writes(c))
    }

    @Test fun unknownConditionsBlock() {
        assertEquals(Conditions.Block.UNKNOWN, Conditions(null, 0, 12.5).block)
        assertEquals(Conditions.Block.UNKNOWN, Conditions(0, 0, null).block)
        assertNull(Conditions(0, 0, 12.2).block)
    }

    @Test fun readsTheRadar() = runBlocking {
        val r = radarCar(car()).run { open(); radar()!! }
        assertEquals("GHP9-67Y1X-G", r.hardware)
        assertEquals("GHP9-67Y10---44", r.software)
        assertEquals(listOf("C1A67-78"), r.codes)
        assertTrue(r.isProven && r.isMazda && r.axisFault)
        assertFalse(r.copy(hardware = "KD49-67Y1X", software = null).isProven)
        assertTrue(r.hasUpdate)
        assertFalse(r.copy(software = "GHP9-67Y10---43").hasUpdate)
        assertTrue(r.copy(software = "GHP9-67Y10---45").hasUpdate)
        assertFalse(r.copy(software = "KD49-67Y10---44").hasUpdate)
        assertFalse(r.copy(software = null).hasUpdate)
    }

    @Test fun unreadCodesAreNotNoCodes() = runBlocking {
        assertEquals(emptyList<String>(), radarCar(car().apply { faulty = false }).run { open(); radar()!! }.codes)
        assertNull(radarCar(car().apply { listsCodes = false }).run { open(); radar()!! }.codes)
    }

    /** The log of 2026-12-30, 15:01, after the calibration that passed: codes in memory are not a deviated axis. */
    @Test fun aStoredCodeIsNotAFault() = runBlocking {
        val c = car()
        val after = object : ElmTransport by c {
            override suspend fun send(cmd: String, timeoutMs: Long) = c.send(cmd, timeoutMs)
                .let { if (cmd == "1902FF") listOf("76C 10 0B 59 02 CA 40 63 54", "76C 21 08 5A 67 54 08 00 00") else it }
        }
        val r = RadarCar(after, pause = { }) { }.run { open(); radar()!! }
        assertEquals(listOf("C0063-54", "C1A67-54"), r.codes)
        assertFalse(r.axisFault)
        assertTrue(radarCar(car()).run { open(); radar()!! }.stored.isEmpty())
    }

    /** The log of 2026-12-30, 15:00: OBDrift was on the same OBDLink CX. */
    @Test fun anotherAppOnTheAdapterStopsBeforeAnyWrite() {
        for ((cmd, answer) in listOf("ATCAF1" to listOf("OK", "?"), "ATSH764" to listOf("STOPPED", "OK"),
            "ATFCSM1" to listOf("OBD SOLUTIONS LLC"), "ATH1" to listOf("7E8 10 0C 62 F4 0C 00 00 04", "7E8 21 15 00 04 F4 04 00 00"))) {
            val c = car()
            val mixed = object : ElmTransport by c {
                override suspend fun send(cmd1: String, timeoutMs: Long) = c.send(cmd1, timeoutMs).let { if (cmd1 == cmd) answer else it }
            }
            val e = runCatching { runBlocking { RadarCar(mixed, pause = { }) { }.run { open(); run(Routine.AIM, Mode.DIRECT) } } }.exceptionOrNull()
            assertTrue("$cmd: $e", e is SharedAdapter)
            assertEquals(emptyList<String>(), writes(c))
        }
    }

    @Test fun anLeOnlyAdapterIsNeverOpenedAsClassic() {
        assertFalse(org.obdrift.garage.radar.link.Adapters.classicFor("OBDLink CX", listed = true))
        assertTrue(org.obdrift.garage.radar.link.Adapters.classicFor("OBDLink MX+ 12345", listed = true))
        assertTrue(org.obdrift.garage.radar.link.Adapters.classicFor("vLinker MC", listed = true))
    }

    @Test fun theManualsCodesAreAllThere() {
        assertEquals(listOf(1, 2, 3, 4, 5, 7, 8), AimingCode.entries.map { it.number })
        assertEquals(null, AimingCode.of(6))
        assertEquals(AimingCode.CAR, AimingCode.of(7))
    }

    /** A line lost in one language would show an incomplete procedure. */
    @Test fun bothLanguagesHaveTheSameLists() {
        fun lists(dir: String) = Regex("<string-array name=\"(\\w+)\">(.*?)</string-array>", RegexOption.DOT_MATCHES_ALL)
            .findAll(java.io.File("src/main/res/$dir/strings.xml").readText())
            .associate { it.groupValues[1] to Regex("<item>").findAll(it.groupValues[2]).count() }
        assertTrue(lists("values").size > 15)
        assertEquals(lists("values"), lists("values-fr"))
    }

    @Test fun everyMeasureHasBothUnitsInBothLanguages() {
        fun marks(dir: String) = Regex("\\{[^}]+\\}").findAll(java.io.File("src/main/res/$dir/strings.xml").readText()).map { it.value }.toList().sorted()
        assertEquals(marks("values"), marks("values-fr"))
        assertEquals(Units.FIGURES.map { it.first }.toSet(), marks("values").toSet())
        assertEquals("16′ 5″, 28″, 140 °F", Units.fill("{5m}, {710mm}, {60C}", true))
        assertEquals("5 m, 710 mm, 1,2 m", Units.fill("{5m}, {710mm}, {1.2m}", false, java.util.Locale.FRANCE))
    }

    /** 5 m and 710 mm decide the axis stored: the imperial figures stay within 5 mm. */
    @Test fun imperialFiguresAreTheMetricOnes() {
        fun mm(s: String) = Regex("(?:(\\d+)′)?\\s*(?:(\\d+)″)?").matchEntire(s)!!.let { (it.groupValues[1].toIntOrNull() ?: 0) * 304.8 + (it.groupValues[2].toIntOrNull() ?: 0) * 25.4 }
        val f = Units.FIGURES.associate { it.first to it.third }
        assertEquals(5000.0, mm(f.getValue("{5m}")), 5.0)
        assertEquals(710.0, mm(f.getValue("{710mm}")), 5.0)
        assertTrue(mm(f.getValue("{8m}")) >= 8000 && mm(f.getValue("{4m}")) >= 4000)
    }

    // --- Lines copied from the owner's logs of 2026-12-29

    private fun parse(line: String, request: String) = RadarCar.parse(line.split(" | "), "76C", request)

    @Test fun realAnswers() {
        assertTrue(parse("76C 03 7F 14 78 | 76C 01 54", "14FFFFFF") is Answer.Positive)
        assertEquals(Answer.Refused(0x22), parse("76C 03 7F 31 22", "3101202F"))
        assertEquals(0x20, (parse("76C 06 71 03 20 2F 20 00", "3103202F") as Answer.Positive).u8(4))
        assertEquals(27, (parse("76C 10 1B 62 F1 13 47 48 50 | 76C 21 39 2D 36 37 59 31 58 | 76C 22 2D 47 00 00 00 00 00 | 76C 23 00 00 00 00 00 00 00",
            "22F113") as Answer.Positive).data.size)
    }

    @Test fun notAnAnswer() {
        assertEquals(Answer.Silent, parse("NO DATA", "3103202F"))
        assertEquals("another routine's result", Answer.Silent, parse("76C 06 71 03 30 21 20 00", "3103202F"))
        assertEquals("another computer", Answer.Silent, parse("7E8 06 71 03 20 2F 20 00", "3103202F"))
        assertEquals("cut short", Answer.Silent, parse("76C 06 71 03 20 2F", "3103202F"))
        assertEquals("a piece is missing", Answer.Silent,
            parse("76C 10 1B 62 F1 13 47 48 50 | 76C 22 2D 47 00 00 00 00 00 | 76C 23 00 00 00 00 00 00 00", "22F113"))
    }
}
