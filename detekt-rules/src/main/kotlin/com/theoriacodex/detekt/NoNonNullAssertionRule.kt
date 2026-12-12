package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtPostfixExpression

class NoNonNullAssertionRule(config: Config) : Rule(
    config,
    "Production code handles a null instead of asserting it away with !!.",
) {
    override fun visitPostfixExpression(expression: KtPostfixExpression) {
        super.visitPostfixExpression(expression)
        if (expression.operationToken != KtTokens.EXCLEXCL) return
        report(Finding(Entity.from(expression.operationReference), "Handle the null instead of asserting it with !!."))
    }
}
