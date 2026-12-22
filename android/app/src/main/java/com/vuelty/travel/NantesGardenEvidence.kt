package com.vuelty.travel

import java.time.Instant

private const val FRESH_SECONDS = 600L

/** Never show verified hours past their validity or after their selected window begins. */
internal fun nantesGardenEvidenceExpiry(checked: Instant, windowStart: Instant): Instant =
    minOf(checked.plusSeconds(FRESH_SECONDS), windowStart)
