package com.theoriacodex.data.repository

import androidx.datastore.core.CorruptionException
import com.theoriacodex.data.storage.CanonicalJson
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.JsonDataStoreSerializer
import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StatisticsDecodeTest {
    @Test
    fun `a file with every field populated decodes the same without building a JSON tree (ADR 0032)`() = runTest {
        val text = sample(StatisticsDataStoreFile.serializer().descriptor).toString()

        val direct = read(text, versionOf = StatisticsDataStoreFile::schemaVersion)

        val written = DurableJson.encodeToString(StatisticsDataStoreFile.serializer(), direct)
        assertEquals(CanonicalJson.decodeFromString(StatisticsDataStoreFile.serializer(), written), direct)
        assertEquals(read(text, versionOf = null), direct)
        assertNotEquals(StatisticsDataStoreFile(), direct)
    }

    @Test
    fun `an old file with fields missing decodes the same without building a JSON tree (ADR 0032)`() = runTest {
        listOf(
            """{"schemaVersion":2,"statistics":{"appOpenCount":3,"watchedByTag":[{"tag":"a"}]}}""",
            """{"profiles":{"main":{"years":{"2025":{}}}}}""",
            """{"schemaVersion":3,"profiles":{"main":{}},"gone":{"since":1}}""",
        ).forEach { text ->
            assertEquals(read(text, versionOf = null), read(text, versionOf = StatisticsDataStoreFile::schemaVersion))
        }
    }

    @Test
    fun `what the writer never writes is read through the JSON tree, as before (ADR 0032)`() = runTest {
        val repeated = """{"statistics":{"appOpenCount":7,"appOpenCount":null}}"""
        assertEquals(read(repeated, versionOf = null), read(repeated, versionOf = StatisticsDataStoreFile::schemaVersion))
        assertThrows(CorruptionException::class.java) {
            kotlinx.coroutines.runBlocking {
                read("""{"schemaVersion":4,"ignored":[1,]}""", versionOf = StatisticsDataStoreFile::schemaVersion)
            }
        }
    }

    @Test
    fun `a newer or broken file is refused as before when decoding without a JSON tree (ADR 0032)`() {
        listOf("""{"schemaVersion":99}""", """{"schemaVersion":99,"profiles":[1]}""").forEach { text ->
            assertThrows(UnsupportedStoreSchemaException::class.java) {
                kotlinx.coroutines.runBlocking { read(text, versionOf = StatisticsDataStoreFile::schemaVersion) }
            }
        }
        listOf("""{"schemaVersion":1}""", """{"profiles":[1]}""", """{"profiles":""").forEach { text ->
            assertThrows(CorruptionException::class.java) {
                kotlinx.coroutines.runBlocking { read(text, versionOf = StatisticsDataStoreFile::schemaVersion) }
            }
        }
    }

    private suspend fun read(text: String, versionOf: ((StatisticsDataStoreFile) -> Int)?): StatisticsDataStoreFile =
        JsonDataStoreSerializer(
            DATASTORE_STATISTICS_FILE_NAME, STATISTICS_DATASTORE_SCHEMA_VERSION, StatisticsDataStoreFile(),
            StatisticsDataStoreFile.serializer(), oldestSchemaVersion = OLDEST_STATISTICS_DATASTORE_SCHEMA_VERSION,
            versionOf = versionOf,
        ).readFrom(text.byteInputStream())

    @OptIn(ExperimentalSerializationApi::class)
    private fun sample(descriptor: SerialDescriptor, name: String = ""): JsonElement = when (descriptor.kind) {
        StructureKind.CLASS -> JsonObject(
            (0 until descriptor.elementsCount).associate { index ->
                val field = descriptor.getElementName(index)
                field to sample(descriptor.getElementDescriptor(index), field)
            },
        )
        StructureKind.LIST -> JsonArray(listOf(sample(descriptor.getElementDescriptor(0))))
        StructureKind.MAP -> JsonObject(mapOf("key" to sample(descriptor.getElementDescriptor(1))))
        PrimitiveKind.STRING -> JsonPrimitive("value")
        PrimitiveKind.BOOLEAN -> JsonPrimitive(true)
        else -> JsonPrimitive(if (name == "schemaVersion") STATISTICS_DATASTORE_SCHEMA_VERSION else 7)
    }
}
