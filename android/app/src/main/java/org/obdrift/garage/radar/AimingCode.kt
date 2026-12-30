package org.obdrift.garage.radar

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes

/**
 * Why an aiming failed: the error table of the workshop manual's aiming page, in our words. It has no code 6.
 * The manual speaks of the codes Mazda's own tool shows; that the radar's answer carries the same numbers is
 * likely, not proven. Seen on a car: 7, with no target in front of the radar, which the manual does not list.
 */
enum class AimingCode(val number: Int, @StringRes val title: Int, @ArrayRes val causes: Int, @ArrayRes val checks: Int) {
    POSITION(1, R.string.code_1, R.array.code_place_causes, R.array.code_place_checks),
    ANGLE(2, R.string.code_2, R.array.code_place_causes, R.array.code_place_checks),
    SEVERAL(3, R.string.code_3, R.array.code_3_causes, R.array.code_3_checks),
    MOVED(4, R.string.code_4, R.array.code_4_causes, R.array.code_4_checks),
    NO_TARGET(5, R.string.code_5, R.array.code_5_causes, R.array.code_5_checks),
    CAR(7, R.string.code_7, R.array.code_7_causes, R.array.code_7_checks),
    NOT_STORED(8, R.string.code_8, R.array.code_8_causes, R.array.code_8_checks);

    companion object {
        fun of(number: Int): AimingCode? = entries.firstOrNull { it.number == number }
    }
}
