package dev.iush.cadence

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class EventWindow(val start: Long, val end: Long, val allDay: Boolean)

internal fun CalendarTask.window(zone: ZoneId): EventWindow? {
    val day = date ?: return null
    val clock = time
    if (clock == null) {
        // CalendarContract stores all-day boundaries in UTC, not local midnight.
        val midnight = day.atStartOfDay(ZoneOffset.UTC)
        return EventWindow(midnight.toInstant().toEpochMilli(), midnight.plusDays(1).toInstant().toEpochMilli(), true)
    }
    val local = day.atTime(clock)
    // Do not silently shift non-existent spring times or pick a side of a DST overlap.
    val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
    val start = local.toInstant(offset).toEpochMilli()
    return EventWindow(start, start + 30 * 60_000L, false)
}

internal fun CalendarTask.whenLabel(zone: ZoneId): String? {
    val slot = window(zone) ?: return null
    val dateText = date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: return null
    return if (slot.allDay) "$dateText · All day"
    else "$dateText · ${time?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))}"
}

/** Only the reviewed task and a suggested time go to the calendar editor; no calendar permission. */
internal fun calendarIntent(title: String, slot: EventWindow?): Intent =
    Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
        putExtra(CalendarContract.Events.TITLE, title.trim())
        if (slot != null) {
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, slot.start)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, slot.end)
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, slot.allDay)
        }
    }

@Composable
internal fun CalendarDraft(task: CalendarTask, dismiss: () -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val slot = task.window(zone)
    var title by remember(task) { mutableStateOf(task.text) }
    var includeDate by remember(task) { mutableStateOf(slot != null) }
    var unavailable by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Add to calendar") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it },
                    label = { Text("Event title") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                if (slot != null) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = includeDate, onCheckedChange = { includeDate = it })
                        Column {
                            Text(task.whenLabel(zone).orEmpty(), color = Mint)
                            Text(if (slot.allDay) "Suggested date" else "30 minutes · ${zone.id}",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(if (includeDate) "Check the suggested date and time before saving in your calendar."
                    else "Choose the date and time in your calendar.")
                Text("Only the title and selected timing go to your calendar app. It may sync events to your account.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                if (unavailable) Text("No calendar editor available. Install or enable a calendar app, or copy the task.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = {
            Button(enabled = title.isNotBlank(), onClick = {
                try {
                    context.startActivity(calendarIntent(title, slot.takeIf { includeDate }))
                    dismiss()
                } catch (_: ActivityNotFoundException) { unavailable = true }
                  catch (_: SecurityException) { unavailable = true }
            }) { Text("Open calendar") }
        }
    )
}
