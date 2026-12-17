package ai.venice.goldeneyes

import java.io.ByteArrayOutputStream
import java.math.BigInteger

// ------------------------------------------------------------------ der
object Der {
    fun wrap(tag: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(tag)
        if (body.size < 0x80) {
            o.write(body.size)
        } else {
            var v = body.size
            val st = ArrayList<Int>()
            while (v > 0) {
                st.add(v and 0xFF)
                v = v shr 8
            }
            o.write(0x80 or st.size)
            for (k in st.indices.reversed()) o.write(st[k])
        }
        o.write(body)
        return o.toByteArray()
    }

    fun seq(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        parts.forEach { o.write(it) }
        return wrap(0x30, o.toByteArray())
    }

    fun set(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        parts.forEach { o.write(it) }
        return wrap(0x31, o.toByteArray())
    }

    fun utf8String(s: String) = wrap(0x0C, s.toByteArray(Charsets.UTF_8))
    fun printableString(s: String) = wrap(0x13, s.toByteArray(Charsets.US_ASCII))
    fun bitString(b: ByteArray) = wrap(0x03, byteArrayOf(0) + b)
    fun nullValue() = byteArrayOf(0x05, 0x00)
    fun explicit(n: Int, body: ByteArray) = wrap(0xA0 + n, body)
    fun utcTime(s: String) = wrap(0x17, s.toByteArray(Charsets.US_ASCII))

    fun int(v: BigInteger): ByteArray {
        var b = v.toByteArray()
        if (b.size > 1 && b[0] == 0.toByte() && b[1].toInt() and 0x80 == 0) {
            b = b.copyOfRange(1, b.size)
        }
        return wrap(0x02, b)
    }

    fun oid(vararg arcs: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(arcs[0] * 40 + arcs[1])
        for (k in 2 until arcs.size) {
            var v = arcs[k]
            val st = ArrayList<Int>()
            st.add(v and 0x7F)
            v = v shr 7
            while (v > 0) {
                st.add((v and 0x7F) or 0x80)
                v = v shr 7
            }
            for (x in st.indices.reversed()) o.write(st[x])
        }
        return wrap(0x06, o.toByteArray())
    }

    fun tlvLen(b: ByteArray, p: Int): Int {
        if (p < 0 || p + 2 > b.size) return -1
        var i = p + 1
        var len = b[i].toInt() and 0xFF
        if (len and 0x80 != 0) {
            val n = len and 0x7F
            if (n <= 0 || n > 3 || i + 1 + n > b.size) return -1
            len = 0
            for (k in 0 until n) len = (len shl 8) or (b[i + 1 + k].toInt() and 0xFF)
            i += n
        }
        val total = i + 1 - p + len
        return if (p + total <= b.size) total else -1
    }
}

