package dev.iush.cadence

import android.app.Application
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        val model = ViewModelProvider(this)[PhoneUiModel::class.java]
        try {
            PhoneSync.enqueue(applicationContext)
        } catch (_: Exception) {
            model.message("Couldn't start watch sync. Reopen Cadence to retry.")
        }
        setContent { MaterialTheme(colorScheme = CadenceColors) { Cadence(model) } }
    }
}

internal val Ink = Color(0xFF100F0F)
internal val Paper = Color(0xFFFAF5EC)
internal val Muted = Color(0xFFC3BBB3)
internal val Coral = Color(0xFFFF684F)
internal val Mint = Color(0xFF8DE2C4)
internal val Panel = Color(0xFF201E1D)
internal val Rule = Color(0xFF423E39)
internal val CadenceColors = darkColorScheme(
    background = Ink, onBackground = Paper, surface = Ink, onSurface = Paper,
    surfaceVariant = Panel, onSurfaceVariant = Muted, surfaceContainerHigh = Panel,
    primary = Mint, onPrimary = Ink, primaryContainer = Color(0xFF263D36),
    onPrimaryContainer = Mint, secondary = Mint, onSecondary = Ink,
    secondaryContainer = Color(0xFF30443D), onSecondaryContainer = Paper,
    tertiary = Coral, onTertiary = Ink, outline = Muted, outlineVariant = Rule,
    error = Color(0xFFFF9987), inverseSurface = Paper, inverseOnSurface = Ink
)

internal data class ProcessingOptions(val mode: Mode, val key: Boolean, val model: Boolean)

internal enum class UiJob(val label: String) {
    LOAD("Checking settings…"), MODE("Saving preference…"), KEY("Updating API key…"),
    INSTALL("Importing model…"), REMOVE("Removing model…"), PROCESS("Starting analysis…"), STOP("Stopping analysis…"),
    EXPORT("Writing ZIP…"), DELETE("Deleting recording…")
}

// Keep file operations alive across rotation without retaining the Activity or persisting input.
internal class PhoneUiModel(application: Application) : AndroidViewModel(application) {
    private val app: Application get() = getApplication()
    private val notices = Channel<String>(Channel.CONFLATED)
    val messages = notices.receiveAsFlow()
    var options by mutableStateOf<ProcessingOptions?>(null)
        private set
    var running by mutableStateOf<UiJob?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    init { loadOptions() }

    fun message(text: String) { notices.trySend(text) }
    fun dismissError() { error = null }
    fun loadOptions() = run(UiJob.LOAD, "Couldn't read processing settings.") {}

    fun run(job: UiJob, failure: String, success: String? = null, work: (Context) -> Unit) {
        if (running != null) {
            message("Wait for the current operation to finish, then try again.")
            return
        }
        running = job
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { work(app) }
                if (success != null) message(success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only surface known, user-facing validation errors, never provider/keystore details.
                error = when {
                    e is ProcessingError -> e.message ?: failure
                    job == UiJob.KEY && e is IllegalArgumentException -> "Check the key for spaces or invalid characters."
                    job == UiJob.INSTALL && e is IllegalStateException -> when (e.message) {
                        "Model exceeds 8 GiB.", "Not enough space to install the model.",
                        "Choose an audio-capable Gemma .litertlm file, not a ZIP or download page." -> e.message
                        else -> failure
                    }
                    else -> failure
                }
            } finally {
                // Re-read after removals as well as saves: Settings may reset automatic processing.
                if (job in listOf(UiJob.LOAD, UiJob.MODE, UiJob.KEY, UiJob.INSTALL, UiJob.REMOVE)) {
                    options = try {
                        withContext(Dispatchers.IO) {
                            ProcessingOptions(Settings.mode(app), Settings.hasKey(app), Settings.model(app).exists())
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = error ?: "Couldn't read processing settings. Please retry."
                        null
                    }
                }
                running = null
            }
        }
    }
}

@Composable
internal fun Cadence(model: PhoneUiModel) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val revision by Store.changes.collectAsStateWithLifecycle()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    val id = selected
    val back = { if (settings) settings = false else selected = null }
    BackHandler(enabled = settings || id != null, onBack = back)
    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(it) } }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            model.running?.takeUnless { it == UiJob.LOAD }?.let { job ->
                Text(job.label, color = Mint, modifier = Modifier.padding(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Box(Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth()) {
                when {
                    settings -> ProcessingSettings(model, back)
                    id != null -> key(id) {
                        NoteDetail(id, revision, model, back, onSettings = { settings = true })
                    }
                    else -> Notebook(
                        revision, listState, query, onQuery = { query = it },
                        onOpen = { selected = it }, onSettings = { settings = true }
                    )
                }
            }
        }
    }
    model.error?.let { text ->
        AlertDialog(
            onDismissRequest = model::dismissError,
            title = { Text("Couldn't finish") }, text = { Text(text) },
            confirmButton = { TextButton(onClick = model::dismissError) { Text("OK") } }
        )
    }
}

@Composable
internal fun PageBar(label: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(label, Modifier.weight(1f).padding(start = 6.dp), fontWeight = FontWeight.Medium, fontSize = 18.sp)
        actions()
    }
}

@Composable
internal fun LoadState(failed: Boolean, retry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Couldn't read your notebook.", color = Muted)
            TextButton(onClick = retry) { Text("Try again") }
        } else CircularProgressIndicator()
    }
}
