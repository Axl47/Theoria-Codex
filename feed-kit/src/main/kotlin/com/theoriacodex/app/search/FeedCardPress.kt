package com.theoriacodex.app.search

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.filterIsInstance

val LocalFeedCardPress = staticCompositionLocalOf<(Post) -> Unit> { {} }

@Composable
internal fun rememberFeedCardPresses(post: Post): MutableInteractionSource {
    val interactions = remember { MutableInteractionSource() }
    val onPress = LocalFeedCardPress.current
    val current = rememberUpdatedState(post)
    LaunchedEffect(interactions, onPress) {
        interactions.interactions.filterIsInstance<PressInteraction.Press>().collect { onPress(current.value) }
    }
    return interactions
}
