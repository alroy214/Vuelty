package com.vuelty.travel

import kotlin.math.ceil

/** A user preference for the one reviewed Monceau walk, not an accessibility claim. */
internal enum class ParisWalkBudget(val maxMinutes: Int?) {
    NO_LIMIT(null), THIRTY(30), FORTY_FIVE(45), SIXTY(60);

    fun estimateMinutes(seconds: Double): Int? =
        seconds.takeIf { it.isFinite() && it in 1.0..ParisWalkTarget.MONCEAU.maxSeconds }
            ?.let { ceil(it / 60.0).toInt() }

    fun permits(seconds: Double): Boolean {
        val chargedMinutes = estimateMinutes(seconds) ?: return false
        return maxMinutes == null || chargedMinutes <= maxMinutes
    }
}
