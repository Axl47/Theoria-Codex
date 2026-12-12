package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCatchClause

class CancellationRethrownFirstRule(config: Config) : Rule(
    config,
    "A CancellationException catch only rethrows it; cleanup belongs in finally.",
) {
    override fun visitCatchSection(catchClause: KtCatchClause) {
        super.visitCatchSection(catchClause)
        if (!catchClause.catchesCancellation() || catchClause.onlyRethrows()) return
        report(Finding(Entity.from(catchClause.catchParameter ?: catchClause), "Rethrow CancellationException at once and clean up in finally."))
    }
}
