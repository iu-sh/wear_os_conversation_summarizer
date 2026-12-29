package dev.iush.cadence

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.SystemClock
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface Capture {
    data class Idle(val message: Int = 0, val saved: Boolean = false) : Capture
    data object Starting : Capture
    data class Active(val base: Long) : Capture
    data object Saving : Capture
}

internal val Context.outbox: File get() = File(filesDir, "outbox")

internal fun Context.syncSaved(limit: Boolean = false): Capture.Idle = try {
    WatchSync.enqueue(this)
    Capture.Idle(if (limit) R.string.limit_saved else R.string.saved, saved = true)
} catch (_: Exception) {
    Capture.Idle(R.string.saved_retry)
}

class RecordingService : Service() {
    private enum class End { USER, LIMIT, INTERRUPTED }

    companion object {
        private const val START = "dev.iush.cadence.start"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION = 1
        private const val MAX_MS = 90 * 60 * 1000
        private val current = MutableStateFlow<Capture>(Capture.Idle())
        internal val state = current.asStateFlow()
        private var stopSignal: CompletableDeferred<End>? = null

        // All transitions are on main. Reserve the session before Android delivers
        // the service intent, including for back-to-back tile and activity taps.
        internal fun start(activity: Activity) {
            if (current.value !is Capture.Idle || !activity.hasWindowFocus()) return
            current.value = Capture.Starting
            try {
                check(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                checkNotNull(activity.startForegroundService(Intent(activity, RecordingService::class.java).setAction(START)))
            } catch (_: Exception) {
                current.value = Capture.Idle(R.string.start_error)
            }
        }

        internal fun stop() { stopSignal?.complete(End.USER) }
    }

    private var sessionId: String? = null
    private val end = CompletableDeferred<End>()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = sessionId
        if (id != null) {
            if (intent?.action == "stop:$id") end.complete(End.USER)
        } else if (intent?.action == START && current.value == Capture.Starting) {
            val newId = UUID.randomUUID().toString()
            sessionId = newId
            stopSignal = end
            // Don't cancel a pending close/rename on destruction. onDestroy signals
            // the same single owner of the recorder as the notification and UI.
            MainScope().launch {
                val result = try {
                    startForeground(NOTIFICATION, notification(newId), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                    record(newId)
                } catch (_: Exception) {
                    Capture.Idle(R.string.start_error)
                }
                stopSignal = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                current.value = result
            }
        } else {
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        end.complete(End.INTERRUPTED)
        super.onDestroy()
    }

    private suspend fun record(id: String): Capture.Idle {
        val recorder = MediaRecorder(this)
        val audio = WatchAudio(outbox, id, System.currentTimeMillis())
        val monitor = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                if (configs.any { it.isClientSilenced }) end.complete(End.INTERRUPTED)
            }
        }
        var started = false
        var reason = End.INTERRUPTED
        var stopped = false
        try {
            withContext(Dispatchers.IO) {
                check(outbox.isDirectory || outbox.mkdirs() || outbox.isDirectory)
                recorder.apply {
                    setOnErrorListener { _, _, _ -> end.complete(End.INTERRUPTED) }
                    setOnInfoListener { _, what, _ ->
                        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) end.complete(End.LIMIT)
                    }
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioChannels(1)
                    setAudioSamplingRate(16_000)
                    setAudioEncodingBitRate(48_000)
                    setMaxDuration(MAX_MS)
                    setOutputFile(audio.part)
                    prepare()
                    registerAudioRecordingCallback(mainExecutor, monitor)
                    if (!end.isCompleted) {
                        start()
                        started = true
                        if (activeRecordingConfiguration?.isClientSilenced == true) end.complete(End.INTERRUPTED)
                    }
                }
            }
            if (started && !end.isCompleted) {
                startForeground(NOTIFICATION, notification(id, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                current.value = Capture.Active(SystemClock.elapsedRealtime())
                reason = withTimeoutOrNull(MAX_MS.toLong()) { end.await() } ?: End.LIMIT
            }
        } catch (_: Exception) {
            reason = End.INTERRUPTED
        } finally {
            current.value = Capture.Saving
            withContext(Dispatchers.IO) {
                runCatching { recorder.unregisterAudioRecordingCallback(monitor) }
                if (started) stopped = runCatching { recorder.stop() }.isSuccess
                runCatching { recorder.release() }
            }
        }
        return withContext(Dispatchers.IO) {
            try {
                when {
                    audio.part.length() <= 7 -> {
                        audio.part.delete()
                        Capture.Idle(if (started) R.string.empty_recording else R.string.start_error)
                    }
                    reason == End.INTERRUPTED -> Capture.Idle(R.string.save_error)
                    stopped -> {
                        audio.publish()
                        syncSaved(reason == End.LIMIT)
                    }
                    // Some encoders already stopped themselves at the duration limit.
                    reason == End.LIMIT && audio.recover() -> syncSaved(limit = true)
                    else -> Capture.Idle(R.string.save_error)
                }
            } catch (_: Exception) {
                Capture.Idle(R.string.save_error)
            }
        }
    }

    private fun notification(id: String, active: Boolean = false): Notification {
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java).setAction("stop:$id"), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_recording)
            .setColor(getColor(R.color.coral))
            .setContentTitle(getString(if (active) R.string.recording else R.string.starting))
            .setContentText(getString(R.string.notification_body))
            .setContentIntent(open)
            .setOngoing(true)
            .setLocalOnly(true)
            .setUsesChronometer(active)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }
}
