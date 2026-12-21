package com.vuelty.localllm

private val publicName = Regex("[\\p{L}\\p{M}][\\p{L}\\p{M} .,'’()-]{0,79}")

internal fun approvedOnlineDestination(online: Boolean, enteredDestination: String): String? =
    enteredDestination.trim().takeIf { online && publicName.matches(it) }

internal fun modelRequestsOnlineSearch(response: String): Boolean =
    response.trim().equals("SEARCH", ignoreCase = true)
