package com.theoriacodex.app.creator

import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.domain.model.CreatorProfile

object CreatorFollowAnchors {
    private const val PAGE = "creator-follow"
    private const val SHEET = "followed-creators"

    fun page(members: List<CreatorProfile>) = UndoAnchor(PAGE, creatorGroupKey(members))

    fun sheetRow(members: List<CreatorProfile>) = UndoAnchor(SHEET, creatorGroupKey(members))
}
