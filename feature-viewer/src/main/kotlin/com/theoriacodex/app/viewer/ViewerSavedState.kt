package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.ui.state.AppRouteSavedStateKeys
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.domain.model.PostId

internal class ViewerSavedState(private val handle: SavedStateHandle) {
    fun restoredViewerState(): ViewerUiState {
        val sessionId = handle.get<String>(AppRouteSavedStateKeys.VIEWER_SESSION_ID)
            ?.takeIf(String::isNotBlank)
            ?: return ViewerUiState.Empty
        return ViewerUiState(
            session = ViewerSessionIdentity(
                value = sessionId,
                queryHash = handle[ViewerSavedStateKeys.QUERY_HASH],
                streamKey = handle[ViewerSavedStateKeys.STREAM_KEY],
            ),
        )
    }

    fun restorationRequest(session: ViewerSessionIdentity) = ViewerRestorationRequest(
        session = session,
        selectedPostId = decodeViewerPostId(handle[ViewerSavedStateKeys.SELECTED_POST]),
        orderedPostIds = handle.get<ArrayList<String>>(ViewerSavedStateKeys.ORDERED_POSTS)
            .orEmpty().mapNotNull(::decodeViewerPostId),
        selectedMediaIndex = handle[ViewerSavedStateKeys.MEDIA_INDEX] ?: 0,
        recentsSection = handle.get<String>(ViewerSavedStateKeys.RECENTS_SECTION)?.let { encoded ->
            RecentPostSection.entries.firstOrNull { it.name == encoded }
        },
        selectedPositionMs = handle.get<Long>(ViewerSavedStateKeys.POSITION_MS)?.takeIf {
            handle.get<String>(ViewerSavedStateKeys.POSITION_POST) == handle.get<String>(ViewerSavedStateKeys.SELECTED_POST) &&
                handle.get<String>(ViewerSavedStateKeys.POSITION_SESSION) == session.value
        },
    )

    fun persist(rendered: ViewerUiState, recentsSection: RecentPostSection?) {
        val current = rendered.forOriginalNavigation()
        val session = current.session ?: run {
            clearSavedState()
            return
        }
        saveIfChanged(AppRouteSavedStateKeys.VIEWER_SESSION_ID, session.value)
        saveIfChanged(ViewerSavedStateKeys.QUERY_HASH, session.queryHash)
        saveIfChanged(ViewerSavedStateKeys.STREAM_KEY, session.streamKey)
        val mediaIndex = current.currentPage?.targetMediaIndex ?: 0
        saveIfChanged(ViewerSavedStateKeys.MEDIA_INDEX, mediaIndex)
        current.currentPage?.let { page ->
            saveIfChanged(ViewerSavedStateKeys.SELECTED_POST, encodeViewerPostId(page.post.id))
            val positionSaved = handle.get<String>(ViewerSavedStateKeys.POSITION_POST) == encodeViewerPostId(page.post.id) &&
                handle.get<String>(ViewerSavedStateKeys.POSITION_SESSION) == session.value
            if (!positionSaved) {
                (current.series as? ViewerSeries.Watching)?.startPositionsMs?.get(page.post.id)
                    ?.let { savePosition(session, page.post.id, it) } ?: clearSavedPosition()
            }
            saveIfChanged(
                ViewerSavedStateKeys.ORDERED_POSTS,
                ArrayList(viewerRestorationWindow(current.pages, current.currentPageIndex)
                    .map { encodeViewerPostId(it.post.id) }),
            )
            saveIfChanged(ViewerSavedStateKeys.RECENTS_SECTION, recentsSection?.name)
        }
    }

    fun savePosition(session: ViewerSessionIdentity, postId: PostId, positionMs: Long) {
        saveIfChanged(ViewerSavedStateKeys.POSITION_SESSION, session.value)
        saveIfChanged(ViewerSavedStateKeys.POSITION_POST, encodeViewerPostId(postId))
        saveIfChanged(ViewerSavedStateKeys.POSITION_MS, positionMs)
    }

    private fun clearSavedPosition() {
        handle.remove<String>(ViewerSavedStateKeys.POSITION_SESSION)
        handle.remove<String>(ViewerSavedStateKeys.POSITION_POST)
        handle.remove<Long>(ViewerSavedStateKeys.POSITION_MS)
    }

    private fun <T> saveIfChanged(key: String, value: T) {
        if (!handle.contains(key) || handle.get<T>(key) != value) {
            handle[key] = value
        }
    }

    fun clearSavedState() {
        handle.remove<String>(AppRouteSavedStateKeys.VIEWER_SESSION_ID)
        handle.remove<String>(ViewerSavedStateKeys.QUERY_HASH)
        handle.remove<String>(ViewerSavedStateKeys.STREAM_KEY)
        handle.remove<Int>(ViewerSavedStateKeys.MEDIA_INDEX)
        handle.remove<String>(ViewerSavedStateKeys.SELECTED_POST)
        handle.remove<ArrayList<String>>(ViewerSavedStateKeys.ORDERED_POSTS)
        handle.remove<String>(ViewerSavedStateKeys.RECENTS_SECTION)
        clearSavedPosition()
    }
}

internal object ViewerSavedStateKeys {
    const val QUERY_HASH = "viewer_query_hash"
    const val STREAM_KEY = "viewer_stream_key"
    const val MEDIA_INDEX = "viewer_media_index"
    const val SELECTED_POST = "viewer_selected_post"
    const val ORDERED_POSTS = "viewer_ordered_posts"
    const val RECENTS_SECTION = "viewer_recents_section"
    const val POSITION_SESSION = "viewer_position_session"
    const val POSITION_POST = "viewer_position_post"
    const val POSITION_MS = "viewer_position_ms"
}
