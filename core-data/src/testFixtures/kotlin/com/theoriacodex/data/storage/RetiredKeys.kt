package com.theoriacodex.data.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

val RETIRED_SETTINGS_KEYS = setOf(
    "viewerAutomaticTextTranslationEnabled", "viewerEnabledOcrLanguages", "scenarioPreset", "viewerAutoRotateVideos",
)

val RETIRED_STATISTICS_KEYS = setOf("translatedPhraseCount", "translatedSourceCharacterCount")

fun JsonElement.withoutRetiredKeys(): JsonElement = when (this) {
    is JsonObject -> JsonObject((this - RETIRED_SETTINGS_KEYS - RETIRED_STATISTICS_KEYS).mapValues { it.value.withoutRetiredKeys() })
    is JsonArray -> JsonArray(map { it.withoutRetiredKeys() })
    else -> this
}
