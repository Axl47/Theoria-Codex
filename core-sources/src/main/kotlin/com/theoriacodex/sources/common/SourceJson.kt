package com.theoriacodex.sources.common

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.diagnostics.OffMainLabel
import com.theoriacodex.domain.diagnostics.OffMainWork
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun parseJsonArray(body: String, errorLabel: String): JsonArray =
    parseJsonOrNull(body) as? JsonArray ?: malformedJson("$errorLabel returned malformed JSON array")

internal fun parseJsonObject(body: String, errorLabel: String): JsonObject =
    parseJsonOrNull(body) as? JsonObject ?: malformedJson("$errorLabel returned malformed JSON object")

internal fun parseJsonElement(body: String, errorLabel: String): JsonElement =
    parseJsonOrNull(body) ?: malformedJson("$errorLabel returned malformed JSON")

internal fun parseJsonOrNull(body: String): JsonElement? {
    OffMainWork.note(OffMainLabel.SOURCE_PARSE)
    return runCatching { Json.parseToJsonElement(body.removePrefix(BYTE_ORDER_MARK)) }.getOrNull()
}

private fun malformedJson(message: String): Nothing =
    throw SourceAdapterException(reason = SourceFailureReason.PARSE, message = message)

internal fun JsonElement?.asLongOrNull(): Long? {
    val primitive = (this as? JsonPrimitive)?.takeUnless { it is JsonNull } ?: return null
    if (primitive.isString) return primitive.content.trim().toLongOrNull()
    return primitive.content.toLongOrNull()
        ?: primitive.content.toDoubleOrNull()
            ?.takeIf { value -> value > Long.MIN_VALUE && value < Long.MAX_VALUE }
            ?.toLong()
}

internal fun JsonElement?.asBooleanOrNull(): Boolean? = when (asStringOrNull()?.trim()?.lowercase()) {
    "true" -> true
    "false" -> false
    else -> null
}

internal fun JsonObject.stringValue(name: String): String? = get(name).asStringOrNull()

internal fun JsonObject.intValue(name: String): Int? = get(name).asIntOrNull()

internal fun JsonObject.longValue(name: String): Long? = get(name).asLongOrNull()

internal fun JsonObject.booleanValue(name: String): Boolean? = get(name).asBooleanOrNull()

internal fun JsonObject.optionalJsonArray(name: String): JsonArray? = get(name) as? JsonArray

internal fun JsonObject.optionalJsonObject(name: String): JsonObject? = get(name) as? JsonObject

internal fun JsonObject.durationFieldMs(name: String, multiplier: Long): Long? {
    val primitive = (get(name) as? JsonPrimitive)?.takeUnless { it is JsonNull } ?: return null
    val parsed = if (primitive.isString) {
        parseFlexibleDurationMs(primitive.content, multiplier)
    } else {
        primitive.content.toDoubleOrNull()?.let { scaleDurationMs(it, multiplier) }
    }
    return parsed?.takeIf { it > 0L }
}

internal fun JsonObject.ambiguousDurationFieldMs(name: String): Long? {
    val number = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()
        ?: return durationFieldMs(name, multiplier = 1_000L)
    return scaleDurationMs(number, if (number >= 1_000.0) 1L else 1_000L)
}

internal fun JsonElement.objectList(envelopeKey: String): List<JsonObject> = when (this) {
    is JsonArray -> objects()
    is JsonObject -> when (val value = get(envelopeKey)) {
        is JsonArray -> value.objects()
        is JsonObject -> listOf(value)
        else -> emptyList()
    }
    else -> emptyList()
}

internal fun JsonObject.objects(name: String): List<JsonObject> = optionalJsonArray(name).objects()

internal fun JsonArray?.objects(): List<JsonObject> = orEmpty().filterIsInstance<JsonObject>()

internal fun JsonElement?.asStringOrNull(): String? = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

internal fun JsonElement?.asIntOrNull(): Int? {
    val primitive = (this as? JsonPrimitive)?.takeUnless { it is JsonNull } ?: return null
    if (primitive.isString) return primitive.content.trim().toIntOrNull()
    return primitive.content.toIntOrNull()
        ?: primitive.content.toDoubleOrNull()
            ?.takeIf { value -> value >= Int.MIN_VALUE && value <= Int.MAX_VALUE }
            ?.toInt()
}

private const val BYTE_ORDER_MARK = "\uFEFF"
