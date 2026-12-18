package com.theoriacodex.sources.health

import com.theoriacodex.domain.model.SearchTerm
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun providerHealthReportJson(report: ProviderHealthReport): String =
    REPORT_JSON.encodeToString<JsonObject>(
        record(
            "liveProvidersEnabled" to JsonPrimitive(report.liveProvidersEnabled),
            "generatedAtEpochMs" to JsonPrimitive(report.generatedAtEpochMs),
            "results" to JsonArray(report.results.map(ProviderHealthCheckResult::toJson)),
            "probeResults" to JsonArray(report.probeResults.map(ProviderProbeStepResult::toJson)),
        ),
    )

private fun ProviderHealthCheckResult.toJson() = record(
    "source" to JsonPrimitive(source.id),
    "checkName" to JsonPrimitive(checkName),
    "status" to JsonPrimitive(status.name),
    "latencyMs" to JsonPrimitive(latencyMs),
    "failureReason" to JsonPrimitive(failureReason?.name),
    "message" to JsonPrimitive(message),
    "checkedAtEpochMs" to JsonPrimitive(checkedAtEpochMs),
)

private fun ProviderProbeStepResult.toJson() = record(
    "source" to JsonPrimitive(source.id),
    "checkName" to JsonPrimitive(checkName),
    "status" to JsonPrimitive(status.name),
    "latencyMs" to JsonPrimitive(latencyMs),
    "failureReason" to JsonPrimitive(failureReason?.name),
    "message" to JsonPrimitive(message),
    "checkedAtEpochMs" to JsonPrimitive(checkedAtEpochMs),
    "includeTags" to JsonArray(includeTags.map(::JsonPrimitive)),
    "includeTerms" to JsonArray(includeTerms.map(SearchTerm::toJson)),
    "autocompletePrefix" to JsonPrimitive(autocompletePrefix),
    "itemCount" to JsonPrimitive(itemCount),
    "samplePostId" to JsonPrimitive(samplePostId),
    "requestUrl" to JsonPrimitive(requestUrl),
)

private fun SearchTerm.toJson() = record(
    "value" to JsonPrimitive(value),
    "facet" to JsonPrimitive(facet.name),
    "sourceNamespace" to JsonPrimitive(sourceNamespace),
)

private fun record(vararg fields: Pair<String, JsonElement>) =
    JsonObject(fields.filterNot { (_, value) -> value == JsonNull }.toMap())

private val REPORT_JSON = Json { prettyPrint = true }
