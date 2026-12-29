package de.gessm.healthbridge

import android.content.Context
import android.util.Log
import de.gessm.healthbridge.core.Feed
import de.gessm.healthbridge.data.BridgeDb
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Passes entries on to watchapps that asked for them. A watchapp only receives messages while it
 * is open, so it asks again every time it opens and then gets what it missed.
 */
object Forwarder {
    private fun now() = System.currentTimeMillis() / 1000

    /** With [answerEmpty], the watchapp also gets an answer when there is nothing new. */
    suspend fun deliver(context: Context, app: String, watches: List<WatchIdentifier>?, answerEmpty: Boolean) {
        val db = BridgeDb.get(context)
        val items = db.undelivered(app, now())
        if (items.isEmpty() && !answerEmpty) return
        val data = mapOf(Feed.KEY_ENTRIES.toUInt() to PebbleDictionaryItem.Bytes(Feed.encode(db.listId, items)))
        // The application context: a binding made with a service's context ends with that service,
        // and the Pebble app ends WatchListenerService right after each call.
        val sender = DefaultPebbleSender(context.applicationContext)
        try {
            val result = withTimeoutOrNull(10_000) { sender.sendDataToPebble(UUID.fromString(app), data, watches) }
            Log.d(TAG, "Sent ${items.size} entries to $app: $result")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not send entries to $app", e)
        } finally {
            // PebbleKit 1.3.2 throws here if it never got connected.
            runCatching { sender.close() }
        }
    }

    /** After new entries. Watchapps that are closed get them the next time they open. */
    suspend fun offerToAll(context: Context) {
        val db = BridgeDb.get(context)
        db.trimFeed(now())
        for (app in db.subscribers()) deliver(context, app, null, answerEmpty = false)
    }

    private const val TAG = "HealthBridge"
}
