package dev.iush.cadence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

@Composable
internal fun Playback(audio: File) {
    val context = LocalContext.current.applicationContext
    val session = remember(audio) { RecordingPlayer(context) }
    var savedPosition by rememberSaveable(audio.path) { mutableIntStateOf(0) }
    var seek by remember { mutableStateOf<Float?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(session, retry) {
        session.prepare(audio, savedPosition)
        onPauseOrDispose {
            savedPosition = session.position
            seek = null
            session.release()
        }
    }
    LaunchedEffect(session.playing) {
        while (session.playing) {
            delay(250)
            session.tick()
        }
    }
    Surface(color = Panel) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                session.failed -> {
                    Text("Audio unavailable", Modifier.weight(1f))
                    TextButton(onClick = { retry++ }) { Text("Retry") }
                }
                !session.ready -> {
                    CircularProgressIndicator(Modifier.padding(10.dp).size(24.dp), strokeWidth = 2.dp)
                    Text("Opening audio…", color = Muted)
                }
                else -> {
                    FilledIconButton(onClick = session::toggle, modifier = Modifier.size(52.dp)) {
                        if (session.playing) Icon(Icons.Rounded.Pause, "Pause")
                        else Icon(Icons.Rounded.PlayArrow, "Play")
                    }
                    Column(Modifier.weight(1f)) {
                        val position = seek?.toInt() ?: session.position
                        if (session.duration > 0) {
                            Slider(
                                value = position.coerceIn(0, session.duration).toFloat(),
                                valueRange = 0f..session.duration.toFloat(),
                                onValueChange = { seek = it },
                                onValueChangeFinished = { seek?.let { session.seekTo(it.toInt()) }; seek = null },
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Playback position" }
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(elapsed(position), style = MaterialTheme.typography.labelMedium)
                            if (session.duration > 0) Text(elapsed(session.duration), color = Muted,
                                style = MaterialTheme.typography.labelMedium)
                        }
                        if (session.focusDenied) Text("Can't play while another app has audio focus.",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
        }
    }
}

private fun elapsed(ms: Int): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

// All callbacks and player state transitions run on the main thread. No background playback.
private class RecordingPlayer(private val context: Context) {
    private val manager = requireNotNull(context.getSystemService(AudioManager::class.java))
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { if (it < 0 && playing) pause() }.build()
    private val unplug = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && playing) pause()
        }
    }
    private var registered = false
    private var player: MediaPlayer? = null
    var position by mutableIntStateOf(0)
        private set
    var duration by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var focusDenied by mutableStateOf(false)
        private set

    fun prepare(file: File, start: Int) {
        failed = false
        focusDenied = false
        position = start
        try {
            val media = MediaPlayer()
            player = media
            media.setAudioAttributes(attributes)
            media.setOnErrorListener { mp, _, _ ->
                if (mp === player) fail()
                true
            }
            media.setOnPreparedListener { mp ->
                if (mp === player) usePlayer {
                    duration = it.duration
                    ready = true
                    if (start > 0 && start < duration) seekTo(start) else position = 0
                }
            }
            media.setOnCompletionListener { mp ->
                if (mp === player) {
                    playing = false
                    manager.abandonAudioFocusRequest(focus)
                    position = 0
                    if (duration > 0) seekTo(0)
                }
            }
            ContextCompat.registerReceiver(context, unplug, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            media.setDataSource(file.absolutePath)
            media.prepareAsync()
        } catch (_: Exception) { fail() }
    }

    fun toggle() {
        if (playing) pause() else usePlayer {
            focusDenied = manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!focusDenied) {
                it.start()
                playing = true
            }
        }
    }

    private fun pause() = usePlayer {
        it.pause()
        position = it.currentPosition
        playing = false
        manager.abandonAudioFocusRequest(focus)
    }

    fun tick() { if (playing) usePlayer { position = it.currentPosition } }

    fun seekTo(ms: Int) = usePlayer {
        it.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
        position = ms
    }

    private fun usePlayer(block: (MediaPlayer) -> Unit) {
        try { player?.let(block) } catch (_: Exception) { fail() }
    }

    private fun fail() {
        release()
        failed = true
    }

    fun release() {
        val old = player
        player = null
        playing = false
        ready = false
        if (registered) {
            registered = false
            context.unregisterReceiver(unplug)
        }
        manager.abandonAudioFocusRequest(focus)
        old?.release()
    }
}
