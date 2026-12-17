package ai.venice.goldeneyes

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPrivateKey

/** Fallback v2 signer, used only when apksig refuses the rebuilt apk. */
object V2 {
    private const val MAGIC = "APK Sig Block 42"
    private const val BLOCK_ID = 0x7109871a
    private const val PAD_ID = 0x42726577
    // APK Signature Scheme v2 ID for RSASSA-PKCS1-v1_5 with SHA-256.
    private const val SIG_ALG = 0x0103
    private const val CHUNK = 1 shl 20

    private fun le32(v: Int): ByteArray =
        byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
        )

    private fun le64(v: Long): ByteArray = ByteArray(8) { i -> ((v shr (8 * i)) and 0xFF).toByte() }

    private fun read32(b: ByteArray, o: Int): Int =
        ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int

    /** Prefixes the concatenation of parts with its uint32 little-endian length. */
    private fun lp(vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()
        return ByteArrayOutputStream().apply { write(le32(body.size)); write(body) }.toByteArray()
    }

    /** Adds the chunk digests for one section. Sections never share a chunk. */
    private fun chunkInto(buf: ByteArray, out: MutableList<ByteArray>) {
        var p = 0
        while (p < buf.size) {
            val n = minOf(CHUNK, buf.size - p)
            val h = MessageDigest.getInstance("SHA-256")
            h.update(0xa5.toByte())
            h.update(le32(n))
            h.update(buf, p, n)
            out += h.digest()
            p += n
        }
    }

    fun sign(file: File, key: RSAPrivateKey, cert: ByteArray, pub: ByteArray) {
        val raf = RandomAccessFile(file, "rw")
        try {
            val len = raf.length()
            val tailLen = minOf(len, 66_000L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(len - tailLen)
            raf.readFully(tail)
            val eocd = eocdOf(tail) ?: error("no end of central directory")
            val cdSize = read32(tail, eocd + 12)
            val cdOff = read32(tail, eocd + 16)
            require(cdOff > 0 && cdSize > 0) { "central directory out of range" }

            val head = ByteArray(cdOff)
            raf.seek(0)
            raf.readFully(head)
            val cd = ByteArray(cdSize)
            raf.seek(cdOff.toLong())
            raf.readFully(cd)

            fun build(digest: ByteArray): ByteArray {
                val digestEntry = lp(le32(SIG_ALG), le32(digest.size), digest)
                val digests = lp(digestEntry)
                val certs = lp(lp(cert))
                val attrs = lp()
                val signed = ByteArrayOutputStream().apply {
                    write(digests)
                    write(certs)
                    write(attrs)
                }.toByteArray()
                val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(signed) }.sign()
                val signature = lp(le32(SIG_ALG), le32(sig.size), sig)
                val signatures = lp(signature)
                val signer = ByteArrayOutputStream().apply {
                    write(lp(signed))
                    write(signatures)
                    write(lp(pub))
                }.toByteArray()
                val value = lp(lp(signer))
                return ByteArrayOutputStream().apply {
                    write(le64((4 + value.size).toLong())); write(le32(BLOCK_ID)); write(value)
                }.toByteArray()
            }

            // Settle the padding pair so the whole signing block is a multiple of 4 KiB.
            val skeleton = build(ByteArray(32))
            val baseLen = 8 + skeleton.size + 12 + 8 + 16
            val padBytes = (4096 - (baseLen % 4096)) % 4096
            val totalLen = baseLen + padBytes
            val outerLen = totalLen - 8

            // The digest uses the original EOCD offset, which points at the head end.
            val digestEocd = tail.copyOfRange(eocd, tailLen)
            val patchedEocd = digestEocd.copyOf()
            ByteBuffer.wrap(patchedEocd, 16, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(cdOff + totalLen)

            val chunkDigests = ArrayList<ByteArray>()
            chunkInto(head, chunkDigests)
            chunkInto(cd, chunkDigests)
            chunkInto(digestEocd, chunkDigests)
            val digest = MessageDigest.getInstance("SHA-256").apply {
                update(0x5a.toByte())
                update(le32(chunkDigests.size))
                chunkDigests.forEach { update(it) }
            }.digest()

            val pair = build(digest)
            val padPair = ByteArrayOutputStream().apply {
                write(le64((4 + padBytes).toLong()))
                write(le32(PAD_ID))
                write(ByteArray(padBytes))
            }.toByteArray()
            check(8 + pair.size + padPair.size + 8 + 16 == totalLen) { "block length drifted" }

            val block = ByteArrayOutputStream().apply {
                write(le64(outerLen.toLong()))
                write(pair)
                write(padPair)
                write(le64(outerLen.toLong()))
                write(MAGIC.toByteArray(Charsets.US_ASCII))
            }.toByteArray()
            check(block.size == totalLen) { "block length drifted" }

            raf.seek(cdOff.toLong())
            raf.write(block)
            raf.write(cd)
            raf.write(patchedEocd)
            raf.setLength(raf.filePointer)
        } finally {
            raf.close()
        }
    }
}
