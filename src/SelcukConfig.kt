package tr.nrtv

import java.io.IOException

// Player metadata format, separate from the media segment format.
object SelcukConfig {
    private const val CONFIG = "5d236d014d9a94cf5d8b18223626458b3065d7706ccc7bb8"

    fun bases(bytes: ByteArray): List<String> {
        val envelope = fields(bytes)
        val nonce = envelope[1]?.takeIf { it.size == 8 } ?: invalid()
        val data = envelope[2] ?: invalid()
        for (i in data.indices) {
            data[i] = (data[i].toInt() xor CONFIG[i % CONFIG.length].code xor nonce[i % 8].toInt() xor (31 * i + 7)).toByte()
        }
        val stream = fields(fields(data)[1] ?: invalid())
        return listOfNotNull(stream[1], stream[2]).map { it.toString(Charsets.UTF_8) }
            .filter { it.startsWith("https://") }.distinct().ifEmpty { invalid() }
    }

    private fun invalid(): Nothing = throw IOException("Selçuk oynatıcı yapılandırması tanınmadı")

    private fun fields(data: ByteArray): Map<Int, ByteArray> {
        val out = mutableMapOf<Int, ByteArray>()
        var pos = 0
        fun next(): Int {
            var value = 0L
            for (shift in 0..28 step 7) {
                if (pos >= data.size) invalid()
                val b = data[pos++].toInt() and 255
                value = value or ((b.toLong() and 127) shl shift)
                if (b < 128) return if (value <= Int.MAX_VALUE) value.toInt() else invalid()
            }
            invalid()
        }
        while (pos < data.size) {
            val key = next()
            val size = when (key and 7) {
                0 -> { next(); continue }
                1 -> 8
                2 -> next()
                5 -> 4
                else -> invalid()
            }
            if (size > data.size - pos) invalid()
            val field = key ushr 3
            if (key and 7 == 2 && field in 1..2) out[field] = data.copyOfRange(pos, pos + size)
            pos += size
        }
        return out
    }
}
