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
import org.junit.Test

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
        val follow = FollowedCreator(creator, "m", baselineAtEpochMs = 42L)
        val record = FollowedCreatorRecord.fromDomain(follow)
        assertEquals(follow, DurableJson.decodeFromString(FollowedCreatorRecord.serializer(), DurableJson.encodeToString(FollowedCreatorRecord.serializer(), record)).toDomain())

        val written = codec.encode(backup(follow))
        assertEquals(42L, codec.decode(written).settings.followedCreators.single().baselineAtEpochMs)

        val older = JsonObject(followRecord(written).filterKeys { it != "baselineAtEpochMs" })
        assertTrue("baselineAtEpochMs" !in older)
        val stripped = DurableJson.decodeFromJsonElement(FollowedCreatorRecord.serializer(), older).toDomain()
        assertNull(requireNotNull(stripped).baselineAtEpochMs)

        val unwritten = codec.encode(backup(FollowedCreator(creator, "m")))
        assertTrue("baselineAtEpochMs" !in followRecord(unwritten))
        assertNull(codec.decode(unwritten).settings.followedCreators.single().baselineAtEpochMs)
        assertEquals(JsonPrimitive(42L), followRecord(written).getValue("baselineAtEpochMs"))
    }
}
