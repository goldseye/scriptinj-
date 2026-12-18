package ai.venice.goldeneyes

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.cert.CertificateFactory
import java.util.zip.ZipFile

private const val BLOCK_V2 = 0x7109871a
private const val BLOCK_V3: Int = -262969152
private const val BLOCK_V3_1 = 0x1b93ad61

// ------------------------------------------------------------------ original cert
// Reads the public signing certificate from the APK. The matching private
// key is never stored in an APK, so it cannot be read or exported here.
// v3 carries the current signer when the key was rotated; v2 may hold the old
// key for older platforms. Try the newest block first.
fun originalCert(apk: File): ByteArray? =
    signingBlockCert(apk, BLOCK_V3_1) ?: signingBlockCert(apk, BLOCK_V3) ?:
        signingBlockCert(apk, BLOCK_V2) ?: v1Cert(apk)

// Re-patching an already patched copy: the new certificate is the only one in
// its signing block, but the guard inside it carries the original certificate
// hex (GE_STORE_HEX). Read it back so the original signature is kept.
private val STORE_HEX_RE = Regex("""const GE_STORE_HEX = "([0-9a-fA-F]{64,})";""")

fun embeddedStoreCert(apk: File): ByteArray? = runCatching {
    ZipFile(apk).use { z ->
        val e = z.getEntry("lib/arm64-v8a/libhook.so") ?: return@runCatching null
        val txt = z.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
        STORE_HEX_RE.find(txt)?.groupValues?.get(1)?.let { hexToBytes(it) }
    }
}.getOrNull()

private fun v1Cert(apk: File): ByteArray? = runCatching {
    ZipFile(apk).use { z ->
        val all = ArrayList<java.util.zip.ZipEntry>()
        val it = z.entries()
        while (it.hasMoreElements()) all.add(it.nextElement())
        val e = all.firstOrNull {
            val n: String = it.name
            n.startsWith("META-INF/") && !n.substring(9).contains('/') &&
                (n.endsWith(".RSA", true) || n.endsWith(".DSA", true) || n.endsWith(".EC", true))
        } ?: return@runCatching null
        val bytes: ByteArray = z.getInputStream(e).use { it.readBytes() }
        CertificateFactory.getInstance("X.509")
            .generateCertificates(bytes.inputStream()).firstOrNull()?.encoded
    }
}.getOrNull()

private fun signingBlockCert(apk: File, blockId: Int): ByteArray? = runCatching {
    val raf = RandomAccessFile(apk, "r")
    try {
        val length = raf.length()
        if (length <= 0 || length > Int.MAX_VALUE) return@runCatching null
        val len: Int = length.toInt()
        val tailSize: Int = minOf(len, 66_000)
        val tail = ByteArray(tailSize)
        raf.seek((len - tailSize).toLong())
        raf.readFully(tail)
        val eocd = eocdOf(tail) ?: return@runCatching null
        val cdOff: Int = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (cdOff < 24 || cdOff > len) return@runCatching null
        val foot = ByteArray(24)
        raf.seek((cdOff - 24).toLong())
        raf.readFully(foot)
        if (String(foot, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") return@runCatching null
        val size: Long = ByteBuffer.wrap(foot, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val start: Int = cdOff - 8 - size.toInt()
        if (start < 0 || cdOff - start > len) return@runCatching null
        val blk = ByteArray(cdOff - start)
        raf.seek(start.toLong())
        raf.readFully(blk)
        fun i32(o: Int): Int {
            if (o >= 0 && o + 4 <= blk.size) {
                return ByteBuffer.wrap(blk, o, 4).order(ByteOrder.LITTLE_ENDIAN).int
            }
            return -1
        }
        var p = 8
        while (p + 12 <= blk.size - 24) {
            val pairLenLong = ByteBuffer.wrap(blk, p, 8).order(ByteOrder.LITTLE_ENDIAN).long
            if (pairLenLong < 4L || pairLenLong > (blk.size - p - 8).toLong()) break
            val pairLen = pairLenLong.toInt()
            if (i32(p + 8) == blockId) {
                var q = p + 12
                val signersLen: Int = i32(q)
                if (signersLen <= 0) return@runCatching null
                q += 4
                val signerLen: Int = i32(q)
                if (signerLen <= 0) return@runCatching null
                q += 4
                val signedLen: Int = i32(q)
                if (signedLen <= 0) return@runCatching null
                q += 4
                val digestsLen: Int = i32(q)
                if (digestsLen < 0) return@runCatching null
                q += 4 + digestsLen
                val certsLen: Int = i32(q)
                if (certsLen <= 0) return@runCatching null
                q += 4
                val certLen: Int = i32(q)
                if (certLen <= 0) return@runCatching null
                q += 4
                if (q + certLen > blk.size) return@runCatching null
                return@runCatching blk.copyOfRange(q, q + certLen)
            } else {
                p += 8 + pairLen
            }
        }
        null
    } finally {
        raf.close()
    }
}.getOrNull()

internal fun eocdOf(tail: ByteArray): Int? {
    if (tail.size < 22) return null
    for (i in tail.size - 22 downTo 0) {
        if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
            tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
        ) {
            val c = ByteBuffer.wrap(tail, i + 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            if (i + 22 + c == tail.size) return i
        }
    }
    return null
}

fun certSubject(cert: ByteArray): ByteArray? = runCatching {
    if (cert.size < 16) return@runCatching null
    val seqLen = Der.tlvLen(cert, 0)
    if (seqLen < 0) return@runCatching null
    var p = 2
    if (cert[1].toInt() and 0x80 != 0) p += cert[1].toInt() and 0x7F
    val tbs = Der.tlvLen(cert, p)
    if (tbs < 0) return@runCatching null
    var q = p + 2
    if (cert[p + 1].toInt() and 0x80 != 0) q += cert[p + 1].toInt() and 0x7F
    if (q < cert.size && cert[q] == 0xA0.toByte()) {
        val l = Der.tlvLen(cert, q)
        if (l < 0) return@runCatching null
        q += l
    }
    var step = 0
    while (step < 4) {
        val l = Der.tlvLen(cert, q)
        if (l < 0) return@runCatching null
        q += l
        step++
    }
    val sl = Der.tlvLen(cert, q)
    if (sl < 0) return@runCatching null
    cert.copyOfRange(q, q + sl)
}.getOrNull()
