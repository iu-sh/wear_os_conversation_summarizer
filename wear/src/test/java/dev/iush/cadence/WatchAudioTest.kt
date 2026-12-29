package dev.iush.cadence

import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WatchAudioTest {
    @get:Rule val temp = TemporaryFolder()

    // LC, 16 kHz, mono; 11-byte ADTS frame with four payload bytes.
    private val frame = byteArrayOf(-1, -15, 0x60, 0x40, 1, 0x7f, -4, 1, 2, 3, 4)

    @Test fun stopsAtFirstIncompleteOrIncompatibleFrame() {
        for (size in 0 until frame.size) {
            assertEquals(11L, completeAdtsBytes((frame + frame.copyOf(size)).inputStream()))
        }
        for (index in 0..4) {
            // Broken sync, profile, channel configuration, or length < header.
            val damaged = frame.clone().also { it[index] = 0 }
            assertEquals(0L, completeAdtsBytes(damaged.inputStream()))
        }
    }

    @Test fun recoveryPublishesOnlyCompleteFramesWithOriginalStart() {
        val dir = temp.newFolder()
        val audio = WatchAudio(dir, UUID.randomUUID().toString(), 1_710_000_000_123L)
        audio.part.writeBytes(frame + frame + frame.copyOf(9))
        dir.resolve("unrelated.part").writeBytes(frame)
        assertEquals(listOf(audio), WatchAudio.interrupted(dir))
        assertTrue(audio.recover())
        assertFalse(audio.part.exists())
        val published = dir.resolve("${audio.id}.aac")
        assertEquals(audio.started, published.lastModified())
        assertArrayEquals(frame + frame, published.readBytes())
        assertTrue(WatchAudio.interrupted(dir).isEmpty())
    }

    @Test fun corruptionDoesNotDestroyFollowingFrames() {
        val audio = WatchAudio(temp.newFolder(), UUID.randomUUID().toString(), 1L)
        val bytes = frame + ByteArray(10) + frame
        audio.part.writeBytes(bytes)
        assertFalse(audio.recover())
        assertArrayEquals(bytes, audio.part.readBytes())
    }

    @Test fun emptyOrTruncatedFirstFrameRemainsPrivate() {
        val audio = WatchAudio(temp.newFolder(), UUID.randomUUID().toString(), 1L)
        audio.part.writeBytes(frame.copyOf(8))
        assertFalse(audio.recover())
        assertTrue(audio.part.exists())
        assertFalse(audio.directory.resolve("${audio.id}.aac").exists())
    }
}
