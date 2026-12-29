package dev.iush.cadence

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NoteDetail(id: String, revision: Long, model: PhoneUiModel, back: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    var current by remember { mutableStateOf<Note?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var processing by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    val destination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) model.run(UiJob.EXPORT, "Couldn't export. Check free space and try a different destination.", "ZIP exported") {
            Store.export(it, id, uri)
        }
    }
    LaunchedEffect(revision, retry) {
        failed = false
        try {
            val result = withContext(Dispatchers.IO) { Store.get(context, id) }
            if (result == null) back() else current = result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failed = true }
    }
    fun copy(text: String) {
        try {
            val clip = ClipData.newPlainText("Cadence", text)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < 33) model.message("Copied")
        } catch (_: Exception) {
            model.message("Couldn't copy that text. Try exporting the ZIP instead.")
        }
    }
    val note = current
    val enabled = model.running == null
    Column(Modifier.fillMaxSize()) {
        PageBar("Recording", back) {
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings") }
            IconButton(onClick = { deleting = true }, enabled = enabled && note != null) {
                Icon(Icons.Rounded.DeleteOutline, "Delete recording")
            }
        }
        if (note == null || failed) {
            LoadState(failed) { retry++ }
            return@Column
        }
        val stamp = DateFormat.getDateInstance(DateFormat.LONG).format(Date(note.started)) + "  ·  " +
            android.text.format.DateFormat.getTimeFormat(context).format(Date(note.started))
        val transcript = remember(note.transcript) { transcriptBlocks(note.transcript) }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 28.dp)
        ) {
            item("title") {
                Text(stamp, color = Muted, style = MaterialTheme.typography.labelLarge)
                Text(note.title.ifBlank { "Recording" }, Modifier.padding(top = 8.dp, bottom = 20.dp),
                    fontSize = 32.sp, lineHeight = 37.sp, letterSpacing = (-.8).sp, fontWeight = FontWeight.Medium)
            }
            item("status") {
                Surface(shape = RoundedCornerShape(20.dp), color = Panel, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (note.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(note.status, fontWeight = FontWeight.Medium)
                        if (note.busy) {
                            TextButton(enabled = enabled, onClick = {
                                model.run(UiJob.STOP, "Couldn't stop processing. Try again.") { Store.stop(it, id) }
                            }) { Text("Stop processing") }
                            Text("Stops further processing. Data already sent to Gemini can’t be recalled.",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                        } else {
                            if (note.source.isNotBlank()) Text(
                                when (note.source) {
                                    "Gemma" -> "Gemma · On this phone"
                                    "Gemini" -> "Gemini · Cloud"
                                    else -> note.source
                                }, color = Muted, style = MaterialTheme.typography.bodyMedium
                            )
                            Button(onClick = { processing = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                                Text(when (note.status) {
                                    SHORT_AUDIO -> "Create notes anyway"
                                    "Saved on phone", UNKNOWN_AUDIO -> "Create notes"
                                    "Ready" -> "Process again"
                                    else -> "Retry processing"
                                })
                            }
                        }
                    }
                }
            }
            if (note.summary.isNotBlank() || note.actions.isNotEmpty()) {
                item("actions") {
                    if (note.actions.isEmpty()) {
                        TextHeading("Action items")
                        Text("No action items detected.", color = Muted)
                    } else {
                        TextHeading("Action items (${note.actions.size})") { copy(note.actions.joinToString("\n")) }
                    }
                }
                items(note.actions) { action ->
                    Row(Modifier.padding(bottom = 10.dp)) {
                        Text("•", modifier = Modifier.padding(end = 12.dp), color = Mint)
                        SelectionContainer { Text(action, lineHeight = 24.sp) }
                    }
                }
            }
            if (note.summary.isNotBlank()) item("summary") {
                TextHeading("Summary") { copy(note.summary) }
                SelectionContainer { Text(note.summary, lineHeight = 25.sp) }
            }
            item("copies") {
                OutlinedButton(
                    enabled = enabled && !note.busy, onClick = { exporting = true },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                ) {
                    Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Export ZIP or back up to Drive")
                }
            }
            if (note.transcript.isNotBlank()) {
                item("transcript") { TextHeading("Transcript") { copy(note.transcript) } }
                items(transcript) { block ->
                    SelectionContainer { Text(block, color = Muted, lineHeight = 25.sp, modifier = Modifier.padding(bottom = 10.dp)) }
                }
            }
        }
        Playback(note.audio)
    }
    if (note == null) return
    if (processing) ProcessNoteDialog(note, model, close = { processing = false }, settings = onSettings)
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false }, title = { Text("Delete recording?") },
        text = { Text("This permanently removes the recording and its notes from this phone and cancels any processing. Watch history, Drive backups and exported files are not deleted.") },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = enabled, onClick = {
                deleting = false
                model.run(UiJob.DELETE, "Couldn't delete the recording. Please retry.", "Recording deleted") {
                    Store.delete(it, id)
                }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        }
    )
    // The backup owns a composition-scoped upload; scrolling a lazy list must not dispose it.
    if (exporting) AlertDialog(
        onDismissRequest = { exporting = false }, title = { Text("Export & backup") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Copies include audio, metadata and any notes and transcript. Save the unencrypted ZIP in a trusted location.")
                Button(enabled = enabled && !note.busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    exporting = false
                    try {
                        destination.launch("Cadence-${note.started}.zip")
                    } catch (_: ActivityNotFoundException) {
                        model.message("No document picker available. Enable the system Files app and retry.")
                    }
                }) { Text("Export ZIP") }
                HorizontalDivider()
                Text("Keep this panel open during Drive backup.", style = MaterialTheme.typography.bodyMedium)
                DriveBackupButton(note)
            }
        },
        confirmButton = { TextButton(onClick = { exporting = false }) { Text("Close") } }
    )
}

@Composable
private fun TextHeading(label: String, copy: (() -> Unit)? = null) {
    HorizontalDivider(Modifier.padding(top = 18.dp, bottom = 8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Medium)
        if (copy != null) IconButton(onClick = copy) { Icon(Icons.Rounded.ContentCopy, "Copy $label", Modifier.size(20.dp), tint = Mint) }
    }
}

// Bound each text layout even if a lengthy recording comes back as a single paragraph.
internal fun transcriptBlocks(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 1200, text.length)
        if (end < text.length) {
            val space = (end - 1 downTo start + 600).firstOrNull { text[it].isWhitespace() }
            if (space != null) end = space + 1
            if (text[end - 1].isHighSurrogate()) end--
        }
        add(text.substring(start, end))
        start = end
    }
}
