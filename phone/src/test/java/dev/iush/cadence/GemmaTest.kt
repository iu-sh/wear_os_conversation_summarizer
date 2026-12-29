package dev.iush.cadence

import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GemmaTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun validateModelFile_rejectsMissingAndInvalidFiles() {
        val missing = File(tempFolder.root, "missing.litertlm")
        try {
            Gemma.validateModelFile(missing, minBytes = 16L)
            fail("Expected ProcessingError for missing model")
        } catch (e: ProcessingError) {
            assertTrue(e.message!!.contains("not installed"))
        }

        val zipFile = tempFolder.newFile("wrong.litertlm")
        zipFile.writeBytes("PK\u0003\u00041234567890123456".toByteArray())
        try {
            Gemma.validateModelFile(zipFile, minBytes = 16L)
            fail("Expected ProcessingError for invalid header")
        } catch (e: ProcessingError) {
            assertTrue(e.message!!.contains("invalid"))
        }

        val tinyFile = tempFolder.newFile("tiny.litertlm")
        tinyFile.writeBytes("LITERTLM".toByteArray())
        try {
            Gemma.validateModelFile(tinyFile, minBytes = 64L)
            fail("Expected ProcessingError for incomplete model")
        } catch (e: ProcessingError) {
            assertTrue(e.message!!.contains("incomplete"))
        }

        val validFile = tempFolder.newFile("valid.litertlm")
        FileOutputStream(validFile).use { out ->
            out.write("LITERTLM".toByteArray())
            out.write(ByteArray(32))
        }
        Gemma.validateModelFile(validFile, minBytes = 16L)
    }

    @Test
    fun cleanTranscriptSegment_filtersSilenceMarkersOnly() {
        assertEquals("", Gemma.cleanTranscriptSegment("   "))
        assertEquals("", Gemma.cleanTranscriptSegment("[silence]"))
        assertEquals("", Gemma.cleanTranscriptSegment(" (Silence) "))
        assertEquals("", Gemma.cleanTranscriptSegment("[no speech]\n[inaudible]"))
        assertEquals(
            "We need to ship by Friday.\nLet's confirm the test plan.",
            Gemma.cleanTranscriptSegment("  We need to ship by Friday. \n [silence] \n Let's confirm the test plan. "),
        )
    }

    @Test
    fun splitForSummary_respectsMaxCharsAndPreservesAllText() {
        val shortText = "Short meeting recap."
        assertEquals(listOf(shortText), Gemma.splitForSummary(shortText, maxChars = 100))

        val paragraphs = (1..10).joinToString("\n\n") { "Paragraph $it has enough words to force multiple segments." }
        val split = Gemma.splitForSummary(paragraphs, maxChars = 140)
        assertTrue(split.size > 1)
        assertTrue(split.all { it.length <= 140 })

        val unbroken = "a".repeat(250)
        val hardSplit = Gemma.splitForSummary(unbroken, maxChars = 100)
        assertEquals(listOf("a".repeat(100), "a".repeat(100), "a".repeat(50)), hardSplit)
    }

    @Test
    fun summarizeTranscript_usesDirectPathForShortTranscript() {
        val prompts = mutableListOf<String>()
        val analysis = Gemma.summarizeTranscript(
            fullTranscript = "We agreed to freeze scope on Tuesday.",
            progress = {},
        ) { _, userPrompt, _ ->
            prompts.add(userPrompt)
            """{"title":"Scope Freeze","summary":"Team agreed to freeze scope on Tuesday.","actions":["Freeze scope on Tuesday"]}"""
        }

        assertEquals(1, prompts.size)
        assertTrue(prompts[0].startsWith(NOTES_PROMPT))
        assertEquals("Scope Freeze", analysis.title)
        assertEquals(listOf("Freeze scope on Tuesday"), analysis.actions)
    }

    @Test
    fun summarizeTranscript_usesHierarchicalMapReduceForLongTranscript() {
        val longTranscript = (1..40).joinToString("\n\n") { idx ->
            "Discussion point $idx: " + "detailed notes about architecture and rollout ".repeat(6)
        }
        assertTrue(longTranscript.length > Gemma.DIRECT_SUMMARY_MAX_CHARS)

        val calls = mutableListOf<String>()
        val progressUpdates = mutableListOf<String>()
        val analysis = Gemma.summarizeTranscript(
            fullTranscript = longTranscript,
            progress = { progressUpdates.add(it) },
        ) { _, userPrompt, _ ->
            calls.add(userPrompt)
            if (userPrompt.startsWith(NOTES_PROMPT)) {
                """```json
                |{"title":"Architecture Rollout","summary":"Consolidated notes across segments.","actions":[]}
                |```""".trimMargin()
            } else {
                "Key rollout points from this part."
            }
        }

        assertTrue(calls.size >= 3)
        assertTrue(calls.last().startsWith(NOTES_PROMPT))
        assertTrue(progressUpdates.any { it.startsWith("Summarizing segment") })
        assertEquals("Architecture Rollout", analysis.title)
        assertEquals(emptyList<String>(), analysis.actions)
    }

    @Test
    fun reductionKeepsTheLastDecision() {
        val closing = "CLOSING-DECISION"
        var reduced = false
        val source = "Some words. ".repeat(2400) + closing
        Gemma.summarizeTranscript(source, {}) { _, prompt, _ ->
            when {
                prompt.startsWith(NOTES_PROMPT) -> {
                    assertTrue(prompt.contains(closing))
                    """{"title":"Review","summary":"Done","actions":[]}"""
                }
                prompt.startsWith("Combine") -> {
                    reduced = true
                    if (prompt.contains(closing)) closing else "Shorter version"
                }
                else -> "Discussion. ".repeat(125) + if (prompt.contains(closing)) closing else ""
            }
        }
        assertTrue(reduced)
    }

    @Test
    fun summarizeTranscript_retriesMalformedJsonOnceAndPropagatesCancellation() {
        var attempts = 0
        val analysis = Gemma.summarizeTranscript(
            fullTranscript = "Quick sync.",
            progress = {},
        ) { _, _, _ ->
            attempts++
            if (attempts == 1) "Not valid JSON"
            else """{"title":"Quick Sync","summary":"Brief status check.","actions":[]}"""
        }
        assertEquals(2, attempts)
        assertEquals("Quick Sync", analysis.title)

        try {
            Gemma.summarizeTranscript(
                fullTranscript = "Quick sync.",
                progress = { throw CancellationException("User cancelled") },
            ) { _, _, _ ->
                fail("Inference should not run after cancellation")
                ""
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
    }
}
