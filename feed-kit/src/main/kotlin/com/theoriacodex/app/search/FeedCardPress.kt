package com.theoriacodex.app.search

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.theoriacodex.domain.model.Post

val LocalFeedCardPress = staticCompositionLocalOf<(Post) -> Unit> { {} }

@Composable
internal fun rememberFeedCardTouchDown(post: Post): Modifier {
    val onPress = LocalFeedCardPress.current
    val current = rememberUpdatedState(post)
    return remember(onPress) {
        Modifier.pointerInput(onPress) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                onPress(current.value)
            }
        }
    }
}
