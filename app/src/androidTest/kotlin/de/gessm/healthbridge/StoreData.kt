package de.gessm.healthbridge

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.gessm.healthbridge.core.AppState
import de.gessm.healthbridge.core.Automation
import de.gessm.healthbridge.core.BridgeEngine
import de.gessm.healthbridge.core.EntryState
import de.gessm.healthbridge.data.BridgeDb
import de.gessm.healthbridge.health.SyncWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.time.ZoneId

/**
 * Example data for the store screenshots, see .github/screenshots.sh.
 * Only runs with "-e storeData 1" on a freshly cleared app.
 */
@RunWith(AndroidJUnit4::class)
class StoreData {
    @Test
    fun fill() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("storeData") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = BridgeDb.get(context)
        val now = System.currentTimeMillis() / 1000
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
        fun at(minutesAgo: Int) = maxOf(now - minutesAgo * 60L, midnight + 60)

        val aquaCave = "0d791d89-bfef-4989-a402-6e5737263d1c"
        db.touchApp(aquaCave)
        db.setAppName(aquaCave, "AquaCave")
        db.setAppState(aquaCave, AppState.ALLOWED)
        var nonce = 1
        fun drink(minutesAgo: Int, ml: Int) = BridgeEngine(db).ingest(
            aquaCave, "Pebble Time 2",
            ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .put(1).put(0).putShort(1).putInt(at(minutesAgo).toInt()).putInt(0)
                .putInt(ml).putInt(0).putShort(nonce.toShort()).putShort(nonce++.toShort()).array(),
        )

        db.createAutomation("Tasker")
        val tasker = db.apps().first { it.isAutomation }.uuid
        fun automation(minutesAgo: Int, vararg extras: Pair<String, String>) = BridgeEngine(db).ingest(
            tasker, "automation",
            Automation.toItem(mapOf(*extras, "end" to "${at(minutesAgo)}"), now, nonce++),
        )

        drink(300, 250)
        automation(290, "type" to "weight", "value" to "72400")
        drink(220, 330)
        drink(150, 200)
        automation(95, "type" to "blood_pressure", "value" to "121", "value2" to "79")
        drink(40, 500)
        drink(8, 250)

        SyncWorker.enqueue(context)
        withTimeoutOrNull(30_000) {
            while (db.recent(20).any { it.state == EntryState.PENDING_WRITE }) delay(250)
        }
        Unit
    }
}
