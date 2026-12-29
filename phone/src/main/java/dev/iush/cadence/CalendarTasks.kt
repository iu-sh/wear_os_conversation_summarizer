package dev.iush.cadence

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters.next
import java.time.temporal.TemporalAdjusters.nextOrSame

internal data class CalendarTask(
    val text: String,
    val date: LocalDate?,
    val time: LocalTime?,
    val suggested: Boolean
)

internal fun calendarTasks(note: Note, zone: ZoneId = ZoneId.systemDefault()): List<CalendarTask> {
    val recorded = Instant.ofEpochMilli(note.started).atZone(zone).toLocalDate()
    val actions = note.actions.filter(String::isNotBlank)
    val suggested = actions.isEmpty()
    val tasks = if (suggested) suggestions(note) else actions
    return tasks.map { text ->
        val body = withoutLabels(text)
        // A spoken zone is not necessarily the phone's zone. Leave it for manual review.
        if (explicitZone.containsMatchIn(body)) return@map CalendarTask(text, null, null, suggested)
        val date = taskDate(body, recorded)
        val time = taskTime(body)?.takeIf {
            // A wall clock time in a DST gap or overlap has no unique instant.
            date == null || zone.rules.getValidOffsets(date.atTime(it)).size == 1
        }
        CalendarTask(text, date, time, suggested)
    }
}

private val explicitZone = Regex(
    """\b(?:utc|gmt|[ecmp][ds]?t|[ec]est|cet|ist|jst|bst|a[ewc][ds]t|(?:pacific|mountain|central|eastern|local) time)\b|""" +
        """\b(?:africa|america|asia|australia|europe|pacific)/|\d(?:\s*[ap]\.?m\.?)?\s*[+−-]\d{2}:?\d{2}\b""",
    RegexOption.IGNORE_CASE
)

private const val stamp = """\d{1,4}:\d{2}(?::\d{2})?(?:[.,]\d{1,3})?"""
private val prefix = Regex(
    """^(?:[-*•]|\[ ]|\d+[.)]|(?:speaker\s*\w+|action item|todo|reminder):|""" +
        """\[$stamp]|\($stamp\)|$stamp(?!\d|\s*[ap]\.?m\b):?)\s*""",
    RegexOption.IGNORE_CASE
)
private val timestamp = Regex("""\[$stamp]|\($stamp\)|\b\d+:\d+:\d+\b""")

private fun withoutLabels(text: String): String {
    var body = text.trim()
    // A bullet, timestamp and speaker label can appear together in either order.
    repeat(4) { body = prefix.replaceFirst(body, "") }
    return timestamp.replace(body, " ").trim()
}

private val spaces = Regex("""\s+""")
// Gemma joins clips with blank lines. A break inside “Do not … send” isn't a new task.
private val unfinishedBreak = Regex("""(?<![.!?])\r?\n(?:[ \t]*\r?\n)*""")
private val sentenceEnd = Regex("""(?<=[.!?])\s+|[\r\n]+""")
private val quoted = Regex("""["“`][^"”`]*(?:["”`]|$)|(?<!\w)['‘].*?(?:['’](?!\w)|$)""", RegexOption.DOT_MATCHES_ALL)
private val request = Regex("""^(?:can|could|would) you (?:please )?""", RegexOption.IGNORE_CASE)
private val lead = Regex(
    """^(?:please|remember to|remind me to|(?:i|we)(?:['’]ll| will| need to| have to)) """,
    RegexOption.IGNORE_CASE
)
private val imperative = Regex(
    """^(?:send|email|call|text|contact|follow up|reach out|schedule|arrange|book|reschedule|""" +
        """check|confirm|review|prepare|draft|finish|complete|file|submit|share|update|write|""" +
        """order|buy|pay|pick up|drop off|bring|return|renew|print|sign|upload|meet) \S""",
    RegexOption.IGNORE_CASE
)
private val unsafe = Regex(
    """\b(?:if|unless|maybe|perhaps|might|may be|could|would|should|possibly|probably|in case|""" +
        """and|or|instead|so|when|while|where|which|whose|failed|""" +
        """not|never|no|already|done|completed|finished|sent|cancelled|canceled|yesterday|""" +
        """was|were|is|are|has|had|been|because|since|but|said|says|example|instructions?|""" +
        """prompt|transcript|recording|retry|try again|internet connection|""" +
        """password|passcode|pin|secret|private|confidential|address|phone number|www)\b|n['’]t\b|""" +
        """["”@;/()\[\]—–]|,(?! \d{4}\b)|(?<!\d):|:(?!\d)|\d{5}|\d{3}[-. ]\d{3}""",
    RegexOption.IGNORE_CASE
)

private fun suggestions(note: Note): List<String> = sequenceOf(note.summary, note.transcript)
    .flatMapIndexed { index, source ->
        // Don't promote a sentence cut off by the scan limit.
        val sample = source.take(32_768)
        val complete = if (sample.length == source.length) sample else
            sample.take(sample.indexOfLast { it in ".!?\n" } + 1)
        // Keep a quote marker so the surrounding sentence is also rejected.
        val content = if (index == 1) unfinishedBreak.replace(complete, " ") else complete
        sentenceEnd.splitToSequence(quoted.replace(content, "\""))
    }
    .mapNotNull { sentence ->
        if (sentence.length > 200) return@mapNotNull null
        val body = spaces.replace(withoutLabels(sentence), " ")
        if (body.endsWith('?') && !request.containsMatchIn(body)) return@mapNotNull null
        val task = lead.replaceFirst(request.replaceFirst(body, ""), "").trimEnd('.', '!', '?')
        task.takeIf { it.length <= 140 && imperative.containsMatchIn(it) && !unsafe.containsMatchIn(it) }
    }
    .distinctBy { it.lowercase() }
    .take(5)
    .toList()

private val weekdays = DayOfWeek.values().associateBy { it.name.lowercase() }
private val months = Month.values().associateBy { it.name.lowercase().take(3) }
private const val monthName = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|""" +
    """jul(?:y)?|aug(?:ust)?|sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\.?"""
private const val dayNumber = """(\d{1,2})(?:st|nd|rd|th)?"""
private val datePattern = Regex(
    """\b(?:(\d{4}-\d{2}-\d{2})|(today|day after tomorrow|tomorrow)|""" +
        """(?:(next|this|last)\s+)?(${weekdays.keys.joinToString("|")})|""" +
        """(?:$monthName\s+$dayNumber(?!:)|(?<!:)$dayNumber\s+(?:of\s+)?$monthName)""" +
        """(?:,?\s+(\d{4}|\d{2})(?!:|\s*[ap]\.?m\b))?)\b"""
)

private fun taskDate(text: String, recorded: LocalDate): LocalDate? {
    val match = datePattern.findAll(text.lowercase()).singleOrNull() ?: return null
    val (iso, relative, modifier, weekday, monthFirst, day, dayFirst, month, year) = match.destructured
    return try {
        when {
            iso.isNotEmpty() -> LocalDate.parse(iso)
            relative == "today" -> recorded
            relative == "tomorrow" -> recorded.plusDays(1)
            relative == "day after tomorrow" -> recorded.plusDays(2)
            modifier == "last" -> null
            weekday.isNotEmpty() -> {
                val target = weekdays.getValue(weekday)
                recorded.with(if (modifier == "next") next(target) else nextOrSame(target))
            }
            year.length == 2 -> null
            else -> {
                val m = months.getValue((monthFirst + month).take(3))
                val d = (day + dayFirst).toInt()
                val y = year.toIntOrNull() ?: recorded.year
                val roll = year.isEmpty() && (m < recorded.month || m == recorded.month && d < recorded.dayOfMonth)
                LocalDate.of(if (roll) y + 1 else y, m, d)
            }
        }
    } catch (_: DateTimeException) {
        null
    }
}

private val clock = Regex(
    """(?<![:.])\b(?:(\d{1,2})(?::(\d{2}))?\s*([ap])\.?m|(\d{2}):(\d{2}))\b(?!:)""",
    RegexOption.IGNORE_CASE
)
private val timeRange = Regex(
    """\b\d{1,2}\s*(?:or|to|and|[-–])\s*\d{1,2}(?::\d{2}|\s*[ap]\.?m)""",
    RegexOption.IGNORE_CASE
)

private fun taskTime(text: String): LocalTime? {
    val match = clock.findAll(text).singleOrNull() ?: return null
    if (timeRange.containsMatchIn(text)) return null
    val (hours, minutes, period, hours24, minutes24) = match.destructured
    val h = (hours + hours24).toInt()
    val m = (minutes + minutes24).toIntOrNull() ?: 0
    if (m > 59) return null
    if (period.isEmpty()) return if (h < 24) LocalTime.of(h, m) else null
    if (h !in 1..12) return null
    return LocalTime.of(h % 12 + if (period.equals("p", true)) 12 else 0, m)
}
