package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.validateOfflineMediaFile
import java.io.File

internal class SpoolFiles(
    private val directory: File,
    private val policy: SpoolPolicy,
    private val maxAgeMs: Long,
    private val clock: () -> Long,
) {
    private val inherited = HashMap<String, File>()
    private var listed = false

    fun claimInherited(key: String): File? = inherited().remove(key)

    fun inherits(key: String): Boolean = key in inherited()

    fun inheritFrom(listing: List<File>) {
        if (listed) return
        listed = true
        inherited += adoptable(listing)
    }

    fun prepare(
        key: String,
        generation: Long,
        earlierRun: File?,
        doomedHere: List<SpoolEntry>,
        seed: (File) -> Boolean,
    ): Pair<File, Long?> {
        directory.mkdirs()
        val plain = File(directory, key)
        val candidate = earlierRun?.takeIf(::fresh)
        val othersGone = ofKey(key) { file -> file == candidate || doomedHere.any { it.owns(file) } }.map(File::delete).all { it }
        val adoptable = candidate != null && othersGone && (candidate == plain || candidate.renameTo(plain))
        if (candidate != null && !adoptable) candidate.delete()
        val plainFree = doomedHere.none { it.owns(plain) || it.final.exists() } && !plain.exists()
        val final = if (adoptable || plainFree) plain else File(directory, "$key.$generation$FINAL_SUFFIX")
        var seededNow = false
        if (!final.exists()) {
            val seeded = File(directory, "$key$SEED_SUFFIX")
            seededNow = seed(seeded) && fresh(seeded) && media(seeded) && seeded.renameTo(final)
            seeded.delete()
        }
        return final to final.takeIf { it.isFile && (adoptable || seededNow) }?.length()
    }

    fun fresh(file: File): Boolean {
        val modified = file.lastModified()
        return file.isFile && file.length() in 1..policy.maxBytes && modified > STALE_MTIME_MS && clock() - modified <= maxAgeMs
    }

    fun markStale(file: File) = file.setLastModified(STALE_MTIME_MS)

    fun deleteOwned(entry: SpoolEntry) = onDisk().filter(entry::owns).forEach(File::delete)

    fun onDisk(excluded: (File) -> Boolean = { false }): List<File> = directory.listFiles().orEmpty().filter { it.isFile && !excluded(it) }

    fun ofKey(key: String, excluded: (File) -> Boolean = { false }): List<File> =
        directory.listFiles().orEmpty().filter { keyOf(it) == key && !excluded(it) }

    fun keyOf(file: File): String = file.name.substringBefore('.')

    fun byteCount(): Long = (1..BYTE_COUNT_LISTINGS).firstNotNullOfOrNull { listedBytes() } ?: directory.listFiles().orEmpty().sumOf(File::length)

    private fun listedBytes(): Long? {
        val files = directory.listFiles().orEmpty().filter(File::isFile)
        val bytes = files.sumOf(File::length)
        return bytes.takeIf { files.all(File::exists) }
    }

    private fun inherited(): MutableMap<String, File> {
        if (!listed) inheritFrom(onDisk())
        return inherited
    }

    private fun adoptable(listing: List<File>): Map<String, File> =
        listing.mapNotNull { file -> adoptionRank(file)?.takeIf { fresh(file) }?.let { rank -> file to rank } }
            .groupBy { (file, _) -> keyOf(file) }
            .mapValues { (_, ranked) -> ranked.maxBy { (_, rank) -> rank }.first }

    private fun adoptionRank(file: File): Long? =
        if ('.' !in file.name) 0L else file.name.removeSuffix(FINAL_SUFFIX).takeIf { it != file.name }?.substringAfter('.')?.toLongOrNull()

    private fun media(file: File): Boolean = runCatching { validateOfflineMediaFile(file) }.isSuccess
}

private const val SEED_SUFFIX = ".seed"
private const val FINAL_SUFFIX = ".final"
private const val STALE_MTIME_MS = 0L
private const val BYTE_COUNT_LISTINGS = 3
