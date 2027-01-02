package com.theoriacodex.app.recommend

import kotlinx.coroutines.withTimeoutOrNull
import com.theoriacodex.domain.coroutines.runCatchingUnlessCallerCancelled
import com.theoriacodex.domain.model.MediaFilter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.creator.creatorProfileActions
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.search.retriesOnReconnect
import com.theoriacodex.app.trails.TrailSpec
import com.theoriacodex.app.trails.asTriageFeed
import com.theoriacodex.app.trails.nextOrNull
import com.theoriacodex.app.triage.HideRules
import com.theoriacodex.app.triage.TriageDecisionEvent
import com.theoriacodex.app.triage.TriageFeed
import com.theoriacodex.app.triage.TriageFeedSnapshot
import com.theoriacodex.app.triage.TriageNotice
import com.theoriacodex.app.triage.hiddenBy
import com.theoriacodex.app.triage.hideRules
import com.theoriacodex.app.triage.noticeLabel
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouVerdictKind
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class ForYouDeckViewModel(
    private val engine: ForYouRouteEngine,
    private val wiring: ForYouDeckWiring,
) : ViewModel(), ViewerFeedOwner {
    private val ui = MutableStateFlow(ForYouDeckUiState())
    val state: StateFlow<ForYouDeckUiState> = ui.asStateFlow()

    private val stack = MutableStateFlow(emptyList<ForYouLevel>())

    val levels: StateFlow<List<ForYouLevel>> = stack.asStateFlow()

    private val playing = ForYouPlayRequest()

    val playRequest: StateFlow<ForYouLevel?> = playing.request

    private val messageChannel = Channel<String>(Channel.BUFFERED)

    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private var settings: AppSettings? = null
    private var inputs: MixInputs? = null
    private var hidden: List<ForYouBlacklistEntry> = emptyList()
    internal val moods = ForYouMoods(engine, ui, ::request, { messageChannel.trySend(it) }) { dealt ->
        if (dealt) controls.softenMood(false)
        rebuild(keepSeed = dealt)
    }
    private var codexSeed by moods::seed

    private var plannedUnder: List<ForYouBlacklistEntry> = emptyList()

    private val hideRules = MutableStateFlow(HideRules())
    private var kept: Set<PostId> = emptySet()
    private var creatorBrowsing: CreatorBrowsing = CreatorBrowsing.Empty
    private var grid = false

    private var mix: ForYouMix? = null
    private var mixFeed = MutableStateFlow(LOADING_FEED)

    private var dealtBefore = false
    private var lastKept: Pair<String, List<Post>>? = null
    private val deckWrites = Channel<KeptDeck>(Channel.CONFLATED)
    private val openingAsks = LinkedHashMap<PostId, Post>()
    private val focusAsks = LinkedHashMap<PostId, Post>()

    private val session = UUID.randomUUID().toString().take(8)

    private var sequence = 0
    private var trailCount = 0

    private val work = SupervisorJob(viewModelScope.coroutineContext.job)
    private val workScope = CoroutineScope(viewModelScope.coroutineContext + work)

    private val seen = mutableSetOf<PostId>()
    private var seenSession = 0

    private val verdictLog = ForYouVerdictLog(wiring.verdicts, wiring.writeScope, workScope, wiring.clock)

    private val controls = ForYouLaneControls(wiring.dials, viewModelScope, wiring.clock, { messageChannel.trySend(COULD_NOT_SAVE) }, ::followDials)

    private val steeredFrom = mutableMapOf<PostId, Pair<DeckSteering, DeckSteering>>()
    private val asking = mutableMapOf<PostId, Job>()

    private var opening = false
    private val forking = SoleJob(workScope)
    private val toppingUp = SoleJob(workScope)

    private val vetting = ForYouVetting(wiring.pictures, hideRules, workScope, ::isKnown, ::shows) { mix ->
        if (mix.wanted) makeUp(mix) else refill(mix)
    }

    private val levelFactory = ForYouLevelFactory(wiring, hideRules, viewModelScope.coroutineContext, ::keepUpcoming)

    private val relatedState = MutableStateFlow<RelatedPostsUiState>(RelatedPostsUiState.Idle)
    private val relatedPosts = RelatedPostsRouteController(
        scope = viewModelScope,
        loader = object : RelatedPostsLoading by wiring.relatedLoader {
            override suspend fun load(seed: Post): List<Post> = wiring.relatedLoader.within(media.filter).load(seed).filter(media::admits)
        },
        currentState = { relatedState.value },
        canonicalPosts = { top.feed.value.posts },
        updateState = { relatedState.value = it },
    )

    private val top: ForYouLevel get() = stack.value.last()

    private val focused: Boolean get() = stack.value.size > 1

    private val dealSize: Int get() = if (grid) GRID_DEAL else DECK_DEAL

    override val streamSource = ViewerStreamSource.FOR_YOU
    override val viewerFeed: ViewerFeedSnapshot get() = top.viewerFeed(top.feed.value, relatedState.value)
    override val viewerFeedChanges: Flow<ViewerFeedSnapshot> = stack.flatMapLatest { levels ->
        val level = levels.last()
        level.feed.combine(relatedState) { feed, related -> level.viewerFeed(feed, related) }
    }.distinctUntilChanged()
    override val related: RelatedPostsRouteController get() = relatedPosts

    init {
        stack.value = listOf(mixLevel())
        wiring.writeScope.launch {
            for (deck in deckWrites) runCatchingPreservingCancellation { engine.rememberDeck(deck.request, deck.posts) }
        }
        viewModelScope.launch { wiring.reconnections.collect { retryAfterReconnect() } }
        viewModelScope.launch {
            engine.codexSeeds.collect { launched ->
                val profileId = inputs?.profileId
                if (launched == null || launched.profileId != profileId) return@collect
                codexSeed = engine.takeCodexSeed(launched.profileId) ?: return@collect
                rebuild(keepSeed = true)
            }
        }
        viewModelScope.launch {
            var wasReady = wiring.pictures.ready.value
            wiring.pictures.ready.collect { ready ->
                val optedOut = wasReady && !ready
                wasReady = ready
                if (optedOut) return@collect rebuild(keepSeed = true)
                val mix = mix ?: return@collect
                if (vetting.vetsPictures) {
                    mix.revet(vetting::needsLook)
                    vetting.vet(mix)
                }
            }
        }
    }

    fun synchronize(environment: ForYouEnvironment) {
        val settings = environment.settings
        val available = engine.availableSources(settings)
        val next = MixInputs(
            settings.activeProfileId, available, environment.selectedSources.intersect(available.toSet()),
            environment.sortMode, environment.media,
        )
        val rules = settings.hideRules()
        val blacklist = settings.hiddenSeeds(rules)
        this.settings = settings
        kept = environment.kept
        grid = environment.grid
        creatorBrowsing = environment.creatorBrowsing
        ui.update {
            it.copy(
                profiles = settings.recommendationProfiles, activeProfileId = settings.activeProfileId,
                availableSources = available, selectedSources = next.selected,
            )
        }
        moods.offer(next)
        val previous = inputs
        inputs = next
        val launched = engine.takeCodexSeed(next.profileId)
        if (launched != null) codexSeed = launched
        val hiddenChanged = blacklist != hidden || rules != hideRules.value
        val unhidden = hidden - blacklist.toSet()
        if (hiddenChanged) {
            val vetted = vetting.vetsPictures
            hidden = blacklist
            hideRules.value = rules
            if (!vetted && vetting.vetsPictures) mix?.revet(vetting::needsLook)
        }
        when {
            previous != next || launched != null -> {
                val sameProfile = previous?.profileId == next.profileId
                if (!sameProfile) {
                    controls.watch(next.profileId)
                    forgetSeen()
                    verdictLog.reset(readFor = null)
                }
                rebuild(keepSeed = sameProfile || launched != null)
            }
            hiddenChanged -> {
                dropHidden()
                if (unhidden.any { it in plannedUnder }) restoreLanes(unhidden)
            }
        }
        if (controls.snoozed() != ui.value.snoozed) followDials()
        keepUpcoming()
    }

    private fun forgetSeen() {
        seenSession++
        seen.clear()
    }

    fun startOver() {
        forgetSeen()
        verdictLog.reset(readFor = inputs?.profileId)
        rebuild()
    }

    fun refresh() = rebuild(keepSeed = true)

    fun rebuild(keepSeed: Boolean = false) {
        if (!keepSeed) codexSeed = null
        val request = request() ?: return
        val profileId = request.settings.activeProfileId
        work.cancelChildren()
        asking.clear()
        mix = null
        steeredFrom.clear()
        plannedUnder = emptyList()
        openingAsks.clear()
        focusAsks.clear()
        resetLevels()
        ui.update { it.copy(mix = ForYouMixState.Dealing, failure = null, lanes = emptyList(), failures = emptyList()) }
        if (request.availableSources.isEmpty()) return settle(ForYouMixState.NoSources)
        val restoring = !dealtBefore && codexSeed == null
        dealtBefore = true
        if (vetting.vetsPictures) workScope.launch { wiring.pictures.prepare() }
        workScope.launch {
            val skips = async { verdictLog.readSkips(profileId) }
            val dials = async { controls.ready() }
            val painted = if (restoring) async { paintLastDeck(request, skips) } else null
            dials.await()
            moods.askNewSources(request)
            val (planned, lanes) = runCatchingPreservingCancellation { settledPlan(skips, painted) }.getOrElse { error ->
                painted?.await()
                Diagnostics.report("for-you", "For You could not build its lanes", error)
                return@launch settle(ForYouMixState.Failed, error.message)
            } ?: return@launch
            install(planned, lanes, painted?.await().orEmpty())
        }
    }

    private fun install(request: ForYouFeedRequest, lanes: List<ForYouLane>, leading: List<Post>) {
        plannedUnder = request.blocked()
        val off = laneOff()
        if (lanes.all(off)) return settle(ForYouMixState.NoLanes)
        val built = ForYouMix(lanes, wiring.copiesOf, leading)
        built.hideLanes(off)
        controls.weigh(built)
        mix = built
        lastKept = request.deckKey() to leading
        val holdsForCodex = lanes.any { it.codexId != null }
        if (holdsForCodex) built.openingSorts = workScope.launch { delay(CODEX_SORT_MS) }
        opening = true
        refill(built)
        opening = false
        if (built.wanted) makeUp(built)
        openingAsks.values.forEach { post -> askForMore(built, post) }
        openingAsks.clear()
        vetting.vet(built)
        if (holdsForCodex) workScope.launch {
            delay(CODEX_HOLD_MS)
            if (mix === built && built.stopHolding()) makeUp(built)
        }
    }

    private suspend fun settledPlan(skips: Deferred<Unit>, painted: Deferred<List<Post>>?) = settledLanes {
        skips.await()
        painted?.await()
    }

    private suspend fun settledLanes(beforeCheck: suspend () -> Unit = {}): Pair<ForYouFeedRequest, List<ForYouLane>>? {
        while (true) {
            val request = request() ?: return null
            val lanes = engine.lanes(request)
            beforeCheck()
            if (request()?.planInputs() == request.planInputs()) return request to lanes
        }
    }

    private suspend fun paintLastDeck(request: ForYouFeedRequest, skips: Deferred<Unit>): List<Post> {
        val saved = runCatchingPreservingCancellation { engine.lastDeck(request) }.getOrDefault(emptyList())
        skips.await()
        controls.ready()
        if (!verdictLog.hasSkipsFor(request.settings.activeProfileId)) return emptyList()
        val snoozed = controls.snoozed()
        val needsLook = if (saved.isEmpty()) return emptyList() else vetting.keptNeedsLook()
        val shown = saved.filter { post ->
            request.offers(post) && !(post.canonicalTags + post.rawTags).matchesDial(post.id.source, snoozed) && showsAgain(post) &&
                !needsLook(post)
        }
        if (shown.isNotEmpty()) mixFeed.value = TriageFeedSnapshot(shown, canLoadMore = true, loadingMore = true)
        return shown
    }

    private fun keepUpcoming() {
        val mix = mix ?: return
        if (codexSeed != null) return
        val request = request() ?: return
        val resolved = stack.value.first().resolved()
        val kept = request.deckKey() to mix.freshFirst().map { resolved[it.id] ?: it }.filter(::showsAgain).take(KEPT_DECK_SIZE)
        if (kept == lastKept) return
        lastKept = kept
        deckWrites.trySend(KeptDeck(request, kept.second))
    }

    private fun request(): ForYouFeedRequest? {
        val inputs = inputs ?: return null
        val settings = settings ?: return null
        return ForYouFeedRequest(settings, inputs.sources, inputs.selected, inputs.sort, inputs.media, codexSeed, controls.snoozed())
    }

    fun retrySource(source: SourceKey? = null) {
        val mix = mix ?: return
        switchLanes(mix)
        mix.failedLanes(source).forEach { lane ->
            lane.clearFailure()
            load(mix, lane)
        }
        if (mix.wanted) makeUp(mix) else refill(mix)
    }

    fun fork(request: TrailRequest, label: String? = null, carry: Post? = request.from, play: Long? = null) {
        val from = top
        val animatedOnly = media == ForYouMedia.Animated
        forking.launchIfIdle {
            val spec = runCatchingPreservingCancellation { wiring.trails(request, animatedOnly) }.getOrNull()
            when {
                top !== from -> Unit
                spec == null -> messageChannel.trySend("Couldn't open ${label ?: request.name()}")
                else -> {
                    val level = push(request, spec, label ?: spec.label, carried = from.deck.state.value.current?.takeIf { !grid && it.id == carry?.id })
                    playing.opened(level, play)
                }
            }
        }
    }

    fun playLane(laneId: String) {
        focusLane(laneId, play = playing.arm())
    }

    fun dropPlay() = playing.drop()

    fun takePlay(level: ForYouLevel): Boolean = playing.take(level)

    fun cancelPlay(level: ForYouLevel) = playing.cancel(level)

    fun focusLane(laneId: String, from: Post? = null, play: Long? = null) {
        val lane = mix?.lanes?.firstOrNull { it.origin.laneId == laneId } ?: return
        val tag = lane.lane.tags.lastOrNull() ?: return
        val current = top.deck.state.value.current
        val post = from ?: current ?: top.feed.value.posts.firstOrNull() ?: return
        val carry = from ?: current?.takeIf { originOf(it.id) == lane.origin }
        fork(
            TrailRequest.Tag(tag, lane.lane.source, lane.lane.cursor.queriesBySource[lane.lane.source], post),
            lane.lane.tags.joinToString(" + ") { it.replace('_', ' ') }.takeIf { lane.lane.codexId != null } ?: lane.origin.label, carry, play,
        )
    }

    fun warmLanes() {
        val mix = mix ?: return
        mix.steering = mix.steering.warmed()
        steeredFrom.clear()
        publish()
    }

    fun popTo(depth: Int) {
        val levels = stack.value
        if (depth !in 0 until levels.lastIndex) return
        levels.drop(depth + 1).forEach(ForYouLevel::close)
        playing.clear()
        relatedPosts.clear("level left")
        resume(levels[depth])
        stack.value = levels.take(depth + 1)
        if (!focused) releaseFocusAsks()
    }

    private fun resume(level: ForYouLevel) {
        val deck = level.deck.state.value
        val decided = (seen - level.leftWith) + deck.posts.drop(deck.index).filter { it.copyOfAny(seen::contains) }.map(Post::id)
        level.deck.passOver(decided, forgetUndo = seen != level.leftWith)
    }

    fun originOf(post: PostId): DeckOrigin? = mix?.origins?.get(post)

    fun laneTags(post: PostId): List<String> {
        val origin = originOf(post) as? DeckOrigin.Lane ?: return emptyList()
        return mix?.lanes?.firstOrNull { it.origin == origin }?.lane?.tags.orEmpty()
    }

    suspend fun resolvePost(postId: PostId): Post? = engine.resolvePost(postId)?.also(::rememberResolvedPost)

    override fun loadNextPage() = top.loadNextPage()

    override fun retryPage() = top.retryPage()

    override fun rememberResolvedPost(post: Post) {
        top.remember(post)
    }

    override fun onCleared() {
        deckWrites.close()
        stack.value.forEach(ForYouLevel::close)
    }

    private fun retryAfterReconnect() {
        if (ui.value.mix == ForYouMixState.Failed) {
            if (mixFeed.value.posts.isEmpty()) rebuild(keepSeed = true)
            return
        }
        mix?.let { mix ->
            switchLanes(mix)
            mix.lanes.filter { it.status?.retriesOnReconnect() == true }.forEach { lane ->
                lane.clearFailure()
                load(mix, lane)
            }
            if (mix.wanted) makeUp(mix) else refill(mix)
        }
        if (stack.value.size > 1 && top.feed.value.pageFailed) top.retryPage()
    }

    private fun settle(state: ForYouMixState, failure: String? = null) {
        ui.update { it.copy(mix = state, failure = failure) }
        mixFeed.value = TriageFeedSnapshot(mixFeed.value.posts, canLoadMore = false, pageFailed = state == ForYouMixState.Failed)
    }

    private fun load(mix: ForYouMix, lane: MixLane) {
        val cursor = lane.cursor ?: return
        lane.loading = true
        workScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val page = runCatchingPreservingCancellation { engine.loadPage(cursor, setOf(lane.lane.source)) }
            val ordered = lane.lane.tasteOrdered(
                wiring.likeness, page.getOrNull()?.items.orEmpty().filter(::shows), mix::awaitSortLimit,
                eligible = { !mix.passesOver(it, ::isKnown) }, descriptions = wiring.descriptions,
            )
            if (this@ForYouDeckViewModel.mix !== mix) return@launch
            lane.loading = false
            page.onSuccess { lane.accept(cursor, it, ordered.filter(::shows), vetting::needsLook) }.onFailure { error ->
                Diagnostics.report("for-you", "A For You lane failed to load", error)
                lane.fail(error.message)
            }
            when {
                opening -> Unit
                mix.wanted -> makeUp(mix)
                else -> refill(mix)
            }
            if (!opening) vetting.vet(mix)
        }
    }

    private fun deal() {
        val mix = mix ?: return
        switchLanes(mix)
        mix.deal(if (mix.opening) DECK_DEAL else dealSize, ::isKnown)
        refill(mix)
    }

    private fun makeUp(mix: ForYouMix) {
        switchLanes(mix)
        mix.deal(mix.owed(if (mix.opening) DECK_DEAL else dealSize), ::isKnown)
        refill(mix)
    }

    private fun refill(mix: ForYouMix) {
        while (true) load(mix, mix.lanesToRefill().firstOrNull() ?: break)
        if (mix.dry) topUp(mix)
        publish()
        if (!opening) vetting.vet(mix)
    }

    private fun publish() {
        val mix = mix ?: return
        mixFeed.value = mix.snapshot()
        keepUpcoming()
        ui.update { state ->
            val lanes = if (mix.released.isEmpty()) emptyList() else mix.lanes.map { lane ->
                val id = lane.origin.laneId
                ForYouLaneChoice(id, lane.origin.label, mix.steering.cooled(id), mix.softened(id), lane.lane.mood)
            }
            state.copy(lanes = lanes, failures = mix.failures())
        }
    }

    private val media: ForYouMedia get() = inputs?.media ?: ForYouMedia.Any

    private fun shows(post: Post): Boolean = media.admits(post) && !post.hiddenBy(hideRules.value, wiring.pictures)

    private fun showsAgain(post: Post): Boolean = !post.copyOfAny(::isKnown) && shows(post)

    private fun laneOff(): (ForYouLane) -> Boolean {
        val snoozed = controls.snoozed()
        return { lane -> hidden.hidesSeed(lane.source, lane.tags) || !lane.mood && lane.tags.matchesDial(lane.source, snoozed) }
    }

    private fun switchLanes(mix: ForYouMix) {
        ui.update { it.copy(snoozed = controls.snoozed()) }
        mix.hideLanes(laneOff())
        if (mix.dry) return
        toppingUp.cancel()
        mix.replan = Replan.Idle
    }

    private fun dropHidden() {
        val mix = mix ?: return
        switchLanes(mix)
        mix.keepWaiting { shows(it) }
        if (mix.wanted) makeUp(mix) else refill(mix)
    }

    private fun restoreLanes(removed: List<ForYouBlacklistEntry>) {
        val mix = mix ?: return rebuild(keepSeed = true)
        workScope.launch {
            val plan = runCatchingPreservingCancellation { settledLanes() }.getOrNull()?.second ?: return@launch
            val gone = removed.filterNot { it in hidden }
            plannedUnder = plannedUnder - gone.toSet()
            addLanes(mix, plan.filter { gone.hidesSeed(it.source, it.tags) })
        }
    }

    private fun addLanes(mix: ForYouMix, plan: List<ForYouLane>) {
        if (!mix.addLanes(plan, laneOff())) return
        controls.weigh(mix)
        when {
            mix.lanes.isEmpty() -> publish()
            mix.wanted -> makeUp(mix)
            else -> refill(mix)
        }
    }

    private fun followDials() {
        ui.update { it.copy(snoozed = controls.snoozed()) }
        if (ui.value.mix == ForYouMixState.NoLanes) return rebuild(keepSeed = true)
        val mix = mix ?: return
        controls.weigh(mix)
        switchLanes(mix)
        if (mix.wanted) makeUp(mix) else refill(mix)
    }

    private fun topUp(mix: ForYouMix) = toppingUp.launchIfIdle {
        mix.replan = Replan.Planning
        publish()
        val plan = runCatchingPreservingCancellation { settledLanes() }
        if (this@ForYouDeckViewModel.mix !== mix) return@launchIfIdle
        mix.replan = Replan.Idle
        plan.onFailure { error ->
            Diagnostics.report("for-you", "For You could not plan lanes for a dry Mix", error)
            mix.replan = Replan.Failed
        }
        plan.getOrNull()?.let { addLanes(mix, it.second) }
        publish()
    }

    fun snooze(laneId: String) {
        laneFor(laneId)?.let { (profile, lane) -> controls.snooze(profile, lane) }
    }

    fun wake(lane: ForYouLaneDialKey) {
        inputs?.let { controls.wake(it.profileId, lane) }
    }

    fun showLess(laneId: String) {
        laneFor(laneId)?.let { (profile, lane) -> controls.showLess(profile, lane) }
    }

    fun showMore(laneId: String) {
        laneFor(laneId)?.let { (profile, lane) -> controls.showMore(profile, lane) }
    }

    private fun laneFor(laneId: String): Pair<String, ForYouLane>? {
        val lane = mix?.lanes?.firstOrNull { it.origin.laneId == laneId } ?: return null
        return (inputs?.profileId ?: return null) to lane.lane
    }

    private fun resetLevels() {
        stack.value.forEach(ForYouLevel::close)
        playing.clear()
        relatedPosts.clear("new mix level")
        mixFeed = MutableStateFlow(mix?.snapshot() ?: LOADING_FEED)
        stack.value = listOf(mixLevel())
    }

    private fun mixLevel(): ForYouLevel {
        val level = ++sequence
        val feed = mixFeed
        val source = object : TriageFeed {
            override val snapshots = feed
            override fun loadNextPage() {
                if (level == sequence) deal()
            }
            override fun retryPage() {
                if (level != sequence) return
                if (ui.value.mix == ForYouMixState.Failed) rebuild(keepSeed = true) else retrySource()
            }
        }
        val profile = inputs?.profileId
        val opened = seenSession
        return levelFactory.level("$LEVEL_ID_PREFIX$session:mix:$level", "Mix", fork = null, query = null, source, DECK_PAGE_AHEAD) { event ->
            decide(profile, opened, event, steers = level == sequence)
        }
    }

    private fun push(request: TrailRequest, spec: TrailSpec, label: String, carried: Post?): ForYouLevel {
        playing.clear()
        val scope = levelFactory.levelScope()
        val known = seen + kept + carried?.let { wiring.copiesOf(it) + it.id }.orEmpty()
        val trail = spec.pager.asTriageFeed(scope) { posts -> posts.filter { !it.copyOfAny(known::contains) && shows(it) } }
        val source = carried?.let { trail.leadingWith(it) } ?: trail
        top.leftWith = seen.toSet()
        relatedPosts.clear("level opened")
        val id = "$LEVEL_ID_PREFIX$session:trail:${++trailCount}"
        val profile = inputs?.profileId
        val opened = seenSession
        val level = levelFactory.level(id, label, request, spec.query, source, scope = scope, lead = carried) { event ->
            decide(profile, opened, event, steers = true)
            if (event is TriageDecisionEvent.Reverted && stack.value.none { it.id == id }) {
                noticeLabel(TriageNotice(event.decision, failed = true))?.let(messageChannel::trySend)
            }
        }
        stack.update { it + level }
        return level
    }

    private fun decide(profile: String?, opened: Int, event: TriageDecisionEvent, steers: Boolean) {
        val current = opened == seenSession
        if (current) record(event)
        when (event) {
            is TriageDecisionEvent.Decided -> profile?.let { verdictLog.record(event.decision, it) }
            is TriageDecisionEvent.Reverted -> verdictLog.revert(event.decision)
        }
        if (current && steers) steer(event)
    }

    private fun record(event: TriageDecisionEvent) {
        val post = event.decision.post
        when (event) {
            is TriageDecisionEvent.Decided -> seen += post.id
            is TriageDecisionEvent.Reverted -> seen -= post.id
        }
        keepUpcoming()
    }

    private fun Post.copyOfAny(ids: (PostId) -> Boolean): Boolean = ids(id) || wiring.copiesOf(this).any(ids)

    private fun isKnown(id: PostId): Boolean = id in seen || id in verdictLog || id in kept

    private fun steer(event: TriageDecisionEvent) {
        val mix = mix
        val post = event.decision.post
        when (event) {
            is TriageDecisionEvent.Decided -> {
                val signal = event.decision.verdictKind() ?: return
                mix?.origins?.get(post.id)?.let { origin ->
                    val before = mix.steering
                    mix.steering = before.after(signal, origin)
                    steeredFrom[post.id] = before.signals() to mix.steering.signals()
                    publish()
                }
                if (signal == ForYouVerdictKind.LIKED || signal == ForYouVerdictKind.SAVED) {
                    when {
                        focused -> holdFocusAsk(post)
                        mix == null -> openingAsks[post.id] = post
                        else -> askForMore(mix, post)
                    }
                }
            }
            is TriageDecisionEvent.Reverted -> {
                openingAsks.remove(post.id)
                focusAsks.remove(post.id)
                if (mix == null) return
                asking.remove(post.id)?.cancel()
                val before = steeredFrom.remove(post.id)?.takeIf { (_, after) -> after == mix.steering.signals() }?.first
                mix.steering = mix.steering.undone(before ?: mix.steering, post.id)
                publish()
            }
        }
    }

    private fun holdFocusAsk(post: Post) {
        focusAsks.remove(post.id)
        focusAsks[post.id] = post
        while (focusAsks.size > FOCUSED_ASKS) focusAsks.remove(focusAsks.keys.first())
    }

    private fun releaseFocusAsks() {
        val mix = mix
        if (mix == null) openingAsks.putAll(focusAsks) else focusAsks.values.forEach { askForMore(mix, it) }
        focusAsks.clear()
    }

    private fun askForMore(mix: ForYouMix, post: Post) {
        val media = media
        val creator = creatorProfileActions(post, creatorBrowsing).firstNotNullOfOrNull { it.profile }
        val job = workScope.launch(start = CoroutineStart.LAZY) {
            suspend fun cards(posts: List<Post>, origin: DeckOrigin, taken: List<DeckCard> = emptyList()): List<DeckCard> {
                val excluded = taken.flatMapTo(mutableSetOf(post.id)) { wiring.copiesOf(it.post) + it.post.id }
                return vetting.vetted(posts.map { DeckCard(it, origin) }.filter { card ->
                    !card.post.copyOfAny { it in excluded || isKnown(it) } && !mix.isDealt(card.post.id) && shows(card.post)
                }.distinctBy { it.post.id }, INJECTED - taken.size)
            }
            var fresh = cards(similarTo(post, media.filter), DeckOrigin.Similar(post.id))
            if (fresh.size < INJECTED && creator != null) {
                val spec = wiring.trails(TrailRequest.Creator(creator, post), media == ForYouMedia.Animated)
                val page = withContext(wiring.fetchContext) { spec?.pager?.nextOrNull() }
                fresh = fresh + cards(page?.posts.orEmpty(), DeckOrigin.Creator(post.id, creator), fresh)
            }
            if (fresh.isEmpty()) return@launch
            mix.steering = mix.steering.inject(fresh)
            if (mix.wanted) makeUp(mix) else publish()
        }
        asking[post.id] = job
        job.invokeOnCompletion { asking.remove(post.id, job) }
        job.start()
    }

    private suspend fun similarTo(post: Post, media: MediaFilter): List<Post> = withContext(wiring.fetchContext) {
        withTimeoutOrNull(SIMILAR_TIMEOUT_MS) {
            runCatchingUnlessCallerCancelled { wiring.relatedLoader.within(media).load(post) }.getOrNull()
        }
    }.orEmpty()

    private companion object {
        const val SIMILAR_TIMEOUT_MS = 15_000L
        const val DECK_DEAL = 4
        const val GRID_DEAL = 12

        const val DECK_PAGE_AHEAD = 2

        const val FOCUSED_ASKS = 3

        const val KEPT_DECK_SIZE = 12

        const val COULD_NOT_SAVE = "Couldn't save"
    }
}

internal const val LEVEL_ID_PREFIX = "for_you:"
internal const val CODEX_HOLD_MS = 4_000L
internal const val CODEX_SORT_MS = 3_000L
