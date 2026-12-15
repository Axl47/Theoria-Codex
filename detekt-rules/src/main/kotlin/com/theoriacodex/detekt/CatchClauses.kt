package com.theoriacodex.detekt

import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtThrowExpression

private val STANDARD_PACKAGES = setOf(
    "kotlin",
    "kotlinx.coroutines",
    "java.lang",
    "java.util.concurrent",
    "kotlin.coroutines.cancellation",
)

private val CANCELLATION_EXCEPTIONS = setOf(
    "kotlin.CancellationException",
    "kotlinx.coroutines.CancellationException",
    "java.util.concurrent.CancellationException",
    "kotlin.coroutines.cancellation.CancellationException",
)

internal fun KtElement.resolveType(written: String?): String? {
    if (written == null || '.' in written) return written
    val imports = containingKtFile.importDirectives
    val import = imports.firstOrNull { (it.aliasName ?: it.importedFqName?.shortName()?.asString()) == written }
    if (import != null) return import.importedFqName?.asString()
    val shadowed = imports.any { it.isAllUnder && it.importedFqName?.asString() !in STANDARD_PACKAGES }
    return if (shadowed) null else "kotlin.$written"
}

internal fun KtElement.namesCancellation(written: String?): Boolean = resolveType(written) in CANCELLATION_EXCEPTIONS

internal fun KtCatchClause.resolvedType(): String? = resolveType(catchParameter?.typeReference?.text)

internal fun KtCatchClause.catchesCancellation(): Boolean = namesCancellation(catchParameter?.typeReference?.text)

internal fun KtCatchClause.onlyRethrows(): Boolean {
    val thrown = (catchBody as? KtBlockExpression)?.statements?.singleOrNull() as? KtThrowExpression
    var thrownExpression = thrown?.thrownExpression
    while (thrownExpression is KtParenthesizedExpression) thrownExpression = thrownExpression.expression
    val name = (thrownExpression as? KtNameReferenceExpression)?.getReferencedName()
    return name != null && name == catchParameter?.name
}
