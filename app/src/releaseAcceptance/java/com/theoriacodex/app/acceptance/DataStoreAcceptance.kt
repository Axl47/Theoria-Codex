package com.theoriacodex.app.acceptance

import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.storage.withDataStoreScope
import com.theoriacodex.data.repository.CodexPostOpen
import com.theoriacodex.data.repository.DATASTORE_SETTINGS_FILE_NAME
import com.theoriacodex.data.repository.DATASTORE_STATISTICS_FILE_NAME
import com.theoriacodex.data.repository.DATASTORE_UI_RESTORE_FILE_NAME
import com.theoriacodex.data.repository.DataStoreSettingsRepository
import com.theoriacodex.data.repository.DataStoreSiteProfileRepository
import com.theoriacodex.data.repository.DataStoreStatisticsRepository
import com.theoriacodex.data.repository.DataStoreUiRestoreRepository
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.ProviderHealthSnapshotStatus
import com.theoriacodex.data.repository.SITE_PROFILES_FILE_NAME
import com.theoriacodex.data.repository.SearchAnimationFilterRestoreState
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal suspend fun writeDataStores(current: File, shipped: File) {
    check(current.mkdirs() && shipped.mkdirs()) { "could not create ${current.path} / ${shipped.path}" }
    withDataStoreScope { scope ->
        val settings = DataStoreSettingsRepository(current, scope)
        settings.updateSettings {
            it.copy(oldSearchBar = true, followedCreators = listOf(followedCreator), creatorAliases = listOf(linkedCreators))
        }
        check(settings.addFavoriteTag(PROFILE, SourceKey.GELBOORU, listOf("cat_ears", "fox_ears"), FAVORITE_NAME)) { "favorite tag was not added" }
        DataStoreUiRestoreRepository(current, scope).apply {
            setLastTab("codex")
            setSearchScrollState("h", SearchScrollState(7, 12))
            setFeedFabRestoreState("ctx", currentFeedFilters)
            updateUnitAlerts { unitAlerts }
            setViewerLaunchContext(launchContext)
            updateInProgressHidden { hiddenPositions }
            updateLeftUnfiled { leftUnfiled }
        }
        DataStoreStatisticsRepository(current, scope).apply {
            recordAppOpen(PROFILE)
            recordWatchedPost(PROFILE, SourceKey.PIXIV, setOf("cat"), CodexPostOpen("codex", "PIXIV:1", "Label & <x>"))
            recordSearch(PROFILE, setOf(SourceKey.PIXIV), searchedTerms)
        }
    }
    shipped.resolve(DATASTORE_SETTINGS_FILE_NAME).writeText(SHIPPED_SETTINGS)
    shipped.resolve(DATASTORE_UI_RESTORE_FILE_NAME).writeText(SHIPPED_UI_RESTORE)
    shipped.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(SHIPPED_STATISTICS)
    val shippedV3 = shipped.resolve(SHIPPED_V3_DIRECTORY)
    check(shippedV3.mkdirs()) { "could not create ${shippedV3.path}" }
    shippedV3.resolve(DATASTORE_STATISTICS_FILE_NAME).writeText(SHIPPED_STATISTICS_V3)
    shipped.resolve(SITE_PROFILES_FILE_NAME).writeText(SHIPPED_SITES)
}

internal suspend fun verifyDataStores(current: File, shipped: File) {
    withDataStoreScope { scope ->
        val settings = DataStoreSettingsRepository(current, scope).apply { awaitReady() }.observeSettings().first()
        val favorites = settings.favoriteTagsByProfile[PROFILE]
        check(settings.oldSearchBar && favorites?.singleOrNull()?.name == FAVORITE_NAME) { "oldSearchBar=${settings.oldSearchBar} favorites=$favorites" }
        check(settings.followedCreators == listOf(followedCreator)) { "followed creators were ${settings.followedCreators}" }
        check(settings.creatorAliases == listOf(linkedCreators)) { "linked creators were ${settings.creatorAliases}" }
        DataStoreUiRestoreRepository(current, scope).apply {
            awaitReady()
            val lastTab = getLastTab()
            check(lastTab == "codex") { "last tab was $lastTab" }
            val scroll = getSearchScrollState("h")
            check(scroll == SearchScrollState(7, 12)) { "search scroll state was $scroll" }
            val fabStates = getFeedFabRestoreStates()
            check(fabStates == mapOf("ctx" to currentFeedFilters)) { "fab restore states were $fabStates" }
            val alerts = observeUnitAlerts().first()
            check(alerts == unitAlerts) { "unit alerts were $alerts" }
            val launch = observeViewerLaunchContext().first()
            check(launch == launchContext) { "viewer launch context was $launch" }
            val hidden = observeInProgressHidden().first()
            check(hidden == hiddenPositions) { "hidden reading positions were $hidden" }
            val left = observeLeftUnfiled().first()
            check(left == leftUnfiled) { "likes left unfiled were $left" }
        }
        val repository = DataStoreStatisticsRepository(current, scope).apply { awaitReady() }
        val statistics = repository.observeLifetime(PROFILE).first()
        check(statistics.appOpenCount == 1L && statistics.watchedPostCount == 1L) { "statistics open/watched counts were ${statistics.appOpenCount} / ${statistics.watchedPostCount}" }
        val codexPost = statistics.codexStatistics["codex"]?.posts?.get("PIXIV:1")
        check(codexPost?.label == "Label & <x>") { "codex stats PIXIV:1 was $codexPost in ${statistics.codexStatistics}" }
        check(statistics.searchedOn.keys.map { it.term }.toSet() == searchedTerms) { "search dates were ${statistics.searchedOn}" }
        val years = repository.observeAvailableYears(PROFILE).first()
        check(years.size == 1) { "statistics years were $years" }
        val year = repository.observeYear(PROFILE, years.single()).first()?.statistics
        check(year?.appOpenCount == 1L && year.watchedPostCount == 1L) { "statistics year ${years.single()} was $year" }
    }
    verifyCurrentKeys(current)
    withDataStoreScope { scope -> verifyShipped(shipped, scope) }
}

private fun verifyCurrentKeys(current: File) {
    val settings = current.json(DATASTORE_SETTINGS_FILE_NAME)
    check(settings.keys == setOf("schemaVersion", "settings")) { "settings keys were ${settings.keys}" }
    val favorite = settings.getValue("settings").jsonObject.getValue("favoriteTagsByProfile").jsonObject
        .getValue(PROFILE).jsonArray.single().jsonObject
    check(favorite.keys == setOf("source", "tag", "tags", "name")) { "favorite keys were ${favorite.keys}" }
    val follow = settings.getValue("settings").jsonObject.getValue("followedCreators").jsonArray.single().jsonObject
    check(
        follow.keys == setOf(
            "source", "name", "profileId", "profileUrl", "uploadsQuery", "membershipId", "seenPostIds", "latestPostIds",
            "checkedAtEpochMs", "attemptedAtEpochMs", "addedAtEpochMs", "unannounced", "comeback", "baselineAtEpochMs",
        ),
    ) { "followed creator keys were ${follow.keys}" }
    val alias = settings.getValue("settings").jsonObject.getValue("creatorAliases").jsonArray.single().jsonArray.first().jsonObject
    check(alias.keys == setOf("source", "displayName", "profileId", "profileUrl", "uploadsQuery")) { "linked creator keys were ${alias.keys}" }
    val restore = current.json(DATASTORE_UI_RESTORE_FILE_NAME)
    check(restore.keys == setOf("schemaVersion", "state")) { "restore keys were ${restore.keys}" }
    val state = restore.getValue("state").jsonObject
    check(
        state.keys == setOf(
            "lastTab", "searchScrollStates", "feedFabRestoreStates", "viewerLaunchContext", "savedSearchNewPosts",
            "switchSourceSkipped", "unitAlerts", "inProgressHidden", "leftUnfiled",
        ),
    ) { "state keys were ${state.keys}" }
    check(state.getValue("searchScrollStates").jsonObject.getValue("h").jsonObject.keys ==
        setOf("firstVisibleItemIndex", "firstVisibleItemOffsetPx")) { "scroll state keys were ${state.getValue("searchScrollStates").jsonObject.getValue("h").jsonObject.keys}" }
    check(state.getValue("viewerLaunchContext").jsonObject.keys ==
        setOf("queryHash", "startIndex", "streamSource", "scrollOffsetHint")) { "launch context keys were ${state.getValue("viewerLaunchContext").jsonObject.keys}" }
    val alert = state.getValue("unitAlerts").jsonObject.getValue(ALERT_UNIT).jsonObject
    check(alert.keys == setOf("pending", "since", "announcedAt", "baselineAt", "listed", "witness")) { "unit alert keys were ${alert.keys}" }
    val filters = state.getValue("feedFabRestoreStates").jsonObject.getValue("ctx").jsonObject
    check(filters["stillsOnly"]?.jsonPrimitive?.content == "true") { "feed filters were $filters" }
    val statistics = current.json(DATASTORE_STATISTICS_FILE_NAME)
    check(statistics.keys == setOf("schemaVersion", "profiles")) { "statistics keys were ${statistics.keys}" }
    val version = statistics.getValue("schemaVersion").jsonPrimitive.content
    check(version == STATISTICS_SCHEMA_VERSION) { "statistics schema version was $version" }
    val profiles = statistics.getValue("profiles").jsonObject
    check(profiles.keys == setOf(PROFILE)) { "statistics profiles were ${profiles.keys}" }
    val profile = profiles.getValue(PROFILE).jsonObject
    check(profile.keys == setOf("years", "lifetimeWatchedByTag", "lifetimeWatchedTagFloors")) {
        "profile statistics keys were ${profile.keys}"
    }
    val year = profile.getValue("years").jsonObject.values.single().jsonObject
    val post = year.getValue("codexStatistics").jsonObject.getValue("codex").jsonObject
        .getValue("posts").jsonObject.getValue("PIXIV:1").jsonObject
    check(post.keys == setOf("label", "opens", "videoMs", "imageMs")) { "post stats keys were ${post.keys}" }
    val searched = year.getValue("searchedOn").jsonArray.single().jsonObject
    check(searched.keys == setOf("source", "tag", "date")) { "search date keys were ${searched.keys}" }
    val typed = year.getValue("typedSearchedOn").jsonArray.single().jsonObject
    check(typed.keys == setOf("source", "tag", "facet", "sourceNamespace", "date")) { "typed search date keys were ${typed.keys}" }
}

private suspend fun verifyShipped(shipped: File, scope: CoroutineScope) {
    val settings = DataStoreSettingsRepository(shipped, scope).apply { awaitReady() }.observeSettings().first()
    check(settings.oldSearchBar && settings.followedCreators.single().membershipId == "follow-1") { "oldSearchBar=${settings.oldSearchBar} followed creators=${settings.followedCreators}" }
    check(settings.providerHealth.getValue(SourceKey.PIXIV).status == ProviderHealthSnapshotStatus.DEGRADED) { "pixiv provider health was ${settings.providerHealth[SourceKey.PIXIV]}" }
    DataStoreUiRestoreRepository(shipped, scope).apply {
        awaitReady()
        val lastTab = getLastTab()
        check(lastTab == "codex") { "last tab was $lastTab" }
        val scroll = getSearchScrollState("h")
        check(scroll == SearchScrollState(7, 12)) { "search scroll state was $scroll" }
        val fabStates = getFeedFabRestoreStates()
        check(fabStates.getValue("ctx") == feedFilters) { "fab restore states were $fabStates" }
        val launch = observeViewerLaunchContext().first()
        check(launch == launchContext) { "viewer launch context was $launch" }
        check(observeInProgressHidden().first().isEmpty()) { "shipped data unexpectedly hid reading positions" }
        check(observeLeftUnfiled().first().isEmpty()) { "shipped data unexpectedly left likes unfiled" }
    }
    val shippedStatistics = DataStoreStatisticsRepository(shipped, scope).apply { awaitReady() }
    val statistics = shippedStatistics.observeLifetime(PROFILE).first()
    val history = shippedStatistics.observeYear(PROFILE, 2026).first()?.statistics?.history.orEmpty()
    check(statistics.appOpenCount == 3L && history[LocalDate.of(2026, 11, 2)]?.watchedPostCount == 2L) { "open count ${statistics.appOpenCount} history $history" }
    check(statistics.codexStatistics.getValue("c").posts.getValue("PIXIV:1").opens == 2L) { "codex stats c was ${statistics.codexStatistics["c"]}" }
    verifyShippedV3(shipped.resolve(SHIPPED_V3_DIRECTORY), scope)
    val sites = DataStoreSiteProfileRepository(shipped, scope).apply { awaitReady() }
    val profiles = sites.observeProfiles().first()
    check(profiles.single().label == "Safe") { "site profiles were $profiles" }
    check(sites.update(SITE_ID) { it.copy(label = "Renamed") }) { "site update did not apply" }
    val site = shipped.json(SITE_PROFILES_FILE_NAME).getValue("sites").jsonArray.single().jsonObject
    check(site.getValue("label").jsonPrimitive.content == "Renamed") { "site label json was ${site["label"]}" }
    check(site.keys == setOf("sourceId", "baseUrl", "label", "family", "credentialsRequired", "addedAt")) { "site keys were ${site.keys}" }
}

private suspend fun verifyShippedV3(shipped: File, scope: CoroutineScope) {
    val repository = DataStoreStatisticsRepository(shipped, scope).apply { awaitReady() }
    val main = repository.observeLifetime(PROFILE).first()
    check(main.appOpenCount == 4L && main.watchedPostCount == 40L) { "v3 main counters were ${main.appOpenCount} / ${main.watchedPostCount}" }
    check(main.watchedTagFloors == mapOf(SourceKey.GELBOORU to 4L)) { "v3 main floors were ${main.watchedTagFloors}" }
    check(main.codexStatistics.keys == setOf("c") && main.codexEntryCounts.keys == setOf("c")) { "v3 main codices were ${main.codexStatistics.keys} / ${main.codexEntryCounts}" }
    val alt = repository.observeLifetime(ALT_PROFILE).first()
    check(alt.codexStatistics.getValue(ALT_CODEX).posts.getValue("PIXIV:2").opens == 3L) { "v3 alt codex stats were ${alt.codexStatistics}" }
    check(alt.codexEntryCounts == mapOf(ALT_CODEX to 5L)) { "v3 alt codex entries were ${alt.codexEntryCounts}" }
    check(alt.appOpenCount == 0L && alt.watchedPostCount == 0L && alt.watchedTagFloors.isEmpty()) { "v3 alt counters were $alt" }
}

private fun File.json(name: String): JsonObject = Json.parseToJsonElement(resolve(name).readText()).jsonObject

private const val PROFILE = "profile-main"
private const val ALT_PROFILE = "profile-alt"
private const val ALT_CODEX = "profile_codex_profile-alt_1"
private const val SHIPPED_V3_DIRECTORY = "statistics-v3"
private const val STATISTICS_SCHEMA_VERSION = "4"
private const val FAVORITE_NAME = "Ears & <co>"
private const val SITE_ID = "custom_safebooru_org"

private val feedFilters = FeedFabRestoreState(
    followedSources = listOf("PIXIV"),
    animatedOnly = true,
    sortMode = "NEWEST",
    searchAnimationByScope = mapOf("s" to SearchAnimationFilterRestoreState(1, 9)),
)

private val currentFeedFilters = feedFilters.copy(animatedOnly = false, stillsOnly = true)

private val linkedCreators = listOf("artist", "alt").map { name ->
    CreatorProfile(SourceKey.PIXIV, name, "id-$name", "https://example.test/$name", "user:$name")
}

private val followedCreator = FollowedCreator(
    creator = linkedCreators.first(),
    membershipId = "follow-current",
    marks = NewPostMarks(
        knownPostIds = listOf("1"),
        latestPostIds = listOf("2", "1"),
        checkedAtEpochMs = 30,
        addedAtEpochMs = 10,
        unannouncedPostIds = listOf("2"),
        comeback = true,
        baselineAtEpochMs = 20,
    ),
    attemptedAtEpochMs = 31,
)

private const val ALERT_UNIT = "creator:follow-current"
private val unitAlerts = mapOf(
    ALERT_UNIT to UnitAlert(pending = 2, since = 40, announcedAt = 41, baselineAt = 20, listed = true, witness = "2"),
)

private val searchedTerms = setOf(SearchTerm("cat"), SearchTerm("artist name", SearchFacet.ARTIST, "artist"))

private val hiddenPositions = mapOf("gallery:WATCHED:PIXIV:1" to "5:5")
private val leftUnfiled = setOf("system_likes_codex/PIXIV:1")

private val launchContext = ViewerLaunchContext("q", 4, ViewerStreamSource.CODEX, 21)

private const val SHIPPED_SETTINGS = """{"schemaVersion":3,"settings":{"followedCreators":[{"source":"PIXIV",""" +
    """"name":"Artist","profileId":"3","uploadsQuery":"user:3","membershipId":"follow-1","seenPostIds":[],""" +
    """"latestPostIds":[]}],"sourceCatalogVersion":3,"enabledSources":["PIXIV"],"sourceWeights":{"PIXIV":1.0},""" +
    """"oldSearchBar":true,"lastSelectedTabRoute":"codex","recommendationProfiles":[{"profileId":"profile-main",""" +
    """"name":"Main & more"}],"activeProfileId":"profile-main","providerHealth":[{"source":"PIXIV",""" +
    """"status":"DEGRADED","checkedAtEpochMs":5}]},"legacyImports":[]}"""

private const val SHIPPED_UI_RESTORE = """{"schemaVersion":2,"state":{"lastTab":"codex","searchScrollStates":""" +
    """{"h":{"firstVisibleItemIndex":7,"firstVisibleItemOffsetPx":12}},"feedFabRestoreStates":{"ctx":{""" +
    """"excludedSavedSearches":[],"followedSources":["PIXIV"],"followedAuthors":[],"animatedOnly":true,""" +
    """"hideLiked":false,"hideSaved":false,"hideWatched":false,"durationMinBucket":0,"durationMaxBucket":25,""" +
    """"sortMode":"NEWEST","fullColorOnly":false,"searchAnimationByScope":{"s":{"animatedOnly":true,""" +
    """"durationMinBucket":1,"durationMaxBucket":9}}}},"viewerLaunchContext":{"queryHash":"q","startIndex":4,""" +
    """"streamSource":"CODEX","scrollOffsetHint":21}},"legacyImports":[]}"""

private const val SHIPPED_STATISTICS = """{"schemaVersion":2,"statistics":{"history":{"2026-11-02":""" +
    """{"appOpenCount":1,"watchedPostCount":2}},"codexStatistics":{"c":{"browsingMs":5,"posts":{"PIXIV:1":""" +
    """{"label":"L","opens":2}}}},"appOpenCount":3,"watchedBySource":{"PIXIV":2},"watchedByTag":""" +
    """[{"source":"PIXIV","tag":"cat","count":2}],"searchesByTypedTag":[{"source":"PIXIV","tag":"a",""" +
    """"facet":"ARTIST","sourceNamespace":"artist","count":1}]}}"""

private const val SHIPPED_STATISTICS_V3 = """{"schemaVersion":3,"statistics":{"codexStatistics":{"c":{"browsingMs":5,""" +
    """"posts":{"PIXIV:1":{"label":"L","opens":1}}},"profile_codex_profile-alt_1":{"browsingMs":7,"posts":""" +
    """{"PIXIV:2":{"label":"Alt","opens":3}}}},"appOpenCount":4,"watchedPostCount":40,"watchedBySource":""" +
    """{"GELBOORU":40},"watchedByTag":[{"source":"GELBOORU","tag":"blush","count":9}],"watchedTagFloors":""" +
    """{"GELBOORU":4},"codexEntryCounts":{"c":2,"profile_codex_profile-alt_1":5}}}"""

private const val SHIPPED_SITES = """{"schemaVersion":1,"sites":[{"sourceId":"custom_safebooru_org",""" +
    """"baseUrl":"https://safebooru.org","label":"Safe","family":"GELBOORU_02","credentialsRequired":false,""" +
    """"addedAt":1}]}"""
