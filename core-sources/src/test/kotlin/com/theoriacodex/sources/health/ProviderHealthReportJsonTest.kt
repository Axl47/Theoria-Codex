package com.theoriacodex.sources.health

import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderHealthReportJsonTest {
    @Test
    fun `the report file keeps every value under its name and leaves out nulls`() {
        val report = ProviderHealthReport(
            liveProvidersEnabled = true,
            generatedAtEpochMs = 5L,
            results = listOf(
                ProviderHealthCheckResult(
                    source = SourceKey.HITOMI,
                    checkName = "source-probe",
                    status = ProviderHealthStatus.FAILED,
                    latencyMs = 12L,
                    failureReason = SourceFailureReason.NETWORK,
                    message = "failed=1 <x>",
                    checkedAtEpochMs = 3L,
                ),
            ),
            probeResults = listOf(
                ProviderProbeStepResult(
                    source = SourceKey.HITOMI,
                    checkName = "newest-search",
                    status = ProviderHealthStatus.OK,
                    latencyMs = 1L,
                    checkedAtEpochMs = 2L,
                    includeTags = listOf("a"),
                    includeTerms = listOf(SearchTerm("najar", SearchFacet.ARTIST, "artist"), SearchTerm("b")),
                    autocompletePrefix = "na",
                    itemCount = 4,
                    samplePostId = "7",
                    requestUrl = "https://x/?a=1&b=2",
                ),
            ),
        )

        val expected = """
            {"liveProvidersEnabled":true,"generatedAtEpochMs":5,
             "results":[{"source":"HITOMI","checkName":"source-probe","status":"FAILED","latencyMs":12,
               "failureReason":"NETWORK","message":"failed=1 <x>","checkedAtEpochMs":3}],
             "probeResults":[{"source":"HITOMI","checkName":"newest-search","status":"OK","latencyMs":1,
               "checkedAtEpochMs":2,"includeTags":["a"],
               "includeTerms":[{"value":"najar","facet":"ARTIST","sourceNamespace":"artist"},{"value":"b","facet":"TAG"}],
               "autocompletePrefix":"na","itemCount":4,"samplePostId":"7","requestUrl":"https://x/?a=1&b=2"}]}
        """

        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(providerHealthReportJson(report)))
    }

    @Test
    fun `probe cases ignore unknown keys and take nulls and missing keys as their defaults`() {
        val cases = ProviderProbeCases.fromJson(
            """[{"source":"IWARA","unknown":{"a":1},"includeTags":null,"includeTerms":[{"value":"v","facet":null}],
                 "sort":null,"mediaProbe":null,"autocompleteProbes":[{"prefix":"p"}],"relatedSeedPostId":" ",
                 "diagnosticUrls":null}]""",
        )

        assertEquals(
            listOf(
                ProviderProbeCase(
                    source = SourceKey.IWARA,
                    includeTerms = listOf(SearchTerm("v")),
                    autocompleteProbes = listOf(ProviderAutocompleteProbe("p")),
                ),
            ),
            cases,
        )
    }
}
