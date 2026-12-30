package org.obdrift.garage.radar.link

import androidx.annotation.StringRes
import org.obdrift.garage.radar.R

/**
 * The adapters known by the name they advertise, from OBDrift's list (its obd/Adapters.kt), and the USB cables.
 * [Status.TESTED] is claimed only from a real car.
 */
object Adapters {
    enum class Link(@StringRes val label: Int) { CLASSIC(R.string.link_classic), BLE(R.string.link_ble), EITHER(R.string.link_either), USB(R.string.link_usb) }
    enum class Status(@StringRes val label: Int) {
        TESTED(R.string.status_tested), EXPECTED(R.string.status_expected), CLONE(R.string.status_clone), UNSUPPORTED(R.string.status_unsupported),
    }

    class Family(val title: String, val link: Link, val status: Status, name: String) {
        internal val pattern = Regex(name, RegexOption.IGNORE_CASE)
    }

    /** Most specific first: the first family whose pattern the name contains wins. */
    val FAMILIES = listOf(
        Family("OBDLink MX / MX+", Link.CLASSIC, Status.TESTED, "obdlink\\s*mx"),
        Family("OBDLink LX", Link.CLASSIC, Status.EXPECTED, "obdlink\\s*lx"),
        Family("OBDLink CX", Link.BLE, Status.TESTED, "obdlink\\s*cx"),
        Family("OBDLink EX", Link.USB, Status.TESTED, "obdlink\\s*ex"),
        Family("ELS27", Link.USB, Status.EXPECTED, "els\\s*27"),
        Family("vLinker MC+ / FS / BM+", Link.EITHER, Status.EXPECTED, "vlinker|vlink\\s*m"),
        Family("Vgate iCar Pro", Link.EITHER, Status.EXPECTED, "icar|ios-vlink|v-link"),
        Family("Veepeak OBDCheck", Link.EITHER, Status.EXPECTED, "veepeak"),
        Family("PLX Kiwi 3", Link.EITHER, Status.EXPECTED, "kiwi"),
        Family("OBDeleven", Link.BLE, Status.UNSUPPORTED, "obdeleven"),
        Family("BlueDriver", Link.BLE, Status.UNSUPPORTED, "bluedriver"),
        Family("VW DataPlug (TEXA)", Link.EITHER, Status.UNSUPPORTED, "dataplug|data\\s*plug|\\bdp[_-][0-9]"),
        Family("ELM327 (OBDII, OBD2…)", Link.EITHER, Status.CLONE, "obd|elm\\s*327|scan"),
    )

    fun of(name: String?): Family? = name?.takeIf { it.isNotBlank() }?.let { n -> FAMILIES.firstOrNull { it.pattern.containsMatchIn(n) } }

    /** A known adapter this app can talk to: listed first. */
    fun usable(name: String?): Boolean = of(name)?.let { it.status != Status.UNSUPPORTED } ?: false

    /** A family that only speaks one kind of Bluetooth is opened that way, whatever list it came from. */
    fun classicFor(name: String?, listed: Boolean): Boolean = when (of(name)?.link) {
        Link.BLE -> false
        Link.CLASSIC -> true
        else -> listed
    }
}
