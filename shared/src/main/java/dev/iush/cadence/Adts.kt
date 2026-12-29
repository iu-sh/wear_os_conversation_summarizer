package dev.iush.cadence

import java.io.InputStream

/** The watch writes AAC-LC mono at 16 kHz. Count samples, not bitrate, file age or transfer time. */
internal data class AdtsScan(val completeBytes: Long, val samples: Long, val corrupt: Boolean) {
    fun durationMs(fileSize: Long): Long? =
        if (!corrupt && completeBytes == fileSize && samples > 0) samples / 16 else null
}

/** Read through the payload too: skipping past EOF can succeed on a regular file. */
internal fun scanAdts(input: InputStream): AdtsScan {
    var samples = 0L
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
            byte(3) shr 6 != 1) return AdtsScan(complete, samples, corrupt = true)
        val length = ((byte(3) and 3) shl 11) or (byte(4) shl 3) or (byte(5) shr 5)
        val header = if (byte(1) and 1 == 1) 7 else 9
        if (length <= header) return AdtsScan(complete, samples, corrupt = true)
        // The payload read reuses the header buffer. Count AAC blocks before overwriting it.
        val blocks = 1 + (byte(6) and 3)
        if (!read(length - 7)) break
        samples += 1024L * blocks
        complete += length
    }
    return AdtsScan(complete, samples, corrupt = false)
}
