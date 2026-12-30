package org.obdrift.garage.radar

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Metres or feet for the guide. The texts carry marks such as {5m}, filled here: one text per language, and
 * one place for the figures. Feet by default where cars are measured so; the owner's choice is kept.
 */
object Units {
    var feet by mutableStateOf(false)
        private set

    /** Mark, metric, imperial. 4 m is a least width: rounded up. */
    val FIGURES = listOf(
        Triple("{8m}", "8 m", "26′ 3″"), Triple("{5m}", "5 m", "16′ 5″"), Triple("{4m}", "4 m", "13′ 2″"),
        Triple("{1.2m}", "1.2 m", "3′ 11″"), Triple("{710mm}", "710 mm", "28″"),
        Triple("{-30}", "-30", "-22"), Triple("{60C}", "60 °C", "140 °F"),
    )

    fun fill(text: String, inFeet: Boolean = feet, locale: Locale = Locale.getDefault()): String = FIGURES.fold(text) { t, (mark, metric, imperial) ->
        t.replace(mark, if (inFeet) imperial else if (mark == "{1.2m}") "%.1f m".format(locale, 1.2) else metric)
    }

    fun load(c: Context) {
        feet = prefs(c).getBoolean(KEY, Locale.getDefault().country in listOf("US", "GB", "LR", "MM"))
    }

    fun choose(c: Context, inFeet: Boolean) {
        feet = inFeet
        prefs(c).edit().putBoolean(KEY, inFeet).apply()
    }

    private const val KEY = "feet"
    private fun prefs(c: Context) = c.getSharedPreferences("units", Context.MODE_PRIVATE)
}
