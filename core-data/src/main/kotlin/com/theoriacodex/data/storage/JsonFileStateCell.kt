package com.theoriacodex.data.storage

import java.io.File
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement

internal fun <R : Any, T : Any> jsonFileStateCell(
    file: File,
    logicalStore: String,
    schemaVersion: Int,
    empty: R,
    serializer: KSerializer<R>,
    recoveries: FileStoreRecoveryRegistry,
    files: AtomicJsonFileStore,
    decode: (R) -> T,
    encode: (T) -> R,
): StateCell<T> {
    val current = RefusesNewerSchema(logicalStore, schemaVersion, serializer)
    return FileStateCell(
        load = {
            recoveries.registerStore(logicalStore, file)
            decode(files.read(file, empty, current, logicalStore, recoveries::record))
        },
        write = { value -> files.write(file, encode(value), serializer) },
    )
}

private class RefusesNewerSchema<R : Any>(
    private val logicalStore: String,
    private val schemaVersion: Int,
    private val record: KSerializer<R>,
) : KSerializer<R> by record {
    override fun deserialize(decoder: Decoder): R {
        val json = decoder as JsonDecoder
        val tree = json.decodeJsonElement()
        tree.refuseNewerSchema(logicalStore, schemaVersion)
        return json.json.decodeFromJsonElement(record, tree)
    }
}

internal fun JsonElement.refuseNewerSchema(logicalStore: String, schemaVersion: Int) {
    val stored = storedVersion("schemaVersion") ?: return
    if (stored > schemaVersion) throw UnsupportedStoreSchemaException(logicalStore, stored, schemaVersion)
}
