package dev.iush.cadence

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class RecordingPolicyTest {
    @Test fun minuteCutoffIsInclusiveAndRespectsBothProviders() {
        for (mode in listOf(Mode.GEMINI, Mode.GEMMA)) {
            assertEquals(Mode.MANUAL, automaticMode(mode, null))
            assertEquals(Mode.MANUAL, automaticMode(mode, 59_999L))
            assertEquals(mode, automaticMode(mode, 60_000L))
            assertEquals(mode, automaticMode(mode, 60_001L))
        }
        assertEquals(Mode.MANUAL, automaticMode(Mode.MANUAL, 90_000L))
    }

    private fun audio(frames: Int) = ByteArrayOutputStream().apply {
        repeat(frames) { i ->
            // Variable length frames: 11 and 12 bytes for the same 1024 samples.
            val length = 11 + i % 2
            write(byteArrayOf(-1, -15, 0x60, 0x40, 1, ((length shl 5) or 31).toByte(), -4))
            write(ByteArray(length - 7))
        }
    }.toByteArray()

    private fun duration(bytes: ByteArray) = scanAdts(bytes.inputStream()).durationMs(bytes.size.toLong())

    @Test fun countsSamplesNotFileSize() {
        assertEquals(59_968L, duration(audio(937)))
        assertEquals(60_032L, duration(audio(938)))
    }

    @Test fun truncatedOrCorruptFramesNeverTriggerAutomaticProcessing() {
        val bytes = audio(940)
        assertNull(duration(bytes.copyOf(bytes.size - 1)))
        assertNull(duration(bytes + byteArrayOf(-1)))
        assertNull(duration(bytes.apply { this[0] = 0 }))
        assertNull(duration(byteArrayOf()))
    }

    @Test fun oldQueuedCloudJobWithoutMetadataKeepsAudioAndClearsBusyFlag() {
        val dir = java.nio.file.Files.createTempDirectory("queued").toFile()
        try {
            val file = dir.resolve("audio.aac")
            val original = audio(250)
            file.writeBytes(original)
            val meta = dir.resolve("metadata.json")
            meta.writeText("""{"busy":true,"auto":true,"mode":"GEMINI","startedWork":false}""")
            assertTrue(Store.skipAutomatic(dir, Mode.GEMINI))
            val saved = org.json.JSONObject(meta.readText())
            assertEquals(SHORT_AUDIO, saved.getString("status"))
            assertFalse(saved.getBoolean("busy"))
            assertFalse(saved.has("auto"))
            assertArrayEquals(original, file.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun preservesMultipleTasksAndAcceptsNoFollowUps() {
        val data = """{"title":"Wrap up","summary":"Planning","actions":["Send the draft", "Review by Wednesday"]}"""
        assertEquals(listOf("Send the draft", "Review by Wednesday"), parseAnalysis(data).actions)
        assertTrue(parseAnalysis("""{"title":"Intro","summary":"Introductions","actions":[]}""").actions.isEmpty())
    }
}
