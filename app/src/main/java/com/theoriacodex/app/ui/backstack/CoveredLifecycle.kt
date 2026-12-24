package com.theoriacodex.app.ui.backstack

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun CoveredLifecycle(covered: Boolean, content: @Composable () -> Unit) {
    val host = LocalLifecycleOwner.current
    val owner = remember(host) { CoveredLifecycleOwner(host) }
    DisposableEffect(owner) {
        host.lifecycle.addObserver(owner.follow)
        onDispose { host.lifecycle.removeObserver(owner.follow) }
    }
    SideEffect { owner.covered = covered }
    CompositionLocalProvider(LocalLifecycleOwner provides owner, content = content)
}

private class CoveredLifecycleOwner(private val host: LifecycleOwner) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    val follow = LifecycleEventObserver { _, _ -> sync() }

    var covered = false
        set(value) {
            field = value
            sync()
        }

    init {
        sync()
    }

    private fun sync() {
        val hostState = host.lifecycle.currentState
        if (hostState == Lifecycle.State.INITIALIZED || registry.currentState == Lifecycle.State.DESTROYED) return
        registry.currentState = if (covered && hostState != Lifecycle.State.DESTROYED) minOf(hostState, Lifecycle.State.CREATED) else hostState
    }
}
