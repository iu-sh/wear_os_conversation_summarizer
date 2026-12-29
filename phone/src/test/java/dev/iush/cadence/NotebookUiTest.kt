package dev.iush.cadence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotebookUiTest {
    @Test fun longTranscriptRetainsAllTextAndPrefersWordBreaks() {
        val text = "Morning review\nIdeas for next week. ".repeat(2000)
        val blocks = transcriptBlocks(text)
        assertEquals(text, blocks.joinToString(""))
        assertTrue(blocks.dropLast(1).all { it.last().isWhitespace() })
        assertTrue(blocks.all { it.length in 1..1200 })
    }

    @Test fun unbrokenTextDoesNotSplitSurrogatePairs() {
        val text = "a".repeat(1199) + "🎙" + "界".repeat(15000)
        val blocks = transcriptBlocks(text)
        assertEquals(text, blocks.joinToString(""))
        assertTrue(blocks.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
        assertTrue(blocks.all { it.length in 1..1200 })
    }
}
