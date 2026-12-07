package com.theoriacodex.app.vision

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class ModelFile(val name: String, val bytes: Long, val sha256: String)

data class VisualModelSpec(val id: String, val name: String, val baseUrl: String, val files: List<ModelFile>) {
    val totalBytes: Long get() = files.sumOf(ModelFile::bytes)

    companion object {
        val WD_MODEL = ModelFile("wd-vit-tagger-v3.int8.tflite", 97_988_336L, "7cab93650b2203f0fc537c88b1115017122e5939156cb4a717321cdf570283aa")
        val WD_VOCABULARY =
            ModelFile("wd-vit-tagger-v3.selected_tags.csv", 308_468L, "298633d94d0031d2081c0893f29c82eab7f0df00b08483ba8f29d1e979441217")

        fun wdVitTaggerV3(baseUrl: String) =
            VisualModelSpec(id = "wd-vit-tagger-v3-int8@1", name = "picture tagger", baseUrl = baseUrl, files = listOf(WD_MODEL, WD_VOCABULARY))

        val CLIP_MERGES = ModelFile("clip-bpe-merges.txt", 524_605L, "d308b7377a8ceaa9707a21614fe8c831b9196e197b7aeb69833359362907af02")
        val CLIP_IMAGE =
            ModelFile("clip-vit-b32-laion2b.image.int8.tflite", 89_299_264L, "8d77a71cdd6bfaf66cdafe3962f653f46a27daac646e55830597bbe19c9eb4ab")
        val CLIP_TEXT =
            ModelFile("clip-vit-b32-laion2b.text.int8.tflite", 65_072_960L, "ddf8d414fa878c30b58e99747491be513b3b94b4afc787a169fe3b7f564435be")

        fun clipB32Description(baseUrl: String) = VisualModelSpec(
            id = "clip-vit-b32-laion2b-int8@1", name = "description model", baseUrl = baseUrl, files = listOf(CLIP_MERGES, CLIP_IMAGE, CLIP_TEXT),
        )
    }
}

data class Installation(val modelId: String, val generation: Long)

enum class ModelFailure { MISSING, NETWORK, MISMATCH }

sealed interface ModelState {
    data object Absent : ModelState
    data class Downloading(val bytes: Long, val total: Long) : ModelState
    data object Ready : ModelState

    data class Failed(val reason: ModelFailure) : ModelState
}

class VisualModelStore(
    private val spec: VisualModelSpec,
    root: File,
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val onDeleted: suspend () -> Unit,
) {
    private val directory = File(root, spec.id.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    private val state = MutableStateFlow(if (installed()) ModelState.Ready else ModelState.Absent.also { directory.deleteRecursively() })
    private var generation = 0L
    private val readyState = MutableStateFlow(state.value == ModelState.Ready)
    private val current = MutableStateFlow(if (state.value == ModelState.Ready) Installation(spec.id, ++generation) else null)
    private val lock = Mutex()
    private var download: Job? = null
    private var verified: Installation? = null

    init {
        scope.launch(Dispatchers.IO) {
            root.listFiles { file -> file.isDirectory && file != directory }?.forEach(File::deleteRecursively)
        }
    }

    val id: String get() = spec.id
    val totalBytes: Long get() = spec.totalBytes
    val states: StateFlow<ModelState> = state.asStateFlow()
    val installation: StateFlow<Installation?> = current.asStateFlow()
    val ready: StateFlow<Boolean> = readyState.asStateFlow()

    fun file(file: ModelFile): File = File(directory, file.name)

    val files: List<File> get() = spec.files.map(::file)

    fun download() {
        scope.launch {
            lock.withLock {
                if (state.value is ModelState.Downloading || state.value == ModelState.Ready) return@withLock
                state.value = ModelState.Downloading(0, spec.totalBytes)
                download = scope.launch(Dispatchers.IO) { fetchAll() }
            }
        }
    }

    suspend fun delete() {
        lock.withLock {
            download?.cancel()
            download?.join()
            remove(ModelState.Absent)
        }
    }

    suspend fun <T> settled(block: suspend (installed: Boolean) -> T): T = lock.withLock { block(directory.isDirectory) }

    suspend fun intact(installation: Installation): Boolean = lock.withLock {
        if (current.value != installation) return@withLock false
        if (verified == installation) return@withLock true
        val damaged = runCatchingPreservingCancellation {
            withContext(Dispatchers.IO) { spec.files.filterNot { sha256(file(it)) == it.sha256 } }
        }.getOrElse { error ->
            Diagnostics.report("vision", "The ${spec.name} files could not be checked", error)
            return@withLock true
        }
        if (damaged.isEmpty()) return@withLock true.also { verified = installation }
        Diagnostics.report("vision", "The ${spec.name} files were damaged and were removed", IOException(damaged.joinToString { it.name }))
        remove(ModelState.Failed(ModelFailure.MISMATCH))
        false
    }

    private suspend fun remove(final: ModelState) = withContext(NonCancellable) {
        settle(ModelState.Absent)
        val discarded = File(directory.parentFile, "${directory.name}.removed")
        withContext(Dispatchers.IO) {
            discarded.deleteRecursively()
            if (!directory.renameTo(discarded)) directory.deleteRecursively()
        }
        onDeleted()
        withContext(Dispatchers.IO) { discarded.deleteRecursively() }
        settle(final)
    }

    private fun settle(next: ModelState) {
        current.value = if (next == ModelState.Ready) Installation(spec.id, ++generation) else null
        readyState.value = next == ModelState.Ready
        state.value = next
    }

    private suspend fun fetchAll() {
        val outcome = runCatchingPreservingCancellation {
            directory.mkdirs()
            var before = 0L
            for (file in spec.files) {
                if (!file(file).isFile) fetch(file) { done -> state.value = ModelState.Downloading(before + done, spec.totalBytes) }
                before += file.bytes
            }
        }
        if (!currentCoroutineContext().isActive) {
            directory.deleteRecursively()
            return
        }
        settle(
            outcome.fold(
                onSuccess = { ModelState.Ready },
                onFailure = { error ->
                    if (error !is MissingException) Diagnostics.report("vision", "The ${spec.name} download failed", error)
                    directory.deleteRecursively()
                    ModelState.Failed(
                        when (error) {
                            is MissingException -> ModelFailure.MISSING
                            is MismatchException -> ModelFailure.MISMATCH
                            else -> ModelFailure.NETWORK
                        },
                    )
                },
            ),
        )
    }

    private suspend fun fetch(file: ModelFile, progress: (Long) -> Unit) {
        val part = File(directory, "${file.name}.part")
        try {
            val request = Request.Builder().url(spec.baseUrl + file.name).header("Accept-Encoding", "identity").build()
            val call = client.newCall(request)
            coroutineScope {
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
                try {
                    call.execute().use { response -> receive(response, file, part, progress) }
                } finally {
                    watcher.cancel()
                }
            }
            if (!part.renameTo(file(file))) throw IOException("could not move ${file.name} into place")
        } finally {
            part.delete()
        }
    }

    private suspend fun receive(response: okhttp3.Response, file: ModelFile, part: File, progress: (Long) -> Unit) {
        if (response.code == HTTP_NOT_FOUND && file == spec.files.first()) throw MissingException(file.name)
        if (!response.isSuccessful) throw IOException("HTTP ${response.code} for ${file.name}")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        part.outputStream().use { output ->
            response.body.byteStream().use { input ->
                input.chunks { buffer, read ->
                    coroutineContext.ensureActive()
                    done += read
                    if (done > file.bytes) throw MismatchException("${file.name} is larger than ${file.bytes} bytes")
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    progress(done)
                }
            }
            output.fd.sync()
        }
        val sha = digest.digest().toHexString()
        if (done != file.bytes || sha != file.sha256) throw MismatchException("${file.name}: $done bytes, sha256 $sha")
    }

    private fun installed(): Boolean = spec.files.all { file(it).length() == it.bytes }

    private fun sha256(file: File): String? {
        if (Files.notExists(file.toPath())) return null
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> input.chunks { buffer, read -> digest.update(buffer, 0, read) } }
        return digest.digest().toHexString()
    }

    private inline fun InputStream.chunks(each: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val read = read(buffer)
            if (read < 0) return
            each(buffer, read)
        }
    }

    private class MismatchException(message: String) : IOException(message)

    private class MissingException(name: String) : IOException("$name is not published")

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val HTTP_NOT_FOUND = 404
    }
}
