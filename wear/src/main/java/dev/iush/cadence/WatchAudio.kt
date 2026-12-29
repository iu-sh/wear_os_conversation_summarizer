package dev.iush.cadence

import java.io.File
import java.io.InputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/** A crash can change mtime, so preserve the start time in the unpublished name too. */
internal data class WatchAudio(val directory: File, val id: String, val started: Long) {
    val part = File(directory, "$id.$started.part")

    fun publish() {
        val target = File(directory, "$id.aac")
        check(!target.exists() && part.length() > 7)
        check(part.setLastModified(started))
        Files.move(part.toPath(), target.toPath(), ATOMIC_MOVE)
    }

    // Invoked only after the wearer chooses to keep this interruption. Never
    // expose half of the final ADTS frame or append to a previous recording.
    fun recover(): Boolean {
        val bytes = part.inputStream().buffered().use { completeAdtsBytes(it, strict = true) }
        if (bytes <= 0L) return false
        val target = File(directory, "$id.aac")
        val copy = File(directory, "$id.recovering")
        check(!target.exists())
        try {
            FileOutputStream(copy).use { output ->
                part.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var remaining = bytes
                    while (remaining > 0L) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        check(n > 0)
                        output.write(buf, 0, n)
                        remaining -= n
                    }
                }
                output.fd.sync()
            }
            check(copy.setLastModified(started))
            Files.move(copy.toPath(), target.toPath(), ATOMIC_MOVE)
            part.delete()
            return true
        } finally { copy.delete() }
    }

    companion object {
        fun interrupted(directory: File): List<WatchAudio> {
            if (!directory.exists()) return emptyList()
            return checkNotNull(directory.listFiles()).mapNotNull { file ->
                if (file.extension != "part") return@mapNotNull null
                val id = file.name.substringBefore('.')
                if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return@mapNotNull null
                val started = file.nameWithoutExtension.substringAfter('.').toLongOrNull() ?: return@mapNotNull null
                WatchAudio(directory, id, started).takeIf { it.part == file && started > 0 }
            }.sortedByDescending { it.started }
        }
    }
}

/** Read through the payload too: skipping past EOF can succeed on a regular file. */
internal fun completeAdtsBytes(input: InputStream, strict: Boolean = false): Long {
    var complete = 0L
    val frame = ByteArray(8191)
    fun read(count: Int): Boolean {
        var offset = 0
        while (offset < count) {
            val n = input.read(frame, offset, count - offset)
            if (n <= 0) return false
            offset += n
        }
        return true
    }
    fun byte(i: Int) = frame[i].toInt() and 0xff
    while (read(7)) {
        // ADTS sync, layer 0, AAC LC profile, 16 kHz (index 8), channel config 1.
        if (byte(0) != 0xff || byte(1) and 0xf6 != 0xf0 || byte(2) and 0xfd != 0x60 ||
            byte(3) shr 6 != 1) return if (strict) -1L else complete
        val length = ((byte(3) and 3) shl 11) or (byte(4) shl 3) or (byte(5) shr 5)
        val header = if (byte(1) and 1 == 1) 7 else 9
        if (length <= header) return if (strict) -1L else complete
        if (!read(length - 7)) break
        complete += length
    }
    return complete
}
