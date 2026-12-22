package com.personal.allmodelsvoice.voice

/**
 * Buffers streamed LLM tokens and emits natural, markdown-cleaned spoken chunks
 * at sentence or long-clause boundaries so Android TextToSpeech can start speaking
 * as soon as the first sentence finishes streaming.
 */
class SentenceChunker(
    private val minSentenceChars: Int = 18,
    private val clauseSplitThreshold: Int = 140
) {
    private val buffer = StringBuilder()

    fun append(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buffer.append(delta)
        val emitted = mutableListOf<String>()

        while (true) {
            val splitIndex = findSplitIndex(buffer) ?: break
            val rawChunk = buffer.substring(0, splitIndex)
            buffer.delete(0, splitIndex)
            val cleaned = cleanForSpeech(rawChunk)
            if (cleaned.isNotEmpty()) {
                emitted.add(cleaned)
            }
        }
        return emitted
    }

    fun flush(): String? {
        if (buffer.isEmpty()) return null
        val remaining = buffer.toString()
        buffer.clear()
        return cleanForSpeech(remaining).takeIf { it.isNotEmpty() }
    }

    fun reset() {
        buffer.clear()
    }

    private fun findSplitIndex(text: CharSequence): Int? {
        val len = text.length
        if (len < minSentenceChars) return null

        // 1. Prefer newline boundaries once we have enough text.
        for (i in 0 until len) {
            if (text[i] == '\n' && i >= minSentenceChars) {
                return i + 1
            }
        }

        // 2. Prefer sentence terminators followed by whitespace (avoids splitting decimals like 3.14).
        for (i in 0 until len - 1) {
            val c = text[i]
            val next = text[i + 1]
            if (c in CJK_ENDERS && i + 1 >= minSentenceChars / 2) {
                return i + 1
            }
            if ((c == '.' || c == '!' || c == '?') && next.isWhitespace() && i + 1 >= minSentenceChars) {
                if (c == '.' && isLikelyAbbreviation(text, i)) continue
                return i + 2
            }
        }

        // 3. Fallback for long run-on sentences: split on a clause delimiter.
        if (len >= clauseSplitThreshold) {
            for (i in (len - 2) downTo (clauseSplitThreshold / 2)) {
                val c = text[i]
                val next = text[i + 1]
                if ((c == ',' || c == ';' || c == ':' || c == '—') && next.isWhitespace()) {
                    return i + 2
                }
            }
            // Hard fallback on whitespace if no punctuation exists.
            for (i in (len - 1) downTo (clauseSplitThreshold / 2)) {
                if (text[i].isWhitespace()) {
                    return i + 1
                }
            }
        }

        return null
    }

    private fun isLikelyAbbreviation(text: CharSequence, dotIndex: Int): Boolean {
        val start = (dotIndex - 5).coerceAtLeast(0)
        val snippet = text.substring(start, dotIndex + 1).lowercase()
        return COMMON_ABBREVIATIONS.any { snippet.endsWith(it) }
    }

    companion object {
        private val CJK_ENDERS = setOf('。', '！', '？')
        private val COMMON_ABBREVIATIONS = listOf(
            "mr.", "mrs.", "ms.", "dr.", "prof.", "st.", "vs.", "etc.", "e.g.", "i.e."
        )

        private val CODE_BLOCK_REGEX = Regex("```[\\s\\S]*?```")
        private val LINK_REGEX = Regex("\\[([^\\]]+)]\\([^)]+\\)")
        private val HEADING_REGEX = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
        private val BULLET_REGEX = Regex("(?m)^\\s*[-*+]\\s+")
        private val MARKDOWN_SYMBOLS_REGEX = Regex("[*_~`]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        fun cleanForSpeech(raw: String): String {
            return raw
                .replace(CODE_BLOCK_REGEX, " code block omitted. ")
                .replace(LINK_REGEX, "$1")
                .replace(HEADING_REGEX, "")
                .replace(BULLET_REGEX, "")
                .replace(MARKDOWN_SYMBOLS_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }
    }
}
