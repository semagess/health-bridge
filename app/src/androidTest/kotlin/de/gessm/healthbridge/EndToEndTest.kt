package de.gessm.healthbridge

import android.os.ParcelFileDescriptor
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.gessm.healthbridge.core.AppState
import de.gessm.healthbridge.core.EntryState
import de.gessm.healthbridge.data.BridgeDb
import de.gessm.healthbridge.health.SyncWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant

/** Simulated Pebble app → PebbleKit → bridge → Health Connect. Needs the :simulator app installed. */
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app = "0d791d89-bfef-4989-a402-6e5737263d1c"
    private val db = BridgeDb.get(context)
    private val client by lazy { HealthConnectClient.getOrCreate(context) }
    private val now = System.currentTimeMillis() / 1000
    private var counter = 0

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    private fun item(op: Int, ml: Int): String =
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .put(1).put(op.toByte()).putShort(1).putInt(now.toInt()).putInt(0)
            .putInt(ml).putInt(0).putInt(counter++).array().joinToString("") { "%02x".format(it) }

    private fun send(hex: String, message: Boolean = false) {
        // NEW_TASK | MULTIPLE_TASK: otherwise Android only brings a sender that is still open to the front.
        shell(
            "am start -W -f 0x18000000 -n de.gessm.healthbridge.simulator/.SendActivity " +
                "--es data $hex --ez message $message",
        )
    }

    private suspend fun waitFor(what: String, condition: suspend () -> Boolean) {
        val ok = withTimeoutOrNull(30_000) {
            while (!condition()) delay(250)
            true
        }
        assertTrue("$what. Entries: ${db.recent(20)}", ok == true)
    }

    private suspend fun amounts(): List<Int> = client.readRecords(
        ReadRecordsRequest(HydrationRecord::class, TimeRangeFilter.after(Instant.ofEpochSecond(now - 3600))),
    ).records.map { it.volume.inMilliliters.toInt() }.sorted()

    @Test
    fun drinksReachHealthConnect() = runBlocking {
        shell("pm grant ${context.packageName} android.permission.health.WRITE_HYDRATION")

        val drink = item(0, 250)
        send(drink)
        waitFor("stored, waiting for approval") { db.recent(9).singleOrNull()?.state == EntryState.PENDING_WRITE }
        delay(2_000)
        assertEquals(emptyList<Int>(), amounts())

        db.setAppState(app, AppState.ALLOWED)
        SyncWorker.enqueue(context)
        waitFor("written after approval") { amounts() == listOf(250) }

        val correction = item(1, 50)
        send(correction)
        waitFor("corrected") { amounts() == listOf(200) }

        send(drink + correction)
        send(item(0, 100), message = true)
        waitFor("repeat ignored, AppMessage accepted") { amounts() == listOf(100, 200) }

        send(item(1, 300))
        waitFor("removed") { amounts().isEmpty() }
    }

    /** What the simulated Pebble app received from the bridge, one message per line. */
    private fun received(): List<String> =
        shell("run-as de.gessm.healthbridge.simulator cat files/received.txt").lines()
            .filter { it.startsWith(app) }.map { it.substringAfter(' ') }

    private fun hex(vararg ints: Int) = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        .apply { ints.forEach { putInt(it) } }.array().joinToString("") { "%02x".format(it) }

    /** Values (ml) and numbers of the items in one received message. */
    private fun items(message: String): List<Pair<Int, Int>> {
        val b = ByteBuffer.wrap(message.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            .order(ByteOrder.LITTLE_ENDIAN)
        b.int
        return buildList {
            while (b.remaining() >= 24) {
                b.position(b.position() + 12)
                val value = b.int
                b.int
                val number = (b.short.toInt() and 0xFFFF) or ((b.short.toInt() and 0xFFFF) shl 16)
                add(value to number)
            }
        }
    }

    /** A watchapp asks for drinks of other sources: it gets Tasker's, but never its own. */
    @Test
    fun watchappsReceiveOtherSources() = runBlocking {
        shell("pm grant ${context.packageName} android.permission.health.WRITE_HYDRATION")
        shell("run-as de.gessm.healthbridge.simulator rm -f files/received.txt")
        db.touchApp(app)
        db.setAppState(app, AppState.ALLOWED)
        val key = db.createAutomation("Home Assistant")
        fun broadcast(value: Int) = shell(
            "am broadcast -a de.gessm.healthbridge.ADD -p ${context.packageName} " +
                "--es key $key --es type hydration --es value $value",
        )
        fun subscribe() = shell(
            "am start -W -f 0x18000000 -n de.gessm.healthbridge.simulator/.SendActivity " +
                "--es data 01010002000a00 --ez message true --es key 48425253",
        )

        subscribe() // hydration, caffeine, weight: answered right away
        waitFor("answer to the subscription") { received().isNotEmpty() }
        val list = received().last().take(8)

        broadcast(123) // arrives without asking, the watchapp is "open"
        waitFor("entry passed on") { received().any { m -> items(m).any { it.first == 123 } } }
        send(item(0, 77), message = true) // the watchapp's own entry does not come back
        broadcast(124)
        waitFor("second entry") { received().any { m -> items(m).any { it.first == 124 } } }
        assertTrue(received().flatMap(::items).none { it.first == 77 })

        val last = received().flatMap(::items).maxOf { it.second }
        shell(
            "am start -W -f 0x18000000 -n de.gessm.healthbridge.simulator/.SendActivity " +
                "--es data $list${hex(last)} --ez message true --es key 48425241",
        )
        delay(2_000)
        val before = received().size
        subscribe() // everything was acknowledged: an empty answer
        waitFor("empty answer") { received().size > before }
        assertEquals(emptyList<Pair<Int, Int>>(), items(received().last()))
    }

    /** Broadcast from the shell, like Tasker does. */
    @Test
    fun automationsNeedTheirKey() = runBlocking {
        shell("pm grant ${context.packageName} android.permission.health.WRITE_HYDRATION")
        val key = db.createAutomation("Tasker")
        fun broadcast(key: String, value: Int, subtract: Boolean = false) = shell(
            "am broadcast -a de.gessm.healthbridge.ADD -p ${context.packageName} " +
                "--es key $key --es type hydration --es value $value --es subtract $subtract",
        )
        broadcast("wrong-key", 111)
        broadcast(key, 150)
        waitFor("written") { amounts() == listOf(150) }
        broadcast(key, 150, subtract = true)
        waitFor("removed again") { amounts().isEmpty() }
    }
}
