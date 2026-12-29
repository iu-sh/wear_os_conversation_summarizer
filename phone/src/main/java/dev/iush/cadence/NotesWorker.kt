package dev.iush.cadence

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class NotesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object { private val queue = Mutex() }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val id = requireNotNull(inputData.getString("id"))
        val mode = Mode.valueOf(requireNotNull(inputData.getString("mode")))
        val automatic = inputData.getBoolean("auto", false)
        val dir = Store.folder(c, id)
        val audio = File(dir, "audio.aac")
        val source = if (mode == Mode.GEMINI) "Gemini" else "Gemma"
        fun checkActive() {
            ensureActive()
            if (automatic && (Settings.mode(c) != mode ||
                (mode == Mode.GEMINI && !Settings.allowAutomaticCloud(c, inputData.getLong("started", 0))))) throw ProcessingError("Automatic processing turned off.")
            if (!audio.exists()) throw CancellationException("Deleted")
        }
        try {
            checkActive()
            if (automatic && Store.skipAutomatic(dir, mode)) return@withContext Result.success()
            Store.status(dir, "Queued · $source", true)
            queue.withLock {
                checkActive()
                setForeground(notification(mode))
                Store.begin(dir, source)
                var transcript = ""
                val update: (String) -> Unit = { message -> checkActive(); Store.status(dir, message, true) }
                val save: (String) -> Unit = { text ->
                    checkActive()
                    transcript = text
                    Store.transcribed(dir, text, source)
                }
                val analysis = when (mode) {
                    Mode.GEMINI -> Gemini.analyze(audio, Settings.key(c), update, save, ::checkActive)
                    Mode.GEMMA -> Gemma.analyze(audio, Settings.model(c), update, save)
                    Mode.MANUAL -> throw ProcessingError("Select a processing method.")
                }
                checkActive()
                Store.complete(dir, transcript, source, analysis)
            }
            Result.success()
        } catch (e: CancellationException) {
            // WorkManager may reschedule. begin() prevents replay of an in-flight paid request.
            throw e
        } catch (e: Exception) {
            ensureActive()
            val message = when (e) {
                is ProcessingError -> e.message ?: "Unable to process."
                is IOException -> "Check your connection and free space, then retry."
                else -> "Processing failed. Check audio and settings, then retry with the app open."
            }
            Store.status(dir, message, false)
            Result.failure()
        } catch (_: LinkageError) {
            Store.status(dir, "This device doesn't support the local AI runtime.", false)
            Result.failure()
        }
    }

    private fun notification(mode: Mode): ForegroundInfo {
        val c = applicationContext
        val manager = checkNotNull(c.getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel("notes", "Note processing", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(c, "notes").setSmallIcon(R.drawable.ic_cadence)
            .setContentTitle("Preparing conversation notes").setOngoing(true).setContentIntent(open)
            .setProgress(0, 0, true).build()
        val type = if (Build.VERSION.SDK_INT >= 35 && mode == Mode.GEMMA)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        return ForegroundInfo(8432, notification, type)
    }
}
