package com.theoriacodex.data.storage

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

val SETTINGS_FULL_GOLDEN_RETIRED_KEYS = setOf("scenarioPreset", "viewerAutoRotateVideos", "providerHealth")

val RETIRED_SETTINGS_KEYS = SETTINGS_FULL_GOLDEN_RETIRED_KEYS + "viewerAutomaticTextTranslationEnabled" + "viewerEnabledOcrLanguages"

val RETIRED_STATISTICS_KEYS = setOf("translatedPhraseCount", "translatedSourceCharacterCount")

private val RETIRED_BY_SECTION = mapOf("settings" to RETIRED_SETTINGS_KEYS, "statistics" to RETIRED_STATISTICS_KEYS)

fun JsonObject.withoutRetiredKeys(): JsonObject = JsonObject(
    mapValues { (section, value) -> RETIRED_BY_SECTION[section]?.let { JsonObject(value.jsonObject - it) } ?: value },
)
