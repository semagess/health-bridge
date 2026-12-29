package de.gessm.healthbridge

import android.util.Log
import de.gessm.healthbridge.core.AppState
import de.gessm.healthbridge.core.BridgeEngine
import de.gessm.healthbridge.core.Feed
import de.gessm.healthbridge.core.Protocol
import de.gessm.healthbridge.data.BridgeDb
import de.gessm.healthbridge.health.SyncWorker
import io.rebble.pebblekit2.client.BasePebbleListenerService
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import io.rebble.pebblekit2.common.model.DataLogSession
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.ReceiveResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** The Pebble app binds this service when a watchapp that names the bridge sends data. */
class WatchListenerService : BasePebbleListenerService() {
    // The Pebble app unbinds right after each call. Work started here, such as sending entries
    // back to the watch, has to outlive that, so the scope belongs to the process.
    override val coroutineScope: CoroutineScope get() = processScope

    override suspend fun onDataLogReceived(
        watchappUUID: UUID,
        session: DataLogSession,
        data: ByteArray,
        itemsLeft: Long,
        watch: WatchIdentifier,
    ): ReceiveResult {
        // Other data logs of the same watchapp are none of our business, but must not be retried.
        if (session.tag != Protocol.TAG || session.itemSize != Protocol.ITEM_SIZE) return ReceiveResult.Ack
        return ingest(watchappUUID, watch, data)
    }

    override suspend fun onDataLogSessionFinished(
        watchappUUID: UUID,
        session: DataLogSession,
        watch: WatchIdentifier,
    ): ReceiveResult = ReceiveResult.Ack

    override suspend fun onMessageReceived(
        watchappUUID: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier,
    ): ReceiveResult {
        // Messages without our keys belong to the PebbleKit JS part of the watchapp. A NACK would
        // reach the watch as a failed send, so they are acknowledged.
        fun bytes(key: Long) = (data[key.toUInt()] as? PebbleDictionaryItem.Bytes)?.value
        bytes(Feed.KEY_ACK)?.let { Feed.parseAck(it) }?.let { ack ->
            val db = BridgeDb.get(this)
            db.acknowledge(watchappUUID.toString(), ack)
            coroutineScope.launch { Forwarder.deliver(this@WatchListenerService, watchappUUID.toString(), listOf(watch), false) }
        }
        bytes(Feed.KEY_SUBSCRIBE)?.let { Feed.parseSubscription(it) }?.let { types -> subscribe(watchappUUID, watch, types) }
        return bytes(Protocol.TAG)?.let { ingest(watchappUUID, watch, it) } ?: ReceiveResult.Ack
    }

    /** A watchapp that opens asks for entries of other sources. It needs the user's approval. */
    private fun subscribe(app: UUID, watch: WatchIdentifier, types: Set<Int>) {
        val db = BridgeDb.get(this)
        val state = db.touchApp(app.toString())
        db.subscribe(app.toString(), types)
        coroutineScope.launch {
            Forwarder.deliver(this@WatchListenerService, app.toString(), listOf(watch), answerEmpty = true)
            if (db.appName(app.toString()) == null) lookUpName(app, watch)?.let { db.setAppName(app.toString(), it) }
            if (state == AppState.WAITING) {
                Notifications.askForApproval(this@WatchListenerService, app.toString(), db.appName(app.toString()))
            }
        }
    }

    private fun ingest(app: UUID, watch: WatchIdentifier, data: ByteArray): ReceiveResult = try {
        val db = BridgeDb.get(this)
        val result = BridgeEngine(db).ingest(app.toString(), watch.value, data)
        if (result.appState != AppState.BLOCKED) {
            coroutineScope.launch { afterIngest(app, watch, result) }
        }
        ReceiveResult.Ack
    } catch (e: Exception) {
        Log.e("HealthBridge", "Could not store data", e)
        ReceiveResult.Nack // the Pebble app tries again
    }

    private suspend fun afterIngest(app: UUID, watch: WatchIdentifier, result: BridgeEngine.Result) {
        if (result.appState == AppState.ALLOWED) {
            SyncWorker.enqueue(this)
            if (result.stored > 0) Forwarder.offerToAll(this)
        }
        val db = BridgeDb.get(this)
        if (db.appName(app.toString()) == null) {
            lookUpName(app, watch)?.let { db.setAppName(app.toString(), it) }
        }
        if (result.appState == AppState.WAITING && result.stored > 0) {
            Notifications.askForApproval(this, app.toString(), db.appName(app.toString()))
        }
    }

    /** Only works while the watchapp is still open. */
    private suspend fun lookUpName(app: UUID, watch: WatchIdentifier): String? = try {
        withTimeoutOrNull(3_000) {
            DefaultPebbleInfoRetriever(this@WatchListenerService).getActiveApp(watch).firstOrNull()
        }?.takeIf { it.id == app }?.name
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("HealthBridge", "Could not look up the watchapp name", e)
        null
    }

    private companion object {
        val processScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
