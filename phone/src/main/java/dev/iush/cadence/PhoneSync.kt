package dev.iush.cadence

import android.content.Context
import androidx.work.WorkerParameters
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.tasks.await
import java.io.File

object PhoneSync {
    fun enqueue(context: Context) {
        SyncWorker.enqueue<PhoneTransferWorker>(context)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "cadence-reconcile", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PhoneTransferWorker>(1, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS).build()
        )
    }
}

class PhoneListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        if (events.any { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path?.startsWith(Wire.AUDIO) == true }) {
            PhoneSync.enqueue(this)
        }
    }
}

internal class PhoneTransferWorker(context: Context, params: WorkerParameters) : SyncWorker(context, params) {
    override suspend fun scan(client: DataClient) {
        Store.reconcile(applicationContext)
        // A serialized scan needs just one scratch file; recover it even after process death.
        val temp = File(applicationContext.cacheDir, "cadence-inbound.part")
        if (temp.exists()) check(temp.delete())
        val audio = Wire.items(client, Wire.AUDIO)
        if (audio.isEmpty()) return
        val acknowledged = Wire.items(client, Wire.ACK).mapTo(mutableSetOf()) { it.stamp }
        for (item in audio) {
            val stamp = item.stamp
            if (stamp in acknowledged) continue
            transfer {
                try {
                    val response = client.getFdForAsset(checkNotNull(item.asset)).await()
                    try {
                        checkNotNull(response.inputStream).use { input ->
                            temp.outputStream().use { stamp.copyVerified(input, it) }
                        }
                    } finally {
                        response.release()
                    }
                    // On replay Store.receive is idempotent, including after a local deletion.
                    // Reject reuse of an existing UUID even for a same-length different file.
                    val existing = File(Store.folder(applicationContext, stamp.id), "audio.aac")
                    if (existing.isFile) check(Wire.stamp(stamp.id, stamp.started, existing) == stamp)
                    Store.receive(applicationContext, stamp.id, stamp.started, temp)
                    Wire.put(client, stamp)
                    acknowledged.add(stamp)
                    true
                } finally {
                    if (temp.exists()) check(temp.delete())
                }
            }
        }
    }
}
