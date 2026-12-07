package com.dsmobile.app.store

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dsmobile.app.DSMobileApplication
import com.dsmobile.app.crypto.SecureKeyStore
import com.dsmobile.app.network.ConnectionState
import com.dsmobile.app.network.RelayClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit

class BackgroundSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val WORK_NAME = "ds_mobile_periodic_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<BackgroundSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        val app = applicationContext as DSMobileApplication
        return app.relayAccess.withLock {
            // The relay allows one socket per device. Yield to the live connection.
            if (app.hasRelayClient) Result.success() else sync(app)
        }
    }

    private suspend fun sync(app: DSMobileApplication): Result {
        val keyStore = SecureKeyStore(applicationContext)
        val host = keyStore.loadPairedHost() ?: return Result.success()
        if (host.pendingPairingCode != null) return Result.success()
        val identity = keyStore.loadOrCreateIdentity()
        val cache = LocalCacheStore(applicationContext)
        val cached = cache.loadTeam(host.hostDeviceId)

        val connectedDeferred = CompletableDeferred<Boolean>()
        val client = RelayClient(
            identity = identity,
            host = host,
            onStateChange = { state ->
                when (state) {
                    is ConnectionState.Connected -> connectedDeferred.complete(true)
                    is ConnectionState.Failed -> connectedDeferred.complete(false)
                    else -> Unit
                }
            },
            onEvent = { _, _ -> },
            onPairingCompleted = {},
        )

        client.connect()
        try {
            val ok = withTimeoutOrNull(12_000L) { connectedDeferred.await() } ?: false
            if (!ok) return Result.retry()

            val payload = buildJsonObject {
                put("avatars", JsonPrimitive("ref"))
                cached?.revision?.let { put("since", JsonPrimitive(it)) }
                cached?.liveKey?.let { put("live", JsonPrimitive(it)) }
            }
            val res = withTimeoutOrNull(12_000L) { client.callBot("state", payload).jsonObject }
                ?: return Result.retry()
            if (app.hasRelayClient) return Result.success()
            if (res["ok"]?.jsonPrimitive?.booleanOrNull != true) return Result.success()
            val value = res["value"]?.jsonObject ?: return Result.success()

            val approvals = value["work"]?.jsonObject?.get("approvals")?.jsonArray
                ?: value["approvals"]?.jsonArray ?: emptyList()

            val readPrefs = applicationContext.getSharedPreferences("dsmobile_read_state", Context.MODE_PRIVATE)
            val unreadNames = mutableListOf<String>()
            value["bots"]?.jsonArray?.forEach { elem ->
                val obj = elem.jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return@forEach
                val lastAt = obj["lastAt"]?.jsonPrimitive?.doubleOrNull ?: return@forEach
                val readAt = Double.fromBits(readPrefs.getLong(id, 0L))
                if (lastAt > readAt) unreadNames.add(obj["name"]?.jsonPrimitive?.content ?: id)
            }

            if (approvals.isNotEmpty()) {
                val first = approvals.first().jsonObject["title"]?.jsonPrimitive?.content ?: "有新的权限审批"
                NotificationHelper.notify(applicationContext, 1001, "DS Bot 需要审批 (${approvals.size})", first)
            } else if (unreadNames.isNotEmpty()) {
                val names = unreadNames.take(3).joinToString("、")
                NotificationHelper.notify(applicationContext, 1002, "DS Bot 有新消息", "$names 发来了新回复")
            }
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Result.retry()
        } finally {
            client.disconnect()
        }
    }
}
