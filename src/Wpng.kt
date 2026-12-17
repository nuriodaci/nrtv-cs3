package tr.nrtv

import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Inflater

/**
 * WPNG v5 decoder (Selçuk segments), written from the analysed algorithm.
 * PNG RGB8 carrier -> keyed BLAKE3 -> block un-shuffle -> XChaCha20-Poly1305 -> MPEG-TS.
 * No WebView, no WebAssembly, no network.
 */
object Wpng {
    private const val BLOCK = 4096
    private const val MAX_PIXELS = 4_000_000L

    // Key 1 = pairwise XOR of eight 64-bit constants compiled into the player module.
    private val K1: ByteArray = run {
        val c = longArrayOf(
            -3711651879122168987L, -8568748749562348169L, -301844203640448633L, -5761200633279394615L,
            -8250208143241542155L, 5861988581970294110L, -1133011642528596853L, 6569127862301336830L
        )
        val out = ByteArray(32)
        longArrayOf(c[6] xor c[7], c[0] xor c[1], c[4] xor c[5], c[2] xor c[3]).forEachIndexed { i, w ->
            for (b in 0 until 8) out[i * 8 + b] = (w ushr (8 * b)).toByte()
        }
        out
    }

    private fun fail(msg: String): Nothing = throw IOException("WPNG: $msg")
    private fun be32(b: ByteArray, i: Int) =
        (b[i].toInt() and 255 shl 24) or (b[i + 1].toInt() and 255 shl 16) or (b[i + 2].toInt() and 255 shl 8) or (b[i + 3].toInt() and 255)
    private fun le32(b: ByteArray, i: Int) =
        (b[i].toInt() and 255) or (b[i + 1].toInt() and 255 shl 8) or (b[i + 2].toInt() and 255 shl 16) or (b[i + 3].toInt() and 255 shl 24)
    private fun putLe32(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i+1] = (v ushr 8).toByte(); b[i+2] = (v ushr 16).toByte(); b[i+3] = (v ushr 24).toByte() }
    private fun putBe32(b: ByteArray, i: Int, v: Int) { b[i] = (v ushr 24).toByte(); b[i+1] = (v ushr 16).toByte(); b[i+2] = (v ushr 8).toByte(); b[i+3] = v.toByte() }

    class Carrier(val width: Int, val height: Int, val rgb: ByteArray)

    /** Non-interlaced 8-bit RGB PNG only (the observed carrier). */
    fun readPng(png: ByteArray): Carrier {
        val sig = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        if (png.size < 33 || !png.copyOfRange(0, 8).contentEquals(sig) || be32(png, 8) != 13 || be32(png, 12) != 0x49484452)
            fail("PNG değil")
        val width = be32(png, 16); val height = be32(png, 20)
        if (png[24].toInt() != 8 || png[25].toInt() != 2 || png[26].toInt() != 0 || png[27].toInt() != 0 || png[28].toInt() != 0)
            fail("desteklenmeyen PNG biçimi")
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) fail("PNG boyutu geçersiz")
        val stride = width * 3
        val raw = ByteArray((stride + 1) * height)
        val inflater = Inflater()
        var produced = 0
        var off = 33
        var ended = false
        try {
            while (off + 12 <= png.size) {
                val len = be32(png, off); val type = be32(png, off + 4)
                if (len < 0 || off + 12 + len > png.size) fail("kesik PNG")
                if (type == 0x49454e44) { ended = true; break }
                if (type == 0x49444154) {
                    inflater.setInput(png, off + 8, len)
                    while (!inflater.needsInput() && !inflater.finished()) {
                        if (produced == raw.size) fail("fazla PNG verisi")
                        val n = inflater.inflate(raw, produced, raw.size - produced)
                        if (n == 0 && inflater.needsDictionary()) fail("PNG sözlüğü")
                        produced += n
                    }
                }
                off += 12 + len
            }
        } finally { inflater.end() }
        if (!ended || produced != raw.size) fail("eksik PNG verisi")
        val rgb = ByteArray(stride * height)
        var k = 0
        for (y in 0 until height) {
            val filter = raw[k++].toInt()
            val row = y * stride
            for (x in 0 until stride) {
                val a = if (x >= 3) rgb[row + x - 3].toInt() and 255 else 0
                val b = if (y > 0) rgb[row - stride + x].toInt() and 255 else 0
                val c = if (x >= 3 && y > 0) rgb[row - stride + x - 3].toInt() and 255 else 0
                val pred = when (filter) {
                    0 -> 0; 1 -> a; 2 -> b; 3 -> (a + b) ushr 1
                    4 -> { val p = a + b - c; val pa = Math.abs(p - a); val pb = Math.abs(p - b); val pc = Math.abs(p - c)
                           if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c }
                    else -> fail("bilinmeyen PNG filtresi")
                }
                rgb[row + x] = (raw[k++] + pred).toByte()
            }
        }
        return Carrier(width, height, rgb)
    }

    // ---------- BLAKE3 (keyed, single chunk <= 64 bytes) ----------
    private val B3_IV = intArrayOf(0x6A09E667, -0x4498517b, 0x3C6EF372, -0x5ab00ac6, 0x510E527F, -0x64fa9774, 0x1F83D9AB, 0x5BE0CD19)
    private val B3_PERM = intArrayOf(2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8)
    private fun g(s: IntArray, a: Int, b: Int, c: Int, d: Int, x: Int, y: Int) {
        s[a] += s[b] + x; s[d] = Integer.rotateRight(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = Integer.rotateRight(s[b] xor s[c], 12)
        s[a] += s[b] + y; s[d] = Integer.rotateRight(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = Integer.rotateRight(s[b] xor s[c], 7)
    }
    fun keyedBlake3(key: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32 && input.size <= 64)
        val block = ByteArray(64); input.copyInto(block)
        var m = IntArray(16) { le32(block, it * 4) }
        val s = IntArray(16)
        for (i in 0 until 8) s[i] = le32(key, i * 4)
        for (i in 0 until 4) s[8 + i] = B3_IV[i]
        s[12] = 0; s[13] = 0; s[14] = input.size; s[15] = 1 or 2 or 8 or 16
        for (r in 0 until 7) {
            g(s,0,4,8,12,m[0],m[1]); g(s,1,5,9,13,m[2],m[3]); g(s,2,6,10,14,m[4],m[5]); g(s,3,7,11,15,m[6],m[7])
            g(s,0,5,10,15,m[8],m[9]); g(s,1,6,11,12,m[10],m[11]); g(s,2,7,8,13,m[12],m[13]); g(s,3,4,9,14,m[14],m[15])
            if (r < 6) m = IntArray(16) { m[B3_PERM[it]] }
        }
        val out = ByteArray(32)
        for (i in 0 until 8) putLe32(out, i * 4, s[i] xor s[i + 8])
        return out
    }

    // ---------- ChaCha20 / XChaCha20 ----------
    private val SIGMA = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574)
    private fun qr(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 16)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 12)
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 8)
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 7)
    }
    private fun doubleRounds(x: IntArray, n: Int) {
        repeat(n) {
            qr(x,0,4,8,12); qr(x,1,5,9,13); qr(x,2,6,10,14); qr(x,3,7,11,15)
            qr(x,0,5,10,15); qr(x,1,6,11,12); qr(x,2,7,8,13); qr(x,3,4,9,14)
        }
    }

    private class XChaCha(key: ByteArray, nonce24: ByteArray) {
        private val init = IntArray(16)
        private val work = IntArray(16)
        val block = ByteArray(64)
        init {
            val h = IntArray(16)
            SIGMA.copyInto(h)
            for (i in 0 until 8) h[4 + i] = le32(key, i * 4)
            for (i in 0 until 4) h[12 + i] = le32(nonce24, i * 4)
            doubleRounds(h, 10)
            SIGMA.copyInto(init)
            intArrayOf(h[0], h[1], h[2], h[3], h[12], h[13], h[14], h[15]).copyInto(init, 4)
            init[13] = 0; init[14] = le32(nonce24, 16); init[15] = le32(nonce24, 20)
        }
        fun keystream(counter: Int): ByteArray {
            init[12] = counter
            init.copyInto(work)
            doubleRounds(work, 10)
            for (i in 0 until 16) putLe32(block, i * 4, work[i] + init[i])
            return block
        }
        fun xor(data: ByteArray, from: Int, len: Int, out: ByteArray, firstCounter: Int) {
            var counter = firstCounter
            var p = 0
            while (p < len) {
                val ks = keystream(counter++)
                val n = minOf(64, len - p)
                for (i in 0 until n) out[p + i] = (data[from + p + i].toInt() xor ks[i].toInt()).toByte()
                p += n
            }
        }
    }

    // ---------- Poly1305 (26-bit limbs) ----------
    private class Poly1305(key: ByteArray) {
        private val M = 0x3ffffffL
        private val r0 = (le32(key, 0).toLong() and 0xffffffffL) and 0x3ffffffL
        private val r1 = ((le32(key, 3).toLong() and 0xffffffffL) ushr 2) and 0x3ffff03L
        private val r2 = ((le32(key, 6).toLong() and 0xffffffffL) ushr 4) and 0x3ffc0ffL
        private val r3 = ((le32(key, 9).toLong() and 0xffffffffL) ushr 6) and 0x3f03fffL
        private val r4 = ((le32(key, 12).toLong() and 0xffffffffL) ushr 8) and 0x00fffffL
        private val s1 = r1 * 5; private val s2 = r2 * 5; private val s3 = r3 * 5; private val s4 = r4 * 5
        private val pad = IntArray(4) { le32(key, 16 + it * 4) }
        private var h0 = 0L; private var h1 = 0L; private var h2 = 0L; private var h3 = 0L; private var h4 = 0L
        private val tmp = ByteArray(16)

        private fun u(b: ByteArray, i: Int) = le32(b, i).toLong() and 0xffffffffL
        private fun block(b: ByteArray, i: Int, hibit: Long) {
            h0 += u(b, i) and M
            h1 += (u(b, i + 3) ushr 2) and M
            h2 += (u(b, i + 6) ushr 4) and M
            h3 += (u(b, i + 9) ushr 6) and M
            h4 += (u(b, i + 12) ushr 8) or hibit
            val d0 = h0*r0 + h1*s4 + h2*s3 + h3*s2 + h4*s1
            var d1 = h0*r1 + h1*r0 + h2*s4 + h3*s3 + h4*s2
            var d2 = h0*r2 + h1*r1 + h2*r0 + h3*s4 + h4*s3
            var d3 = h0*r3 + h1*r2 + h2*r1 + h3*r0 + h4*s4
            var d4 = h0*r4 + h1*r3 + h2*r2 + h3*r1 + h4*r0
            var c = d0 ushr 26; h0 = d0 and M
            d1 += c; c = d1 ushr 26; h1 = d1 and M
            d2 += c; c = d2 ushr 26; h2 = d2 and M
            d3 += c; c = d3 ushr 26; h3 = d3 and M
            d4 += c; c = d4 ushr 26; h4 = d4 and M
            h0 += c * 5; c = h0 ushr 26; h0 = h0 and M; h1 += c
        }
        /** Process bytes and zero-pad to a 16-byte boundary (AEAD layout). */
        fun padded(b: ByteArray, off: Int, len: Int) {
            var p = 0
            while (len - p >= 16) { block(b, off + p, 1L shl 24); p += 16 }
            if (p < len) {
                tmp.fill(0); System.arraycopy(b, off + p, tmp, 0, len - p)
                block(tmp, 0, 1L shl 24)
            }
        }
        fun lengths(aad: Long, ct: Long) {
            for (i in 0 until 8) { tmp[i] = (aad ushr (8 * i)).toByte(); tmp[8 + i] = (ct ushr (8 * i)).toByte() }
            block(tmp, 0, 1L shl 24)
        }
        fun finish(): ByteArray {
            var c = h1 ushr 26; h1 = h1 and M; h2 += c
            c = h2 ushr 26; h2 = h2 and M; h3 += c
            c = h3 ushr 26; h3 = h3 and M; h4 += c
            c = h4 ushr 26; h4 = h4 and M; h0 += c * 5
            c = h0 ushr 26; h0 = h0 and M; h1 += c
            var g0 = h0 + 5; c = g0 ushr 26; g0 = g0 and M
            var g1 = h1 + c; c = g1 ushr 26; g1 = g1 and M
            var g2 = h2 + c; c = g2 ushr 26; g2 = g2 and M
            var g3 = h3 + c; c = g3 ushr 26; g3 = g3 and M
            val g4 = h4 + c - (1L shl 26)
            if (g4 >= 0) { h0 = g0; h1 = g1; h2 = g2; h3 = g3; h4 = g4 }
            val w0 = (h0 or (h1 shl 26)) and 0xffffffffL
            val w1 = ((h1 ushr 6) or (h2 shl 20)) and 0xffffffffL
            val w2 = ((h2 ushr 12) or (h3 shl 14)) and 0xffffffffL
            val w3 = ((h3 ushr 18) or (h4 shl 8)) and 0xffffffffL
            val out = ByteArray(16)
            var f = w0 + (pad[0].toLong() and 0xffffffffL); putLe32(out, 0, f.toInt())
            f = w1 + (pad[1].toLong() and 0xffffffffL) + (f ushr 32); putLe32(out, 4, f.toInt())
            f = w2 + (pad[2].toLong() and 0xffffffffL) + (f ushr 32); putLe32(out, 8, f.toInt())
            f = w3 + (pad[3].toLong() and 0xffffffffL) + (f ushr 32); putLe32(out, 12, f.toInt())
            return out
        }
    }

    // ---------- block permutation (PCG seed expansion + ChaCha12 + Lemire) ----------
    fun shuffleOrder(seed: Long, n: Int): IntArray {
        var state = seed
        val base = IntArray(16)
        SIGMA.copyInto(base)
        for (i in 4 until 12) {
            state = state * 6364136223846793005L + -6812164046247290893L
            base[i] = Integer.rotateRight(((state ushr 45) xor (state ushr 27)).toInt(), (state ushr 59).toInt())
        }
        val buf = IntArray(16)
        var idx = 16
        fun next(): Int {
            if (idx == 16) {
                base.copyInto(buf)
                doubleRounds(buf, 6)
                for (i in 0 until 16) buf[i] += base[i]
                base[12]++
                idx = 0
            }
            return buf[idx++]
        }
        val order = IntArray(n) { it }
        for (i in n downTo 2) {
            val v = i.toLong()
            val zone = (((i shl Integer.numberOfLeadingZeros(i)) - 1).toLong()) and 0xffffffffL
            while (true) {
                val prod = (next().toLong() and 0xffffffffL) * v
                if ((prod and 0xffffffffL) <= zone) {
                    val hi = (prod ushr 32).toInt()
                    val t = order[i - 1]; order[i - 1] = order[hi]; order[hi] = t
                    break
                }
            }
        }
        return order
    }

    fun decode(png: ByteArray): ByteArray {
        val img = readPng(png)
        val rgb = img.rgb
        if (rgb.size < 61 || rgb[0].toInt() != 5) fail("desteklenmeyen sürüm")
        val nameLen = rgb[47].toInt() and 255
        val start = 48 + nameLen
        if (nameLen == 0 || start + BLOCK > rgb.size) fail("başlık geçersiz")
        val k2 = keyedBlake3(K1, rgb.copyOfRange(1, 19))
        val nonce = rgb.copyOfRange(19, 43)
        val flipped = nonce.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val mask = be32(XChaCha(k2, flipped).keystream(1), 0)
        val blocksLen = be32(rgb, 43) xor mask
        if (blocksLen < BLOCK || blocksLen > (1 shl 24) || blocksLen % BLOCK != 0 || start.toLong() + blocksLen > rgb.size) fail("blok alanı geçersiz")
        val count = blocksLen / BLOCK
        val seedHash = keyedBlake3(k2, nonce)
        var seed = 0L
        for (i in 7 downTo 0) seed = (seed shl 8) or (seedHash[i].toLong() and 255)
        val order = shuffleOrder(seed, count)
        val inner = ByteArray(blocksLen)
        for (a in 0 until count) System.arraycopy(rgb, start + a * BLOCK, inner, order[a] * BLOCK, BLOCK)
        val n = be32(inner, 0)
        if (n < 564 || n % 188 != 0 || n.toLong() + 20 > blocksLen) fail("iç uzunluk geçersiz")
        val tagAt = 4 + n
        val innerPadAt = tagAt + 16
        val outerAt = start + blocksLen

        val x = XChaCha(k2, nonce)
        val mac = Poly1305(x.keystream(0).copyOf(32))
        // AAD as one padded stream: name | rgb[0:19] | masked size | W | H | inner len | inner pad | outer pad
        val head = ByteArray(nameLen + 19 + 4 + 8 + 4)
        System.arraycopy(rgb, 48, head, 0, nameLen)
        System.arraycopy(rgb, 0, head, nameLen, 19)
        System.arraycopy(rgb, 43, head, nameLen + 19, 4)
        putBe32(head, nameLen + 23, img.width); putBe32(head, nameLen + 27, img.height)
        System.arraycopy(inner, 0, head, nameLen + 31, 4)
        val aadLen = head.size.toLong() + (blocksLen - innerPadAt) + (rgb.size - outerAt)
        val aad = ByteArray(aadLen.toInt())
        head.copyInto(aad)
        System.arraycopy(inner, innerPadAt, aad, head.size, blocksLen - innerPadAt)
        System.arraycopy(rgb, outerAt, aad, head.size + blocksLen - innerPadAt, rgb.size - outerAt)
        mac.padded(aad, 0, aad.size)
        mac.padded(inner, 4, n)
        mac.lengths(aadLen, n.toLong())
        if (!MessageDigest.isEqual(mac.finish(), inner.copyOfRange(tagAt, tagAt + 16))) fail("doğrulama etiketi tutmadı")
        val ts = ByteArray(n)
        x.xor(inner, 4, n, ts, 1)
        for (i in 0 until n step 188) if (ts[i].toInt() != 0x47) fail("MPEG-TS senkron hatası")
        return ts
    }
}
