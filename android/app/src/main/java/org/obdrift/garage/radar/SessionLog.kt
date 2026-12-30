package org.obdrift.garage.radar

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What was said with the car, one file per connection, written line by line: a run that passed is
 * never overwritten by the next one. The app never asks for the VIN and does not write the adapter's
 * address here, so a shared log names neither.
 */
class SessionLog(private val dir: File, header: String) {
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    val file = File(dir.apply { mkdirs() }, SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".txt")

    init {
        dir.listFiles()?.sortedByDescending { it.name }?.drop(KEEP - 1)?.forEach { it.delete() }
        add(header)
    }

    @Synchronized fun add(line: String) {
        runCatching { file.appendText("[${time.format(Date())}] $line\n") }
    }

    private companion object { const val KEEP = 30 }
}
