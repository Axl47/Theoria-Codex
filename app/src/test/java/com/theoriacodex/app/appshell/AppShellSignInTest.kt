package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.sourceauth.CredentialStoreRecoveryState
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test

class AppShellSignInTest {
    private class Exchange(val callback: String) {
        val answer = CompletableDeferred<Result<Unit>>()
        var cancelled = false
    }

    private class Process(val saved: SavedStateHandle, val recovery: MutableStateFlow<CredentialStoreRecoveryState>) {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val shell = AppShellViewModel(saved, scope)
        val exchanges = mutableListOf<Exchange>()
        val running get() = exchanges.filter { !it.answer.isCompleted && !it.cancelled }

        fun showScreen() = shell.completeSignIns(recovery) { callback ->
            val exchange = Exchange(callback).also(exchanges::add)
            try {
                exchange.answer.await()
            } finally {
                if (!exchange.answer.isCompleted) exchange.cancelled = true
            }
        }

        fun accept(callback: String) = shell.onAction(AppShellAction.AcceptSignInCallback(callback))

        val reports = mutableListOf<String?>()

        fun collectReports() {
            scope.launch { shell.effects.collect { reports += (it as AppShellEffect.SignInFinished).errorMessage } }
        }
    }

    @Test
    fun `a sign-in is exchanged once, waits for stored credentials, and reports even if no screen is collecting (ADR 0194)`() {
        val app = Process(SavedStateHandle(), MutableStateFlow(CredentialStoreRecoveryState.Loading))
        app.showScreen()
        app.accept(CALLBACK)
        assertEquals(0, app.exchanges.size)

        app.recovery.value = CredentialStoreRecoveryState.Ready
        app.showScreen()
        app.accept(CALLBACK)
        app.recovery.value = CredentialStoreRecoveryState.Loading
        assertEquals(listOf(CALLBACK), app.running.map { it.callback })
        assertEquals(1, app.exchanges.size)

        app.exchanges.single().answer.complete(Result.failure(IllegalStateException("refused")))
        assertEquals(null, app.shell.state.value.pendingSignIn)
        app.collectReports()
        assertEquals(listOf("refused"), app.reports)
        app.scope.cancel()
    }

    @Test
    fun `whatever order sign-ins, answers, recovery changes and process death come in, one exchange runs for the latest and none is lost (ADR 0194)`() {
        repeat(500) { seed ->
            val random = Random(seed)
            val saved = SavedStateHandle()
            val recovery = MutableStateFlow<CredentialStoreRecoveryState>(CredentialStoreRecoveryState.Loading)
            var app = Process(saved, recovery)
            var latest: String? = null
            app.collectReports()
            repeat(random.nextInt(1, 30)) { step ->
                val trace = "seed $seed step $step"
                when (random.nextInt(6)) {
                    0 -> "$CALLBACK&attempt=${random.nextInt(3)}".let {
                        app.accept(it)
                        latest = it
                    }
                    1 -> app.running.singleOrNull()?.let { exchange ->
                        val failure = trace.takeIf { random.nextBoolean() }
                        val before = app.reports.size
                        exchange.answer.complete(failure?.let { Result.failure(IllegalStateException(it)) } ?: Result.success(Unit))
                        latest = null
                        assertEquals(trace, listOf(failure), app.reports.drop(before))
                    }
                    2 -> recovery.value = CredentialStoreRecoveryState.Ready
                    3 -> recovery.value = CredentialStoreRecoveryState.Loading
                    4 -> app.showScreen()
                    else -> {
                        app.scope.cancel()
                        app = Process(saved, recovery).apply { collectReports() }
                    }
                }
                assertEquals(trace, latest, app.shell.state.value.pendingSignIn)
                assertEquals(trace, true, app.running.size <= 1)
                app.running.singleOrNull()?.let { assertEquals(trace, latest, it.callback) }
            }
            app.showScreen()
            recovery.value = CredentialStoreRecoveryState.Ready
            assertEquals("seed $seed", listOfNotNull(latest), app.running.map { it.callback })
            app.scope.cancel()
        }
    }

    private companion object {
        const val CALLBACK = "theoriacodex://pixiv-auth/callback?code=1"
    }
}
