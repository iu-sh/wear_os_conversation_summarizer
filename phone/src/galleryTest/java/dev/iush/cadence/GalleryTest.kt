package dev.iush.cadence

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import android.graphics.Canvas
import android.view.View
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import org.robolectric.shadows.ShadowDialog
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** Synthetic examples only. Runs inside Robolectric, never on a paired device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h892dp-xhdpi")
class GalleryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun sample(title: String, date: String, duration: Long, provider: String) {
        val id = UUID.nameUUIDFromBytes(title.toByteArray()).toString()
        val dir = Store.folder(ui.activity, id).apply { mkdirs() }
        val started = LocalDateTime.parse(date).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val meta = JSONObject().put("started", started).put("title", title).put("id", id)
            .put("source", provider).put("durationMs", duration).put("busy", false)
            .put("status", if (provider.isEmpty()) SHORT_AUDIO else "Ready")
        dir.resolve("metadata.json").writeText(meta.toString())
        val audio = dir.resolve("audio.aac").apply { createNewFile() }
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(audio.absolutePath),
            ShadowMediaPlayer.MediaInfo(duration.toInt(), 0))
        if (title == "Studio check-in") {
            dir.resolve("summary.txt").writeText("The team chose the green cover for the field guide. A first draft is due Friday, ahead of the print review next week.")
            dir.resolve("actions.txt").writeText("Send the draft by Friday\nReview print samples on Monday at 10 am")
            dir.resolve("transcript.txt").writeText("Speaker 1: Let's use the green cover. I'll send the draft by Friday.\nSpeaker 2: Great. Let's review the print samples on Monday at 10 am.")
        }
    }

    private fun waitForText(value: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
    }

    // Window PixelCopy waits for a hardware frame, which a JVM renderer cannot provide.
    // Draw the real Compose hierarchy and, when present, its modal window on a native canvas.
    private fun save(name: String, modal: Boolean = false) {
        if (!modal) ui.waitForIdle()
        val bitmap = ui.runOnUiThread {
            val root = checkNotNull(ui.activity.findViewById<View>(android.R.id.content))
            val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            root.draw(canvas)
            if (modal) {
                val dialog = checkNotNull(ShadowDialog.getLatestDialog())
                check(dialog.isShowing)
                val view = checkNotNull(dialog.window).decorView
                check(view.width > 0 && view.height > 0) { "No calendar dialog layout" }
                canvas.drawColor(0x80000000.toInt())
                canvas.translate((root.width - view.width) / 2f, (root.height - view.height) / 2f)
                view.draw(canvas)
            }
            image
        }
        val output = File("build/gallery/$name.png")
        output.parentFile.mkdirs()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun notebookToCalendar() {
        sample("Studio check-in", "2026-09-09T14:30", 782000, "Gemini")
        sample("Garden plans", "2026-09-09T09:15", 306000, "Gemma")
        sample("Watch recording", "2026-09-08T16:45", 41000, "")
        sample("Field guide outline", "2026-09-08T11:00", 1460000, "Gemini")
        sample("Weekend hike", "2026-09-06T10:00", 543000, "Gemma")
        val model = PhoneUiModel(ui.activity.application)
        ui.setContent { MaterialTheme(colorScheme = CadenceColors) { Cadence(model) } }
        waitForText("Studio check-in")
        save("notebook")
        ui.onNodeWithText("Studio check-in").performClick()
        waitForText("Add to calendar")
        save("conversation")
        ui.onNodeWithText("Transcript").performClick()
        waitForText("Speaker 1: Let's use the green cover. I'll send the draft by Friday.\nSpeaker 2: Great. Let's review the print samples on Monday at 10 am.")
        ui.onNodeWithText("Notes").performClick()
        waitForText("Add to calendar")
        ui.onAllNodesWithText("Add to calendar").onFirst().performClick()
        // Robolectric's multi-window idle detection can wait indefinitely on a modal.
        // Drive the Compose and Android test clocks explicitly, then check the dialog window.
        repeat(3) {
            ui.mainClock.advanceTimeBy(200)
            ui.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
        }
        save("calendar", modal = true)
    }

    @Test fun calendarIntentSharesOnlyReviewedFields() {
        val draft = calendarIntent("  Send the draft  ", EventWindow(1000, 2000, false))
        assertEquals(android.content.Intent.ACTION_INSERT, draft.action)
        assertEquals(android.provider.CalendarContract.Events.CONTENT_URI, draft.data)
        assertEquals("Send the draft", draft.getStringExtra(android.provider.CalendarContract.Events.TITLE))
        assertEquals(4, draft.extras!!.size())
        assertEquals(1, calendarIntent("Call", null).extras!!.size())
    }
}
