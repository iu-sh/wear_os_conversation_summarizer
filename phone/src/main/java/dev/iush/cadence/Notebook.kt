package dev.iush.cadence

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

@Composable
internal fun Notebook(
    revision: Long, state: LazyListState, query: String, onQuery: (String) -> Unit,
    onOpen: (String) -> Unit, onSettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = ZoneId.systemDefault()
    val locale = LocalConfiguration.current.locales[0]
    var notebook by remember { mutableStateOf<Map<LocalDate, List<TimedNote>>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision, retry, zone, locale) {
        failed = false
        try {
            // Format once off the main thread, not on every search keystroke.
            notebook = withContext(Dispatchers.IO) {
                val clock = android.text.format.DateFormat.getTimeFormat(context)
                Store.list(context).groupBy(
                    { Instant.ofEpochMilli(it.started).atZone(zone).toLocalDate() },
                    { TimedNote(it, clock.format(Date(it.started))) }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failed = true }
    }
    BackHandler(query.isNotEmpty()) { onQuery("") }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Wave(Modifier.size(28.dp))
            Text("Cadence", Modifier.padding(start = 10.dp).weight(1f), fontSize = 21.sp, color = Paper,
                letterSpacing = (-0.6).sp, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = onSettings) {
                Box(Modifier.size(42.dp).background(Panel, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Settings, "Settings", tint = Paper, modifier = Modifier.size(22.dp))
                }
            }
        }
        val days = notebook
        when {
            failed || days == null -> LoadState(failed) { retry++ }
            days.isEmpty() -> Welcome(onSettings)
            else -> {
                val count = remember(days) { days.values.sumOf { it.size } }
                val today = LocalDate.now(zone)
                val labels = remember(days, today, locale) {
                    val dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
                    days.keys.associateWith { dayName(it, today, dates) }
                }
                val term = query.trim()
                val groups = remember(days, labels, term) {
                    if (term.isEmpty()) days else days.mapValues { (date, entries) ->
                        if (labels.getValue(date).contains(term, true) || date.toString().contains(term)) entries
                        else entries.filter { (note, time) ->
                            note.title.contains(term, true) || note.source.contains(term, true) ||
                                note.status.contains(term, true) || time.contains(term, true)
                        }
                    }.filterValues { it.isNotEmpty() }
                }
                val search: (String) -> Unit = {
                    onQuery(it)
                    if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) {
                        scope.launch { state.scrollToItem(0) }
                    }
                }
                LazyColumn(
                    state = state, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item("heading") {
                        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Notebook", Modifier.weight(1f, fill = false).semantics { heading() },
                                fontSize = 38.sp, lineHeight = 44.sp, color = Paper,
                                letterSpacing = (-1.3).sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.width(12.dp))
                            Text(count.toString(), color = Mint, style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.background(Mint.copy(alpha = .1f), CircleShape)
                                    .padding(horizontal = 12.dp, vertical = 5.dp).clearAndSetSemantics {
                                        contentDescription = if (count == 1) "1 recording" else "$count recordings"
                                    })
                        }
                    }
                    item("search") { NotebookSearch(query, search) }
                    if (groups.isEmpty()) item("no-matches") {
                        Column(Modifier.fillMaxWidth().padding(top = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("No matches", color = Paper, style = MaterialTheme.typography.titleLarge)
                            Text("Try another title, date or status.", color = Muted,
                                modifier = Modifier.padding(vertical = 8.dp), textAlign = TextAlign.Center)
                            TextButton(onClick = { search("") }) { Text("Clear search") }
                        }
                    }
                    for ((date, entries) in groups) {
                        item("day$date") {
                            Text(labels.getValue(date), color = Muted, style = MaterialTheme.typography.labelLarge,
                                letterSpacing = .3.sp, modifier = Modifier.padding(top = 16.dp, bottom = 2.dp)
                                    .semantics { heading() })
                        }
                        items(entries, key = { it.note.id }) { (note, time) ->
                            RecordingCard(note, time) { onOpen(note.id) }
                        }
                    }
                }
            }
        }
    }
}

private data class TimedNote(val note: Note, val time: String)

@Composable
private fun NotebookSearch(query: String, search: (String) -> Unit) {
    val focus = LocalFocusManager.current
    TextField(
        value = query, onValueChange = search,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search recordings" },
        placeholder = { Text("Search title, date or status", color = Muted) },
        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Muted) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { search("") }) { Icon(Icons.Rounded.Close, "Clear search", tint = Mint) }
        }),
        singleLine = true, shape = RoundedCornerShape(20.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Panel, unfocusedContainerColor = Panel,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            focusedTextColor = Paper, unfocusedTextColor = Paper, cursorColor = Mint
        )
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingCard(note: Note, time: String, open: () -> Unit) {
    val duration = note.durationMs
    Surface(onClick = open, color = Panel, contentColor = Paper, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.padding(end = 12.dp)) {
                    Text(time, color = Mint, style = MaterialTheme.typography.labelLarge)
                    if (duration != null && duration > 0) {
                        val seconds = duration / 1000
                        val length = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                        Text("  ·  $length", Modifier.clearAndSetSemantics { contentDescription = "Duration $length" },
                            color = Muted, style = MaterialTheme.typography.labelLarge)
                    }
                }
                if (note.source.isNotBlank()) {
                    Text(note.source, color = Muted, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(note.title.ifBlank { "Recording" }, fontSize = 20.sp, lineHeight = 26.sp,
                        letterSpacing = (-.35).sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (note.busy) {
                            CircularProgressIndicator(Modifier.size(15.dp), color = Mint, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(note.status, style = MaterialTheme.typography.bodyMedium, color = Muted,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Muted)
            }
        }
    }
}

private fun dayName(day: LocalDate, today: LocalDate, dates: DateTimeFormatter): String {
    val prefix = when (day) {
        today -> "Today  ·  "
        today.minusDays(1) -> "Yesterday  ·  "
        else -> ""
    }
    return prefix + dates.format(day)
}

// Cadence's five-stroke mark, independent of recording data.
private val markHeights = floatArrayOf(.20f, .56f, .86f, .40f, .14f)

@Composable
private fun Wave(modifier: Modifier) {
    Canvas(modifier) {
        markHeights.forEachIndexed { index, scale ->
            val x = center.x + (index - 2) * size.width * .21f
            val h = size.height * scale / 2f
            drawLine(Coral, Offset(x, center.y - h), Offset(x, center.y + h), size.width * .13f, StrokeCap.Round)
        }
    }
}

@Composable
private fun Welcome(onSettings: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            Box(Modifier.fillMaxWidth().height(224.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.minDimension / 2f
                    drawCircle(Brush.radialGradient(listOf(Coral.copy(alpha = .20f), Ink), radius = radius), radius)
                    drawCircle(Coral.copy(alpha = .20f), radius * .62f, style = Stroke(1.dp.toPx()))
                    drawCircle(Coral.copy(alpha = .09f), radius * .83f, style = Stroke(1.dp.toPx()))
                }
                Icon(Icons.Rounded.Watch, null, modifier = Modifier.size(104.dp), tint = Paper)
                Wave(Modifier.background(Ink, CircleShape).padding(10.dp).size(30.dp))
            }
        }
        item {
            Text("Record on your watch", fontSize = 34.sp, lineHeight = 40.sp, color = Paper,
                textAlign = TextAlign.Center, letterSpacing = (-1).sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.semantics { heading() })
        }
        item {
            Text("Ask everyone for permission first. Open Cadence on your watch, tap Record, then stop. Your recording will appear here after it syncs.",
                modifier = Modifier.padding(top = 14.dp, bottom = 32.dp), textAlign = TextAlign.Center,
                color = Muted, lineHeight = 24.sp)
        }
        item {
            Surface(onClick = onSettings, color = Panel, shape = RoundedCornerShape(24.dp)) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Processing settings", fontWeight = FontWeight.SemiBold, color = Mint)
                        Text("Save audio only, or create notes on this phone or in the cloud.",
                            color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.width(16.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = Mint)
                }
            }
        }
    }
}
