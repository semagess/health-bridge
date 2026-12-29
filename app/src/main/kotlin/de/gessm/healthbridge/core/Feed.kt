package de.gessm.healthbridge.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An accepted entry as it arrived, numbered in arrival order. Watchapps can receive these. */
data class FeedItem(
    val number: Long,
    val source: String,
    val typeCode: Int,
    val subtract: Boolean,
    val automatic: Boolean,
    val endSec: Long,
    val durationSec: Long,
    val value1: Int,
    val value2: Int,
)

/**
 * Messages between watchapps and the bridge for passing entries on, see docs/PROTOCOL.md.
 * All values are byte arrays, little endian.
 */
object Feed {
    /** Phone → watch: list id (4 bytes), then up to [BATCH] items of the usual 24 bytes. */
    const val KEY_ENTRIES = 0x48425245L

    /** Watch → phone: protocol version (1 byte), then the wanted types (2 bytes each). */
    const val KEY_SUBSCRIBE = 0x48425253L

    /** Watch → phone: list id and number of the last item received (4 bytes each). */
    const val KEY_ACK = 0x48425241L

    /** 4 + 10 × 24 = 244 bytes, so a watchapp inbox of 300 bytes is enough. */
    const val BATCH = 10

    /** Older entries are of no use to a watchapp. */
    const val MAX_AGE_SEC = 7 * 24 * 3600L

    data class Ack(val list: Int, val number: Long)

    fun parseSubscription(data: ByteArray): Set<Int>? {
        if (data.isEmpty() || data[0].toInt() != Protocol.VERSION || data.size % 2 != 1) return null
        val buffer = ByteBuffer.wrap(data, 1, data.size - 1).order(ByteOrder.LITTLE_ENDIAN)
        return buildSet { while (buffer.remaining() >= 2) add(buffer.short.toInt() and 0xFFFF) }
    }

    fun parseAck(data: ByteArray): Ack? {
        if (data.size != 8) return null
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        return Ack(buffer.int, buffer.int.toLong() and 0xFFFFFFFFL)
    }

    fun encode(list: Int, items: List<FeedItem>): ByteArray {
        require(items.size <= BATCH)
        val buffer = ByteBuffer.allocate(4 + items.size * Protocol.ITEM_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(list)
        for (item in items) {
            buffer.put(Protocol.VERSION.toByte())
            buffer.put(((if (item.subtract) 1 else 0) or (if (item.automatic) 0x10 else 0)).toByte())
            buffer.putShort(item.typeCode.toShort())
            buffer.putInt(item.endSec.toInt())
            buffer.putInt(item.durationSec.toInt())
            buffer.putInt(item.value1)
            buffer.putInt(item.value2)
            buffer.putShort((item.number and 0xFFFF).toShort()) // nonce: low half of the number
            buffer.putShort((item.number shr 16 and 0xFFFF).toShort()) // counter: high half
        }
        return buffer.array()
    }
}
