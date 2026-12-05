package com.theoriacodex.domain.encoding

import java.net.IDN
import java.util.Locale

fun asciiHost(raw: String): String? =
    runCatching { IDN.toASCII(raw) }.getOrNull()?.lowercase(Locale.ROOT)?.removeSuffix(".")?.takeIf(String::isNotEmpty)
