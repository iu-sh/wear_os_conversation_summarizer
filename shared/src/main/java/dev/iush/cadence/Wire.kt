package dev.iush.cadence

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal object Wire {
    const val AUDIO = "/cadence/audio/"
    const val ACK = "/cadence/ack/"
    private const val ASSET = "aac"
    private const val MAX_BYTES = 64L * 1024 * 1024 // 90 min at 48 kb/s is about 32 MB.
    private val uuid = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val sha256 = Regex("[0-9a-f]{64}")

    fun validId(id: String) = uuid.matches(id)

    // Equality is the acknowledgement check. Never match on the path alone.
    data class Stamp(val id: String, val started: Long, val size: Long, val digest: String) {
        init {
            require(validId(id) && started > 0 && size in 1..MAX_BYTES && sha256.matches(digest))
        }

        fun copyVerified(input: InputStream, output: OutputStream) {
            check(hash(input, size, output) == digest)
        }
    }

    fun stamp(id: String, started: Long, file: File): Stamp {
        val size = file.length()
        return Stamp(id, started, size, file.inputStream().use { hash(it, size) })
    }

    private fun hash(input: InputStream, expected: Long, output: OutputStream? = null): String {
        require(expected in 1..MAX_BYTES)
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(64 * 1024)
        var remaining = expected
        while (true) {
            val n = input.read(bytes)
            if (n == -1) break
            check(n > 0 && n <= remaining)
            remaining -= n
            md.update(bytes, 0, n)
            output?.write(bytes, 0, n)
        }
        check(remaining == 0L)
        return md.digest().toHexString()
    }

    data class Item(val uri: Uri, val stamp: Stamp, val asset: Asset?, val published: Long)

    suspend fun items(client: DataClient, prefix: String): List<Item> = withContext(NonCancellable) {
        val uri = Uri.parse("wear://*$prefix")
        val buffer = client.getDataItems(uri, DataClient.FILTER_PREFIX).await()
        try {
            buffer.mapNotNull { item ->
                val path = item.uri.encodedPath ?: return@mapNotNull null
                val id = path.removePrefix(prefix)
                if (!validId(id) || path != prefix + id) return@mapNotNull null
                try {
                    val map = DataMapItem.fromDataItem(item).dataMap
                    if (map.getString("id") != id) return@mapNotNull null
                    val stamp = Stamp(id, map.getLong("started"), map.getLong("size"),
                        map.getString("sha256").orEmpty())
                    Item(item.uri, stamp, map.getAsset(ASSET), map.getLong("published"))
                } catch (_: RuntimeException) {
                    null // A malformed or incompatible item must not block the rest of the inbox.
                }
            }
        } finally {
            buffer.release()
        }
    }

    suspend fun put(client: DataClient, stamp: Stamp, audio: Asset? = null) {
        val path = if (audio == null) ACK else AUDIO
        val request = PutDataMapRequest.create(path + stamp.id)
        with(request.dataMap) {
            putString("id", stamp.id)
            putLong("started", stamp.started)
            putLong("size", stamp.size)
            putString("sha256", stamp.digest)
            if (audio != null) {
                putAsset(ASSET, audio)
                // Refresh the same path occasionally to wake a phone that missed DATA_CHANGED.
                putLong("published", System.currentTimeMillis())
            }
        }
        client.putDataItem(request.asPutDataRequest().setUrgent()).await()
    }
}

// A fresh event must wake even a backed-off scan. REPLACE can overlap cancellation,
// so serialize scans and finish the current file transaction before releasing the lock.
internal abstract class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        private val lock = Mutex()

        inline fun <reified W : SyncWorker> enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<W>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniqueWork("cadence-transfer", ExistingWorkPolicy.REPLACE, request)
        }
    }

    private var retry = false
    protected abstract suspend fun scan(client: DataClient)

    protected suspend fun transfer(block: suspend () -> Boolean) {
        currentCoroutineContext().ensureActive()
        try {
            if (!withContext(NonCancellable) { block() }) retry = true
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            retry = true
        }
    }

    final override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                scan(Wearable.getDataClient(applicationContext))
                if (retry) Result.retry() else Result.success()
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                Result.retry()
            }
        }
    }
}
