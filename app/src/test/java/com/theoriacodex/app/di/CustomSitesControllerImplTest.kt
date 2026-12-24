package com.theoriacodex.app.di

import com.theoriacodex.app.customsites.BuiltInAgentStore
import com.theoriacodex.app.customsites.BuiltInTestResult
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import java.net.SocketTimeoutException
import com.theoriacodex.app.customsites.CredentialEdit
import com.theoriacodex.app.customsites.CustomSiteAvailability
import com.theoriacodex.app.customsites.CustomSiteDraft
import com.theoriacodex.app.customsites.CustomSiteEdit
import com.theoriacodex.app.customsites.HeaderEdit
import com.theoriacodex.app.customsites.CustomSiteMutation
import com.theoriacodex.app.customsites.FakeBrowserCookieStore
import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.sourceauth.InMemorySiteCredentialsStore
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemorySiteProfileRepository
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.source.ProtocolFamily
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.domain.source.SiteCredentials
import com.theoriacodex.domain.source.SiteHeaders
import com.theoriacodex.domain.source.SiteProbeResult
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.sources.custom.FamilyProbe
import com.theoriacodex.sources.custom.GelbooruFamily
import com.theoriacodex.sources.custom.SiteFamily
import com.theoriacodex.sources.custom.SiteFamilyRegistry
import com.theoriacodex.sources.custom.SiteProber
import com.theoriacodex.sources.custom.SiteRequestContext
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry

@OptIn(ExperimentalCoroutinesApi::class)
class CustomSitesControllerImplTest {
    private val profiles = InMemorySiteProfileRepository()
    private val keys = InMemorySiteCredentialsStore()
    private val settings = InMemorySettingsRepository()
    private val family = ScriptedFamily()
    private val families = SiteFamilyRegistry(listOf(family), emptyList())
    private var libraryHasData = false
    private var now = 1_000L
    private val outages = HostOutageTracker()
    private val cookieStore = FakeBrowserCookieStore()

    private val installs = mutableListOf<Pair<Set<SourceKey>, Set<SourceKey>>>()
    private val labels = mutableMapOf<SourceKey, String>()

    private val bridge = SiteCookieBridge(cookieStore)
    private val builtInAgents = object : BuiltInAgentStore {
        val saved = mutableMapOf<String, String>()
        override fun read(): Map<String, String> = saved
        override fun save(host: String, userAgent: String) {
            saved[host] = userAgent
        }
    }
    private val clearanceChecks = mutableListOf<Pair<String, String>>()
    private var challengeCleared = true
    private val rateLimitRetries = mutableListOf<String>()
    private var stillLimited = true
    private var builtInSearch: suspend () -> Boolean = { true }

    private class Graph(val controller: CustomSitesControllerImpl, val registry: CompositeSourceAdapterRegistry)

    private fun TestScope.graph(): Graph {
        val scope: CoroutineScope = backgroundScope + UnconfinedTestDispatcher(testScheduler)
        var built: CustomSourceRuntime? = null
        val runtime = CustomSourceRuntime(profiles.observeProfiles(), keys, families, NoNetwork, scope) { presentations ->
            installs += presentations.mapTo(mutableSetOf()) { it.source } to built?.snapshot?.value?.adapters?.keys.orEmpty()
            presentations.forEach { labels[it.source] = it.label }
        }
        built = runtime
        val controller = CustomSitesControllerImpl(
            profiles = profiles,
            credentials = keys,
            prober = SiteProber(families, NoNetwork, builtInHosts = emptyMap()),
            runtime = runtime.snapshot,
            settings = settings,
            openedSettings = settings.observeSettings(),
            library = { libraryHasData },
            scope = scope,
            outages = outages,
            cookieBridge = bridge,
            builtInAgents = builtInAgents,
            clearsChallenge = { url, agent ->
                clearanceChecks += url to agent
                challengeCleared
            },
            retryRateLimit = { url ->
                rateLimitRetries += url
                val host = checkNotNull(HostOutageTracker.hostKey(url))
                if (!stillLimited) outages.lift(host, outages.outages.value.getValue(host))
            },
            runBuiltInSearch = { builtInSearch() },
            clock = { now },
        )
        return Graph(controller, CompositeSourceAdapterRegistry(FakeRegistry(), MutableStateFlow(emptySet()), runtime.snapshot))
    }

    @Test
    fun `an added site becomes an available source and joins Unified only when asked`() = runTest {
        val graph = graph()

        assertEquals(CustomSiteMutation.Success, graph.controller.add(draft(include = true)))

        val summary = graph.controller.sites.value.single()
        assertEquals(CustomSiteAvailability.AVAILABLE, summary.availability)
        assertEquals("Booru", summary.label)
        assertTrue(summary.includedInUnifiedAndForYou)
        assertEquals(setOf(SITE), graph.registry.availableSources())
        assertEquals(SITE, graph.registry.adapterFor(SITE)?.sourceKey)
        assertTrue(SITE in settings.observeSettings().first().runtime.enabledSources)
    }

    @Test
    fun `presentations are installed before a site's adapter appears and withdrawn after it goes`() = runTest {
        val graph = graph()

        graph.controller.add(draft())
        assertTrue("installed while the adapter was still hidden", installs.any { (installed, visible) -> SITE in installed && SITE !in visible })
        assertEquals("Booru", labels[SITE])

        installs.clear()
        graph.controller.remove(SITE.id)
        assertEquals(listOf(setOf(SITE) to setOf(SITE), emptySet<SourceKey>() to emptySet()), installs)
    }

    @Test
    fun `a restored keyed site is unavailable until keys are entered, and again after they are cleared`() = runTest {
        profiles.mergeRestored(listOf(profile(credentialsRequired = true)))
        val graph = graph()
        assertEquals(CustomSiteAvailability.NEEDS_CREDENTIALS, graph.controller.sites.value.single().availability)
        assertNull(graph.registry.adapterFor(SITE))

        graph.controller.update(SITE.id, CustomSiteEdit(credentials = CredentialEdit.Replace(SiteCredentials("42", "k"))))

        assertEquals(CustomSiteAvailability.AVAILABLE, graph.controller.sites.value.single().availability)
        assertTrue(graph.controller.sites.value.single().hasCredentials)
        assertNotNull(graph.registry.adapterFor(SITE))

        graph.controller.update(SITE.id, CustomSiteEdit(credentials = CredentialEdit.Clear))

        assertEquals(CustomSiteAvailability.NEEDS_CREDENTIALS, graph.controller.sites.value.single().availability)
        assertEquals(emptySet<SourceKey>(), graph.registry.availableSources())
    }

    @Test
    fun `a family this version does not know is kept and reported`() = runTest {
        profiles.mergeRestored(listOf(profile().copy(familyId = "MOEBOORU")))
        val graph = graph()

        assertEquals(CustomSiteAvailability.UNSUPPORTED_FAMILY, graph.controller.sites.value.single().availability)
        assertNull(graph.registry.adapterFor(SITE))
    }

    @Test
    fun `re-adding a site with library data asks before reconnecting`() = runTest {
        val graph = graph()
        libraryHasData = true

        assertEquals(CustomSiteMutation.ReconnectConfirmationNeeded("booru.example"), graph.controller.add(draft()))
        assertEquals(emptyList<SiteProfile>(), profiles.observeProfiles().first())
        assertEquals(CustomSiteMutation.Success, graph.controller.add(draft().copy(confirmReconnect = true)))
        assertEquals(CustomSiteMutation.DuplicateHost(SITE.id), graph.controller.add(draft()))
    }

    @Test
    fun `labels are trimmed and bounded`() = runTest {
        val graph = graph()

        assertEquals(CustomSiteMutation.InvalidLabel(SiteProfile.MAX_LABEL_LENGTH), graph.controller.add(draft(label = "  ")))
        assertEquals(CustomSiteMutation.InvalidLabel(SiteProfile.MAX_LABEL_LENGTH), graph.controller.add(draft(label = "x".repeat(41))))
        graph.controller.add(draft(label = "  Mine  "))
        assertEquals("Mine", graph.controller.sites.value.single().label)
    }

    @Test
    fun `removing a site drops its profile, keys, opt-in and cookies`() = runTest {
        val graph = graph()
        graph.controller.add(draft(include = true).copy(credentials = SiteCredentials("42", "k")))

        assertEquals(CustomSiteMutation.Success, graph.controller.remove(SITE.id))

        assertEquals(emptyList<Any>(), graph.controller.sites.value)
        assertNull(keys.get(SITE.id))
        assertFalse(SITE in settings.observeSettings().first().runtime.enabledSources)
        assertEquals(emptySet<SourceKey>(), graph.registry.availableSources())
        assertEquals(listOf("https://booru.example/"), cookieStore.expired)
        assertEquals(CustomSiteMutation.NotFound, graph.controller.remove(SITE.id))
    }

    @Test
    fun `a link that led to setup is ready once the live source has its keys`() = runTest {
        val graph = graph()
        val link = "https://booru.example/index.php?page=post&s=view&id=7"

        graph.controller.add(draft().copy(credentials = SiteCredentials("name", "key"), linkAfterSetup = link))

        assertEquals(link, graph.controller.linkAfterSetup.value)
        assertTrue(graph.controller.sites.value.single().hasCredentials)
        graph.controller.clearLinkAfterSetup()
        assertNull(graph.controller.linkAfterSetup.value)
    }

    @Test
    fun `a link that led to setup gives way to a newer site waiting for the save (ADR 0243)`() = runTest {
        val graph = graph()
        graph.controller.requestSetup("https://other.example", probe = false)

        graph.controller.add(draft().copy(linkAfterSetup = "https://booru.example/index.php?page=post&s=view&id=7"))

        assertNull(graph.controller.linkAfterSetup.value)
    }

    @Test
    fun `adding a site, changing its keys and a passing re-test each lift its down mark`() = runTest {
        val graph = graph()
        val markDown = { outages.record("https://booru.example/posts.json", HostOutageKind.CHALLENGE) }

        markDown()
        graph.controller.add(draft())
        assertTrue("add", outages.outages.value.isEmpty())

        markDown()
        graph.controller.update(SITE.id, CustomSiteEdit(label = "Renamed"))
        assertFalse("keys unchanged", outages.outages.value.isEmpty())
        graph.controller.update(SITE.id, CustomSiteEdit(credentials = CredentialEdit.Replace(SiteCredentials("name", "key"))))
        assertTrue("new keys", outages.outages.value.isEmpty())

        markDown()
        graph.controller.retest(SITE.id)
        assertTrue("re-test", outages.outages.value.isEmpty())
    }

    @Test
    fun `re-test refreshes the verified time on the same family and never switches family`() = runTest {
        val graph = graph()
        graph.controller.add(draft())
        now = 2_000L

        assertTrue(graph.controller.retest(SITE.id) is SiteProbeResult.Supported)
        assertEquals(2_000L, graph.controller.sites.value.single().verifiedAtEpochMs)

        now = 3_000L
        family.answer = FamilyProbe.NoMatch
        assertTrue(graph.controller.retest(SITE.id) is SiteProbeResult.NotABooru)
        assertEquals(2_000L, graph.controller.sites.value.single().verifiedAtEpochMs)
        assertEquals(ProtocolFamily.GELBOORU_02, graph.controller.sites.value.single().family)
    }

    @Test
    fun `testing a rate-limited built-in site asks once and tests it only when the limit is over (ADR 0315)`() = runTest {
        val controller = graph().controller
        var searches = 0
        builtInSearch = { searches++; true }
        outages.recordResponse("https://nhentai.net/api/v2/search", 429, emptyMap())

        assertEquals(BuiltInTestResult.RATE_LIMITED, controller.testBuiltIn(SourceKey.NHENTAI))
        assertEquals(0, searches)
        assertEquals(listOf("https://nhentai.net/"), rateLimitRetries)
        assertTrue(outages.isRateLimited("https://nhentai.net/"))
        assertFalse(controller.checkVerification(SourceKey.NHENTAI, "WebView/2"))
        assertTrue(clearanceChecks.isEmpty())

        stillLimited = false
        assertEquals(BuiltInTestResult.WORKING, controller.testBuiltIn(SourceKey.NHENTAI))
        assertEquals(1, searches)
        assertFalse(outages.isRateLimited("https://nhentai.net/"))
    }

    @Test
    fun `re-testing a rate-limited custom site asks each limited host once and probes only when none is limited (ADR 0315)`() = runTest {
        val controller = graph().controller
        controller.add(draft())
        family.probedWith = null
        outages.recordResponse("https://booru.example/posts.json", 429, emptyMap())
        outages.recordResponse("https://img.booru.example/a.jpg", 429, emptyMap())

        val limited = controller.retest(SITE.id)
        assertEquals(ProbeFailure.RATE_LIMITED, (limited as SiteProbeResult.Unreachable).reason)
        assertEquals(null, family.probedWith)
        assertEquals(2, rateLimitRetries.size)
        assertTrue("https://img.booru.example/" in rateLimitRetries)

        stillLimited = false
        assertTrue(controller.retest(SITE.id) is SiteProbeResult.Supported)
        assertTrue(outages.rateLimits().isEmpty())
    }

    @Test
    fun `checking a verification probes with the browser agent and changes nothing`() = runTest {
        val graph = graph()
        val stored = SiteHeaders(userAgent = "Old/1", referer = "https://ref.example/")
        graph.controller.add(draft().copy(headers = stored))
        outages.record("https://booru.example/posts.json", HostOutageKind.CHALLENGE)
        now = 5_000L

        assertTrue(graph.controller.checkVerification(SITE, "WebView/2"))
        assertEquals(SiteHeaders(userAgent = "WebView/2", referer = "https://ref.example/"), family.probedWith)
        family.answer = FamilyProbe.Failed(ProbeFailure.BLOCKED)
        assertFalse(graph.controller.checkVerification(SITE, "WebView/2"))

        val site = graph.controller.sites.value.single()
        assertEquals(stored, site.headers)
        assertEquals(1_000L, site.verifiedAtEpochMs)
        assertEquals(setOf("booru.example"), outages.outages.value.keys)
        assertEquals(0, cookieStore.flushes)
    }

    @Test
    fun `completing a verification saves the agent beside the other headers, clears the outage and flushes cookies`() = runTest {
        val graph = graph()
        graph.controller.add(draft().copy(headers = SiteHeaders(userAgent = "Old/1", referer = "https://ref.example/")))
        outages.record("https://booru.example/posts.json", HostOutageKind.CHALLENGE)
        now = 5_000L
        assertTrue(graph.controller.checkVerification(SITE, "WebView/2"))
        family.probedWith = null

        graph.controller.completeVerification(SITE, "WebView/2")

        assertEquals(setOf("booru.example"), outages.working.value)
        val site = graph.controller.sites.value.single()
        assertEquals(SiteHeaders(userAgent = "WebView/2", referer = "https://ref.example/"), site.headers)
        assertEquals(5_000L, site.verifiedAtEpochMs)
        assertTrue(outages.outages.value.isEmpty())
        assertEquals(1, cookieStore.flushes)
        assertNull("completing makes no request", family.probedWith)
    }

    @Test
    fun `an edit to one header keeps the other as stored`() = runTest {
        val graph = graph()
        graph.controller.add(draft().copy(headers = SiteHeaders(userAgent = "Old/1", referer = "https://ref.example/")))
        graph.controller.completeVerification(SITE, "WebView/2")

        graph.controller.update(SITE.id, CustomSiteEdit(referer = HeaderEdit.Replace(null)))

        assertEquals(SiteHeaders(userAgent = "WebView/2"), graph.controller.sites.value.single().headers)
    }

    @Test
    fun `testing a built-in source retries it and reports what the real search found`() = runTest {
        val graph = graph()
        outages.record("https://www.iwara.tv/", HostOutageKind.MAINTENANCE)
        assertEquals(BuiltInTestResult.WORKING, graph.controller.testBuiltIn(SourceKey.IWARA))
        assertTrue("the old outage must not refuse the retry", outages.outages.value.isEmpty())
        assertTrue(graph.controller.builtInSites.value.first { it.source == SourceKey.IWARA }.working)

        builtInSearch = { false }
        assertEquals(BuiltInTestResult.NEEDS_ACCOUNT, graph.controller.testBuiltIn(SourceKey.IWARA))
        assertFalse(graph.controller.builtInSites.value.first { it.source == SourceKey.IWARA }.working)

        builtInSearch = { throw SourceAdapterException(SourceFailureReason.AUTH_REQUIRED) }
        assertEquals(BuiltInTestResult.NEEDS_ACCOUNT, graph.controller.testBuiltIn(SourceKey.IWARA))
        builtInSearch = { throw SocketTimeoutException() }
        assertEquals(BuiltInTestResult.UNREACHABLE, graph.controller.testBuiltIn(SourceKey.IWARA))
        builtInSearch = { error("parser broke") }
        assertEquals(BuiltInTestResult.FAILED, graph.controller.testBuiltIn(SourceKey.IWARA))
    }

    @Test
    fun `a challenge outranks a search that only succeeded through a fallback`() = runTest {
        val graph = graph()
        builtInSearch = {
            outages.record("https://api.iwara.tv/videos", HostOutageKind.CHALLENGE)
            true
        }

        assertEquals(BuiltInTestResult.NEEDS_BROWSER_CHECK, graph.controller.testBuiltIn(SourceKey.IWARA))
        assertFalse(graph.controller.builtInSites.value.first { it.source == SourceKey.IWARA }.working)
    }

    @Test
    fun `checking a built-in source tests its challenged hosts and changes nothing`() = runTest {
        val graph = graph()
        outages.record("https://api.iwara.tv/videos", HostOutageKind.CHALLENGE)

        challengeCleared = false
        assertFalse(graph.controller.checkVerification(SourceKey.IWARA, "WebView/2"))
        challengeCleared = true
        clearanceChecks.clear()
        assertTrue(graph.controller.checkVerification(SourceKey.IWARA, "WebView/2"))

        assertEquals(
            listOf("https://www.iwara.tv/" to "WebView/2", "https://api.iwara.tv/" to "WebView/2"),
            clearanceChecks,
        )
        assertTrue(graph.controller.builtInSites.value.first { it.source == SourceKey.IWARA }.needsVerification)
        assertEquals(setOf("api.iwara.tv"), outages.outages.value.keys)
        assertTrue(builtInAgents.saved.isEmpty())
    }

    @Test
    fun `completing a built-in source sends its agent and cookies, lifts the outage and marks it working`() = runTest {
        val graph = graph()
        cookieStore.cookies["api.iwara.tv"] = "cf_clearance=abc"
        outages.record("https://api.iwara.tv/videos", HostOutageKind.CHALLENGE)
        assertNull(bridge.userAgentFor("https://api.iwara.tv/videos"))
        assertNull(bridge.cookiesFor("https://api.iwara.tv/videos"))

        graph.controller.completeVerification(SourceKey.IWARA, "WebView/2")

        assertEquals("WebView/2", bridge.userAgentFor("https://api.iwara.tv/videos"))
        assertNull("other sources are untouched", bridge.userAgentFor("https://gelbooru.com/"))
        assertEquals("cf_clearance=abc", bridge.cookiesFor("https://api.iwara.tv/videos"))
        assertEquals(mapOf("iwara.tv" to "WebView/2"), builtInAgents.saved)
        assertTrue(outages.outages.value.isEmpty())
        val iwara = graph.controller.builtInSites.value.first { it.source == SourceKey.IWARA }
        assertTrue(iwara.working)
        assertFalse(iwara.needsVerification)
        assertEquals(1, cookieStore.flushes)
    }

    @Test
    fun `the unified orchestrator is rebuilt only when the custom sites change`() = runTest {
        val graph = graph()
        graph.controller.add(draft())
        val first = graph.registry.unifiedOrchestrator()

        assertSame(first, graph.registry.unifiedOrchestrator())
        graph.controller.update(SITE.id, CustomSiteEdit(label = "Renamed"))
        assertNotSame(first, graph.registry.unifiedOrchestrator())
    }

    private fun draft(label: String = "Booru", include: Boolean = false) = CustomSiteDraft(
        probe = SiteProbeResult.Supported(ADDRESS, ProtocolFamily.GELBOORU_02, "booru.example", null, credentialsRequired = false),
        label = label,
        includeInUnifiedAndForYou = include,
    )

    private fun profile(credentialsRequired: Boolean = false) = SiteProfile(
        sourceId = SITE.id,
        address = ADDRESS,
        label = "Booru",
        familyId = ProtocolFamily.GELBOORU_02.name,
        credentialsRequired = credentialsRequired,
        addedAtEpochMs = 0,
    )

    private class ScriptedFamily : SiteFamily by GelbooruFamily {
        var answer: FamilyProbe = FamilyProbe.Match(suggestedLabel = null, searchTermLimit = null)

        var probedWith: SiteHeaders? = null

        override suspend fun probe(address: SiteAddress, context: SiteRequestContext): FamilyProbe {
            probedWith = context.headers
            return answer
        }
    }

    private object NoNetwork : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("No network in this test")

        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("No network in this test")
    }

    private companion object {
        val ADDRESS = (SiteAddress.parse("booru.example") as SiteAddressParse.Valid).address
        val SITE: SourceKey = requireNotNull(SourceKey.parse(ADDRESS.derivedSourceId))
    }
}
