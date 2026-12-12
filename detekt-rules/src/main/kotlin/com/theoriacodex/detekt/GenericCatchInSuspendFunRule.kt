package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTryExpression

class GenericCatchInSuspendFunRule(config: Config) : Rule(
    config,
    "A catch-all written directly in a suspend function lets CancellationException through first.",
) {
    override fun visitTryExpression(expression: KtTryExpression) {
        super.visitTryExpression(expression)
        if (!expression.inSuspendFunctionBody()) return
        expression.catchClauses
            .takeWhile { !it.catchesCancellation() }
            .filter { it.resolvedType() in CATCH_ALLS && !it.letsCancellationThrough() }
            .forEach {
                report(
                    Finding(
                        Entity.from(it.catchParameter ?: it),
                        "Catch CancellationException before this, or start the catch with throw or ensureActive().",
                    ),
                )
            }
    }

    private fun KtTryExpression.inSuspendFunctionBody(): Boolean {
        val owner = generateSequence(parent) { it.parent }.firstOrNull { it is KtDeclarationWithBody || it is KtClassOrObject || it is KtFile }
        return owner is KtNamedFunction && owner.hasModifier(KtTokens.SUSPEND_KEYWORD)
    }

    private fun KtCatchClause.letsCancellationThrough(): Boolean {
        val first = (catchBody as? KtBlockExpression)?.statements?.firstOrNull() ?: return false
        val guarded = (first as? KtIfExpression)?.takeIf { checksCancellation(it) }?.then
        return (guarded?.firstStatement() ?: first).throwsOrEnsuresActive()
    }

    private fun KtCatchClause.checksCancellation(statement: KtIfExpression): Boolean {
        val check = statement.condition as? KtIsExpression ?: return false
        val subject = (check.leftHandSide as? KtNameReferenceExpression)?.getReferencedName()
        return !check.isNegated && subject == catchParameter?.name && namesCancellation(check.typeReference?.text)
    }

    private fun KtExpression.firstStatement(): KtExpression? = if (this is KtBlockExpression) statements.firstOrNull() else this

    private fun KtExpression.throwsOrEnsuresActive(): Boolean {
        if (this is KtThrowExpression) return true
        val call = (this as? KtQualifiedExpression)?.selectorExpression ?: this
        return call is KtCallExpression && (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() == ENSURE_ACTIVE
    }

    private companion object {
        const val ENSURE_ACTIVE = "ensureActive"
        val CATCH_ALLS = setOf(
            "kotlin.Throwable",
            "java.lang.Throwable",
            "kotlin.Exception",
            "java.lang.Exception",
            "kotlin.RuntimeException",
            "java.lang.RuntimeException",
        )
    }
}
