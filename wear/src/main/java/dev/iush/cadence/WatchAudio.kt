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

internal fun completeAdtsBytes(input: InputStream, strict: Boolean = false): Long {
    val scan = scanAdts(input)
    return if (strict && scan.corrupt) -1L else scan.completeBytes
}
