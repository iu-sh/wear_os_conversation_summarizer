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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
    var notes by remember { mutableStateOf<List<Note>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision, retry) {
        failed = false
        try {
            notes = withContext(Dispatchers.IO) { Store.list(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failed = true }
    }
    BackHandler(query.isNotEmpty()) { onQuery("") }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Wave(Modifier.size(25.dp))
            Text("Cadence", Modifier.padding(start = 10.dp).weight(1f), fontSize = 21.sp,
                letterSpacing = (-0.6).sp, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings") }
        }
        val all = notes
        when {
            failed || all == null -> LoadState(failed) { retry++ }
            all.isEmpty() -> Welcome(onSettings)
            else -> {
                val today = LocalDate.now()
                val zone = ZoneId.systemDefault()
                val dates = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG) }
                val clock = android.text.format.DateFormat.getTimeFormat(context)
                val groups = remember(all, query, today, zone) {
                    val term = query.trim()
                    all.groupBy { Instant.ofEpochMilli(it.started).atZone(zone).toLocalDate() }
                        .mapValues { (date, items) ->
                            val day = dayName(date, today, dates)
                            if (term.isEmpty() || day.contains(term, true) || date.toString().contains(term)) items
                            else items.filter {
                                it.title.contains(term, true) || it.source.contains(term, true) ||
                                    it.status.contains(term, true) || clock.format(Date(it.started)).contains(term, true)
                            }
                        }.filterValues { it.isNotEmpty() }
                }
                LazyColumn(
                    state = state, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    item("heading") {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                            Text("Notebook", Modifier.weight(1f), fontSize = 38.sp, lineHeight = 44.sp,
                                letterSpacing = (-1.3).sp, fontWeight = FontWeight.Medium)
                            Text(all.size.toString(), color = Mint, fontWeight = FontWeight.Medium,
                                modifier = Modifier.background(Mint.copy(alpha = .1f), CircleShape)
                                    .padding(horizontal = 13.dp, vertical = 6.dp))
                        }
                    }
                    item("search") {
                        val search: (String) -> Unit = {
                            onQuery(it)
                            scope.launch { state.scrollToItem(0) }
                        }
                        TextField(
                            value = query, onValueChange = search, modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Search title, date or status") },
                            leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            trailingIcon = if (query.isEmpty()) null else ({
                                IconButton(onClick = { search("") }) { Icon(Icons.Rounded.Close, "Clear search") }
                            }),
                            singleLine = true, shape = RoundedCornerShape(18.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent
                            )
                        )
                    }
                    if (groups.isEmpty()) item {
                        Text("No matches. Try a different title or date.", color = Muted,
                            modifier = Modifier.padding(vertical = 28.dp))
                    }
                    for ((date, entries) in groups) {
                        item("day$date") {
                            Text(dayName(date, today, dates), color = Muted,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(top = 14.dp, bottom = 3.dp))
                        }
                        items(entries, key = { it.id }) { note ->
                            Surface(onClick = { onOpen(note.id) }, color = Panel, shape = RoundedCornerShape(20.dp)) {
                                Row(Modifier.fillMaxWidth().padding(17.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Text(clock.format(Date(note.started)), color = Mint, style = MaterialTheme.typography.labelLarge)
                                        Text(note.title.ifBlank { "Recording" }, fontSize = 19.sp, lineHeight = 24.sp,
                                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(note.status, style = MaterialTheme.typography.bodyMedium, color = Muted,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    if (note.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Muted)
                                }
                            }
                        }
                    }
                }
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

@Composable
private fun Wave(modifier: Modifier) {
    Canvas(modifier) {
        listOf(.24f, .61f, .95f, .46f, .22f).forEachIndexed { i, scale ->
            val x = size.width * (.08f + i * .21f)
            val h = size.height * scale * .44f
            drawLine(Coral, Offset(x, center.y - h), Offset(x, center.y + h), size.width * .13f, StrokeCap.Round)
        }
    }
}

@Composable
private fun Welcome(onSettings: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 30.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(196.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(Brush.radialGradient(listOf(Coral.copy(alpha = .17f), Ink), radius = size.height / 2),
                        radius = size.height / 2)
                    for (i in -22..22) {
                        if (i in -6..6) continue
                        val x = center.x + i * size.width / 46
                        val h = (1 + (i * i * 17 % 23)) * size.height / 125f
                        drawLine(Coral.copy(alpha = .66f), Offset(x, center.y - h), Offset(x, center.y + h),
                            2.dp.toPx(), StrokeCap.Round)
                    }
                }
                Icon(Icons.Rounded.Watch, null, modifier = Modifier.size(102.dp), tint = Paper)
                Wave(Modifier.background(Ink, CircleShape).padding(10.dp).size(28.dp))
            }
            Text("Record on your watch", fontSize = 35.sp, lineHeight = 40.sp,
                letterSpacing = (-1).sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(14.dp))
            Text("Ask everyone for permission. Open Cadence on your watch, tap Record, then stop. Your recording will appear here after it syncs.",
                color = Muted, lineHeight = 24.sp)
            Spacer(Modifier.height(28.dp))
            Surface(onClick = onSettings, color = Panel, shape = RoundedCornerShape(22.dp)) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Processing settings", fontWeight = FontWeight.SemiBold, color = Mint)
                        Text("Save audio only, or turn conversations into notes on this phone or in the cloud.",
                            color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.width(16.dp))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = Mint)
                }
            }
        }
    }
}
