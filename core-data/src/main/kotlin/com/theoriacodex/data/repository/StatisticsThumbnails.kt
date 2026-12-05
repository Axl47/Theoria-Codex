package com.theoriacodex.data.repository

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

fun rankedStatisticsPosts(
    posts: Map<String, CodexPostStatistics>,
    value: (CodexPostStatistics) -> Long,
): List<Map.Entry<String, CodexPostStatistics>> = posts.entries.filter { value(it.value) > 0L }
    .sortedWith(compareByDescending<Map.Entry<String, CodexPostStatistics>> { value(it.value) }.thenBy { it.key })
    .take(5)

enum class StatisticsPostList { OPENED, VIDEOS, IMAGES }

data class StatisticsPostPromotion(val codexId: String, val list: StatisticsPostList, val postKey: String)

fun statisticsPostPromotions(statistics: LifetimeStatistics): Set<StatisticsPostPromotion> =
    statistics.codexStatistics.flatMapTo(linkedSetOf()) { (codexId, codex) ->
        listOf(
            StatisticsPostList.OPENED to rankedStatisticsPosts(codex.posts) { it.opens },
            StatisticsPostList.VIDEOS to rankedStatisticsPosts(codex.posts) { it.videoMs },
            StatisticsPostList.IMAGES to rankedStatisticsPosts(codex.posts) { it.imageMs },
        ).flatMap { (list, posts) -> posts.map { StatisticsPostPromotion(codexId, list, it.key) } }
    }

fun promotedStatisticsPostKeys(statistics: LifetimeStatistics): Set<String> =
    statisticsPostPromotions(statistics).mapTo(linkedSetOf()) { it.postKey }

fun statisticsPostPromotions(profiles: Map<String, ProfileStatisticsSnapshot>): Set<StatisticsPostPromotion> =
    profiles.values.flatMapTo(linkedSetOf()) { profile ->
        (listOf(profile.lifetime) + profile.years.values.map(YearlyStatistics::statistics)).flatMap(::statisticsPostPromotions)
    }

fun promotedStatisticsPostKeys(profiles: Map<String, ProfileStatisticsSnapshot>): Set<String> =
    statisticsPostPromotions(profiles).mapTo(linkedSetOf()) { it.postKey }

class StatisticsThumbnailStore(private val directory: File) {
    private val mutex = Mutex()
    private val activePending = hashSetOf<String>()

    suspend fun reconcile(
        promoted: Set<String>,
        candidates: Map<String, suspend (File) -> Boolean> = emptyMap(),
        currentPromoted: suspend () -> Set<String> = { promoted },
    ): Map<String, String> {
        val pending = mutex.withLock {
            directory.mkdirs()
            val active = currentPromoted()
            pruneLocked(active)
            candidates.filterKeys { key ->
                key in active && !File(directory, fileName(key)).let { it.isFile && it.length() > 0L }
            }
        }
        val fetched = linkedMapOf<String, File>()
        try {
            for ((key, fetch) in pending) {
                if (key !in currentPromoted()) continue
                val temporary = reservePendingFile()
                val ok = fetchIntoPending(temporary, fetch)
                if (ok) fetched[key] = temporary else releasePendingFile(temporary)
            }
            return mutex.withLock {
                val active = currentPromoted()
                for ((key, temporary) in fetched) {
                    if (key in active) promoteLocked(key, temporary)
                    activePending.remove(temporary.name)
                    temporary.delete()
                }
                pruneLocked(active)
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    fetched.values.forEach { temporary ->
                        activePending.remove(temporary.name)
                        temporary.delete()
                    }
                }
            }
        }
    }

    suspend fun pruneUnpromoted(currentPromoted: suspend () -> Set<String>): Map<String, String> = mutex.withLock {
        pruneLocked(currentPromoted())
    }

    private suspend fun reservePendingFile(): File = mutex.withLock {
        directory.mkdirs()
        File.createTempFile("stats-thumb-", ".pending", directory).also { activePending.add(it.name) }
    }

    private suspend fun releasePendingFile(temporary: File) = withContext(NonCancellable) {
        mutex.withLock {
            activePending.remove(temporary.name)
            temporary.delete()
        }
    }

    private suspend fun fetchIntoPending(temporary: File, fetch: suspend (File) -> Boolean): Boolean = try {
        fetch(temporary) && temporary.length() > 0L
    } catch (cancellation: CancellationException) {
        releasePendingFile(temporary)
        throw cancellation
    } catch (_: Exception) {
        false
    }

    private fun promoteLocked(key: String, temporary: File) {
        val destination = File(directory, fileName(key))
        if (!destination.isFile || destination.length() == 0L) {
            check(temporary.renameTo(destination)) { "Unable to promote statistics thumbnail" }
        }
    }

    private fun pruneLocked(promoted: Set<String>): Map<String, String> {
        val retainedNames = promoted.mapTo(hashSetOf()) { fileName(it) }
        directory.listFiles().orEmpty()
            .filter { it.name !in retainedNames && it.name !in activePending }
            .forEach { it.delete() }
        return promoted.mapNotNull { key ->
            File(directory, fileName(key))
                .takeIf { it.isFile && it.length() > 0L }?.let { key to it.absolutePath }
        }.toMap()
    }

    private fun fileName(key: String): String = MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray(Charsets.UTF_8)).toHexString() + ".webp"
}
