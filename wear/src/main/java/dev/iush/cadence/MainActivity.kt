package dev.iush.cadence

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {
    private enum class Page { HOME, CONSENT, PAST, REVIEW, DELETE }
    private val prefs by lazy { getSharedPreferences("capture", MODE_PRIVATE) }
    private val scope = MainScope()
    private var observer: Job? = null
    private var refresh: Job? = null
    private var page = Page.HOME
    private var view: RoundPage? = null
    private var resumedForCapture = false
    private var wantsRecord = false
    private var requesting = false
    private var updating = false
    private var notice = 0
    private var entries = emptyList<WatchEntry>()
    private var partials = emptyList<WatchAudio>()
    private var selected: WatchAudio? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { goBack() }
        }
        if (savedInstanceState == null) acceptLaunch(intent)
        else requesting = savedInstanceState.getBoolean("requesting")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("requesting", requesting)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptLaunch(intent)
        render()
        loadHistory()
        advanceRecording()
    }

    private fun acceptLaunch(incoming: Intent) {
        setIntent(Intent(this, MainActivity::class.java))
        if (busy || requesting) return
        val tap = TileTap.read(this, incoming)
        wantsRecord = tap == TileTap.RECORD
        notice = 0
        page = if (tap == TileTap.PAST) Page.PAST else Page.HOME
    }

    private val busy get() = updating || RecordingService.state.value !is Capture.Idle

    override fun onStart() {
        super.onStart()
        observer = scope.launch {
            RecordingService.state.collect {
                if (it !is Capture.Idle) {
                    notice = 0
                    wantsRecord = false
                    page = Page.HOME
                }
                render()
                loadHistory()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumedForCapture = true
        enqueueSync()
        advanceRecording()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) advanceRecording()
    }

    override fun onPause() {
        resumedForCapture = false
        super.onPause()
    }

    override fun onStop() {
        observer?.cancel()
        refresh?.cancel()
        wantsRecord = false
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() = goBack()

    private fun goBack() {
        wantsRecord = false
        when (page) {
            Page.HOME -> finish()
            Page.DELETE -> navigate(Page.REVIEW)
            Page.REVIEW -> navigate(Page.PAST)
            else -> navigate(Page.HOME)
        }
    }

    private fun navigate(destination: Page, message: Int = 0) {
        page = destination
        notice = message
        render()
        loadHistory()
    }

    private fun requestCapture() {
        wantsRecord = true
        advanceRecording()
    }

    private fun allowed(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // A tile and a tap share this gate. Never launch from a permission callback
    // until the watch UI is both resumed and in focus again.
    private fun advanceRecording() {
        if (!resumedForCapture || !hasWindowFocus() || !wantsRecord || requesting || busy) return
        wantsRecord = false
        if (!prefs.getBoolean("consent", false)) {
            navigate(Page.CONSENT)
            return
        }
        val missing = mutableListOf<String>()
        if (!allowed(Manifest.permission.RECORD_AUDIO)) missing += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && !allowed(Manifest.permission.POST_NOTIFICATIONS) &&
            !prefs.getBoolean("askedNotifications", false)) {
            missing += Manifest.permission.POST_NOTIFICATIONS
            prefs.edit().putBoolean("askedNotifications", true).apply()
        }
        if (missing.isNotEmpty()) {
            requesting = true
            requestPermissions(missing.toTypedArray(), 1)
        } else {
            RecordingService.start(this)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1 || !requesting) return
        requesting = false
        if (allowed(Manifest.permission.RECORD_AUDIO)) requestCapture()
        else navigate(Page.HOME, R.string.mic_required)
    }

    private fun enqueueSync(retry: Boolean = false) {
        try {
            WatchSync.enqueue(applicationContext)
            if (retry) navigate(Page.PAST, R.string.retry_sent)
        } catch (_: Exception) {
            notice = R.string.sync_error
            render()
        }
    }

    private fun loadHistory() {
        refresh?.cancel()
        if (busy || (page != Page.HOME && page != Page.PAST)) return
        val showHistory = page == Page.PAST
        refresh = scope.launch {
            do {
                val snapshot = withContext(Dispatchers.IO) {
                    runCatching {
                        val files = WatchAudio.interrupted(outbox)
                        val history = if (showHistory) WatchSync.history(applicationContext) else emptyList()
                        files to history
                    }.getOrNull()
                }
                if (snapshot == null) {
                    notice = R.string.history_error
                    render()
                    break
                }
                if (partials != snapshot.first || entries != snapshot.second) {
                    partials = snapshot.first
                    entries = snapshot.second
                    render(keepPosition = true)
                }
                if (!showHistory) break
                delay(5_000)
            } while (true)
        }
    }

    private fun updatePartial(audio: WatchAudio, delete: Boolean) {
        if (busy) return
        updating = true
        render()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    when {
                        delete -> {
                            check(audio.part.delete())
                            0
                        }
                        audio.recover() -> applicationContext.syncSaved().message
                        else -> R.string.recovery_failed
                    }
                } catch (_: Exception) {
                    R.string.file_error
                }
            }
            updating = false
            if (result == R.string.file_error || result == R.string.recovery_failed) {
                navigate(Page.REVIEW, result)
            } else {
                partials = partials - audio
                navigate(Page.PAST, result)
            }
        }
    }

    private fun render(keepPosition: Boolean = false) {
        val state = RecordingService.state.value
        val position = if (keepPosition) view?.scrollY ?: 0 else 0
        val compact = page == Page.HOME && notice == 0
        val content = RoundPage(this, compact)
        with(content) {
            when {
                updating || state == Capture.Saving -> label(R.string.saving)
                state == Capture.Starting -> label(R.string.starting)
                state is Capture.Active -> {
                    label(R.string.recording, 16, R.color.coral, bold = true)
                    timer(state.base)
                    button(R.string.stop, primary = true) { RecordingService.stop() }
                    if (getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == false) {
                        label(R.string.notification_off, 13, R.color.muted)
                    }
                }
                state is Capture.Idle -> idlePage(state)
                else -> Unit
            }
        }
        view = content
        setContentView(content)
        content.requestFocus()
        if (position > 0) content.post { content.scrollTo(0, position) }
    }

    private fun RoundPage.idlePage(state: Capture.Idle) {
        if (notice != 0) {
            val ok = notice == R.string.retry_sent || notice == R.string.saved
            label(notice, 14, if (ok) R.color.mint else R.color.coral)
        }
        when (page) {
            Page.HOME -> {
                when {
                    notice != 0 -> Unit
                    state.message != 0 && !state.saved -> label(state.message, 14, R.color.coral)
                    partials.isNotEmpty() -> label(R.string.partial_in_past, 15, R.color.coral, true)
                    state.saved -> label(state.message, 15, R.color.mint, true)
                    else -> mark()
                }
                button(R.string.record, primary = true) { requestCapture() }
                button(R.string.past, narrow = true) { navigate(Page.PAST) }
            }
            Page.CONSENT -> {
                label(R.string.consent_title, 17, bold = true)
                label(R.string.consent_details)
                button(R.string.agree_record, primary = true) {
                    prefs.edit().putBoolean("consent", true).apply()
                    requestCapture()
                }
                button(R.string.cancel) { goBack() }
            }
            Page.PAST -> {
                label(R.string.past, 20, bold = true)
                for (audio in partials) {
                    label(time(audio.started))
                    button(R.string.interrupted) {
                        selected = audio
                        navigate(Page.REVIEW)
                    }
                }
                if (entries.isEmpty() && partials.isEmpty()) label(R.string.no_history, color = R.color.muted)
                if (entries.any { !it.delivered } || notice == R.string.history_error || notice == R.string.sync_error) {
                    button(R.string.retry) { enqueueSync(retry = true) }
                }
                for (entry in entries) {
                    label(time(entry.started), 16, bold = true)
                    if (entry.delivered) label(R.string.delivered, 14, R.color.mint)
                    else label(R.string.pending, 14, R.color.muted)
                }
                button(R.string.back, narrow = true) { goBack() }
            }
            Page.REVIEW, Page.DELETE -> {
                val audio = selected ?: return
                label(time(audio.started), 16, bold = true)
                if (page == Page.DELETE) {
                    label(R.string.discard_question)
                    button(R.string.delete_audio, primary = true) { updatePartial(audio, delete = true) }
                } else {
                    label(R.string.partial_details)
                    button(R.string.recover, primary = true) { updatePartial(audio, delete = false) }
                    button(R.string.discard) { navigate(Page.DELETE) }
                }
                button(R.string.cancel, narrow = true) { goBack() }
            }
        }
    }

    private fun time(started: Long): String {
        val date = Date(started)
        return DateFormat.getMediumDateFormat(this).format(date) + "\n" + DateFormat.getTimeFormat(this).format(date)
    }
}
