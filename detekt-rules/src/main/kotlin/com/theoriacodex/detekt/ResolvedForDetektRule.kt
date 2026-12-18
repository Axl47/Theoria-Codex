package com.theoriacodex.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.psi.KtFile

class ResolvedForDetektRule(config: Config) :
    Rule(config, "Typed Detekt resolves every line, so rules that need types are not blind anywhere."),
    RequiresAnalysisApi {
    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val errors = analyze(file) {
            file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                .filter { it.severity == KaSeverity.ERROR }
                .map { it.psi to it.defaultMessage }
        }
        errors.forEach { (element, message) ->
            report(Finding(Entity.from(element), "Typed Detekt cannot resolve this, so rules that need types skip it: $message"))
        }
    }
}
