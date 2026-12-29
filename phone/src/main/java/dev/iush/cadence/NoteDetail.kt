package dev.iush.cadence

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import java.time.ZoneId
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
    var tasks by remember(id) { mutableStateOf(emptyList<CalendarTask>()) }
    var draft by remember(id) { mutableStateOf<CalendarTask?>(null) }
    var showTranscript by rememberSaveable(id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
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
            if (result == null) back() else {
                val detected = if (result.busy && result.summary.isBlank()) emptyList() else withContext(Dispatchers.Default) {
                    // Bad date hints must not make the audio or original notes inaccessible.
                    try { calendarTasks(result) } catch (_: IllegalArgumentException) {
                        result.actions.map { CalendarTask(it, null, null, false) }
                    }
                }
                current = result
                tasks = detected
            }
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
        PageBar("Conversation", back) {
            IconButton(enabled = enabled && note != null && !note.busy, onClick = { exporting = true }) {
                Icon(Icons.Rounded.IosShare, "Export or back up")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (note != null && note.summary.isNotBlank()) {
                        DropdownMenuItem(text = { Text("Process again") }, enabled = enabled && !note.busy,
                            onClick = { menu = false; processing = true })
                    }
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
                    DropdownMenuItem(text = { Text("Delete recording", color = MaterialTheme.colorScheme.error) },
                        enabled = enabled && note != null, onClick = { menu = false; deleting = true })
                }
            }
        }
        if (note == null || failed) {
            LoadState(failed) { retry++ }
            return@Column
        }
        val stamp = DateFormat.getDateInstance(DateFormat.LONG).format(Date(note.started)) + "  ·  " +
            android.text.format.DateFormat.getTimeFormat(context).format(Date(note.started))
        val transcript = remember(note.transcript) { transcriptBlocks(note.transcript) }
        val completed = note.summary.isNotBlank()
        val hasText = note.transcript.isNotBlank()
        val reading = hasText && showTranscript
        val notesScroll = rememberLazyListState()
        val transcriptScroll = rememberLazyListState()
        LazyColumn(
            state = if (reading) transcriptScroll else notesScroll,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 20.dp, top = 12.dp, end = 20.dp, bottom = 32.dp)
        ) {
            item("title") {
                Text(stamp, color = Muted, style = MaterialTheme.typography.labelLarge)
                Text(note.title.ifBlank { "Recording" }, Modifier.padding(top = 6.dp, bottom = 12.dp),
                    fontSize = 33.sp, lineHeight = 38.sp, letterSpacing = (-.9).sp, fontWeight = FontWeight.SemiBold)
                if (completed) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Icon(Icons.Rounded.GraphicEq, null, Modifier.size(19.dp), tint = Coral)
                        Text(when (note.source) {
                            "Gemma" -> "Gemma  ·  On device"
                            "Gemini" -> "Gemini  ·  Cloud"
                            else -> "Conversation notes"
                        }, color = Muted, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (!completed || note.busy || note.status != "Ready") item("status") {
                Surface(shape = RoundedCornerShape(22.dp), color = Panel,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (note.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(note.status, fontWeight = FontWeight.Medium)
                        if (note.busy) {
                            TextButton(enabled = enabled, onClick = {
                                model.run(UiJob.STOP, "Couldn't stop processing. Try again.") { Store.stop(it, id) }
                            }) { Text("Stop processing") }
                            Text("Data already sent to Gemini can’t be recalled.", color = Muted,
                                style = MaterialTheme.typography.bodySmall)
                        } else {
                            if (note.status == SHORT_AUDIO) Text("Your audio is saved. Automatic notes start at one minute.",
                                color = Muted, style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { processing = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                                Text(when (note.status) {
                                    SHORT_AUDIO -> "Create notes anyway"
                                    "Saved on phone", UNKNOWN_AUDIO -> "Create notes"
                                    else -> "Retry processing"
                                })
                            }
                        }
                    }
                }
            }
            if (hasText) item("switch") {
                Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp)
                    .clip(RoundedCornerShape(28.dp)).background(Panel).padding(4.dp)) {
                    listOf("Notes", "Transcript").forEachIndexed { index, label ->
                        val selected = reading == (index == 1)
                        Surface(selected = selected, onClick = { showTranscript = index == 1 },
                            modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp),
                            color = if (selected) Mint else Panel, contentColor = if (selected) Ink else Muted) {
                            Box(Modifier.heightIn(min = 46.dp).padding(8.dp), contentAlignment = Alignment.Center) {
                                Text(label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            if (reading) {
                item("transcript") { TextHeading("Transcript") { copy(note.transcript) } }
                items(transcript) { block ->
                    SelectionContainer { Text(block, lineHeight = 26.sp, modifier = Modifier.padding(bottom = 12.dp)) }
                }
            } else {
                if (completed || tasks.isNotEmpty()) {
                    item("actions") {
                        if (tasks.isEmpty()) {
                            TextHeading("Action items")
                            Text("No action items detected.", color = Muted)
                        } else {
                            TextHeading("Action items (${tasks.size})") { copy(tasks.joinToString("\n") { it.text }) }
                            if (tasks.first().suggested) Text("Suggested from your notes or transcript. Check before adding.",
                                modifier = Modifier.padding(bottom = 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    items(tasks) { task -> TaskCard(task) { draft = task } }
                }
                if (completed) item("summary") {
                    TextHeading("Summary") { copy(note.summary) }
                    SelectionContainer { Text(note.summary, lineHeight = 26.sp) }
                }
                if (completed || hasText) item("copies") {
                    OutlinedButton(enabled = enabled && !note.busy, onClick = { exporting = true },
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp)) {
                        Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Export ZIP or back up to Drive")
                    }
                }
            }
        }
        Playback(note.audio)
    }
    if (note == null) return
    draft?.let { task -> CalendarDraft(task) { draft = null } }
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
private fun TaskCard(task: CalendarTask, open: () -> Unit) {
    Surface(color = Panel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 14.dp, top = 16.dp, bottom = 6.dp)) {
            Icon(Icons.Rounded.TaskAlt, null, modifier = Modifier.size(21.dp), tint = Mint)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                SelectionContainer { Text(task.text, lineHeight = 23.sp, fontWeight = FontWeight.Medium) }
                task.whenLabel(ZoneId.systemDefault())?.let { timing ->
                    Text(timing, color = Muted, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 5.dp))
                }
                TextButton(onClick = open, contentPadding = PaddingValues(vertical = 8.dp, horizontal = 0.dp)) {
                    Icon(Icons.Rounded.Event, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add to calendar")
                }
            }
        }
    }
}

@Composable
private fun TextHeading(label: String, copy: (() -> Unit)? = null) {
    Spacer(Modifier.height(12.dp))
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
