package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.source.SiteProfile
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer

const val PROFILE_BACKUP_MAX_BYTES = 32 * 1024 * 1024

private const val PROFILE_STATISTICS_VERSION = 6

private const val CREATOR_ALIASES_VERSION = 7

private const val SERIES_SHELVES_VERSION = 8

private const val SMART_CODICES_VERSION = 9

private const val HIDDEN_CREATORS_VERSION = 10

private const val PROFILE_BACKUP_VERSION = 10

private val PROFILE_STATISTICS_SERIALIZER = MapSerializer(String.serializer(), serializer<ProfileStatisticsStoreRecord>())

private fun ProfileBackup.version(statistics: StatisticsStoreRecord?) = when {
    settings.hiddenCreatorsByProfile.isNotEmpty() -> HIDDEN_CREATORS_VERSION
    library.codices.any { it.smartRule != null } -> SMART_CODICES_VERSION
    library.holdsShelfData() -> SERIES_SHELVES_VERSION
    settings.creatorAliases.isNotEmpty() -> CREATOR_ALIASES_VERSION
    profileStatistics != null -> PROFILE_STATISTICS_VERSION
    statistics?.watchedTagFloors != null -> 5
    extensionRepos.isNotEmpty() -> 4
    library.series.isNotEmpty() -> 3
    else -> 2
}

private const val MAX_BACKUP_EXTENSION_REPOS = 256

private const val MAX_BACKUP_SITE_PROFILES = 256

private const val MAX_NAMED_POSTS = 10

class ProfileBackupCodec {
    fun encode(backup: ProfileBackup): ByteArray =
        encodeDocument(backup).toString().toByteArray(Charsets.UTF_8).also {
            require(it.size <= PROFILE_BACKUP_MAX_BYTES) { "Backup exceeds the 32 MiB metadata limit" }
        }

    internal fun encodeDocument(written: ProfileBackup): JsonObject {
        val backup = written.writable()
        validate(backup)
        val statistics = backup.statistics?.let(StatisticsStoreRecord::fromDomain)
        return buildJsonObject {
            put("format", "theoria-profile-backup")
            put("version", backup.version(statistics))
            put("createdAt", backup.createdAtEpochMs)
            put("settings", DurableJson.encodeToJsonElement(
                serializer<SettingsStoreRecord>(), SettingsStoreRecord.fromDomain(portableSettings(backup.settings)),
            ))
            put("library", encodeLibrary(backup.library))
            put("savedSearches", backupArray(backup.savedSearches) { entry -> buildJsonObject {
                put("id", entry.id)
                put("name", entry.name)
                put("savedAt", entry.savedAtEpochMs)
                put("search", backupSearch(entry.search))
            } })
            put("readingPositions", backupArray(backup.readingPositions) { entry -> buildJsonObject {
                putId(entry.postId)
                put("section", entry.section.name)
                put("mediaNumber", entry.mediaNumber)
                put("lastViewedAt", entry.lastViewedAt)
            } })
            if (backup.galleryReadingModes != GalleryReadingChoices()) {
                put("galleryReadingModes", DurableJson.encodeToJsonElement(
                    serializer<GalleryReadingModesFile>(), encodeGalleryReadingModes(backup.galleryReadingModes),
                ))
            }
            statistics?.let { put("statistics", DurableJson.encodeToJsonElement(serializer<StatisticsStoreRecord>(), it)) }
            backup.profileStatistics?.let { profiles ->
                put("profileStatistics", DurableJson.encodeToJsonElement(PROFILE_STATISTICS_SERIALIZER,
                    profiles.toSortedMap().mapValues { (_, snapshot) -> ProfileStatisticsStoreRecord.fromDomain(snapshot) }))
            }
            if (backup.customSources.isNotEmpty()) {
                put("customSources", backupArray(backup.customSources) {
                    DurableJson.encodeToJsonElement(serializer<SiteProfileRecord>(), SiteProfileRecord.fromDomain(it))
                })
            }
            if (backup.extensionRepos.isNotEmpty()) {
                put("extensionRepos", backupArray(backup.extensionRepos) { repo -> buildJsonObject {
                    put("url", repo.url)
                    put("name", repo.name)
                    put("signingKey", repo.signingKey)
                } })
            }
        }
    }

    fun decode(bytes: ByteArray): ProfileBackup {
        require(bytes.isNotEmpty() && bytes.size <= PROFILE_BACKUP_MAX_BYTES) { "Backup must be at most 32 MiB" }
        val raw = decodeDocumentUtf8(bytes)
        checkDocumentDepth(raw)
        return decodeDocument(parseBackupObject(raw))
    }

    internal fun decodeDocument(root: JsonObject): ProfileBackup = rejectMalformedBackup {
        require(root.backupString("format") == "theoria-profile-backup") { "This is not a Theoria profile backup" }
        val version = root.backupInt("version")
        require(version in 1..PROFILE_BACKUP_VERSION) { "This backup needs a newer version of Theoria" }
        ProfileBackup(
            createdAtEpochMs = root.backupLong("createdAt"),
            settings = decodeSettings(root.backupObject("settings"), version),
            library = decodeLibrary(root.backupObject("library"), version),
            savedSearches = root.backupObjects("savedSearches", MAX_SAVED_SEARCHES).map { entry ->
                SavedSearchEntry(entry.backupString("id"), entry.backupString("name"),
                    entry.backupObject("search").readBackupSearch(), entry.backupLong("savedAt"))
            },
            readingPositions = root.backupObjects("readingPositions", MAX_READING_POSITIONS).withoutForYouSection().map { entry ->
                ReadingPosition(entry.backupId(), RecentPostSection.valueOf(entry.backupString("section")),
                    entry.backupInt("mediaNumber"), entry.backupLong("lastViewedAt"))
            },
            statistics = if ("statistics" !in root) null else DurableJson.decodeFromJsonElement(
                serializer<StatisticsStoreRecord>(), root.backupObject("statistics"),
            ).also(StatisticsStoreRecord::validate).toDomain(),
            customSources = decodeCustomSources(root),
            extensionRepos = if ("extensionRepos" !in root) emptyList() else root.backupObjects("extensionRepos", MAX_BACKUP_EXTENSION_REPOS).map { repo ->
                ExtensionRepo(repo.backupString("url"), repo.backupString("name"), repo.backupString("signingKey"))
            },
            profileStatistics = decodeProfileStatistics(root, version),
            galleryReadingModes = if ("galleryReadingModes" !in root) GalleryReadingChoices() else decodeGalleryReadingModes(
                DurableJson.decodeFromJsonElement(serializer<GalleryReadingModesFile>(), root.backupObject("galleryReadingModes")),
            ),
        ).also(::validate)
    }

    private fun decodeProfileStatistics(root: JsonObject, version: Int): Map<String, ProfileStatisticsSnapshot>? {
        if ("profileStatistics" !in root) return null
        require(version >= PROFILE_STATISTICS_VERSION) { "Invalid backup field: profileStatistics" }
        require("statistics" !in root) { "Backup holds two statistics formats" }
        return DurableJson.decodeFromJsonElement(PROFILE_STATISTICS_SERIALIZER, root.backupObject("profileStatistics"))
            .mapValues { (profileId, record) -> record.toDomain(profileId) }
    }

    private fun decodeCustomSources(root: JsonObject): List<SiteProfile> {
        if (!root.containsKey("customSources")) return emptyList()
        return root.backupObjects("customSources", MAX_BACKUP_SITE_PROFILES).map { record ->
            requireNotNull(DurableJson.decodeFromJsonElement(serializer<SiteProfileRecord>(), record).toDomainOrNull()) {
                "Backup contains an invalid site"
            }
        }
    }

    private fun encodeLibrary(library: BackupLibrary): JsonObject = buildJsonObject {
        put("codices", backupArray(library.codices) { codex -> buildJsonObject {
            put("id", codex.codexId)
            put("name", codex.name)
            put("createdAt", codex.createdAtEpochMs)
            put("automaticTags", backupArray(codex.automaticTags) { tag -> buildJsonObject {
                put("source", tag.source.id)
                put("tag", tag.tag)
                put("group", tag.groupIndex)
            } })
            codex.smartRule?.let { put("smartRule", SmartRuleCodec.element(it)) }
        } })
        put("items", backupArray(library.items) { item -> buildJsonObject {
            put("codexId", item.codexId)
            putId(item.postId)
            put("savedAt", item.savedAtEpochMs)
        } })
        put("posts", backupArray(library.posts, ::encodeBackupPost))
        put("likes", backupArray(library.likes) { like -> buildJsonObject {
            put("profileId", like.profileId)
            putId(like.postId)
            put("likedAt", like.likedAtEpochMs)
            put("tags", backupArray(like.tags) { JsonPrimitive(it) })
        } })
        put("watched", backupArray(library.watched) { entry -> buildJsonObject {
            putId(entry.post.id)
            put("viewedAt", entry.viewedAtEpochMs)
            put("origin", entry.origin.name)
            put("queryHash", entry.originQueryHash)
            put("section", entry.section.name)
            put("highestMedia", entry.maxViewedMediaNumber)
        } })
        put("searches", backupArray(library.searches, ::backupSearch))
        if (library.shelves.isNotEmpty()) put("shelves", backupArray(library.shelves) { JsonPrimitive(it) })
        if (library.series.isNotEmpty()) {
            put("series", backupArray(library.series) {
                DurableJson.encodeToJsonElement(serializer<BackupSeriesRecord>(), BackupSeriesRecord.fromDomain(it))
            })
        }
    }

    private fun decodeLibrary(root: JsonObject, version: Int): BackupLibrary {
        val seriesObjects = if ("series" !in root) emptyList() else root.backupObjects("series", MAX_BACKUP_SERIES)
        val shelfKeys = listOf("shelves", "preferredGroup", "pageLayout")
        if (version < SERIES_SHELVES_VERSION) {
            shelfKeys.firstOrNull { it in root || seriesObjects.any { series -> it in series } }?.let {
                throw IllegalArgumentException("Invalid backup field: $it")
            }
        }
        val codexObjects = root.backupObjects("codices", 10_000)
        if (version < SMART_CODICES_VERSION) {
            require(codexObjects.none { "smartRule" in it }) { "Invalid backup field: smartRule" }
        }
        val posts = root.backupObjects("posts").map(::decodeBackupPost)
        val postsById = posts.associateBy { it.id }
        return BackupLibrary(
            codices = codexObjects.map { codex ->
                Codex(codex.backupString("id"), codex.backupString("name"), codex.backupLong("createdAt"),
                    codex.backupObjects("automaticTags", 10_000).map { tag ->
                        CodexAutomaticTag(SourceKey.parseOrThrow(tag.backupString("source")),
                            tag.backupString("tag"), tag.backupInt("group"))
                    },
                    codex["smartRule"]?.takeUnless { it is JsonNull }?.let(SmartRuleCodec::decodeElement))
            },
            items = root.backupObjects("items").map {
                CodexItem(it.backupString("codexId"), it.backupId(), it.backupLong("savedAt"))
            },
            posts = posts,
            likes = root.backupObjects("likes").map {
                LikedPost(it.backupString("profileId"), it.backupId(), it.backupLong("likedAt"), it.backupStrings("tags"))
            },
            watched = root.backupObjects("watched", 2_000).withoutForYouSection().map {
                RecentPostEntry(requireNotNull(postsById[it.backupId()]) { "Recent post missing from backup" },
                    it.backupLong("viewedAt"), ViewerStreamSource.valueOf(it.backupString("origin")),
                    it["queryHash"]?.takeUnless { value -> value is JsonNull }?.jsonPrimitive?.content,
                    RecentPostSection.valueOf(it.backupString("section")), it.backupInt("highestMedia"))
            },
            searches = root.backupObjects("searches", 2_000).map { it.readBackupSearch() }
                .filterNot(RecentSearchEntry::isRetiredForYouSearch),
            series = seriesObjects.map { DurableJson.decodeFromJsonElement(serializer<BackupSeriesRecord>(), it).toDomain() },
            shelves = if ("shelves" !in root) emptyList() else root.backupStrings("shelves"),
        )
    }

    private fun decodeSettings(root: JsonObject, version: Int): AppSettings {
        val profiles = root.backupObjects("recommendationProfiles", 1_000)
        require(profiles.isNotEmpty()) { "Backup has no profiles" }
        profiles.forEach { it.backupString("profileId"); it.backupString("name") }
        validateBackupSettings(root, profiles.map { it.backupString("profileId") }.toSet())
        val record = DurableJson.decodeFromJsonElement(serializer<SettingsStoreRecord>(), root)
        if ("creatorAliases" in root) {
            require(version >= CREATOR_ALIASES_VERSION) { "Invalid backup field: creatorAliases" }
            require(record.creatorAliases.isStrictAliasList()) { "Backup contains invalid or duplicate linked creators" }
        }
        val settings = record.toDomain()
        if ("hiddenCreatorsByProfile" in root) {
            require(version >= HIDDEN_CREATORS_VERSION) { "Invalid backup field: hiddenCreatorsByProfile" }
            require(record.hiddenCreatorsByProfile == settings.hiddenCreatorsByProfile.mapValues { (_, creators) -> creators.toCreatorRecords() }) {
                "Backup contains invalid or duplicate hidden creators"
            }
        }
        require(settings.recommendationProfiles.size == profiles.size) { "Backup contains duplicate profiles" }
        require(root.backupString("activeProfileId") in settings.recommendationProfiles.map { it.profileId })
        require(root.backupObjects("followedCreators", MAX_FOLLOWED_CREATORS).size == settings.followedCreators.size) {
            "Backup contains invalid or duplicate followed creators"
        }
        return portableSettings(settings)
    }

    private fun portableSettings(settings: AppSettings): AppSettings = settings.copy(
        followedCreators = settings.followedCreators.map { it.copy(creator = portableBackupCreator(it.creator)) },
        hiddenCreatorsByProfile = settings.hiddenCreatorsByProfile.mapValues { (_, creators) ->
            creators.map(::portableBackupCreator).distinctBy(CreatorProfile::identityKey)
        },
        creatorAliases = settings.creatorAliases.map { group -> group.map(::portableBackupCreator) },
    )
}

private fun ProfileBackup.writable(): ProfileBackup {
    fun PostId.fits() = isPortableSourcePostId(sourcePostId)
    val refused = (library.posts.map(Post::id) + readingPositions.map(ReadingPosition::postId)).filterNot(PostId::fits).distinct()
    if (refused.isNotEmpty()) {
        Diagnostics.report("backup", "Left out of the backup, since restore refuses their ids: " +
            refused.joinToString(limit = MAX_NAMED_POSTS) { "${it.source.id} ${it.sourcePostId}" })
    }
    return copy(
        library = library.copy(
            items = library.items.filter { it.postId.fits() },
            posts = library.posts.filter { it.id.fits() },
            likes = library.likes.filter { it.postId.fits() },
            watched = library.watched.filter { it.post.id.fits() },
            series = library.series.writable(),
        ),
        readingPositions = readingPositions.filter { it.postId.fits() },
    )
}

private fun validate(backup: ProfileBackup) {
    val library = backup.library
    val profiles = backup.settings.recommendationProfiles.map { it.profileId }
    val codexIds = library.codices.map { it.codexId }
    val postIds = library.posts.map { it.id }
    require(backup.createdAtEpochMs >= 0 && profiles.isNotEmpty() && profiles.size <= 1_000)
    require(profiles.distinct().size == profiles.size && codexIds.distinct().size == codexIds.size)
    require(postIds.distinct().size == postIds.size) { "Backup contains duplicate posts" }
    val knownPosts = postIds.toSet()
    val knownCodices = codexIds.toSet()
    library.codices.forEach { codex ->
        require(codex.name.isNotBlank() && codex.createdAtEpochMs >= 0)
        require(profiles.count { ProfileLibraryIds.belongsTo(codex.codexId, it) } == 1) { "Collection has no unique profile" }
        require(codex.automaticTags == CodexLikesPolicy.normalizeAutomaticTags(codex.automaticTags)) {
            "Backup contains invalid automatic tag groups"
        }
        val smart = ProfileLibraryIds.isSmartCodex(codex.codexId)
        require(smart == (codex.smartRule != null)) { "Backup contains a Smart Codex rule mismatch" }
        require(!smart || codex.automaticTags.isEmpty()) { "Backup gives a Smart Codex automatic tags" }
    }
    require(library.items.none { ProfileLibraryIds.isSmartCodex(it.codexId) }) { "Backup stores items in a Smart Codex" }
    require(library.items.distinctBy { it.codexId to it.postId }.size == library.items.size)
    require(library.likes.distinctBy { it.profileId to it.postId }.size == library.likes.size)
    require(library.watched.distinctBy { it.post.id to it.section }.size == library.watched.size)
    require(library.searches.distinctBy { it.queryHash }.size == library.searches.size)
    require(library.items.all { it.codexId in knownCodices && it.postId in knownPosts && it.savedAtEpochMs >= 0 })
    require(library.likes.all { it.profileId in profiles && it.postId in knownPosts && it.likedAtEpochMs >= 0 })
    require(library.watched.all { it.post.id in knownPosts && it.maxViewedMediaNumber > 0 && it.viewedAtEpochMs >= 0 })
    validateBackupSeries(library.series)
    validateBackupShelves(library)
    require(backup.savedSearches.size <= MAX_SAVED_SEARCHES)
    require(backup.savedSearches.distinctBy { it.id }.size == backup.savedSearches.size)
    require(backup.savedSearches.all { it.id.isNotBlank() && it.name.isNotBlank() && it.name.length <= MAX_SAVED_SEARCH_NAME_LENGTH })
    require(backup.readingPositions.size <= MAX_READING_POSITIONS)
    require(backup.readingPositions.distinctBy { it.postId to it.section }.size == backup.readingPositions.size)
    require(backup.extensionRepos.size <= MAX_BACKUP_EXTENSION_REPOS)
    require(backup.customSources.size <= MAX_BACKUP_SITE_PROFILES)
    require(backup.customSources.distinctBy(SiteProfile::sourceId).size == backup.customSources.size) {
        "Backup contains duplicate sites"
    }
    require(backup.profileStatistics.orEmpty().keys.all { it in profiles }) { "Backup statistics name an unknown profile" }
    backup.profileStatistics.orEmpty().forEach { (profileId, snapshot) ->
        val codexKeys = snapshot.lifetime.codexStatistics.keys + snapshot.lifetime.codexEntryCounts.keys +
            snapshot.years.values.flatMap { it.statistics.codexStatistics.keys + it.statistics.codexEntryCounts.keys }
        require(codexKeys.all { it.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX) || ProfileLibraryIds.belongsTo(it, profileId) }) {
            "Backup statistics assign a Codex to the wrong profile"
        }
    }
}

private fun List<JsonObject>.withoutForYouSection(): List<JsonObject> = filterNot { it.backupString("section") == "FYP" }
