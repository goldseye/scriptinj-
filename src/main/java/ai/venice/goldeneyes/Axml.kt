package ai.venice.goldeneyes

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val ATTR_EXTRACT = 0x010104ea
private const val ATTR_VERSION_CODE = 0x0101021b
private const val TYPE_INT_BOOLEAN = 0x12
private const val TYPE_INT_DEC = 0x10

// ------------------------------------------------------------------ axml
object Axml {
    class Out(val bytes: ByteArray, val ok: Boolean, val notes: List<String>)

    private fun i16(b: ByteArray, o: Int): Int =
        if (o >= 0 && o + 2 <= b.size)
            ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        else -1

    private fun i32(b: ByteArray, o: Int): Int =
        if (o >= 0 && o + 4 <= b.size)
            ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int
        else -1

    private fun setAttr(b: ByteArray, j: Int, type: Int, data: Int) {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(j + 8, -1)
        bb.putShort(j + 12, 8.toShort())
        b[j + 14] = 0
        b[j + 15] = type.toByte()
        bb.putInt(j + 16, data)
    }

    private fun poolAt(b: ByteArray): Pair<Int, List<String>>? {
        if (b.size < 40) return null
        if (i16(b, 0) != 0x0003) return null
        val off = 8
        if (i16(b, off) != 0x0001) return null
        val hdr = i16(b, off + 2)
        val size = i32(b, off + 4)
        val count = i32(b, off + 8)
        if (hdr <= 0 || size <= 0 || count <= 0 || count > 400_000) return null
        if (hdr + count * 4 > size) return null
        val flags = i32(b, off + 16)
        val start = i32(b, off + 20)
        if (start < 0) return null
        val utf8 = flags and 0x100 != 0
        val out = ArrayList<String>(count)
        for (k in 0 until count) {
            val p = off + start + i32(b, off + hdr + k * 4)
            if (p < 0 || p + 2 > b.size) {
                out += ""
                continue
            }
            runCatching {
                if (utf8) {
                    var i = p
                    val first = b[i].toInt() and 0xFF
                    if (first and 0x80 != 0) {
                        if (i + 1 >= b.size) { out += ""; return@runCatching }
                        i += 2
                    } else {
                        i += 1
                    }
                    if (i >= b.size) { out += ""; return@runCatching }
                    var bl = b[i].toInt() and 0xFF
                    if (bl and 0x80 != 0) {
                        if (i + 1 >= b.size) { out += ""; return@runCatching }
                        bl = ((bl and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
                        i += 2
                    } else {
                        i += 1
                    }
                    if (i + bl > b.size) { out += ""; return@runCatching }
                    out += String(b, i, bl, Charsets.UTF_8)
                } else {
                    val len = i16(b, p)
                    if (len < 0 || p + 2 + len * 2 > b.size) { out += ""; return@runCatching }
                    out += String(b, p + 2, len * 2, Charsets.UTF_16LE)
                }
            }.onFailure { out += "" }
        }
        val list: List<String> = out
        return Pair(off, list)
    }

    fun patch(b: ByteArray): Out {
        val notes = ArrayList<String>()
        val pool = poolAt(b)
            ?: return Out(b, false, listOf("manifest string pool unreadable"))
        val (poolOff, strings) = pool
        val poolSize = i32(b, poolOff + 4)
        val poolEnd = poolOff + poolSize
        if (poolSize <= 0 || poolEnd > b.size) {
            return Out(b, false, listOf("manifest pool malformed"))
        }
        val out = b.copyOf()
        var map: IntArray? = null
        var sawApplication = false
        var flipped = false
        var keptCode = -1
        var i = poolEnd
        while (i + 8 <= out.size) {
            val type = i16(out, i)
            val size = i32(out, i + 4)
            if (type < 0 || size <= 0 || i + size > out.size) break
            if (type == 0x0180) {
                if (size >= 12) {
                    val n = (size - 8) / 4
                    map = IntArray(n) { k -> i32(out, i + 8 + k * 4) }
                }
            } else if (type == 0x0102) {
                val el = strings.getOrNull(i32(out, i + 20)) ?: ""
                if (el == "application") sawApplication = true
                val astart = i16(out, i + 24).let { if (it < 0) 20 else it }
                val asize = i16(out, i + 26).let { if (it < 20) 20 else it }
                val acount = i16(out, i + 28).let { if (it < 0) 0 else it }
                var j = i + 16 + astart
                for (k in 0 until acount) {
                    if (j + 20 > out.size) break
                    val idx = i32(out, j + 4)
                    val m = map
                    val id = if (m != null && idx >= 0 && idx < m.size) m[idx] else 0
                    val name = strings.getOrNull(idx) ?: ""
                    if (el == "application" && !flipped &&
                        (id == ATTR_EXTRACT || name == "extractNativeLibs")
                    ) {
                        setAttr(out, j, TYPE_INT_BOOLEAN, -1)
                        flipped = true
                        notes += "extractNativeLibs forced to true"
                    }
                    // Keep the store versionCode. Some games compare it with a
                    // build stamp inside the game and treat any other value as
                    // a changed copy.
                    if (el == "manifest" && keptCode < 0 &&
                        (id == ATTR_VERSION_CODE || name == "versionCode")
                    ) {
                        val attrType = out[j + 15].toInt() and 0xff
                        val cur = i32(out, j + 16)
                        if (attrType == TYPE_INT_DEC && cur in 0..2_000_000_000) {
                            keptCode = cur
                            notes += "versionCode kept at $cur"
                        }
                    }
                    j += asize
                }
            }
            i += size
        }
        if (!flipped) {
            if (sawApplication) {
                notes += "extractNativeLibs was not present, libs stay uncompressed but 4K aligned"
            } else {
                return Out(out, false, notes + "no application element found")
            }
        }
        if (keptCode < 0) notes += "versionCode not found"
        return Out(out, true, notes)
    }
}

