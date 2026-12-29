package dev.iush.cadence

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.concurrent.TimeUnit

data class WatchEntry(val id: String, val started: Long, val delivered: Boolean)

object WatchSync {
    fun enqueue(context: Context) = SyncWorker.enqueue<WatchTransferWorker>(context)

    fun history(context: Context): List<WatchEntry> = history(context.filesDir)

    internal fun history(root: File): List<WatchEntry> {
        // Snapshot pending first: the worker commits the dated receipt before unlinking audio.
        val entries = outbox(root).associate { file ->
            val id = file.nameWithoutExtension
            id to WatchEntry(id, file.lastModified(), false)
        }.toMutableMap()
        for (name in File(root, "delivered").list().orEmpty()) {
            val id = name.substringBefore('.')
            val started = name.substringAfter('.', "").toLongOrNull() ?: continue
            if (Wire.validId(id) && started > 0) entries[id] = WatchEntry(id, started, true)
        }
        return entries.values.sortedByDescending { it.started }
    }

    internal fun outbox(root: File): List<File> {
        val dir = File(root, "outbox")
        if (!dir.exists()) return emptyList()
        return checkNotNull(dir.listFiles()).filter {
            it.isFile && it.extension == "aac" && Wire.validId(it.nameWithoutExtension)
        }
    }
}

class WatchListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        if (events.any { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path?.startsWith(Wire.ACK) == true }) {
            WatchSync.enqueue(this)
        }
    }
}

internal class WatchTransferWorker(context: Context, params: WorkerParameters) : SyncWorker(context, params) {
    override suspend fun scan(client: DataClient) {
        val root = applicationContext.filesDir
        val pending = WatchSync.outbox(root).associateBy { it.nameWithoutExtension }
        val receipts = File(root, "delivered")
        val acks = Wire.items(client, Wire.ACK).groupBy { it.stamp }
        val ackIds = acks.keys.mapTo(mutableSetOf()) { it.id }
        val audio = if (pending.isEmpty()) emptyMap() else Wire.items(client, Wire.AUDIO).groupBy { it.stamp.id }
        val now = System.currentTimeMillis()
        val refreshAfter = TimeUnit.HOURS.toMillis(6)

        for ((id, file) in pending) transfer {
            val started = file.lastModified()
            val published = audio[id].orEmpty()
            // Finalized files are immutable. Avoid rehashing hours of queued audio on each
            // wake-up, but always rehash before trusting an ACK or publishing an Asset.
            val recent = published.filter {
                it.asset != null && it.stamp.started == started && it.stamp.size == file.length() &&
                    now - it.published in 0L until refreshAfter
            }
            if (id !in ackIds && recent.isNotEmpty()) return@transfer false
            val stamp = Wire.stamp(id, started, file)
            val matches = acks[stamp]
            if (matches == null) {
                if (recent.none { it.stamp == stamp }) {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                        Wire.put(client, stamp, Asset.createFromFd(checkNotNull(fd)))
                    }
                }
                // A local Data Layer write is not delivery. Back off and rescan for lost events.
                false
            } else {
                // Delete only exact, matching items, never the whole prefix (other watches).
                for (item in published) if (item.stamp == stamp) client.deleteDataItems(item.uri).await()
                check(receipts.isDirectory || receipts.mkdirs())
                val receipt = File(receipts, "$id.${stamp.started}")
                check(receipt.createNewFile() || receipt.isFile)
                check(file.delete())
                for (ack in matches) client.deleteDataItems(ack.uri).await()
                true
            }
        }

        // Crash after local deletion, or a duplicate ACK arriving after cleanup.
        for ((stamp, matches) in acks) {
            if (stamp.id !in pending && File(receipts, "${stamp.id}.${stamp.started}").isFile) transfer {
                for (ack in matches) client.deleteDataItems(ack.uri).await()
                true
            }
        }
    }
}
