package dev.iush.cadence

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class WireTest {
    @get:Rule val files = TemporaryFolder()
    private val id = "e968ca54-6bf7-48bf-8aa1-8fa72a27b622"
    private val other = "6dafbebd-eda5-45f0-87aa-dd5965f08a06"
    private val stamp = Wire.Stamp(id, 1234, 3,
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

    @Test fun ackBindsRecordingAndBytes() {
        val audio = files.newFile().apply { writeText("abc") }
        assertEquals(stamp, Wire.stamp(id, 1234, audio))
        assertNotEquals(stamp, stamp.copy(id = other))
        assertNotEquals(stamp, stamp.copy(started = 1235))
        assertNotEquals(stamp, stamp.copy(size = 4))
        audio.writeText("abd")
        assertNotEquals(stamp, Wire.stamp(id, 1234, audio))
    }

    @Test fun rejectsUnsafeMetadata() {
        for (bad in listOf("../$id", id.uppercase(), "$id/", "1-2-3-4-5")) {
            assertThrows(IllegalArgumentException::class.java) { stamp.copy(id = bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { stamp.copy(started = 0) }
        assertThrows(IllegalArgumentException::class.java) { stamp.copy(size = 0) }
        assertThrows(IllegalArgumentException::class.java) { stamp.copy(size = Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { stamp.copy(digest = "z".repeat(64)) }
    }

    @Test fun rejectsShortLongAndCorruptStreams() {
        for (bad in listOf("ab", "abcd", "abd")) {
            assertThrows(IllegalStateException::class.java) {
                stamp.copyVerified(bad.byteInputStream(), ByteArrayOutputStream())
            }
        }
        val payload = ByteArray(150_001) { it.toByte() }
        val file = files.newFile().apply { writeBytes(payload) }
        val out = ByteArrayOutputStream()
        Wire.stamp(id, 1234, file).copyVerified(payload.inputStream(), out)
        assertArrayEquals(payload, out.toByteArray())
    }

    @Test fun historyExcludesPartialFilesAndSurvivesInterruptedCleanup() {
        val dir = files.newFolder("outbox")
        File(dir, "$id.aac").writeText("abc")
        File(dir, "$other.aac").apply { writeText("xyz"); setLastModified(200000) }
        File(dir, "unfinished.aac").writeText("x")
        File(dir, "12345678-1234-1234-1234-123456789abc.300000.part").writeText("x")
        val receipt = files.newFolder("delivered")
        File(receipt, "$id.100000").createNewFile()
        val expected = listOf(WatchEntry(other, 200000, false), WatchEntry(id, 100000, true))
        assertEquals(expected, WatchSync.history(files.root))
        File(dir, "$id.aac").delete()
        assertEquals(expected, WatchSync.history(files.root))
    }
}
