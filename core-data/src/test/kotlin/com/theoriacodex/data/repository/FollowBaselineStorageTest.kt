package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FollowBaselineStorageTest {
    private val creator = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
    private val codec = ProfileBackupCodec()

    private fun backup(follow: FollowedCreator) = ProfileBackup(
        1L, RepositoryPolicies.normalizeSettings(AppSettings(followedCreators = listOf(follow))),
        BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
    )

    private fun followRecord(bytes: ByteArray): JsonObject =
        DurableJson.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("settings").jsonObject.getValue("followedCreators").jsonArray.single().jsonObject

    @Test fun `a follow's baseline survives its file and a backup, and a record without one still loads (ADR 0250)`() {
        val follow = FollowedCreator(creator, "m", NewPostMarks(baselineAtEpochMs = 42L), followedAtEpochMs = 41L)
        val record = FollowedCreatorRecord.fromDomain(follow)
        assertEquals(follow, DurableJson.decodeFromString(FollowedCreatorRecord.serializer(), DurableJson.encodeToString(FollowedCreatorRecord.serializer(), record)).toDomain())

        val written = codec.encode(backup(follow))
        assertEquals(42L, codec.decode(written).settings.followedCreators.single().marks.baselineAtEpochMs)
        assertEquals(41L, codec.decode(written).settings.followedCreators.single().followedAtEpochMs)

        val older = JsonObject(followRecord(written).filterKeys { it != "baselineAtEpochMs" })
        assertTrue("baselineAtEpochMs" !in older)
        val stripped = DurableJson.decodeFromJsonElement(FollowedCreatorRecord.serializer(), older).toDomain()
        assertNull(requireNotNull(stripped).marks.baselineAtEpochMs)

        val unwritten = codec.encode(backup(FollowedCreator(creator, "m")))
        assertTrue("baselineAtEpochMs" !in followRecord(unwritten))
        assertNull(codec.decode(unwritten).settings.followedCreators.single().marks.baselineAtEpochMs)
        assertEquals(JsonPrimitive(42L), followRecord(written).getValue("baselineAtEpochMs"))
    }

    @Test fun `a restore keeps the local follow's baseline, brings a missing follow's own, and a record without one starts at its first check (ADR 0250)`() = runTest {
        val other = CreatorProfile(SourceKey.IWARA, "Other", "2", uploadsQuery = "user:2")
        val third = CreatorProfile(SourceKey.GELBOORU, "Third", "3", uploadsQuery = "user:3")
        val local = InMemorySettingsRepository()
        local.updateSettings { it.copy(followedCreators = listOf(FollowedCreator(creator, "local", NewPostMarks(baselineAtEpochMs = 50L)))) }
        val service = ProfileBackupService(
            local, FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(),
            temporary.newFolder().resolve("restore.json"),
        )
        val imported = ProfileBackup(
            1L,
            RepositoryPolicies.normalizeSettings(
                AppSettings(
                    followedCreators = listOf(
                        FollowedCreator(creator, "old", NewPostMarks(baselineAtEpochMs = 1L)),
                        FollowedCreator(other, "carried", NewPostMarks(baselineAtEpochMs = 7L)),
                        FollowedCreator(third, "bare"),
                    ),
                ),
            ),
            BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
        )

        service.restore(codec.encode(imported))

        assertEquals(
            mapOf("local" to 50L, "carried" to 7L, "bare" to null),
            local.observeSettings().first().followedCreators.associate { it.membershipId to it.marks.baselineAtEpochMs },
        )
    }

    @get:Rule val temporary = TemporaryFolder()
}
