package dev.iush.cadence

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class Note(
    val id: String, val started: Long, val title: String, val status: String,
    val transcript: String, val summary: String, val actions: List<String>,
    val audio: File, val busy: Boolean, val source: String, val durationMs: Long? = null
)

internal fun File.writeSynced(value: String) {
    val temp = File(parentFile, ".$name.tmp")
    FileOutputStream(temp).use { stream ->
        stream.write(value.toByteArray())
        stream.fd.sync()
    }
    check(temp.renameTo(this)) { "Couldn't save changes. Check free space." }
}

private fun File.syncDirectory() {
    check(isDirectory)
    val fd = Os.open(absolutePath, OsConstants.O_RDONLY, 0)
    try { Os.fsync(fd) } finally { Os.close(fd) }
}

internal const val MIN_AUTO_MS = 60_000L
internal const val SHORT_AUDIO = "Audio only · Under 60 seconds"
internal const val UNKNOWN_AUDIO = "Audio only · Duration unavailable"

internal fun automaticMode(mode: Mode, durationMs: Long?): Mode =
    if (durationMs != null && durationMs >= MIN_AUTO_MS) mode else Mode.MANUAL

internal fun durationOf(audio: File): Long? = try {
    audio.inputStream().buffered().use { scanAdts(it).durationMs(audio.length()) }
} catch (_: java.io.IOException) { null }

internal fun audioOnlyStatus(duration: Long?): String = when {
    duration == null -> UNKNOWN_AUDIO
    duration < MIN_AUTO_MS -> SHORT_AUDIO
    else -> "Saved on phone"
}

object Store {
    private val revision = MutableStateFlow(0L)
    val changes: StateFlow<Long> = revision
    private fun changed() = revision.update { it + 1 }
    private fun root(c: Context) = File(c.filesDir, "conversations")
    fun folder(context: Context, id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(root(context), id)
    }
    private fun metadata(dir: File) = File(dir, "metadata.json")
    private fun read(dir: File) = JSONObject(metadata(dir).readText())
    private fun save(dir: File, meta: JSONObject) {
        metadata(dir).writeSynced(meta.toString(2))
        changed()
    }
    internal fun texts(dir: File): File {
        val version = read(dir).optString("version")
        return if (Wire.validId(version)) File(dir, version) else dir
    }
    private fun note(dir: File, full: Boolean): Note? {
        if (!metadata(dir).isFile) return null
        val m = read(dir)
        val content = if (full) texts(dir) else dir
        fun body(name: String) = if (full) File(content, "$name.txt").takeIf { it.isFile }?.readText().orEmpty() else ""
        return Note(dir.name, m.getLong("started"), m.getString("title"), m.getString("status"),
            body("transcript"), body("summary"), body("actions").lines().filter(String::isNotBlank),
            File(dir, "audio.aac"), m.optBoolean("busy"), m.optString("source"),
            m.optLong("durationMs", -1L).takeIf { it > 0 })
    }
    @Synchronized fun list(context: Context) = root(context).listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith('.') }
        .mapNotNull { runCatching { note(it, false) }.getOrNull() }.sortedByDescending { it.started }
    @Synchronized fun get(context: Context, id: String) = note(folder(context, id), true)

    // A directory is never visible to the library (or acknowledged) half-written.
    @Synchronized fun receive(context: Context, id: String, started: Long, audio: File) {
        val dir = folder(context, id)
        if (File(root(context), ".deleted-$id").exists()) return
        if (metadata(dir).exists()) {
            check(File(dir, "audio.aac").length() == audio.length())
            root(context).syncDirectory()
            restore(context, dir)
            return
        }
        val mode = Settings.mode(context).let {
            if (it == Mode.GEMINI && !Settings.allowAutomaticCloud(context, started)) Mode.MANUAL else it
        }
        val stage = File(root(context), ".receiving-$id")
        stage.deleteRecursively()
        check(stage.mkdirs() && audio.length() > 0)
        try {
            FileOutputStream(File(stage, "audio.aac")).use { out ->
                audio.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
            // A missing or malformed duration must never lose audio or trigger a cloud upload.
            val duration = durationOf(audio)
            val status = audioOnlyStatus(duration)
            val meta = JSONObject().put("id", id).put("started", started).put("title", "Watch recording")
                .put("status", status).put("busy", false).put("source", "")
            if (duration != null) meta.put("durationMs", duration)
            val automatic = automaticMode(mode, duration)
            if (automatic != Mode.MANUAL) pending(meta, automatic, true)
            metadata(stage).writeSynced(meta.toString(2))
            stage.syncDirectory()
            check(stage.renameTo(dir))
            root(context).syncDirectory()
            context.filesDir.syncDirectory()
        } finally { stage.deleteRecursively() }
        changed()
        restore(context, dir)
    }

    private fun pending(meta: JSONObject, mode: Mode, auto: Boolean): JSONObject {
        require(mode != Mode.MANUAL)
        val provider = if (mode == Mode.GEMMA) "Gemma" else "Gemini"
        return meta.put("busy", true).put("status", "Queued · $provider")
            .put("mode", mode.name).put("auto", auto).put("startedWork", false)
    }

    // Reserve the provider before publishing a busy item. No request may silently
    // supersede another method (particularly a local request versus a cloud one).
    @Synchronized fun process(context: Context, id: String, mode: Mode) {
        val dir = folder(context, id)
        val meta = read(dir)
        if (meta.optBoolean("busy")) throw ProcessingError("This recording is already being processed.")
        save(dir, pending(meta, mode, false))
        restore(context, dir)
    }
    @Synchronized fun reconcile(context: Context) {
        root(context).listFiles().orEmpty().filter { Wire.validId(it.name) && metadata(it).isFile }.forEach {
            runCatching { restore(context, it) }
        }
    }
    private fun restore(context: Context, dir: File) {
        val meta = read(dir)
        if (!meta.optBoolean("busy")) return
        val key = "notes-${dir.name}"
        val manager = WorkManager.getInstance(context)
        if (manager.getWorkInfosForUniqueWork(key).get().any { !it.state.isFinished }) return
        if (meta.optBoolean("startedWork")) {
            status(dir, "Processing interrupted. Retry when ready.", false)
            return
        }
        val work = OneTimeWorkRequestBuilder<NotesWorker>().setInputData(workDataOf(
            "id" to dir.name, "started" to meta.getLong("started"), "mode" to meta.getString("mode"), "auto" to meta.getBoolean("auto")
        )).build()
        try {
            manager.enqueueUniqueWork(key, ExistingWorkPolicy.KEEP, work).result.get()
        } catch (_: Exception) {
            status(dir, "Couldn't queue analysis. Please retry.", false)
        }
    }
    // WorkManager can retain an automatic request enqueued by a pre-cutoff version.
    // Re-evaluate it before touching either provider, using the audio for legacy notes.
    @Synchronized internal fun skipAutomatic(dir: File, mode: Mode): Boolean {
        val duration = read(dir).optLong("durationMs", -1L).takeIf { it >= 0L }
            ?: durationOf(File(dir, "audio.aac"))
        if (automaticMode(mode, duration) != Mode.MANUAL) return false
        status(dir, audioOnlyStatus(duration), false)
        return true
    }
    @Synchronized internal fun begin(dir: File, source: String) {
        val m = read(dir)
        if (m.optBoolean("startedWork")) throw ProcessingError("Processing interrupted. Tap to retry.")
        save(dir, m.put("startedWork", true).put("status", "Preparing · $source"))
    }

    @Synchronized internal fun status(dir: File, status: String, busy: Boolean) {
        if (!dir.exists()) return
        val meta = read(dir).put("status", status).put("busy", busy)
        if (!busy) clearJob(meta)
        save(dir, meta)
    }
    private fun clearJob(meta: JSONObject) {
        for (field in listOf("mode", "auto", "startedWork")) meta.remove(field)
    }
    @Synchronized internal fun transcribed(dir: File, text: String, source: String) {
        check(dir.isDirectory)
        // A failed re-run must not replace an earlier successful set of notes.
        if (!File(texts(dir), "summary.txt").exists()) {
            File(dir, "transcript.txt").writeSynced(text)
            save(dir, read(dir).put("source", source))
        }
    }
    @Synchronized internal fun complete(dir: File, text: String, source: String, result: Analysis) {
        check(dir.isDirectory && text.isNotBlank())
        // Publish all three files as one generation. A failed rerun leaves the
        // previous generation readable, never a mixture of two model responses.
        val previous = texts(dir)
        val next = File(dir, UUID.randomUUID().toString())
        check(next.mkdir())
        try {
            File(next, "transcript.txt").writeSynced(text)
            File(next, "summary.txt").writeSynced(result.summary)
            File(next, "actions.txt").writeSynced(result.actions.joinToString("\n") { it.replace('\n', ' ') })
            next.syncDirectory()
            dir.syncDirectory()
            val meta = read(dir).put("title", result.title).put("source", source).put("version", next.name)
                .put("busy", false).put("status", "Ready")
            clearJob(meta)
            save(dir, meta)
        } catch (e: Exception) {
            next.deleteRecursively()
            throw e
        }
        dir.syncDirectory()
        if (previous == dir) File(dir, "transcript.txt").delete() else previous.deleteRecursively()
    }
    @Synchronized fun stop(context: Context, id: String) {
        val dir = folder(context, id)
        Gemini.cancel(File(dir, "audio.aac"))
        WorkManager.getInstance(context).cancelUniqueWork("notes-$id").result.get()
        status(dir, "Processing stopped. Audio saved.", false)
    }
    @Synchronized fun delete(context: Context, id: String) {
        val dir = folder(context, id)
        if (!dir.exists()) return
        stop(context, id)
        // Keep just the random ID to prevent a delayed resend from undoing a deletion.
        File(root(context), ".deleted-$id").writeSynced("")
        check(dir.deleteRecursively()) { "Couldn't delete all files. Try again." }
        changed()
    }
    fun export(context: Context, id: String, destination: Uri) {
        val dir = folder(context, id)
        val content = texts(dir)
        val out = context.contentResolver.openOutputStream(destination, "wt") ?: error("Can't write this destination.")
        ZipOutputStream(out.buffered()).use { zip ->
            for (name in listOf("audio.aac", "metadata.json", "transcript.txt", "summary.txt", "actions.txt")) {
                val file = File(if (name.endsWith(".txt")) content else dir, name)
                if (!file.isFile && name.endsWith(".txt")) continue
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
