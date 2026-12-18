package com.theoriacodex.sources.common

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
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

private fun parseJsonOrNull(body: String): JsonElement? {
    OffMainWork.note(OffMainWork.SOURCE_PARSE)
    return runCatching { Json.parseToJsonElement(body.removePrefix(BYTE_ORDER_MARK)) }.getOrNull()
}

private fun malformedJson(message: String): Nothing =
    throw SourceAdapterException(reason = SourceFailureReason.PARSE, message = message)

internal fun JsonObject.stringValue(name: String): String? = get(name).asStringOrNull()

internal fun JsonObject.intValue(name: String): Int? = get(name).asIntOrNull()

internal fun JsonObject.optionalJsonArray(name: String): JsonArray? = get(name) as? JsonArray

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
