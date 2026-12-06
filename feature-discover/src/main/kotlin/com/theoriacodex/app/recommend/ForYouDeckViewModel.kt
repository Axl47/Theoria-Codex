package com.theoriacodex.app.recommend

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
import com.theoriacodex.app.triage.TriageDecisionEvent
import com.theoriacodex.app.triage.TriageDeck
import com.theoriacodex.app.triage.TriageFeed
import com.theoriacodex.app.triage.TriageFeedSnapshot
import com.theoriacodex.app.triage.TriageNotice
import com.theoriacodex.app.triage.hiddenBy
import com.theoriacodex.app.triage.needsPictureCheck
import com.theoriacodex.app.triage.noticeLabel
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ForYouBlacklistEntry
import com.theoriacodex.data.repository.ForYouLaneDialKey
import com.theoriacodex.data.repository.ForYouVerdictKind
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PictureLook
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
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

    private val messageChannel = Channel<String>(Channel.BUFFERED)

    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private var settings: AppSettings? = null
    private var inputs: MixInputs? = null
    private var hidden: List<ForYouBlacklistEntry> = emptyList()
    private var codexSeed: CodexLaneSeed? = null

    private var plannedUnder: List<ForYouBlacklistEntry> = emptyList()
    private var eligibility = 0

    internal val eligibilityRevision: Int get() = eligibility
    internal var plannedRevision = -1
        private set

    private val hiddenTokens = MutableStateFlow(emptyMap<SourceKey, Set<String>>())
    private var kept: Set<PostId> = emptySet()
    private var creatorSources: Set<SourceKey> = emptySet()
    private var grid = false

    private var mix: ForYouMix? = null
    private var mixFeed = MutableStateFlow(LOADING_FEED)

    private var dealtBefore = false
    private var lastKept: Pair<String, List<Post>>? = null
    private val deckWrites = Channel<KeptDeck>(Channel.CONFLATED)
    private val heldAsks = LinkedHashMap<PostId, Post>()

    private val session = UUID.randomUUID().toString().take(8)

    private var sequence = 0
    private var trailCount = 0

    private val work = SupervisorJob(viewModelScope.coroutineContext.job)
    private val workScope = CoroutineScope(viewModelScope.coroutineContext + work)

    private val seen = mutableSetOf<PostId>()

    private val verdictLog = ForYouVerdictLog(wiring.verdicts, wiring.writeScope, workScope, wiring.clock)

    private val controls =
        ForYouLaneControls(wiring.dials, wiring.clock, { hidden }, viewModelScope, { messageChannel.trySend(COULD_NOT_SAVE) }, ::followDials)

    private val steeredFrom = mutableMapOf<PostId, Pair<DeckSteering, DeckSteering>>()
    private val asking = mutableMapOf<PostId, Job>()

    private var opening = false
    private val forking = SoleJob(workScope)

    private val vetting = SoleJob(workScope)

    private val relatedState = MutableStateFlow<RelatedPostsUiState>(RelatedPostsUiState.Idle)
    private val relatedPosts = RelatedPostsRouteController(
        scope = viewModelScope,
        loader = object : RelatedPostsLoading by wiring.relatedLoader {
            override suspend fun load(seed: PostId): List<Post> = wiring.relatedLoader.load(seed).filter(media::admits)
        },
        currentState = { relatedState.value },
        canonicalPosts = { top.feed.value.posts },
        updateState = { relatedState.value = it },
    )

    private val top: ForYouLevel get() = stack.value.last()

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
                if (launched != null && launched.profileId == profileId) engine.takeCodexSeed(launched.profileId)?.let(::launchCodexLane)
            }
        }
        viewModelScope.launch {
            var wasReady = wiring.pictures.ready.value
            wiring.pictures.ready.collect { ready ->
                val optedOut = wasReady && !ready
                wasReady = ready
                if (optedOut) return@collect rebuild(keepSeed = true)
                val mix = mix ?: return@collect
                if (vetsPictures) {
                    mix.revet(::needsLook)
                    vet(mix)
                }
            }
        }
    }

    fun synchronize(environment: ForYouEnvironment) {
        val settings = environment.settings
        val available = engine.availableSources(settings)
        val next = MixInputs(
            settings.activeProfileId, available, environment.selectedSource?.takeIf { it in available },
            environment.sortMode, environment.media,
        )
        val blacklist = settings.forYouBlacklistByProfile[settings.activeProfileId].orEmpty()
        this.settings = settings
        kept = environment.kept
        grid = environment.grid
        creatorSources = environment.creatorBrowsingSources
        ui.update {
            it.copy(
                profiles = settings.recommendationProfiles, activeProfileId = settings.activeProfileId,
                availableSources = available, selectedSource = next.source,
            )
        }
        val previous = inputs
        inputs = next
        val launched = engine.takeCodexSeed(next.profileId)
        if (launched != null) codexSeed = launched
        val hiddenChanged = blacklist != hidden
        val unhidden = hidden - blacklist.toSet()
        if (hiddenChanged) {
            eligibility++
            val vetted = vetsPictures
            hidden = blacklist
            hiddenTokens.value = blacklist.filter { it.tags.size == 1 }
                .groupBy({ it.source }) { normalizeMatchToken(it.tags.single()) }.mapValues { it.value.toSet() }
            if (!vetted && vetsPictures) mix?.revet(::needsLook)
        }
        when {
            previous != next || launched != null -> {
                val sameProfile = previous?.profileId == next.profileId
                if (!sameProfile) {
                    controls.watch(next.profileId)
                    seen.clear()
                    verdictLog.reset(readFor = null)
                }
                rebuild(keepSeed = sameProfile || launched != null)
            }
            hiddenChanged -> {
                dropHidden()
                restoreUnhidden()
            }
        }
        keepUpcoming()
    }

    private fun launchCodexLane(seed: CodexLaneSeed) {
        codexSeed = seed
        rebuild(keepSeed = true)
    }

    fun startOver() {
        seen.clear()
        verdictLog.reset(readFor = inputs?.profileId)
        rebuild()
    }

    fun rebuild(keepSeed: Boolean = false) {
        if (!keepSeed) codexSeed = null
        val request = request() ?: return
        val profileId = request.settings.activeProfileId
        eligibility++
        work.cancelChildren()
        asking.clear()
        mix = null
        controls.reset()
        steeredFrom.clear()
        plannedUnder = emptyList()
        heldAsks.clear()
        resetLevels()
        ui.update { it.copy(mix = ForYouMixState.Dealing, failure = null, lanes = emptyList(), failures = emptyList()) }
        if (request.availableSources.isEmpty()) return settle(ForYouMixState.NoSources)
        val restoring = !dealtBefore && codexSeed == null
        dealtBefore = true
        if (vetsPictures) workScope.launch { wiring.pictures.prepare() }
        workScope.launch {
            val skips = async { verdictLog.readSkips(profileId) }
            val dials = async { controls.ready() }
            val painted = if (restoring) async { paintLastDeck(request, skips, dials) } else null
            dials.await()
            val planned = runCatchingPreservingCancellation { settledPlan(skips, painted) }.getOrElse { error ->
                painted?.await()
                Diagnostics.report("for-you", "For You could not build its lanes", error)
                return@launch settle(ForYouMixState.Failed, error.message)
            } ?: return@launch
            if (planned.lanes.isEmpty() && !planned.current) return@launch rebuild(keepSeed = true)
            install(planned, request, painted?.await().orEmpty())
        }
    }

    private suspend fun install(planned: PlannedLanes, request: ForYouFeedRequest, leading: List<Post>) {
        controls.planned(planned.inputs.request.snoozed)
        plannedUnder = planned.inputs.request.blocked()
        plannedRevision = planned.inputs.revision
        if (planned.lanes.isEmpty()) return settle(ForYouMixState.NoLanes)
        val built = ForYouMix(planned.lanes, wiring.copiesOf, leading)
        mix = built
        lastKept = request.deckKey() to leading
        reconcile(built)
        restoreUnhidden()
        opening = true
        refill(built)
        opening = false
        if (built.wanted) makeUp(built)
        heldAsks.values.forEach { post -> askForMore(built, post) }
        heldAsks.clear()
        vet(built)
    }

    private suspend fun settledPlan(skips: Deferred<Unit>, painted: Deferred<List<Post>>?): PlannedLanes? {
        var latest: PlannedLanes? = null
        repeat(MAX_PLANS) {
            val inputs = planInputs() ?: return null
            val lanes = engine.lanes(inputs.request)
            skips.await()
            painted?.await()
            val plan = PlannedLanes(lanes, inputs, current = !outdated(inputs))
            if (plan.current) return plan
            latest = plan
        }
        return latest
    }

    private fun planInputs(): PlanInputs? = request()?.let { PlanInputs(it, eligibility) }

    private fun outdated(inputs: PlanInputs): Boolean = inputs.revision != eligibility || inputs.request.snoozed != controls.snoozed()

    private suspend fun paintLastDeck(request: ForYouFeedRequest, skips: Deferred<Unit>, dials: Deferred<Unit>): List<Post> {
        val saved = runCatchingPreservingCancellation { engine.lastDeck(request) }.getOrDefault(emptyList())
        skips.await()
        dials.await()
        if (!verdictLog.hasSkipsFor(request.settings.activeProfileId) || controls.snoozed().isNotEmpty()) return emptyList()
        val shown = saved.filter { post -> request.offers(post) && showsAgain(post) && !needsLook(post) }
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
        return ForYouFeedRequest(settings, inputs.sources, inputs.source, inputs.sort, inputs.media, controls.snoozed(), codexSeed)
    }

    fun retrySource(source: SourceKey? = null) {
        val mix = mix ?: return
        mix.failedLanes(source).forEach { lane ->
            lane.clearFailure()
            load(mix, lane)
        }
        publish()
    }

    fun fork(request: TrailRequest, label: String? = null, carry: Post? = request.from) {
        val from = top
        val animatedOnly = media == ForYouMedia.Animated
        forking.launchIfIdle {
            val spec = runCatchingPreservingCancellation { wiring.trails(request, animatedOnly) }.getOrNull()
            when {
                top !== from -> Unit
                spec == null -> messageChannel.trySend("Couldn't open ${label ?: request.name()}")
                else -> push(request, spec, label ?: spec.label, carried = from.deck.state.value.current?.takeIf { !grid && it.id == carry?.id })
            }
        }
    }

    fun focusLane(laneId: String, from: Post? = null) {
        val lane = mix?.lanes?.firstOrNull { it.origin.laneId == laneId } ?: return
        val tag = lane.lane.tags.lastOrNull() ?: return
        val current = top.deck.state.value.current
        val post = from ?: current ?: top.feed.value.posts.firstOrNull() ?: return
        val carry = from ?: current?.takeIf { originOf(it.id) == lane.origin }
        fork(
            TrailRequest.Tag(tag, lane.lane.source, lane.lane.cursor.queriesBySource[lane.lane.source], post),
            tag.replace('_', ' ').takeIf { lane.lane.codexId != null } ?: lane.origin.label, carry,
        )
    }

    fun warmLanes() {
        eligibility++
        inputs?.profileId?.let(controls::wake)
        val mix = mix ?: return if (ui.value.mix == ForYouMixState.NoLanes) rebuild(keepSeed = true) else Unit
        mix.steering = mix.steering.warmed()
        steeredFrom.clear()
        publish()
    }

    fun popTo(depth: Int) {
        val levels = stack.value
        if (depth !in 0 until levels.lastIndex) return
        levels.drop(depth + 1).forEach(ForYouLevel::close)
        relatedPosts.clear("level left")
        resume(levels[depth])
        stack.value = levels.take(depth + 1)
    }

    private fun resume(level: ForYouLevel) {
        val deck = level.deck.state.value
        val decided = (seen - level.leftWith) + deck.posts.filter { it.copyOfAny(seen::contains) }.map(Post::id)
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
            mix.lanes.filter { it.status?.retriesOnReconnect() == true }.forEach { lane ->
                lane.clearFailure()
                load(mix, lane)
            }
            publish()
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
                wiring.likeness, page.getOrNull()?.items.orEmpty().filter(::shows), eligible = { !mix.passesOver(it, ::isKnown) },
            )
            if (this@ForYouDeckViewModel.mix !== mix) return@launch
            lane.loading = false
            page.onSuccess { lane.accept(cursor, it, ordered.filter(::shows), ::needsLook) }.onFailure { error ->
                Diagnostics.report("for-you", "A For You lane failed to load", error)
                lane.fail(error.message)
            }
            when {
                opening -> Unit
                mix.wanted -> makeUp(mix)
                else -> refill(mix)
            }
            if (!opening) vet(mix)
        }
    }

    private val vetsPictures: Boolean get() = wiring.pictures.ready.value && hiddenTokens.value.values.any { it.isNotEmpty() }

    private fun vet(mix: ForYouMix) {
        vetting.launchIfIdle {
            while (true) {
                val (lane, post) = mix.nextToVet(VET_AHEAD) ?: break
                vetOne(mix, lane, post)
                if (mix.wanted) makeUp(mix) else publish()
            }
        }
    }

    private suspend fun vetOne(mix: ForYouMix, lane: MixLane, post: Post) {
        val passed = mix.passesOver(post, ::isKnown)
        if (passed || !vetsPictures) return lane.vetted(post, !passed && shows(post))
        when (wiring.pictures.look(post)) {
            is PictureLook.Seen -> lane.vetted(post, shows(post))
            PictureLook.Unseen -> lane.vetted(post, shows = false)
            PictureLook.Blind -> delay(BLIND_RETRY_MS)
        }
    }

    private fun deal() {
        val mix = mix ?: return
        mix.deal(if (mix.opening) DECK_DEAL else dealSize, ::isKnown)
        refill(mix)
    }

    private fun makeUp(mix: ForYouMix) {
        mix.deal(mix.owed(if (mix.opening) DECK_DEAL else dealSize), ::isKnown)
        refill(mix)
    }

    private fun refill(mix: ForYouMix) {
        while (true) load(mix, mix.lanesToRefill().firstOrNull() ?: break)
        publish()
        if (!opening) vet(mix)
    }

    private fun publish() {
        val mix = mix ?: return
        if (mix.lanes.isEmpty()) {
            mixFeed.value = TriageFeedSnapshot(emptyList(), canLoadMore = false)
            ui.update { it.copy(mix = ForYouMixState.NoLanes, lanes = emptyList(), failures = emptyList()) }
            return
        }
        if (ui.value.mix == ForYouMixState.NoLanes) ui.update { it.copy(mix = ForYouMixState.Dealing) }
        mixFeed.value = mix.snapshot()
        keepUpcoming()
        ui.update { state ->
            val lanes = if (mix.released.isEmpty()) emptyList() else mix.lanes.map { lane ->
                val id = lane.origin.laneId
                ForYouLaneChoice(id, lane.origin.label, mix.steering.cooled(id), mix.softened(id))
            }
            state.copy(lanes = lanes, failures = mix.failures())
        }
    }

    private val media: ForYouMedia get() = inputs?.media ?: ForYouMedia.Any

    private fun shows(post: Post): Boolean = media.admits(post) && !post.hiddenBy(hiddenTokens.value, wiring.pictures)

    private fun showsAgain(post: Post): Boolean = !post.copyOfAny(::isKnown) && shows(post)

    private fun needsLook(post: Post): Boolean = vetsPictures && post.needsPictureCheck(wiring.pictures.library.value.baseRates.keys)

    private fun dropHidden() {
        val mix = mix ?: return
        reconcile(mix)
        mix.keepWaiting { shows(it) }
        if (mix.wanted) makeUp(mix) else refill(mix)
    }

    private fun restoreUnhidden() {
        val unhidden = plannedUnder.filterNot(hidden::contains)
        if (unhidden.isEmpty()) return
        restoreLanes({ unhidden.hidesSeed(it.source, it.tags) }) { plannedUnder = plannedUnder - unhidden.filterNot(hidden::contains).toSet() }
    }

    private fun followDials() {
        eligibility++
        val mix = mix ?: return if (ui.value.mix == ForYouMixState.NoLanes && controls.woke().isNotEmpty()) rebuild(keepSeed = true) else Unit
        reconcile(mix)
        if (mix.wanted) makeUp(mix) else refill(mix)
    }

    private fun reconcile(mix: ForYouMix) {
        val woke = controls.reconcile(mix)
        if (woke.isNotEmpty()) restoreLanes({ it.tags.matchesDial(it.source, woke) }) { controls.restored(woke) }
    }

    private fun restoreLanes(woke: (ForYouLane) -> Boolean, planned: () -> Unit = {}) {
        val mix = mix ?: return rebuild(keepSeed = true)
        val request = request() ?: return
        workScope.launch {
            val plan = runCatchingPreservingCancellation { engine.lanes(request) }.getOrNull() ?: return@launch
            planned()
            if (mix.addLanes(plan.filter { woke(it) && !controls.suppresses(it) })) {
                reconcile(mix)
                refill(mix)
            }
        }
    }

    fun showLess(laneId: String) {
        laneFor(laneId)?.let { (profile, lane) -> controls.showLess(profile, lane) }
    }

    fun showMore(laneId: String) {
        laneFor(laneId)?.let { (profile, lane) -> controls.showMore(profile, lane) }
    }

    fun snooze(laneId: String) {
        laneFor(laneId)?.let { (profile, lane) -> controls.snooze(profile, lane) }
    }

    private fun laneFor(laneId: String): Pair<String, ForYouLane>? {
        val lane = mix?.every?.firstOrNull { it.origin.laneId == laneId } ?: return null
        return (inputs?.profileId ?: return null) to lane.lane
    }

    private fun resetLevels() {
        stack.value.forEach(ForYouLevel::close)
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
        val id = "$LEVEL_ID_PREFIX$session:mix:$level"
        return level(id, "Mix", fork = null, query = null, source, DECK_PAGE_AHEAD, withdrawn = controls.withdrawn) { event ->
            record(event)
            if (level == sequence) {
                steer(event)
            }
        }
    }

    private fun push(request: TrailRequest, spec: TrailSpec, label: String, carried: Post?) {
        val scope = levelScope()
        val known = seen + kept + carried?.let { wiring.copiesOf(it) + it.id }.orEmpty()
        val trail = spec.pager.asTriageFeed(scope) { posts -> posts.filter { !it.copyOfAny(known::contains) && shows(it) } }
        val source = carried?.let { trail.leadingWith(it) } ?: trail
        top.leftWith = seen.toSet()
        relatedPosts.clear("level opened")
        val id = "$LEVEL_ID_PREFIX$session:trail:${++trailCount}"
        val level = level(id, label, request, spec.query, source, scope = scope, lead = carried) { event ->
            record(event)
            steer(event)
            if (event is TriageDecisionEvent.Reverted && stack.value.none { it.id == id }) {
                noticeLabel(TriageNotice(event.decision, failed = true))?.let(messageChannel::trySend)
            }
        }
        stack.update { it + level }
    }

    private fun level(
        id: String,
        label: String,
        fork: TrailRequest?,
        query: Query?,
        source: TriageFeed,
        pageAhead: Int = TRAIL_PAGE_AHEAD,
        scope: CoroutineScope = levelScope(),
        lead: Post? = null,
        withdrawn: Flow<(Post) -> Boolean> = flowOf(NOTHING_WITHDRAWN),
        onDecision: (TriageDecisionEvent) -> Unit,
    ): ForYouLevel {
        val resolved = MutableStateFlow(emptyMap<PostId, Post>())
        val fuller = combine(source.snapshots, resolved) { snapshot, fuller ->
            if (fuller.isEmpty()) snapshot else snapshot.copy(posts = snapshot.posts.map { fuller[it.id] ?: it })
        }
        val leaving = withdrawn.map { gone -> { post: Post -> !media.admits(post) || gone(post) } }
        val feed = combine(fuller, hiddenTokens, wiring.pictures.library, leaving) { snapshot, hidden, _, gone ->
            snapshot.copy(posts = snapshot.posts.filter { !gone(it) && !it.hiddenBy(hidden, wiring.pictures) })
        }.stateIn(scope, SharingStarted.Eagerly, LOADING_FEED)
        val shared = paging(feed, source)
        val deck = TriageDeck(
            scope, paging(fuller, source), wiring.actions, wiring.quickSave, query, fromForYou = true, wiring.writeScope,
            pageAhead = pageAhead, onDecision = onDecision, ownerHidden = hiddenTokens, withdrawn = leaving,
            pictures = wiring.pictures, lead = lead,
        )
        return ForYouLevel(id, label, fork, query, deck, feed, shared, scope, { resolved.value }) { post ->
            resolved.update { it + (post.id to post) }
            keepUpcoming()
        }
    }

    private fun paging(snapshots: Flow<TriageFeedSnapshot>, source: TriageFeed) = object : TriageFeed {
        override val snapshots = snapshots
        override fun loadNextPage() = source.loadNextPage()
        override fun retryPage() = source.retryPage()
    }

    private fun levelScope(): CoroutineScope {
        val context = viewModelScope.coroutineContext
        return CoroutineScope(context + SupervisorJob(context.job))
    }

    private fun record(event: TriageDecisionEvent) {
        val post = event.decision.post
        when (event) {
            is TriageDecisionEvent.Decided -> {
                seen += post.id
                keepUpcoming()
                verdictLog.record(event.decision, inputs?.profileId ?: return)
            }
            is TriageDecisionEvent.Reverted -> {
                seen -= post.id
                keepUpcoming()
                verdictLog.revert(event.decision)
            }
        }
    }

    private fun Post.copyOfAny(ids: (PostId) -> Boolean): Boolean = ids(id) || wiring.copiesOf(this).any(ids)

    private fun isKnown(id: PostId): Boolean = id in seen || id in verdictLog || id in kept

    private fun steer(event: TriageDecisionEvent) {
        val mix = mix ?: return holdAsk(event)
        val post = event.decision.post
        when (event) {
            is TriageDecisionEvent.Decided -> {
                val signal = event.decision.verdictKind() ?: return
                mix.origins[post.id]?.let { origin ->
                    val before = mix.steering
                    mix.steering = before.after(signal, origin)
                    steeredFrom[post.id] = before.signals() to mix.steering.signals()
                    publish()
                }
                if (signal == ForYouVerdictKind.LIKED || signal == ForYouVerdictKind.SAVED) askForMore(mix, post)
            }
            is TriageDecisionEvent.Reverted -> {
                asking.remove(post.id)?.cancel()
                val before = steeredFrom.remove(post.id)?.takeIf { (_, after) -> after == mix.steering.signals() }?.first
                mix.steering = mix.steering.undone(before ?: mix.steering, post.id)
                publish()
            }
        }
    }

    private fun holdAsk(event: TriageDecisionEvent) {
        val post = event.decision.post
        when (event) {
            is TriageDecisionEvent.Decided -> when (event.decision.verdictKind()) {
                ForYouVerdictKind.LIKED, ForYouVerdictKind.SAVED -> heldAsks[post.id] = post
                else -> Unit
            }
            is TriageDecisionEvent.Reverted -> heldAsks.remove(post.id)
        }
    }

    private fun askForMore(mix: ForYouMix, post: Post) {
        val animatedOnly = media == ForYouMedia.Animated
        val creator = creatorProfileActions(post, creatorSources).firstNotNullOfOrNull { it.profile }
        val job = workScope.launch(start = CoroutineStart.LAZY) {
            val similar = wiring.trails(TrailRequest.Similar(post), animatedOnly)
            val (spec, origin) = when {
                similar != null -> similar to DeckOrigin.Similar(post.id)
                creator != null -> wiring.trails(TrailRequest.Creator(creator, post), animatedOnly) to DeckOrigin.Creator(post.id, creator)
                else -> null to null
            }
            val page = withContext(wiring.fetchContext) { spec?.pager?.nextOrNull() }
            val found = if (origin == null) emptyList() else page?.posts.orEmpty().map { DeckCard(it, origin) }
            val fresh = vetted(found.filter { card ->
                !card.post.copyOfAny { it == post.id || isKnown(it) } && !mix.isDealt(card.post.id) && shows(card.post)
            }.distinctBy { it.post.id })
            if (fresh.isEmpty()) return@launch
            mix.steering = mix.steering.inject(fresh)
            if (mix.wanted) makeUp(mix) else publish()
        }
        asking[post.id] = job
        job.invokeOnCompletion { asking.remove(post.id, job) }
        job.start()
    }

    private suspend fun vetted(candidates: List<DeckCard>): List<DeckCard> {
        if (!vetsPictures) return candidates.take(INJECTED)
        val fresh = mutableListOf<DeckCard>()
        for (card in candidates) {
            if (fresh.size == INJECTED) break
            if (!needsLook(card.post) || wiring.pictures.look(card.post) is PictureLook.Seen && shows(card.post)) fresh += card
        }
        return fresh
    }

    private companion object {
        const val DECK_DEAL = 4
        const val MAX_PLANS = 3

        const val BLIND_RETRY_MS = 5_000L
        const val GRID_DEAL = 12

        const val DECK_PAGE_AHEAD = 2
        const val TRAIL_PAGE_AHEAD = 5
        const val INJECTED = 2

        const val VET_AHEAD = 3

        const val KEPT_DECK_SIZE = 12

        const val COULD_NOT_SAVE = "Couldn't save"
    }
}

internal const val LEVEL_ID_PREFIX = "for_you:"
