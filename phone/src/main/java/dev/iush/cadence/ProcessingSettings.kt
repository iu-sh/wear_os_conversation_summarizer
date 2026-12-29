package dev.iush.cadence

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Mode.label: String get() = when (this) {
    Mode.MANUAL -> "Audio only"
    Mode.GEMMA -> "Gemma · On this phone"
    Mode.GEMINI -> "Gemini · Cloud"
}

private fun ProcessingOptions.ready(mode: Mode) = when (mode) {
    Mode.MANUAL -> true
    Mode.GEMMA -> model
    Mode.GEMINI -> key
}

private const val CLOUD_NOTICE = "Audio and transcript are sent to Google’s Gemini API using your key. API charges may apply."
private const val LOCAL_NOTICE = "Transcribe and summarize on this phone without sending audio to an AI service."

@Composable
private fun ModeChoice(mode: Mode, active: Boolean, ready: Boolean, enabled: Boolean, choose: () -> Unit) {
    Surface(
        color = if (active) Mint.copy(alpha = .09f) else Panel,
        border = if (active) BorderStroke(1.dp, Mint.copy(alpha = .6f)) else null,
        shape = RoundedCornerShape(22.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().selectable(selected = active, enabled = enabled,
                role = Role.RadioButton, onClick = choose).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(mode.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, color = if (active) Mint else Paper)
                RadioButton(selected = active, onClick = null, enabled = enabled,
                    colors = RadioButtonDefaults.colors(selectedColor = Mint, unselectedColor = Muted))
            }
            Text(when (mode) {
                Mode.MANUAL -> "Save the audio. You can create notes later, one recording at a time."
                Mode.GEMMA -> LOCAL_NOTICE
                Mode.GEMINI -> CLOUD_NOTICE
            }, color = Muted, style = MaterialTheme.typography.bodyMedium, lineHeight = 21.sp)
            if (!ready) Text(if (mode == Mode.GEMMA) "Model required" else "API key required",
                color = Paper, style = MaterialTheme.typography.labelLarge)
        }
    }
}

private enum class SetupDialog { ENABLE_LOCAL, ENABLE_CLOUD, CLEAR_KEY, REMOVE_MODEL, REPLACE_MODEL, NEED_MODEL, NEED_KEY }

@Composable
internal fun ProcessingSettings(model: PhoneUiModel, back: () -> Unit) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) model.message("Notifications are off. Check progress in your notebook.")
    }
    val openModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.run(
            UiJob.INSTALL, "Couldn't import the model. Check the file and available space, then retry.", "Model imported"
        ) { Settings.importModel(it, uri) }
    }
    var dialog by rememberSaveable { mutableStateOf<SetupDialog?>(null) }
    val options = model.options
    val enabled = model.running == null
    fun chooseModel() {
        try {
            openModel.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            model.message("No document picker available. Enable the system Files app and retry.")
        }
    }
    fun setMode(mode: Mode) {
        model.run(UiJob.MODE, "Couldn't save your processing choice. Please retry.") { Settings.setMode(it, mode) }
        if (mode != Mode.MANUAL && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // Progress notifications are optional, not a prerequisite to starting work.
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    Column(Modifier.fillMaxSize()) {
        PageBar("Settings", back)
        if (options == null) {
            LoadState(enabled, model::loadOptions)
            return@Column
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("New recordings", Modifier.semantics { heading() }, color = Paper,
                fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-.9).sp, fontWeight = FontWeight.Medium)
            Text("Automatic notes start at 60 seconds. Shorter recordings are saved as audio only. You can still create notes manually.",
                modifier = Modifier.padding(bottom = 8.dp), color = Muted, lineHeight = 23.sp,
                style = MaterialTheme.typography.bodyLarge)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (mode in listOf(Mode.MANUAL, Mode.GEMMA, Mode.GEMINI)) {
                    ModeChoice(mode, mode == options.mode, options.ready(mode), enabled) {
                        when {
                            mode == Mode.GEMMA && !options.model -> dialog = SetupDialog.NEED_MODEL
                            mode == Mode.GEMINI && !options.key -> dialog = SetupDialog.NEED_KEY
                            mode == options.mode -> Unit
                            mode == Mode.MANUAL -> setMode(mode)
                            mode == Mode.GEMMA -> dialog = SetupDialog.ENABLE_LOCAL
                            else -> dialog = SetupDialog.ENABLE_CLOUD
                        }
                    }
                }
            }
            SectionHeading("Gemma model")
            Text(if (options.model) "Installed on this phone" else "No local model installed",
                style = MaterialTheme.typography.labelLarge, color = if (options.model) Mint else Muted)
            Text("Choose a compatible Gemma .litertlm file that supports audio. Cadence copies it into private storage. Keep the app open during import.",
                style = MaterialTheme.typography.bodyMedium, lineHeight = 21.sp, color = Muted)
            SetupActions(
                label = if (options.model) "Replace model" else "Import model",
                enabled = enabled, onAction = {
                    if (options.model) dialog = SetupDialog.REPLACE_MODEL else chooseModel()
                },
                removeLabel = if (options.model) "Remove" else null,
                onRemove = { dialog = SetupDialog.REMOVE_MODEL }
            )
            SectionHeading("Gemini API key")
            KeyEditor(options.key, enabled, onClear = { dialog = SetupDialog.CLEAR_KEY }) { value ->
                model.run(UiJob.KEY, "Couldn't save the key. Re-enter it and try again.", "API key saved") {
                    Settings.saveKey(it, value)
                }
            }
            SectionHeading("Consent & transfer")
            Text("Get consent before recording or sharing. Watch recordings reach this phone through the Wear Data Layer, which may relay them via Google even in audio-only or on-device mode. This is separate from sending content to Gemini for analysis or choosing a Drive backup.",
                color = Muted, lineHeight = 22.sp, style = MaterialTheme.typography.bodyMedium)
        }
    }
    dialog?.let { pending ->
        val (title, body, action) = when (pending) {
            SetupDialog.ENABLE_CLOUD -> Triple("Use Gemini automatically?", "For recordings of at least 60 seconds made after you opt in, including delayed transfers: $CLOUD_NOTICE Only proceed if everyone agrees to cloud processing.", "Enable cloud")
            SetupDialog.ENABLE_LOCAL -> Triple("Use Gemma automatically?", "New recordings of at least 60 seconds will be processed on this phone. Longer recordings may use significant battery and take time.", "Enable Gemma")
            SetupDialog.CLEAR_KEY -> Triple("Clear API key?", "This removes the saved key from this phone. If Gemini is automatic, new recordings will switch to audio only. Pending Gemini jobs may fail.", "Clear key")
            SetupDialog.REMOVE_MODEL -> Triple("Remove local model?", "Only Cadence’s private copy will be removed. If Gemma is automatic, new recordings will switch to audio only. Pending Gemma jobs may fail.", "Remove")
            SetupDialog.REPLACE_MODEL -> Triple("Replace local model?", "Choose another compatible model. Wait until any active Gemma analysis finishes before replacing it.", "Choose file")
            SetupDialog.NEED_MODEL -> Triple("Set up Gemma", "Import a model under Gemma model below, then select Gemma to enable automatic processing.", "OK")
            SetupDialog.NEED_KEY -> Triple("Set up Gemini", "Save a key under Gemini API key below, then select Gemini to enable automatic cloud processing.", "OK")
        }
        AlertDialog(
            onDismissRequest = { dialog = null }, title = { Text(title) },
            text = { Text(body, Modifier.verticalScroll(rememberScrollState())) },
            dismissButton = {
                if (pending != SetupDialog.NEED_KEY && pending != SetupDialog.NEED_MODEL)
                    TextButton(onClick = { dialog = null }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    dialog = null
                    when (pending) {
                        SetupDialog.ENABLE_CLOUD -> setMode(Mode.GEMINI)
                        SetupDialog.ENABLE_LOCAL -> setMode(Mode.GEMMA)
                        SetupDialog.REPLACE_MODEL -> chooseModel()
                        SetupDialog.REMOVE_MODEL -> model.run(UiJob.REMOVE, "Couldn't remove the model. Please retry.", "Model removed") {
                            Settings.removeModel(it)
                        }
                        SetupDialog.CLEAR_KEY -> model.run(UiJob.KEY, "Couldn't clear the key. Please retry.", "API key cleared") {
                            Settings.saveKey(it, "")
                        }
                        else -> Unit
                    }
                }) { Text(action) }
            }
        )
    }
}

@Composable
private fun SectionHeading(text: String) {
    HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Muted.copy(alpha = .2f))
    Text(text, Modifier.semantics { heading() }, color = Paper, letterSpacing = (-.4).sp,
        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupActions(
    label: String, enabled: Boolean, onAction: () -> Unit,
    removeLabel: String?, onRemove: () -> Unit, canSave: Boolean = true
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(enabled = enabled && canSave, onClick = onAction,
            colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink)) {
            Text(label)
        }
        if (removeLabel != null) {
            TextButton(enabled = enabled, onClick = onRemove,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(removeLabel)
            }
        }
    }
}

@Composable
private fun KeyEditor(saved: Boolean, enabled: Boolean, onClear: () -> Unit, onSave: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    if (saved) Text("Key saved on this phone", style = MaterialTheme.typography.labelLarge, color = Mint)
    OutlinedTextField(
        value = input, onValueChange = { input = it }, singleLine = true, enabled = enabled,
        label = { Text(if (saved) "New API key" else "API key") },
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Mint, focusedLabelColor = Mint,
            unfocusedBorderColor = Muted.copy(alpha = .5f), unfocusedLabelColor = Muted, cursorColor = Mint),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    if (visible) "Hide key" else "Show key")
            }
        }
    )
    SetupActions(
        label = if (saved) "Replace key" else "Save key",
        enabled = enabled, canSave = input.isNotBlank(),
        onAction = {
            onSave(input.trim())
            input = ""
            visible = false
        },
        removeLabel = if (saved) "Clear key" else null,
        onRemove = { input = ""; visible = false; onClear() }
    )
}

@Composable
internal fun ProcessNoteDialog(note: Note, model: PhoneUiModel, close: () -> Unit, settings: () -> Unit) {
    val options = model.options
    var choice by rememberSaveable { mutableStateOf(options?.mode?.takeUnless { it == Mode.MANUAL }) }
    val mode = choice
    val canRun = mode != null && options?.ready(mode) == true
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Process this recording") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose once for this recording. Analysis starts from the beginning and can replace existing text. Your automatic setting won’t change.")
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (candidate in listOf(Mode.GEMMA, Mode.GEMINI)) {
                        ModeChoice(candidate, candidate == choice, options?.ready(candidate) == true, !note.busy) {
                            choice = candidate
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        confirmButton = {
            Button(enabled = !note.busy && model.running == null && mode != null, onClick = {
                close()
                if (mode != null && canRun) {
                    model.run(UiJob.PROCESS, "Couldn't start analysis. Check your processing settings and retry.") {
                        Store.process(it, note.id, mode)
                    }
                } else settings()
            }) {
                Text(when {
                    mode == null -> "Choose a mode"
                    !canRun -> "Open settings"
                    mode == Mode.GEMINI -> "Send to Gemini"
                    else -> "Run on phone"
                })
            }
        }
    )
}
