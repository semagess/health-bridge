package de.gessm.healthbridge

import de.gessm.healthbridge.core.Feed
import de.gessm.healthbridge.core.FeedItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FeedTest {
    @Test
    fun subscription() {
        assertEquals(setOf(1, 2, 300), Feed.parseSubscription(byteArrayOf(1, 1, 0, 2, 0, 0x2C, 1)))
        assertEquals(emptySet<Int>(), Feed.parseSubscription(byteArrayOf(1)))
        assertNull(Feed.parseSubscription(byteArrayOf(2, 1, 0)))
        assertNull(Feed.parseSubscription(byteArrayOf(1, 1)))
        assertNull(Feed.parseSubscription(ByteArray(0)))
    }

    @Test
    fun ack() {
        val bytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(-5).putInt(-1).array()
        assertEquals(Feed.Ack(-5, 0xFFFFFFFFL), Feed.parseAck(bytes))
        assertNull(Feed.parseAck(ByteArray(7)))
    }

    /** Same layout as the watch library reads it, see watch/test. */
    @Test
    fun entries() {
        val item = FeedItem(
            number = 0x12345, source = "automation-x", typeCode = 1, subtract = true, automatic = true,
            endSec = 1_800_000_000, durationSec = 60, value1 = 300, value2 = 0,
        )
        val bytes = Feed.encode(0x01020304, listOf(item))
        assertEquals(28, bytes.size)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x01020304, b.int)
        assertEquals(1, b.get().toInt())
        assertEquals(0x11, b.get().toInt())
        assertEquals(1, b.short.toInt())
        assertEquals(1_800_000_000, b.int)
        assertEquals(60, b.int)
        assertEquals(300, b.int)
        assertEquals(0, b.int)
        assertEquals(0x2345, b.short.toInt())
        assertEquals(1, b.short.toInt())
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), Feed.encode(0, emptyList()))
    }
}
