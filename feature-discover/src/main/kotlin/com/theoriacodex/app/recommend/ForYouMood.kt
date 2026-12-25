package com.theoriacodex.app.recommend

import com.theoriacodex.app.source.inPresentationOrder
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.coroutines.mapConcurrent
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface MoodLookup {
    class Found(val seed: CodexLaneSeed) : MoodLookup

    data object NoTags : MoodLookup

    data object Unreachable : MoodLookup
}

data class ForYouMood(
    val offered: Boolean = false,
    val sentence: String? = null,
    val tags: List<String> = emptyList(),
    val without: Set<String> = emptySet(),
    val editing: Boolean = false,
)

internal class ForYouMoods(
    private val engine: ForYouRouteEngine,
    private val ui: MutableStateFlow<ForYouDeckUiState>,
    private val request: () -> ForYouFeedRequest?,
    private val say: (String) -> Unit,
    private val rebuild: (dealt: Boolean) -> Unit,
) {
    private var asked: List<SourceKey> = emptyList()

    var seed: CodexLaneSeed? = null
        set(value) {
            field = value
            val mood = value?.takeIf(CodexLaneSeed::mood)
            show { it.copy(sentence = mood?.name, tags = mood?.lanes.orEmpty().flatMap(CodexLaneTag::tags).distinct()) }
        }

    fun offer(inputs: MixInputs) {
        val offered = inputs.sources.any { (inputs.selected.isEmpty() || it in inputs.selected) && engine.readsMoods(it) }
        show { it.copy(offered = offered) }
    }

    fun edit(editing: Boolean) = show { it.copy(editing = editing) }

    suspend fun deal(sentence: String, without: Set<String> = emptySet()): MoodLookup {
        val asking = request() ?: return MoodLookup.Unreachable
        val found = engine.mood(asking, sentence, without)
        if (found is MoodLookup.Found) {
            if (found.seed.profileId != request()?.settings?.activeProfileId) return MoodLookup.Unreachable
            take(found.seed, asking.plannedSources, without)
            rebuild(true)
        }
        return found
    }

    fun drop() {
        if (seed?.mood == true) rebuild(false)
    }

    private fun take(found: CodexLaneSeed, sources: List<SourceKey>, without: Set<String>) {
        asked = sources
        seed = found
        show { it.copy(without = without) }
    }

    suspend fun askNewSources(request: ForYouFeedRequest) {
        val mood = seed?.takeIf { it.mood && asked != request.plannedSources } ?: return
        val without = ui.value.mood.without
        when (val found = engine.mood(request, mood.name, without)) {
            is MoodLookup.Found -> take(found.seed, request.plannedSources, without)
            else -> {
                seed = null
                say("Mood removed. These sources don’t match it.")
            }
        }
    }

    private fun show(change: (ForYouMood) -> ForYouMood) = ui.update { it.copy(mood = change(it.mood)) }
}

internal class MoodTags(private val registry: SourceAdapterRegistry, private val computation: CoroutineDispatcher) {
    fun reads(source: SourceKey): Boolean = lookupFor(source) != null

    suspend fun find(request: ForYouFeedRequest, sentence: String, without: Set<String>): MoodLookup = withContext(computation) {
        val runs = sentenceRuns(sentence)
        val names = runs.flatMap(SentenceRun::spellings).distinct()
        if (names.isEmpty()) return@withContext MoodLookup.NoTags
        val blocked = request.blocked()
        val answers = request.plannedSources.inPresentationOrder().filter(::reads)
            .mapConcurrent(SOURCES_AT_ONCE) { source -> source to lookupFor(source)?.let { countsOf(it, names) } }
        val searches = answers.mapNotNull { (source, answer) ->
            val counts = answer ?: return@mapNotNull null
            val tags = sentenceTags(runs, counts).filterNot { it in without || blocked.hidesSeed(source, listOf(it)) }
            if (tags.isEmpty()) null else tags.size to sentenceSearches(tags, counts).map { CodexLaneTag(source, it) }
        }.sortedByDescending { (matched, _) -> matched }.take(SOURCE_LIMIT).flatMap { it.second }
        when {
            searches.isNotEmpty() -> MoodLookup.Found(CodexLaneSeed(request.settings.activeProfileId, MOOD_SEED_ID, sentence, searches))
            answers.all { it.second == null } -> MoodLookup.Unreachable
            else -> MoodLookup.NoTags
        }
    }

    private fun lookupFor(source: SourceKey) = registry.adapterFor(source) as? TypedTagCountLookupSourceAdapter

    private suspend fun countsOf(adapter: TypedTagCountLookupSourceAdapter, names: List<String>): Map<String, Int>? {
        val found = ConcurrentHashMap<String, Int>()
        val answered = withTimeoutOrNull(LOOKUP_MS) {
            runCatchingPreservingCancellation {
                adapter.fetchTagCountsWithKinds(names) { counts ->
                    counts.forEach { (tag, answer) -> if (answer.kind == null || answer.kind == TagKind.GENERAL) found[tag] = answer.count }
                }
            }.isSuccess
        } == true
        return found.takeIf { answered || it.isNotEmpty() }
    }

    private companion object {
        const val SOURCES_AT_ONCE = 8
        const val SOURCE_LIMIT = 2
        const val LOOKUP_MS = 3_000L
    }
}

internal val CodexLaneSeed.mood: Boolean get() = codexId == MOOD_SEED_ID

internal val ForYouLane.mood: Boolean get() = codexId == MOOD_SEED_ID

private const val MOOD_SEED_ID = "mood"
