package de.gessm.healthbridge.simulator

import android.app.Activity
import android.os.Bundle
import android.util.Log
import io.rebble.pebblekit2.common.model.DataLogSession
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.WatchIdentifier
import io.rebble.pebblekit2.server.BasePebbleSenderReceiver
import io.rebble.pebblekit2.server.DefaultPebbleListenerConnector
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.time.Instant

/**
 * Sends protocol items to the bridge the way the Pebble app does:
 * adb shell am start -n de.gessm.healthbridge.simulator/.SendActivity --es data HEX [--es uuid UUID] [--ez message true]
 * A message can use another key: --es key 48425253
 */
class SendActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent.getStringExtra("data").orEmpty().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val app = UUID.fromString(intent.getStringExtra("uuid") ?: "0d791d89-bfef-4989-a402-6e5737263d1c")
        val asMessage = intent.getBooleanExtra("message", false)
        val key = intent.getStringExtra("key")?.toLong(16) ?: TAG
        val watch = WatchIdentifier("SIMULATOR")
        MainScope().launch {
            val connector = DefaultPebbleListenerConnector(applicationContext, listOf("de.gessm.healthbridge"))
            val result = if (asMessage) {
                connector.sendOnMessageReceived(app, mapOf(key.toUInt() to PebbleDictionaryItem.Bytes(data)), watch)
            } else {
                val session = DataLogSession(TAG, Instant.fromEpochSeconds(System.currentTimeMillis() / 1000), 24)
                connector.sendOnDataLogReceived(app, session, data, 0, watch)
            }
            Log.i("PebbleSimulator", "Result: $result")
            connector.close()
            finish()
        }
    }

    private companion object {
        const val TAG = 0x48425247L
    }
}

/**
 * Receives what the bridge sends to the watch. Every message is added as one line of hex to
 * files/received.txt: watchapp UUID, a space, then the bytes under Health Bridge's entries key.
 */
class PebbleAppService : BasePebbleSenderReceiver() {
    override suspend fun sendDataToPebble(
        callingPackage: String?,
        watchappUUID: UUID,
        data: PebbleDictionary,
        watches: List<WatchIdentifier>?,
    ): Map<WatchIdentifier, TransmissionResult> {
        val bytes = (data[0x48425245u] as? PebbleDictionaryItem.Bytes)?.value ?: ByteArray(0)
        val line = "$watchappUUID ${bytes.joinToString("") { "%02x".format(it) }}\n"
        synchronized(this) { File(filesDir, "received.txt").appendText(line) }
        return mapOf(WatchIdentifier("SIMULATOR") to TransmissionResult.Success)
    }

    override suspend fun startAppOnTheWatch(watchappUUID: UUID, watches: List<WatchIdentifier>?) =
        mapOf(WatchIdentifier("SIMULATOR") to TransmissionResult.Success)

    override suspend fun stopAppOnTheWatch(watchappUUID: UUID, watches: List<WatchIdentifier>?) =
        mapOf(WatchIdentifier("SIMULATOR") to TransmissionResult.Success)
}
