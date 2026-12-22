package com.personal.allmodelsvoice.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SentenceChunkerTest {

    @Test
    fun splitsSentencesOnPunctuationFollowedBySpace() {
        val chunker = SentenceChunker()
        val first = chunker.append("Hello there! How can I ")
        assertEquals(emptyList<String>(), first)

        // Once sentence meets minSentenceChars and has trailing space, it emits
        val second = chunker.append("help you today? Let's get started.")
        assertEquals(listOf("Hello there! How can I help you today?"), second)

        val remainder = chunker.flush()
        assertEquals("Let's get started.", remainder)
        assertNull(chunker.flush())
    }

    @Test
    fun avoidsSplittingDecimalsAndAbbreviations() {
        val chunker = SentenceChunker(minSentenceChars = 10)
        val emitted = chunker.append("Dr. Smith measured pi as 3.14 today. Next sentence")
        assertEquals(listOf("Dr. Smith measured pi as 3.14 today."), emitted)
        assertEquals("Next sentence", chunker.flush())
    }

    @Test
    fun cleansMarkdownForNaturalSpeech() {
        val cleaned = SentenceChunker.cleanForSpeech(
            "## Summary\n- Use **Fast ZDR** via [AllModels](https://allmodels.io) with `hopper`."
        )
        assertEquals("Summary Use Fast ZDR via AllModels with hopper.", cleaned)
    }

    @Test
    fun splitsLongRunOnSentenceAtClauseBoundary() {
        val chunker = SentenceChunker(minSentenceChars = 15, clauseSplitThreshold = 60)
        val longText = "This is a fairly long spoken explanation without any periods yet, so it should split neatly here and continue"
        val emitted = chunker.append(longText)
        assertEquals(1, emitted.size)
        assertEquals("This is a fairly long spoken explanation without any periods yet,", emitted[0])
        assertEquals("so it should split neatly here and continue", chunker.flush())
    }
}
