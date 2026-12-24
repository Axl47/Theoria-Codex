package com.theoriacodex.app.testing

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.theoriacodex.app.ui.TheoriaScreenHost
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.BackStackEntry

@Composable
internal fun TestScreenHost(stack: AppBackStack, modifier: Modifier = Modifier, content: @Composable (BackStackEntry) -> Unit) {
    SharedTransitionLayout(modifier) { TheoriaScreenHost(stack, this, Modifier.fillMaxSize(), content) }
}
