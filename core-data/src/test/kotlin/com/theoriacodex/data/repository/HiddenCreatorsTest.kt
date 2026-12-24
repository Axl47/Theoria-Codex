package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HiddenCreatorsTest {
    @get:Rule val temporary = TemporaryFolder()

    private val main = defaultRecommendationProfiles().first().profileId
    private val pixiv = CreatorProfile(SourceKey.PIXIV, "Mika", "7", "https://www.pixiv.net/en/users/7", "7")
    private val named = CreatorProfile(SourceKey.RULE34VIDEO, "Studio One")
    private val codec = ProfileBackupCodec()

    private fun backup(vararg creators: CreatorProfile) = ProfileBackup(
        1L, RepositoryPolicies.normalizeSettings(AppSettings(hiddenCreatorsByProfile = mapOf(main to creators.toList()))),
        BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
    )

    private suspend fun SettingsRepository.hidden() = observeSettings().first().hiddenCreatorsByProfile

    @Test fun `a creator is hidden once per profile, by account or by name where the site gives no account`() = runTest {
        val settings = InMemorySettingsRepository()
        val second = settings.addRecommendationProfile("Second").profileId

        assertTrue(settings.hideCreators(main, listOf(pixiv, named)))
        assertFalse(settings.hideCreators(main, listOf(pixiv.copy(displayName = "Renamed"), named.copy(displayName = "studio_one"))))
        assertFalse(settings.hideCreators("missing", listOf(pixiv)))
        assertTrue(settings.hideCreators(second, listOf(pixiv)))
        assertEquals(mapOf(main to listOf(pixiv, named), second to listOf(pixiv)), settings.hidden())

        assertTrue(settings.unhideCreators(main, listOf(pixiv)))
        assertFalse(settings.unhideCreators(main, listOf(pixiv)))
        assertTrue(settings.removeRecommendationProfile(second))
        assertEquals(mapOf(main to listOf(named)), settings.hidden())
    }

    @Test fun `the settings file keeps hidden creators, and stays as it was without them (ADR 0036)`() {
        val stored = SettingsDataStoreFile.fromDomain(backup(pixiv, named).settings)
        val text = DurableJson.encodeToString(SettingsDataStoreFile.serializer(), stored)

        assertEquals(mapOf(main to listOf(pixiv, named)), DurableJson.decodeFromString(SettingsDataStoreFile.serializer(), text).toDomain().hiddenCreatorsByProfile)
        assertFalse("hiddenCreators" in DurableJson.encodeToString(SettingsDataStoreFile.serializer(), SettingsDataStoreFile.fromDomain(AppSettings())))
    }

    @Test fun `hidden creators make a backup version 10, older versions and lists needing repair are refused (ADR 0024)`() {
        val written = codec.encode(backup(pixiv, named))
        val tree = DurableJson.parseToJsonElement(written.decodeToString()).jsonObject
        assertEquals(10, tree.getValue("version").jsonPrimitive.int)
        assertEquals(mapOf(main to listOf(pixiv, named)), codec.decode(written).settings.hiddenCreatorsByProfile)
        assertEquals(2, DurableJson.parseToJsonElement(codec.encode(backup()).decodeToString()).jsonObject.getValue("version").jsonPrimitive.int)

        fun refuses(version: Int, hidden: String) {
            val settings = JsonObject(tree.getValue("settings").jsonObject + ("hiddenCreatorsByProfile" to DurableJson.parseToJsonElement(hidden)))
            val edited = JsonObject(tree + ("version" to JsonPrimitive(version)) + ("settings" to settings))
            assertTrue("$version $hidden", runCatching { codec.decode(edited.toString().toByteArray()) }.isFailure)
        }
        val creator = """{"source":"PIXIV","displayName":"Mika","profileId":"7"}"""
        refuses(9, """{"$main":[$creator]}""")
        refuses(10, """{"$main":[$creator,$creator]}""")
        refuses(10, """{"missing":[$creator]}""")
        refuses(10, """{"$main":[{"source":"NOWHERE","displayName":"Mika","profileId":"7"}]}""")
        refuses(10, """{"$main":[{"source":"PIXIV","displayName":" ","profileId":"7"}]}""")
    }

    @Test fun `restoring adds a backup's hidden creators to the ones already hidden, and a second restore changes nothing (ADR 0025)`() = runTest {
        val local = InMemorySettingsRepository()
        local.hideCreators(main, listOf(named))
        val service = ProfileBackupService(
            local, FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(), temporary.newFolder().resolve("restore.json"),
        )
        repeat(2) {
            service.restore(codec.encode(backup(pixiv, named)))
            assertEquals(mapOf(main to listOf(named, pixiv)), local.hidden())
        }
    }

    @Test fun `a backup drops a private profile link and the copy it leaves behind (ADR 0024)`() {
        val linked = CreatorProfile(SourceKey.RULE34VIDEO, "Studio One", profileUrl = "https://rule34video.com/?token=secret")
        val written = codec.encode(backup(linked, linked.copy(profileUrl = "https://rule34video.com/?token=other")))

        assertFalse("token" in written.decodeToString())
        assertEquals(mapOf(main to listOf(named)), codec.decode(written).settings.hiddenCreatorsByProfile)
    }

    @Test fun `a full list still restores a backup that knows its creators by older names`() = runTest {
        val creators = List(MAX_PERSISTED_BLACKLIST_ENTRIES_PER_PROFILE) { pixiv.copy(displayName = "Artist $it", profileId = "$it", profileUrl = null, uploadsQuery = null) }
        val local = InMemorySettingsRepository()
        local.hideCreators(main, creators)
        val service = ProfileBackupService(
            local, FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(), temporary.newFolder().resolve("restore.json"),
        )

        service.restore(codec.encode(backup(*creators.map { it.copy(displayName = "Old ${it.displayName}") }.toTypedArray())))
        assertEquals(mapOf(main to creators), local.hidden())
        assertTrue(runCatching { local.hideCreators(main, listOf(named)) }.isFailure)
    }
}
