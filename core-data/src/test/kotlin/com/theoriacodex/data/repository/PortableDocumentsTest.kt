package com.theoriacodex.data.repository

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun `keys and values count toward the value budget, separators inside strings do not (ADR 0147)`() {
        checkDocumentDepth("""{"a":[1,2],"b":"x,y:z[{"}""", maximumValues = 6)
        assertEquals(TOO_MANY_VALUES, refusal { checkDocumentDepth("""{"a":[1,2,3],"b":"x"}""", maximumValues = 6) })
    }

    @Test fun `a dense backup within the byte cap is refused by the value budget before parsing (ADR 0147)`() {
        val dense = "[" + "0,".repeat(MAX_DOCUMENT_VALUES) + "0]"
        assertEquals(TOO_MANY_VALUES, refusal { codec.decode(dense.toByteArray()) })
    }

    @Test fun `a backup as dense as any golden fixture reaches the byte cap before the value budget (ADR 0147)`() {
        goldenBackups().forEach { file ->
            val bytes = file.readBytes()
            val budgetShare = (MAX_DOCUMENT_VALUES.toLong() * bytes.size / PROFILE_BACKUP_MAX_BYTES).toInt()
            val refused = runCatching { checkDocumentDepth(bytes.decodeToString(), maximumValues = budgetShare) }
            assertNull(file.name, refused.exceptionOrNull())
        }
    }

    private fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)

    private fun refusal(check: () -> Unit): String? = assertThrows(IllegalArgumentException::class.java, check).message

    private fun goldenBackups(): List<File> = resource("/golden/backup").listFiles().orEmpty().toList() +
        resource("/golden/source-identity/backup-multi-source.json")

    private fun resource(path: String) = File(checkNotNull(javaClass.getResource(path)) { "Missing $path" }.toURI())

    private companion object {
        const val TOO_DEEP = "Document nesting is too deep"
        const val TOO_MANY_VALUES = "Document holds too many values"
    }
}
