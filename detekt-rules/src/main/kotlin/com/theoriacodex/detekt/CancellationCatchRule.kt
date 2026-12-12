package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtTryExpression

class CancellationCatchRule(config: Config) : Rule(
    config,
    "A catch that only rethrows CancellationException before a catch-all should use a runCatching helper.",
) {
    override fun visitTryExpression(expression: KtTryExpression) {
        super.visitTryExpression(expression)
        if (expression.finallyBlock != null) return
        val (cancellation, catchAll) = expression.catchClauses.takeIf { it.size == 2 } ?: return
        if (!cancellation.catchesCancellation() || !cancellation.onlyRethrows()) return
        val helper = when (catchAll.resolvedType()) {
            "kotlin.Throwable", "java.lang.Throwable" -> "runCatchingPreservingCancellation"
            "kotlin.Exception", "java.lang.Exception" -> "runCatchingExceptionsPreservingCancellation"
            else -> return
        }
        report(Finding(Entity.from(expression.tryKeyword ?: expression), "Use $helper instead of rethrowing CancellationException by hand."))
    }
}
