package org.obdrift.garage.radar.link

import android.content.Intent
import org.obdrift.garage.radar.Adapter

/** The virtual adapter is for debug builds: this one has no Internet permission. */
@Suppress("UNUSED_PARAMETER")
internal fun virtualAdapter(i: Intent): Adapter? = null

internal val virtualCars = emptyList<Pair<String, Adapter>>()

@Suppress("UNUSED_PARAMETER")
internal fun virtualLink(address: String): ElmTransport = error("debug builds only")
