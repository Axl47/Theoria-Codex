package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.saveable.listSaver
import com.theoriacodex.app.creator.decodeCreatorNavigationIdentity
import com.theoriacodex.app.creator.encodeCreatorNavigationIdentity
import com.theoriacodex.domain.model.CreatorProfile

internal val CreatorProfileStateSaver = listSaver<CreatorProfile?, String>(
    save = { creator -> creator?.let(::encodeCreatorNavigationIdentity).orEmpty() },
    restore = ::decodeCreatorNavigationIdentity,
)
