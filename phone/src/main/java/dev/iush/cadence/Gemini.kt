package dev.iush.cadence

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Base64
import java.util.Locale
import java.util.Timer
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.schedule

object Gemini {
    private val active = java.util.concurrent.ConcurrentHashMap<File, HttpsURLConnection>()
    internal fun cancel(audio: File) { active.remove(audio)?.disconnect() }
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
    private const val CHUNK_SECONDS = 4 * 60
    private const val BAD_RESPONSE = "Gemini returned an unreadable response. Please retry."
    private const val TIMEOUT = "Gemini timed out. Check your connection and retry."
    private const val BAD_KEY = "Check your Gemini API key and its permissions in Settings."

    fun analyze(
        audio: File,
        key: String,
        progress: (String) -> Unit,
        transcript: (String) -> Unit,
        checkActive: () -> Unit = {},
    ): Analysis {
        val apiKey = key.trim()
        if (apiKey.isEmpty() || apiKey.any { it !in '!'..'~' }) throw ProcessingError(BAD_KEY)
        return analyzeChunks(progress, transcript, { seconds, consume ->
            safely("Couldn’t process the audio. Check the recording and available storage, then retry.") {
                AudioChunks.decode(audio, seconds, consume)
            }
        }) { body -> post(apiKey, body, audio, checkActive) }
    }

    internal fun analyzeChunks(
        progress: (String) -> Unit,
        transcript: (String) -> Unit,
        decode: (Int, (ByteArray) -> Unit) -> Unit,
        request: (List<ByteArray>) -> JSONObject,
    ): Analysis {
        val parts = mutableListOf<String>()
        var count = 0
        decode(CHUNK_SECONDS) { wav ->
            val start = count++ * CHUNK_SECONDS
            progress("Transcribing part $count…")
            val response = request(audioBody(wav))
            val text = readOutput(response, diarize = true).trim()
            if (text.isNotEmpty()) {
                val time = String.format(Locale.ROOT, "%02d:%02d", start / 60, start % 60)
                parts += "[$time]\n$text"
            }
        }
        if (parts.isEmpty()) throw ProcessingError("No speech detected. Check the recording and try again.")
        val full = if (count == 1) parts.single().substringAfter('\n') else {
            "Speaker numbers restart in each section.\n\n" + parts.joinToString("\n\n")
        }
        transcript(full)
        progress("Writing notes…")
        val output = readOutput(request(listOf(notesBody(full))), diarize = false)
        return parseAnalysis(output)
    }

    // The base64 alphabet needs no JSON escaping. Write three segments rather than building
    // another 10 MB string and then another UTF-8 copy for each four-minute WAV.
    private fun audioBody(wav: ByteArray) = listOf(
        """{"model":"gemini-transcribe-1","store":false,
           "generation_config":{"transcription_config":{"mode":{"type":"verbatim","diarization_mode":"speaker"}}},
           "input":[{"type":"audio","mime_type":"audio/wav","data":"""".toByteArray(),
        Base64.getEncoder().encode(wav),
        "\"}]}".toByteArray(),
    )

    private fun notesBody(text: String): ByteArray {
        val format = JSONObject(
            """{
              "type":"text", "mime_type":"application/json",
              "schema":{
                "type":"object", "required":["title","summary","actions"],
                "properties":{
                  "title":{"type":"string"}, "summary":{"type":"string"},
                  "actions":{"type":"array","description":"All concrete follow-ups, promises, requests and reminders, including those without an owner or deadline. One per entry.","items":{"type":"string"}}
                }
              }
            }""",
        )
        return JSONObject()
            .put("model", "gemini-helium")
            .put("store", false)
            .put("system_instruction", NOTES_PROMPT)
            .put("input", text)
            .put("response_format", format)
            .toString().toByteArray()
    }

    private fun readOutput(response: JSONObject, diarize: Boolean): String = safely(BAD_RESPONSE) {
        if (response.opt("status") != "completed" || !response.isNull("error") ||
            (response.optJSONArray("errors")?.length() ?: 0) > 0
        ) throw ProcessingError("Gemini couldn’t complete the request. Please retry later.")
        val steps = response.getJSONArray("steps")
        val labels = mutableMapOf<String, Int>()
        val pieces = mutableListOf<String>()
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            if (step.opt("type") != "model_output") continue
            val content = step.getJSONArray("content")
            for (j in 0 until content.length()) {
                val part = content.getJSONObject(j)
                if (part.opt("type") != "text") continue
                val text = part.opt("text") as? String ?: throw ProcessingError(BAD_RESPONSE)
                pieces += if (diarize) labelTurns(text, part, labels) else text
            }
        }
        if (pieces.isEmpty()) throw ProcessingError(BAD_RESPONSE)
        // Structured JSON may be split in the middle of a string or token.
        pieces.joinToString(if (diarize) "\n" else "")
    }

    // WordInfo is optional and can be sparse. Insert labels into the original text instead
    // of rebuilding it from words, which would lose punctuation and unannotated speech.
    private fun labelTurns(text: String, part: JSONObject, labels: MutableMap<String, Int>): String {
        val annotations = part.optJSONArray("annotations") ?: return text
        val bytes = text.toByteArray()
        var byteIndex = 0
        var charIndex = 0
        var cursor = 0
        var previous: String? = null
        var insertedAt = 0
        val result = StringBuilder()
        for (i in 0 until annotations.length()) {
            val word = annotations.optJSONObject(i) ?: continue
            if (word.opt("type") != "word_info") continue
            val token = (word.opt("text") as? String).orEmpty().trim()
            // start_index is a UTF-8 byte offset, not a Kotlin String index. Some responses
            // supply only the word text; locate repeated words in order in that case.
            val offset = word.optInt("start_index", -1)
            val validOffset = offset in byteIndex until bytes.size && (bytes[offset].toInt() and 0xc0) != 0x80
            if (validOffset) {
                // Decode only the span since the last annotation, not the whole prefix per word.
                charIndex += String(bytes, byteIndex, offset - byteIndex, Charsets.UTF_8).length
                byteIndex = offset
            }
            val start = when {
                validOffset && charIndex >= cursor && text.startsWith(token, charIndex) -> charIndex
                token.isNotEmpty() -> {
                    var at = text.indexOf(token, cursor)
                    while (at >= 0 && ((token.first().isLetterOrDigit() && text.getOrNull(at - 1)?.isLetterOrDigit() == true) ||
                            (token.last().isLetterOrDigit() && text.getOrNull(at + token.length)?.isLetterOrDigit() == true))) {
                        at = text.indexOf(token, at + 1)
                    }
                    at
                }
                else -> -1
            }
            if (start < 0) continue
            cursor = start + token.length.coerceAtLeast(1)
            val speaker = (word.opt("speaker") as? String)?.takeIf { it.isNotBlank() } ?: continue
            if (speaker == previous) continue
            result.appendRange(text, insertedAt, start)
            while (result.isNotEmpty() && result.last().isWhitespace()) result.setLength(result.length - 1)
            if (result.isNotEmpty()) result.append('\n')
            val number = labels.getOrPut(speaker) { labels.size + 1 }
            result.append("Speaker $number: ")
            previous = speaker
            insertedAt = start
        }
        return result.appendRange(text, insertedAt, text.length).toString()
    }

    private inline fun <T> safely(message: String, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ProcessingError) {
        throw e
    } catch (_: Exception) {
        // JSON exceptions can include the entire body, including an echoed request.
        throw ProcessingError(message)
    }

    private fun post(key: String, body: List<ByteArray>, audio: File, checkActive: () -> Unit): JSONObject = safely(
        "Couldn’t connect to Gemini. Check your connection and retry."
    ) {
        val connection = URL(ENDPOINT).openConnection() as HttpsURLConnection
        // URLConnection has no write timeout. Bound the entire exchange, including a stalled upload.
        val deadline = Timer(true)
        val timeout = deadline.schedule(360_000L) { connection.disconnect() }
        try {
            active[audio] = connection
            checkActive()
            connection.apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 20_000
                readTimeout = 240_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-goog-api-key", key)
                setFixedLengthStreamingMode(body.sumOf { it.size })
            }
            connection.outputStream.use { stream ->
                for (bytes in body) for (offset in bytes.indices step 65536) {
                    checkActive()
                    stream.write(bytes, offset, minOf(65536, bytes.size - offset))
                }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw httpError(status)
            val response = InputStreamReader(connection.inputStream, Charsets.UTF_8.newDecoder()).use { reader ->
                val buffer = CharArray(8192)
                buildString {
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        // Allow for an echoed inline audio input, but never read without a bound.
                        if (length + n > 14 * 1024 * 1024) throw ProcessingError(BAD_RESPONSE)
                        appendRange(buffer, 0, n)
                    }
                }
            }
            safely(BAD_RESPONSE) { JSONObject(response) }
        } catch (_: SocketTimeoutException) {
            throw ProcessingError(TIMEOUT)
        } catch (_: IOException) {
            if (!timeout.cancel()) throw ProcessingError(TIMEOUT)
            throw ProcessingError("Couldn’t reach Gemini. Check your internet connection and retry.")
        } finally {
            active.remove(audio, connection)
            deadline.cancel()
            connection.disconnect()
        }
    }

    private fun httpError(status: Int) = ProcessingError(when (status) {
        400 -> "Gemini rejected the request. Check your API key and model access."
        401, 403 -> BAD_KEY
        404 -> "Gemini model unavailable. Check model access for your API key."
        408, 504 -> TIMEOUT
        413 -> "Gemini couldn’t accept this much data. Try a shorter recording."
        429 -> "Gemini limit reached. Check your quota or retry later."
        in 500..599 -> "Gemini is temporarily unavailable. Retry later."
        else -> "Gemini request failed (HTTP $status). Please retry."
    })
}
