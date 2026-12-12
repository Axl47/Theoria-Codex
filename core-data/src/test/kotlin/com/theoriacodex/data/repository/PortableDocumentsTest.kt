package com.theoriacodex.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PortableDocumentsTest {
    private val codec = ProfileBackupCodec()

    @Test fun `nesting up to the depth limit passes and one level deeper is refused`() {
        checkDocumentDepth(nested(64))
        assertEquals(TOO_DEEP, refusal { checkDocumentDepth(nested(65)) })
    }

    @Test fun `brackets and escaped quotes inside strings do not count toward depth`() {
        checkDocumentDepth("""{"text":"${"[{".repeat(100)}\"${"{".repeat(100)}"}""")
    }

    @Test fun `a well-formed backup nested past the limit is refused by the depth check, not the parser`() {
        assertEquals(TOO_DEEP, refusal { codec.decode(nested(65).toByteArray()) })
    }

    private fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)

    private fun refusal(check: () -> Unit): String? = assertThrows(IllegalArgumentException::class.java, check).message

    private companion object {
        const val TOO_DEEP = "Document nesting is too deep"
    }
}
