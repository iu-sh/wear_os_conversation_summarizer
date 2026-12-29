package dev.iush.cadence

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class NotesTest {
    @Test fun preservesAllSamplesAcrossUnevenInput() {
        val pcm = ByteArray(97_774) { (it % 251).toByte() }
        val result = mutableListOf<ByteArray>()
        val writer = WavWriter(1) { result += it }
        writer.write(pcm.copyOfRange(0, 814))
        writer.write(pcm.copyOfRange(814, pcm.size))
        writer.finish()
        assertEquals(listOf(32044, 32044, 32044, 1818), result.map { it.size })
        for (wav in result) {
            val head = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(wav, 0, 4))
            assertEquals("WAVEfmt ", String(wav, 8, 8))
            assertEquals(wav.size - 8, head.getInt(4))
            assertEquals(16000, head.getInt(24))
            assertEquals(wav.size - 44, head.getInt(40))
        }
        assertArrayEquals(pcm, result.flatMap { it.drop(44) }.toByteArray())
    }
    @Test fun exactBoundaryDoesNotEmitEmptyClip() {
        var count = 0
        WavWriter(1) { count++ }.run { write(ByteArray(32000)); finish() }
        assertEquals(1, count)
    }
    @Test(expected = ProcessingError::class) fun emptyRecording() = WavWriter(1) {}.finish()
    @Test fun fencedJsonAndNonLatinText() {
        val notes = parseAnalysis("""```json
            {"title":"   Team\n校对 ", "summary":"Résumé", "actions":[" Check audio ", ""]}
            ```""")
        assertEquals(Analysis("Team 校对", "Résumé", listOf("Check audio")), notes)
    }
    @Test fun invalidOutputDoesNotLeakRawContent() {
        listOf("secret", """{"title":"secret","summary":"ok","actions":[]}{}""", """{"title":"secret", "summary":"Summary", "actions":[{}]}""",
            """{"title":"secret", "summary":"Summary"}""").forEach {
            val error = assertThrows(ProcessingError::class.java) { parseAnalysis(it) }
            assertFalse(error.message!!.contains("secret"))
        }
    }
    @Test fun atomicPublishReplacesAndCleansTemporaryFile() {
        val dir = Files.createTempDirectory("cadence").toFile()
        try {
            val target = dir.resolve("metadata.json")
            target.writeSynced("before")
            target.writeSynced("after")
            assertEquals("after", target.readText())
            assertEquals(listOf("metadata.json"), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }
}
