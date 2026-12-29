package dev.iush.cadence

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Stream ADTS through the platform decoder. Never buffer an entire meeting as PCM. */
object AudioChunks {
    fun decode(audio: File, seconds: Int, consume: (ByteArray) -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(audio.absolutePath)
            val format = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val chunks = WavWriter(seconds, consume)
                val info = MediaCodec.BufferInfo()
                var inputEnded = false
                var stalled = 0
                while (true) {
                    if (!inputEnded) {
                        val slot = codec.dequeueInputBuffer(10_000)
                        if (slot >= 0) {
                            val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(slot)), 0)
                            if (size < 0) {
                                codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                            stalled = 0
                        }
                    }
                    val slot = codec.dequeueOutputBuffer(info, 10_000)
                    if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val out = codec.outputFormat
                        if (out.getInteger(MediaFormat.KEY_SAMPLE_RATE) != 16000 ||
                            out.getInteger(MediaFormat.KEY_CHANNEL_COUNT) != 1 ||
                            out.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) != AudioFormat.ENCODING_PCM_16BIT
                        ) throw ProcessingError("Unsupported recording format. Expected 16 kHz mono audio.")
                    } else if (slot >= 0) {
                        val data = if (info.size > 0) ByteArray(info.size).also {
                            checkNotNull(codec.getOutputBuffer(slot)).apply { position(info.offset); get(it) }
                        } else null
                        codec.releaseOutputBuffer(slot, false)
                        if (data != null) chunks.write(data)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        stalled = 0
                    } else if (++stalled > 500) throw ProcessingError("Decoding timed out. Try again.")
                }
                chunks.finish()
            } finally { codec.release() }
        } finally { extractor.release() }
    }
}

internal class WavWriter(seconds: Int, private val consume: (ByteArray) -> Unit) {
    private val buffer = ByteArray(44 + 32000 * seconds.also { require(it in 1..300) })
    private var pos = 44
    private var emitted = false
    fun write(data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val size = minOf(data.size - offset, buffer.size - pos)
            data.copyInto(buffer, pos, offset, offset + size)
            offset += size
            pos += size
            if (pos == buffer.size) flush()
        }
    }
    fun finish() {
        if (pos > 44) flush()
        if (!emitted) throw ProcessingError("No audio could be decoded. Play the original to check it.")
    }
    private fun flush() {
        ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(pos - 8); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pos - 44)
        }
        consume(buffer.copyOf(pos))
        emitted = true
        pos = 44
    }
}
