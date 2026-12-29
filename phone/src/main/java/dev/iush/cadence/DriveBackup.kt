package dev.iush.cadence

import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
private const val ROOT_FOLDER_NAME = "Cadence"
private const val APP_ID_VALUE = "dev.iush.cadence"

private const val PROP_ROLE = "cadenceRole"
private const val PROP_APP = "cadenceApp"
private const val PROP_NOTE_ID = "cadenceNoteId"
private const val PROP_FILE_NAME = "cadenceFileName"
private const val PROP_SHA256 = "cadenceSha256"

private const val MULTIPART_THRESHOLD_BYTES = 512L * 1024L
private const val RESUMABLE_CHUNK_BYTES = 512 * 1024
private const val CONNECT_TIMEOUT_MS = 20_000
private const val READ_TIMEOUT_MS = 60_000

private data class DriveBackupSummary(
    val uploaded: Int,
    val updated: Int,
    val unchanged: Int
) {
    fun formatSummary(): String {
        val parts = buildList {
            if (uploaded > 0) add("$uploaded uploaded")
            if (updated > 0) add("$updated updated")
            if (unchanged > 0) add("$unchanged unchanged")
        }
        return if (parts.isEmpty()) "All files up to date" else parts.joinToString(" · ")
    }
}

private data class LocalBackupFile(
    val fileName: String,
    val file: File,
    val mimeType: String
)

private data class RemoteDriveFile(
    val id: String,
    val name: String,
    val fileNameKey: String?,
    val sha256: String?
)

private class DriveUnauthorizedException : Exception("Google Drive authorization expired.")

private class DriveApiException(
    val httpCode: Int,
    val reason: String?
) : Exception("Drive API error $httpCode")

/** The surrounding export dialog owns this operation. Dismissing it cancels the scope. */
@Composable
fun DriveBackupButton(note: Note) {
    val context = LocalContext.current
    val auth = remember(context) { Identity.getAuthorizationClient(context) }
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var awaitingConsent by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Float?>(null) }

    fun perform(action: suspend () -> Unit) {
        if (job != null || note.busy) return
        // Launch lazily so even an immediate authorization failure clears the correct job.
        val pending = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                action()
            } catch (e: CancellationException) {
                message = "Stopped. Documents already sent remain on Drive."
                throw e
            } catch (e: ApiException) {
                message = mapAuthException(e)
            } catch (e: DriveApiException) {
                message = mapDriveApiError(e)
            } catch (e: IOException) {
                message = mapNetworkError(e)
            } catch (_: Exception) {
                message = "Backup failed. Check Google Play services, OAuth setup and network access."
            } finally {
                job = null
                progress = null
            }
        }
        job = pending
        pending.start()
    }

    suspend fun upload(token: String?) {
        if (token.isNullOrBlank()) {
            message = "Drive access unavailable. Check OAuth setup and try again."
            return
        }
        try {
            val summary = withContext(Dispatchers.IO) {
                backupNoteToDrive(context.applicationContext, note, token) { status, fraction ->
                    withContext(Dispatchers.Main) { message = status; progress = fraction }
                }
            }
            message = "Drive · " + summary.formatSummary()
        } catch (_: DriveUnauthorizedException) {
            clearCachedToken(auth, token)
            message = "Drive authorization expired. Back up again to reconnect."
        }
    }

    val authorize = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (!awaitingConsent) return@rememberLauncherForActivityResult
        awaitingConsent = false
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) message = "Drive access cancelled."
        else perform { upload(auth.getAuthorizationResultFromIntent(data).accessToken) }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (job != null) {
            if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { progress ?: 0f }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = { job?.cancel() }) { Text("Stop backup") }
        } else {
            OutlinedButton(onClick = { confirm = true }, enabled = !note.busy && !awaitingConsent,
                modifier = Modifier.fillMaxWidth()) { Text("Back up to Google Drive") }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Back up this conversation?") },
        text = { Text("Send audio, metadata and available notes to a Cadence folder on Google Drive. " +
            "This one-way backup updates app-created files, does not encrypt them separately, and never deletes Drive copies.") },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        confirmButton = {
            Button(onClick = {
                confirm = false
                perform {
                    message = "Connecting to Drive…"
                    val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE))).build()
                    val result = auth.authorize(request).await()
                    if (result.hasResolution()) {
                        val intent = requireNotNull(result.pendingIntent)
                        authorize.launch(IntentSenderRequest.Builder(intent.intentSender).build())
                        awaitingConsent = true
                    } else upload(result.accessToken)
                }
            }) { Text("Back up now") }
        }
    )
}

private suspend fun clearCachedToken(authClient: AuthorizationClient, token: String) {
    try {
        authClient.clearToken(
            ClearTokenRequest.builder()
                .setToken(token)
                .build()
        ).await()
    } catch (_: Exception) {
        // Best-effort cache eviction before re-authorization.
    }
}

private suspend fun backupNoteToDrive(
    context: Context,
    note: Note,
    accessToken: String,
    onProgress: suspend (String, Float?) -> Unit
): DriveBackupSummary {
    val files = collectLocalBackupFiles(context, note)
    check(files.isNotEmpty()) { "No local files found for this note to back up." }

    currentCoroutineContext().ensureActive()
    onProgress("Locating Cadence folder in Google Drive…", null)
    val rootFolderId = ensureRootFolder(accessToken)

    currentCoroutineContext().ensureActive()
    onProgress("Preparing note folder in Google Drive…", null)
    val noteFolderId = ensureNoteFolder(accessToken, rootFolderId, note)

    currentCoroutineContext().ensureActive()
    onProgress("Checking existing backed-up files…", null)
    val remoteFiles = listNoteFiles(accessToken, noteFolderId, note.id)

    val totalBytes = files.sumOf { it.file.length().coerceAtLeast(1L) }.coerceAtLeast(1L)
    var completedBytes = 0L
    var uploadedCount = 0
    var updatedCount = 0
    var unchangedCount = 0

    for ((index, spec) in files.withIndex()) {
        currentCoroutineContext().ensureActive()
        val fileBytes = spec.file.length().coerceAtLeast(1L)
        val baseFraction = completedBytes.toFloat() / totalBytes.toFloat()
        onProgress("Checking ${spec.fileName} (${index + 1}/${files.size})…", baseFraction)

        val localSha = sha256Hex(spec.file)
        val existing = remoteFiles[spec.fileName]
        if (existing != null && existing.sha256 == localSha) {
            unchangedCount++
            completedBytes += fileBytes
            onProgress(
                "${spec.fileName} unchanged (${index + 1}/${files.size})",
                completedBytes.toFloat() / totalBytes.toFloat()
            )
            continue
        }

        val actionLabel = if (existing == null) "Uploading" else "Updating"
        onProgress("$actionLabel ${spec.fileName} (${index + 1}/${files.size})…", baseFraction)
        uploadOrUpdateFile(
            token = accessToken,
            noteId = note.id,
            noteFolderId = noteFolderId,
            spec = spec,
            localSha256 = localSha,
            existingFileId = existing?.id,
            onFileBytes = { sent, total ->
                val current = completedBytes + sent.coerceAtMost(total)
                val fraction = current.toFloat() / totalBytes.toFloat()
                val pct = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(0, 100) else 100
                onProgress("$actionLabel ${spec.fileName} ($pct%)…", fraction)
            }
        )

        if (existing == null) uploadedCount++ else updatedCount++
        completedBytes += fileBytes
    }

    return DriveBackupSummary(
        uploaded = uploadedCount,
        updated = updatedCount,
        unchanged = unchangedCount
    )
}

private fun collectLocalBackupFiles(context: Context, note: Note): List<LocalBackupFile> {
    val folder = Store.folder(context, note.id)
    val texts = Store.texts(folder)
    val allowed = listOf(
        "audio.aac" to "audio/aac",
        "metadata.json" to "application/json",
        "transcript.txt" to "text/plain",
        "summary.txt" to "text/plain",
        "actions.txt" to "text/plain"
    )
    val collected = mutableListOf<LocalBackupFile>()
    for ((name, mimeType) in allowed) {
        val candidate = File(if (name.endsWith(".txt")) texts else folder, name)
        if (candidate.exists() && candidate.isFile) {
            collected.add(LocalBackupFile(name, candidate, mimeType))
        } else if (name == "audio.aac" && note.audio.exists() && note.audio.isFile) {
            collected.add(LocalBackupFile(name, note.audio, mimeType))
        }
    }
    check(collected.any { it.fileName == "audio.aac" } && collected.any { it.fileName == "metadata.json" })
    return collected
}

private suspend fun ensureRootFolder(token: String): String {
    val query = "'root' in parents and mimeType = '$FOLDER_MIME_TYPE' and trashed = false " +
        "and appProperties has { key='$PROP_ROLE' and value='root' }"
    val existing = queryFolders(token, query).firstOrNull()
    if (existing != null) return existing.id

    val body = JSONObject().apply {
        put("name", ROOT_FOLDER_NAME)
        put("mimeType", FOLDER_MIME_TYPE)
        put("parents", JSONArray().put("root"))
        put(
            "appProperties",
            JSONObject().apply {
                put(PROP_ROLE, "root")
                put(PROP_APP, APP_ID_VALUE)
            }
        )
    }
    val created = executeJsonRequest(
        url = "$DRIVE_FILES_URL?fields=id,name",
        method = "POST",
        methodOverride = null,
        token = token,
        body = body
    )
    return created.getString("id")
}

private suspend fun ensureNoteFolder(token: String, rootFolderId: String, note: Note): String {
    val desiredName = buildNoteFolderName(note)
    val safeParent = escapeQueryValue(rootFolderId)
    val safeNoteId = escapeQueryValue(note.id)
    val query = "'$safeParent' in parents and mimeType = '$FOLDER_MIME_TYPE' and trashed = false " +
        "and appProperties has { key='$PROP_ROLE' and value='note' } " +
        "and appProperties has { key='$PROP_NOTE_ID' and value='$safeNoteId' }"
    val existing = queryFolders(token, query).firstOrNull()
    if (existing != null) {
        if (existing.name != desiredName) {
            val patchBody = JSONObject().apply { put("name", desiredName) }
            executeJsonRequest(
                url = "$DRIVE_FILES_URL/${urlEncode(existing.id)}?fields=id,name",
                method = "POST",
                methodOverride = "PATCH",
                token = token,
                body = patchBody
            )
        }
        return existing.id
    }

    val body = JSONObject().apply {
        put("name", desiredName)
        put("mimeType", FOLDER_MIME_TYPE)
        put("parents", JSONArray().put(rootFolderId))
        put(
            "appProperties",
            JSONObject().apply {
                put(PROP_ROLE, "note")
                put(PROP_NOTE_ID, note.id)
            }
        )
    }
    val created = executeJsonRequest(
        url = "$DRIVE_FILES_URL?fields=id,name",
        method = "POST",
        methodOverride = null,
        token = token,
        body = body
    )
    return created.getString("id")
}

private suspend fun queryFolders(token: String, query: String): List<RemoteDriveFile> {
    val url = "$DRIVE_FILES_URL?spaces=drive&orderBy=${urlEncode("createdTime asc")}" +
        "&pageSize=10&fields=${urlEncode("files(id,name,appProperties)")}&q=${urlEncode(query)}"
    val json = executeJsonRequest(
        url = url,
        method = "GET",
        methodOverride = null,
        token = token,
        body = null
    )
    return parseDriveFilesArray(json.optJSONArray("files"))
}

private suspend fun listNoteFiles(token: String, noteFolderId: String, noteId: String): Map<String, RemoteDriveFile> {
    val safeParent = escapeQueryValue(noteFolderId)
    val query = "'$safeParent' in parents and trashed = false and mimeType != '$FOLDER_MIME_TYPE' " +
        "and appProperties has { key='$PROP_NOTE_ID' and value='${escapeQueryValue(noteId)}' }"
    val result = linkedMapOf<String, RemoteDriveFile>()
    var pageToken: String? = null
    do {
        currentCoroutineContext().ensureActive()
        val pagePart = pageToken?.let { "&pageToken=${urlEncode(it)}" }.orEmpty()
        val url = "$DRIVE_FILES_URL?spaces=drive&pageSize=100" +
            "&fields=${urlEncode("nextPageToken,files(id,name,appProperties,sha256Checksum)")}" +
            "&q=${urlEncode(query)}$pagePart"
        val json = executeJsonRequest(
            url = url,
            method = "GET",
            methodOverride = null,
            token = token,
            body = null
        )
        for (file in parseDriveFilesArray(json.optJSONArray("files"))) {
            val key = file.fileNameKey ?: continue
            result.putIfAbsent(key, file)
        }
        pageToken = nonBlankJsonString(json, "nextPageToken")
    } while (pageToken != null)
    return result
}

private fun parseDriveFilesArray(array: JSONArray?): List<RemoteDriveFile> {
    if (array == null) return emptyList()
    val items = ArrayList<RemoteDriveFile>(array.length())
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val id = nonBlankJsonString(obj, "id") ?: continue
        val name = nonBlankJsonString(obj, "name").orEmpty()
        val props = obj.optJSONObject("appProperties")
        items.add(
            RemoteDriveFile(
                id = id,
                name = name,
                fileNameKey = props?.let { nonBlankJsonString(it, PROP_FILE_NAME) },
                sha256 = nonBlankJsonString(obj, "sha256Checksum")
            )
        )
    }
    return items
}

private fun nonBlankJsonString(obj: JSONObject, key: String): String? {
    if (obj.isNull(key)) return null
    return obj.optString(key).takeIf { it.isNotBlank() }
}

private suspend fun uploadOrUpdateFile(
    token: String,
    noteId: String,
    noteFolderId: String,
    spec: LocalBackupFile,
    localSha256: String,
    existingFileId: String?,
    onFileBytes: suspend (Long, Long) -> Unit
) {
    val metadata = JSONObject().apply {
        put("name", spec.fileName)
        if (existingFileId == null) {
            put("parents", JSONArray().put(noteFolderId))
        }
        put(
            "appProperties",
            JSONObject().apply {
                put(PROP_NOTE_ID, noteId)
                put(PROP_FILE_NAME, spec.fileName)
                put(PROP_SHA256, localSha256)
            }
        )
    }
    val length = spec.file.length()
    if (length <= MULTIPART_THRESHOLD_BYTES) {
        uploadMultipart(token, metadata, spec, existingFileId, onFileBytes)
    } else {
        uploadResumable(token, metadata, spec, existingFileId, onFileBytes)
    }
}

private suspend fun uploadMultipart(
    token: String,
    metadata: JSONObject,
    spec: LocalBackupFile,
    existingFileId: String?,
    onFileBytes: suspend (Long, Long) -> Unit
) {
    currentCoroutineContext().ensureActive()
    val boundary = "cadence-${UUID.randomUUID()}"
    val header = ("--$boundary\r\n" +
        "Content-Type: application/json; charset=UTF-8\r\n\r\n" +
        metadata.toString() +
        "\r\n--$boundary\r\n" +
        "Content-Type: ${spec.mimeType}\r\n\r\n").toByteArray(StandardCharsets.UTF_8)
    val footer = "\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8)
    val fileLen = spec.file.length()
    val totalLen = header.size.toLong() + fileLen + footer.size.toLong()

    val endpoint = if (existingFileId == null) {
        "$DRIVE_UPLOAD_URL?uploadType=multipart&fields=id"
    } else {
        "$DRIVE_UPLOAD_URL/${urlEncode(existingFileId)}?uploadType=multipart&fields=id"
    }

    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        requestMethod = "POST"
        if (existingFileId != null) {
            setRequestProperty("X-HTTP-Method-Override", "PATCH")
        }
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        doOutput = true
        setFixedLengthStreamingMode(totalLen)
    }

    try {
        conn.outputStream.use { out ->
            out.write(header)
            val buffer = ByteArray(8192)
            var sent = 0L
            var lastReported = 0L
            FileInputStream(spec.file).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    sent += read
                    if (sent - lastReported >= 65_536L) {
                        lastReported = sent
                        onFileBytes(sent, fileLen)
                    }
                }
            }
            out.write(footer)
            out.flush()
        }
        onFileBytes(fileLen, fileLen)
        val status = conn.responseCode
        if (status !in 200..299) {
            throw parseDriveHttpError(status, conn.errorStream)
        }
        conn.inputStream.use { it.readBytes() }
    } finally {
        conn.disconnect()
    }
}

private suspend fun uploadResumable(
    token: String,
    metadata: JSONObject,
    spec: LocalBackupFile,
    existingFileId: String?,
    onFileBytes: suspend (Long, Long) -> Unit
) {
    val fileLen = spec.file.length()
    val initEndpoint = if (existingFileId == null) {
        "$DRIVE_UPLOAD_URL?uploadType=resumable&fields=id"
    } else {
        "$DRIVE_UPLOAD_URL/${urlEncode(existingFileId)}?uploadType=resumable&fields=id"
    }

    val sessionUri = initiateResumableSession(
        endpoint = initEndpoint,
        isUpdate = existingFileId != null,
        token = token,
        metadata = metadata,
        mimeType = spec.mimeType,
        totalBytes = fileLen
    )

    val buffer = ByteArray(RESUMABLE_CHUNK_BYTES)
    var offset = 0L
    FileInputStream(spec.file).use { input ->
        while (offset < fileLen) {
            currentCoroutineContext().ensureActive()
            val toRead = minOf(RESUMABLE_CHUNK_BYTES.toLong(), fileLen - offset).toInt()
            val chunkSize = readFully(input, buffer, toRead)
            if (chunkSize != toRead) throw IOException()

            val endInclusive = offset + chunkSize - 1L
            val conn = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "PUT"
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", spec.mimeType)
                setRequestProperty("Content-Range", "bytes $offset-$endInclusive/$fileLen")
                doOutput = true
                setFixedLengthStreamingMode(chunkSize.toLong())
            }
            try {
                conn.outputStream.use { out ->
                    out.write(buffer, 0, chunkSize)
                    out.flush()
                }
                val status = conn.responseCode
                when (status) {
                    in 200..299 -> {
                        conn.inputStream.use { it.readBytes() }
                        onFileBytes(fileLen, fileLen)
                        return
                    }
                    308 -> {
                        val rangeHeader = conn.getHeaderField("Range")
                        val acceptedEnd = parseRangeEnd(rangeHeader)
                        if (acceptedEnd != endInclusive || endInclusive + 1L == fileLen) throw IOException()
                        offset = endInclusive + 1L
                        onFileBytes(offset, fileLen)
                    }
                    else -> throw parseDriveHttpError(status, conn.errorStream)
                }
            } finally {
                conn.disconnect()
            }
        }
    }
}

private suspend fun initiateResumableSession(
    endpoint: String,
    isUpdate: Boolean,
    token: String,
    metadata: JSONObject,
    mimeType: String,
    totalBytes: Long
): String {
    currentCoroutineContext().ensureActive()
    val payload = metadata.toString().toByteArray(StandardCharsets.UTF_8)
    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        requestMethod = "POST"
        if (isUpdate) {
            setRequestProperty("X-HTTP-Method-Override", "PATCH")
        }
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        setRequestProperty("X-Upload-Content-Type", mimeType)
        setRequestProperty("X-Upload-Content-Length", totalBytes.toString())
        doOutput = true
        setFixedLengthStreamingMode(payload.size.toLong())
    }
    try {
        conn.outputStream.use { it.write(payload) }
        val status = conn.responseCode
        if (status !in 200..299) {
            throw parseDriveHttpError(status, conn.errorStream)
        }
        val location = conn.getHeaderField("Location")
        if (location.isNullOrBlank()) {
            throw IOException("Missing resumable upload Location header.")
        }
        conn.inputStream.use { it.readBytes() }
        val endpointUrl = URL(location)
        if (endpointUrl.protocol != "https" || endpointUrl.host != "www.googleapis.com" ||
            endpointUrl.port !in listOf(-1, 443) || endpointUrl.userInfo != null) throw IOException()
        return location
    } finally {
        conn.disconnect()
    }
}

private suspend fun executeJsonRequest(
    url: String,
    method: String,
    methodOverride: String?,
    token: String,
    body: JSONObject?
): JSONObject {
    currentCoroutineContext().ensureActive()
    val payload = body?.toString()?.toByteArray(StandardCharsets.UTF_8)
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        requestMethod = method
        if (methodOverride != null) {
            setRequestProperty("X-HTTP-Method-Override", methodOverride)
        }
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Accept", "application/json")
        if (payload != null) {
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            doOutput = true
            setFixedLengthStreamingMode(payload.size.toLong())
        }
    }
    try {
        if (payload != null) {
            conn.outputStream.use { it.write(payload) }
        }
        val status = conn.responseCode
        if (status !in 200..299) {
            throw parseDriveHttpError(status, conn.errorStream)
        }
        val responseText = conn.inputStream.use { stream ->
            String(stream.readBytes(), StandardCharsets.UTF_8)
        }
        return if (responseText.isBlank()) JSONObject() else JSONObject(responseText)
    } finally {
        conn.disconnect()
    }
}

private fun parseDriveHttpError(status: Int, errorStream: InputStream?): Exception {
    if (status == 401) return DriveUnauthorizedException()
    val reason = try {
        val raw = errorStream?.use { String(it.readBytes(), StandardCharsets.UTF_8) }.orEmpty()
        if (raw.isBlank()) {
            null
        } else {
            val errorObj = JSONObject(raw).optJSONObject("error")
            errorObj?.optJSONArray("errors")
                ?.optJSONObject(0)
                ?.optString("reason")
                ?.takeIf { it.isNotBlank() }
        }
    } catch (_: Exception) {
        null
    }
    return DriveApiException(httpCode = status, reason = reason)
}

private fun parseRangeEnd(rangeHeader: String?): Long? {
    if (rangeHeader.isNullOrBlank()) return null
    val match = Regex("bytes=\\d+-(\\d+)").find(rangeHeader) ?: return null
    return match.groupValues[1].toLongOrNull()
}

private fun readFully(input: InputStream, buffer: ByteArray, length: Int): Int {
    var totalRead = 0
    while (totalRead < length) {
        val read = input.read(buffer, totalRead, length - totalRead)
        if (read < 0) break
        totalRead += read
    }
    return totalRead
}

private fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    FileInputStream(file).use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun buildNoteFolderName(note: Note): String {
    val shortId = note.id.take(8).ifBlank { "note" }
    val cleanTitle = note.title
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")
    val base = if (cleanTitle.isNotBlank()) {
        cleanTitle.take(64).trim()
    } else {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US)
        "Recording ${formatter.format(Date(note.started))}"
    }
    return "$base ($shortId)"
}

private fun escapeQueryValue(value: String): String =
    value.replace("\\", "\\\\").replace("'", "\\'")

private fun urlEncode(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name())

private fun mapAuthException(e: ApiException): String {
    return when (e.statusCode) {
        CommonStatusCodes.CANCELED -> "Google Drive authorization was cancelled."
        CommonStatusCodes.NETWORK_ERROR ->
            "Network unavailable while contacting Google Drive sign-in. Check your connection and try again."
        CommonStatusCodes.DEVELOPER_ERROR,
        12500 ->
            "Google Drive OAuth is not configured for this build (package $APP_ID_VALUE). " +
                "Register an Android OAuth 2.0 client with this build's SHA-1 fingerprint and " +
                "enable the Google Drive API in Google Cloud Console."
        CommonStatusCodes.API_NOT_CONNECTED ->
            "Google Play services is unavailable or needs updating to authorize Google Drive."
        CommonStatusCodes.SIGN_IN_REQUIRED ->
            "Sign in to a Google account on this device and try again."
        else -> {
            val detail = e.statusCode
            "Google Drive authorization failed (code $detail). Verify your Google account and OAuth setup."
        }
    }
}

private fun mapDriveApiError(e: DriveApiException): String {
    return when (e.reason) {
        "accessNotConfigured" ->
            "The Google Drive API is not enabled for this app's Google Cloud project. Enable Google Drive API in Cloud Console."
        "storageQuotaExceeded" ->
            "Your Google Drive storage is full. Free up space and try backing up again."
        "insufficientFilePermissions", "insufficientPermissions" ->
            "Google Drive did not grant file access. Tap Back up to authorize again."
        "rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded" ->
            "Google Drive request limit reached. Please wait a moment and try again."
        else -> when (e.httpCode) {
            403 -> "Google Drive rejected the request (403). Check Google Drive permissions or OAuth API setup."
            404 -> "Google Drive folder was not found. Tap Back up to recreate the Cadence backup folder."
            in 500..599 -> "Google Drive is temporarily unavailable (${e.httpCode}). Try again shortly."
            else -> "Google Drive returned HTTP ${e.httpCode}. Please try again."
        }
    }
}

private fun mapNetworkError(e: IOException): String {
    return when (e) {
        is UnknownHostException ->
            "Cannot reach Google Drive. Check your internet connection and try again."
        is SocketTimeoutException ->
            "Google Drive upload timed out. Check your connection and try again."
        else ->
            "Network error while uploading to Google Drive. Tap Back up to retry."
    }
}
