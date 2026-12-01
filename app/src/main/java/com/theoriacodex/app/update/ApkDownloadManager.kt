package com.theoriacodex.app.update

import android.content.Context
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ApkDownloadManager(
    private val context: Context,
    private val legacyFileName: String,
    private val transport: ApkTransport = HttpApkTransport(),
    private val timeoutMs: Long = 300_000L,
    private val io: CoroutineContext = Dispatchers.IO,
    private val move: (File, File) -> Unit = ::moveAtomically,
) {
    private val directory: File get() = File(context.filesDir, "theoria_codex/updates")

    fun apk(key: UpdateKey): File {
        require(key.releaseId > 0L && key.versionCode > 0) { "Update identity must be positive" }
        return File(directory, "update-${key.releaseId}-${key.versionCode}.apk")
    }

    fun newStagingFile(): File {
        val updates = directory
        check(updates.isDirectory || updates.mkdirs() || updates.isDirectory) { "Could not create update directory" }
        return File.createTempFile("update-", ".part", updates)
    }

    suspend fun stage(release: RemoteUpdate, target: File, onProgress: (Float?) -> Unit): Result<Unit> =
        withContext(io) {
            runCatchingPreservingCancellation {
                withTimeoutOrNull(timeoutMs) { transport.fetch(release, target, onProgress) }
                    ?: throw IOException("Update download timed out")
            }
        }

    fun publish(staged: File, key: UpdateKey) = move(staged, apk(key))

    fun prune(keep: Collection<UpdateKey>) {
        val kept = keep.map(::apk)
        directory.listFiles().orEmpty()
            .filter { FINAL_APK.matches(it.name) && it !in kept }
            .forEach(File::delete)
    }

    fun sweepLeftovers() {
        directory.listFiles().orEmpty()
            .filter { isLeftover(it.name) }
            .forEach(File::delete)
    }

    private fun isLeftover(name: String): Boolean =
        name == legacyFileName || name == "$legacyFileName.part" ||
            name.startsWith("update-") && name.endsWith(".part")

    private companion object {
        val FINAL_APK = Regex("update-\\d+-\\d+\\.apk")
    }
}

internal fun moveAtomically(source: File, target: File) {
    Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
}
