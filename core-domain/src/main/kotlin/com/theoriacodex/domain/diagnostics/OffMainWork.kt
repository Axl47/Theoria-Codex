package com.theoriacodex.domain.diagnostics

import java.util.concurrent.atomic.AtomicReference

enum class OffMainLabel(private val text: String) {
    SOURCE_PARSE("source-parse"),
    SELF_TEST("self-test"),
    ;

    override fun toString(): String = text
}

fun interface OffMainChecker {
    fun check(label: OffMainLabel)
}

object OffMainWork {
    private val checker = AtomicReference<OffMainChecker?>()

    fun install(checker: OffMainChecker?): OffMainChecker? = this.checker.getAndSet(checker)

    fun note(label: OffMainLabel) {
        checker.get()?.check(label)
    }
}
