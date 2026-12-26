package com.pocketlink.app

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Ordered fragments live inside the existing, authenticated PocketLink frames. */
internal class TabletFrames(private val id: Long, private val remoteScreen: Boolean = false, private val textWidth: Int = 0) {
    data class Frame(val sequence: Int, val codec: Int, val w: Int, val h: Int, val data: ByteArray)

    private var expected = 1
    private var frame: Frame? = null
    private var offset = 0

    fun accept(packet: ByteArray): Frame? {
        require(packet.size in (HEADER + 1)..(HEADER + 256 * 1024))
        val buffer = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        if (buffer.long != id) return null // late data from a previous connection
        val sequence = buffer.int
        val codec = buffer.get().toInt()
        val width = buffer.short.toInt()
        val height = buffer.short.toInt()
        val start = buffer.int
        val total = buffer.int
        require(sequence == expected && (codec in JPEG..AVC ||
            (remoteScreen && textWidth > 0 && width <= textWidth && codec in STRIP..PATCH)))
        if (codec == UNCHANGED) require(total == 4)
        if (codec == PATCH) require(total in 9..(24 * 1024))
        val minEdge = if (remoteScreen) 2 else 480
        val maxBytes = if (remoteScreen) 2 * 1024 * 1024 else MAX_SIZE
        require(width in minEdge..2560 && height in minEdge..2560 && width * height <= 4096000)
        require((width or height) and 1 == 0)
        require(total in 1..maxBytes && start == offset && buffer.remaining() <= total - start)
        val f = frame ?: Frame(sequence,codec,width,height,ByteArray(total)).also { frame = it }
        require(f.w == width && f.h == height && f.codec == codec && f.data.size == total)
        val len = buffer.remaining()
        buffer.get(f.data,start,len)
        offset += len
        if (offset != total) return null
        frame = null
        offset = 0
        expected++
        return f
    }

    companion object {
        const val JPEG = 1
        const val AVC = 2
        // Only negotiated over 0x74, never interpreted by the tablet decoder.
        const val STRIP = 3
        const val UNCHANGED = 4
        const val PATCH = 5
        const val HEADER = 25
        const val MAX_SIZE = 8 * 1024 * 1024

        // MediaCodec's default render timestamp is the input PTS in nanoseconds.
        // A fast decoder may release N+1 while the TextureView still shows N.
        fun presented(timestampNs: Long, fps: Int, released: Int): Int {
            val seq = (timestampNs / 1000L * fps + 500_000L) / 1_000_000L
            // Some codecs use a device clock instead. Do not deadlock the sender.
            return if (seq in 1..released.toLong()) seq.toInt() else released
        }

        /** H.264 SPS/PPS including a four-byte Annex B start code. */
        fun config(bytes: ByteArray): Pair<ByteArray,ByteArray> {
            var sps: ByteArray? = null
            var pps: ByteArray? = null
            var pos = 0
            var start = -1
            fun end(until: Int) {
                if (start !in 0 until until || until - start !in 2..65536) return
                when (bytes[start].toInt() and 31) {
                    7 -> sps = byteArrayOf(0,0,0,1) + bytes.copyOfRange(start,until)
                    8 -> pps = byteArrayOf(0,0,0,1) + bytes.copyOfRange(start,until)
                }
            }
            while (pos + 2 < bytes.size) {
                if (bytes[pos].toInt() == 0 && bytes[pos+1].toInt() == 0 && bytes[pos+2].toInt() == 1) {
                    end(if (pos > 0 && bytes[pos-1].toInt() == 0) pos-1 else pos)
                    if (sps != null && pps != null) break
                    start = pos + 3
                    pos += 3
                } else pos++
            }
            if (sps == null || pps == null) end(bytes.size)
            return requireNotNull(sps) to requireNotNull(pps)
        }
    }
}
