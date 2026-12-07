package com.theoriacodex.app.vision

import java.io.Reader
import java.text.Normalizer

class ClipTokenizer(merges: Reader) {
    private val byteSymbols: Array<String> = byteSymbols()
    private val ranks = HashMap<Pair<String, String>, Int>()
    private val encoder = HashMap<String, Int>()
    private val cache = HashMap<String, List<String>>()

    init {
        val pairs = merges.buffered().lineSequence().filter(String::isNotBlank).map { line ->
            val (first, second) = line.split(' ', limit = 2)
            first to second
        }.toList()
        val bytes = byteSymbols.sortedBy { it.single().code }
        val vocabulary = bytes + bytes.map { "$it$WORD_END" } + pairs.map { it.first + it.second } +
            listOf(START_TEXT, END_TEXT)
        vocabulary.forEachIndexed { index, symbol -> encoder[symbol] = index }
        pairs.forEachIndexed { index, pair -> ranks[pair] = index }
        check(encoder[START_TEXT] == START && encoder[END_TEXT] == END) { "merges list has ${pairs.size} entries" }
    }

    fun encode(text: String): IntArray {
        val ids = ArrayList<Int>(CONTEXT)
        ids += START
        for (match in TOKEN.findAll(clean(text))) {
            val bytes = match.value.toByteArray(Charsets.UTF_8).joinToString("") { byteSymbols[it.toInt() and BYTE_MASK] }
            bpe(bytes).mapTo(ids) { checkNotNull(encoder[it]) { "no id for $it" } }
            if (ids.size >= CONTEXT) break
        }
        ids += END
        val out = IntArray(CONTEXT)
        for (i in 0 until minOf(ids.size, CONTEXT)) out[i] = ids[i]
        if (ids.size > CONTEXT) out[CONTEXT - 1] = END
        return out
    }

    private fun bpe(token: String): List<String> = synchronized(cache) {
        cache.getOrPut(token) {
            var word = token.dropLast(1).map(Char::toString) + "${token.last()}$WORD_END"
            while (word.size > 1) {
                val best = word.zipWithNext().minByOrNull { ranks[it] ?: Int.MAX_VALUE }?.takeIf { it in ranks } ?: break
                val merged = ArrayList<String>(word.size)
                var i = 0
                while (i < word.size) {
                    if (i < word.size - 1 && word[i] == best.first && word[i + 1] == best.second) {
                        merged += best.first + best.second
                        i += 2
                    } else {
                        merged += word[i++]
                    }
                }
                word = merged
            }
            word
        }
    }

    companion object {
        const val CONTEXT = 77
        const val START = 49406
        const val END = 49407
        private const val START_TEXT = "<|startoftext|>"
        private const val END_TEXT = "<|endoftext|>"
        private const val WORD_END = "</w>"
        private const val BYTE_MASK = 0xFF
        private const val SPACE = """\s\p{Z}\u001c-\u001f\u0085"""
        private val TOKEN = Regex("""<\|startoftext\|>|<\|endoftext\|>|'s|'t|'re|'ve|'m|'ll|'d|[\p{L}]+|[\p{N}]|[^$SPACE\p{L}\p{N}]+""")
        private val SPACES = Regex("""[$SPACE]+""")
        private val ENTITY = Regex("""&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z]+);""")
        private val NAMED: Map<String, String> = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'") +
            LATIN1_NAMES.split(' ').mapIndexed { index, name -> name to (LATIN1_START + index).toChar().toString() }
        private val SINGLE_QUOTES = Regex("[\u2018\u2019\u201A\u201B]")
        private val DOUBLE_QUOTES = Regex("[\u201C\u201D\u201E\u201F]")
        private val FULL_WIDTH = Regex("[\uFF01-\uFF5E\u3000]")

        internal fun clean(text: String): String = SPACES.replace(unescape(unescape(fold(text))).trim(), " ").trim().lowercase()

        private fun fold(text: String): String {
            val composed = Normalizer.normalize(text, Normalizer.Form.NFC)
            val narrow = FULL_WIDTH.replace(composed) { Normalizer.normalize(it.value, Normalizer.Form.NFKC) }
            return DOUBLE_QUOTES.replace(SINGLE_QUOTES.replace(narrow, "'"), "\"")
        }

        private fun unescape(text: String): String = ENTITY.replace(text) { match ->
            val body = match.groupValues[1]
            when {
                body.startsWith("#x") || body.startsWith("#X") -> body.drop(2).toIntOrNull(HEX)?.let(::codePoint)
                body.startsWith("#") -> body.drop(1).toIntOrNull()?.let(::codePoint)
                else -> NAMED[body]
            } ?: match.value
        }

        private fun codePoint(value: Int): String? = if (Character.isValidCodePoint(value)) String(Character.toChars(value)) else null

        private const val HEX = 16
        private const val LATIN1_START = 0xA0
        private const val LATIN1_NAMES =
            "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg " +
            "plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 " +
            "iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml " +
            "Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave " +
            "Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil " +
            "egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde " +
            "ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"

        private fun byteSymbols(): Array<String> {
            val printable = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toSet()
            var extra = 0
            return Array(BYTE_MASK + 1) { byte ->
                if (byte in printable) byte.toChar().toString() else (BYTE_MASK + 1 + extra++).toChar().toString()
            }
        }
    }
}
