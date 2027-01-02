package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
import kotlinx.coroutines.flow.flowOf

internal fun testCodexLibrary(
    codices: List<Codex>,
    itemCounts: Map<String, Int> = emptyMap(),
    likesCodexId: String = ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID),
) = CodexActionLibrary(codices, itemCounts, coverCandidates = emptyMap(), likesCodexId, observeOptions = { flowOf(CodexActionOptions()) })

internal fun testCodexActions(
    clean: (String, Set<String>) -> Unit = { _, _ -> },
    makeAvailableOffline: ((String) -> Unit)? = null,
    moreLike: ((Codex) -> Unit)? = null,
    play: ((String) -> Unit)? = null,
) = CodexActions(
    download = {}, share = {}, filterByTag = {}, rename = { _, _ -> }, setAutomaticTag = { _, _, _ -> }, delete = {},
    clean = clean, makeAvailableOffline = makeAvailableOffline, moreLike = moreLike, play = play,
)
