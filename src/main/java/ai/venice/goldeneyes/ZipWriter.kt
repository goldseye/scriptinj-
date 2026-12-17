package ai.venice.goldeneyes

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.Deflater

private const val BUF = 1 shl 16
private const val UTF8_FLAG = 0x0800

// ------------------------------------------------------------------ zip writer
class ZipWriter(private val out: File) {
    private val raf = RandomAccessFile(out, "rw").apply { setLength(0) }
    private val cd = ByteArrayOutputStream()
    private val part = File(out.absoluteFile.parentFile, out.name + ".part")
    private var count = 0
    private var pos = 0L

    private fun w(b: ByteArray) {
        raf.write(b)
        pos += b.size
    }

    private fun wFile(f: File) {
        val buf = ByteArray(BUF)
        f.inputStream().use { i ->
            while (true) {
                val n = i.read(buf)
                if (n <= 0) break
                raf.write(buf, 0, n)
                pos += n
            }
        }
    }

    private fun u16(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
    }

    private fun u32(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
        o.write((v shr 16) and 0xFF)
        o.write((v shr 24) and 0xFF)
    }

    private fun copyCrc(src: File, dst: File): Long {
        val c = CRC32()
        val buf = ByteArray(BUF)
        src.inputStream().use { i ->
            dst.outputStream().use { o ->
                while (true) {
                    val n = i.read(buf)
                    if (n <= 0) break
                    c.update(buf, 0, n)
                    o.write(buf, 0, n)
                }
            }
        }
        return c.value
    }

    private fun deflateCrc(src: File, dst: File): Long {
        val c = CRC32()
        val def = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val buf = ByteArray(BUF)
        val ob = ByteArray(BUF)
        dst.outputStream().use { o ->
            src.inputStream().use { i ->
                while (true) {
                    val n = i.read(buf)
                    if (n <= 0) break
                    c.update(buf, 0, n)
                    def.setInput(buf, 0, n)
                    while (!def.needsInput()) {
                        val m = def.deflate(ob)
                        if (m > 0) o.write(ob, 0, m)
                    }
                }
            }
            def.finish()
            while (!def.finished()) {
                val m = def.deflate(ob)
                if (m > 0) o.write(ob, 0, m)
            }
        }
        def.end()
        return c.value
    }

    fun addFile(name: String, src: File, store: Boolean, align: Int = 0) {
        require(count < 0xFFFF) { "too many zip entries" }
        val nameB = name.toByteArray(Charsets.UTF_8)
        require(nameB.size <= 0xFFFF) { "zip entry name is too long" }
        val flags = if (nameB.any { (it.toInt() and 0x80) != 0 }) UTF8_FLAG else 0
        val rawSize = src.length()
        val crc: Long
        val compSize: Long
        if (store) {
            crc = copyCrc(src, part)
            compSize = rawSize
        } else {
            crc = deflateCrc(src, part)
            compSize = part.length()
        }
        try {
            var extra = ByteArray(0)
            if (align > 0) {
                val base = pos + 30 + nameB.size
                var need = ((align - (base % align)) % align).toInt()
                // The 0xD935 extra field carries a 2-byte alignment value, so
                // it needs at least 6 bytes in total.
                while (need in 1..5) need += align
                if (need >= 6) {
                    extra = ByteArray(need)
                    extra[0] = 0x35
                    extra[1] = 0xD9.toByte()
                    val l = need - 4
                    extra[2] = (l and 0xFF).toByte()
                    extra[3] = ((l shr 8) and 0xFF).toByte()
                    extra[4] = (align and 0xFF).toByte()
                    extra[5] = ((align shr 8) and 0xFF).toByte()
                }
            }
            val method = if (store) 0 else 8
            val off = pos
            val h = ByteArrayOutputStream()
            u32(h, 0x04034b50)
            u16(h, 20)
            u16(h, flags)
            u16(h, method)
            u16(h, 0)
            u16(h, 0x5C21)
            u32(h, crc.toInt())
            u32(h, compSize.toInt())
            u32(h, rawSize.toInt())
            u16(h, nameB.size)
            u16(h, extra.size)
            w(h.toByteArray())
            w(nameB)
            w(extra)
            wFile(part)
            val e = ByteArrayOutputStream()
            u32(e, 0x02014b50)
            u16(e, 20)
            u16(e, 20)
            u16(e, flags)
            u16(e, method)
            u16(e, 0)
            u16(e, 0x5C21)
            u32(e, crc.toInt())
            u32(e, compSize.toInt())
            u32(e, rawSize.toInt())
            u16(e, nameB.size)
            u16(e, 0)
            u16(e, 0)
            u16(e, 0)
            u16(e, 0)
            u32(e, 0)
            u32(e, off.toInt())
            e.write(nameB)
            cd.write(e.toByteArray())
            count++
        } finally {
            part.delete()
        }
    }

    fun add(name: String, data: ByteArray, store: Boolean, align: Int = 0) {
        val t = File(part.absoluteFile.parentFile, part.name + ".d")
        t.writeBytes(data)
        try {
            addFile(name, t, store, align)
        } finally {
            t.delete()
        }
    }

    fun finish() {
        require(pos < 0xFFFFFFFFL) { "zip grew past 4 GiB" }
        val cdOff = pos
        w(cd.toByteArray())
        val cdSize = (pos - cdOff).toInt()
        val e = ByteArrayOutputStream()
        u32(e, 0x06054b50)
        u16(e, 0)
        u16(e, 0)
        u16(e, count)
        u16(e, count)
        u32(e, cdSize)
        u32(e, cdOff.toInt())
        u16(e, 0)
        w(e.toByteArray())
    }

    fun close() {
        runCatching { raf.close() }
        part.delete()
    }
}

internal fun isSignatureFile(name: String): Boolean {
    if (!name.startsWith("META-INF/")) return false
    val n = name.substring(9)
    if (n.contains('/')) return false
    return n.endsWith(".SF", true) || n.endsWith(".RSA", true) ||
        n.endsWith(".DSA", true) || n.endsWith(".EC", true) ||
        n.equals("MANIFEST.MF", true)
}

