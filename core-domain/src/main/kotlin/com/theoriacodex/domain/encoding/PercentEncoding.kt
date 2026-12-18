package com.theoriacodex.domain.encoding

import java.net.URLEncoder

fun String.percentEncode(): String = URLEncoder.encode(this, Charsets.UTF_8).replace("+", "%20")

fun Map<String, String>.toQueryString(): String =
    entries.joinToString("&") { (key, value) -> "${key.percentEncode()}=${value.percentEncode()}" }
