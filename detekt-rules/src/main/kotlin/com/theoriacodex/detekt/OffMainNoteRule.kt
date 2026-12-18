package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtWhenExpression

class OffMainNoteRule(config: Config) : Rule(
    config,
    "OffMainWork.note runs first in the non-suspend function that does the work.",
) {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (!expression.notesOffMainWork()) return
        val statement = (expression.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == expression } ?: expression
        if (!statement.opensNonSuspendFunction()) {
            report(Finding(Entity.from(statement), "Call OffMainWork.note first in the non-suspend function that does the work."))
        }
    }

    private fun KtCallExpression.notesOffMainWork(): Boolean {
        if ((calleeExpression as? KtNameReferenceExpression)?.getReferencedName() != NOTE) return false
        val qualified = parent as? KtQualifiedExpression
        if (qualified != null && qualified.selectorExpression == this) {
            return qualified is KtDotQualifiedExpression && qualified.receiverExpression.endsWithOffMainWork()
        }
        return containingKtFile.importDirectives.any { !it.isAllUnder && it.aliasName == null && it.importedFqName?.asString() == IMPORTED_NOTE }
    }

    private fun KtExpression.endsWithOffMainWork(): Boolean = when (this) {
        is KtNameReferenceExpression -> getReferencedName() == OFF_MAIN_WORK
        is KtDotQualifiedExpression -> selectorExpression?.endsWithOffMainWork() == true
        else -> false
    }

    private fun KtExpression.opensNonSuspendFunction(): Boolean {
        val block = parent as? KtBlockExpression ?: return false
        if (block.statements.firstOrNull() != this) return false
        val owner = generateSequence(block.parent) { it.parent }.firstOrNull {
            it is KtNamedFunction || it is KtBlockExpression || it is KtWhenExpression || it is KtClassBody || it is KtParameter || it is KtFile ||
                it is KtFunctionLiteral && !it.runsInPlace()
        }
        return owner is KtNamedFunction && owner.name != null && !owner.hasModifier(KtTokens.SUSPEND_KEYWORD)
    }

    private fun KtFunctionLiteral.runsInPlace(): Boolean {
        val lambda = parent as? KtLambdaExpression ?: return false
        val call = (lambda.parent as? KtLambdaArgument)?.parent as? KtCallExpression ?: return false
        return (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() in IN_PLACE_SCOPE_FUNCTIONS
    }

    private companion object {
        const val NOTE = "note"
        const val OFF_MAIN_WORK = "OffMainWork"
        const val IMPORTED_NOTE = "com.theoriacodex.domain.diagnostics.OffMainWork.note"
        val IN_PLACE_SCOPE_FUNCTIONS = setOf("let", "run", "also", "apply", "takeIf", "takeUnless", "with")
    }
}
