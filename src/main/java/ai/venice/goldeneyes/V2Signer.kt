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
    private const val DIGEST_ALG = 1
    private const val CHUNK = 1 shl 20

    private fun le32(v: Int): ByteArray =
        byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
        )

    private fun le64(v: Long): ByteArray = ByteArray(8) { i -> ((v shr (8 * i)) and 0xFF).toByte() }

    private fun read32(b: ByteArray, o: Int): Int =
        ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun eocdOf(tail: ByteArray): Int? {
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

    /** Feeds one buffer into the chunked digest the v2 scheme expects. */
    private fun chunkInto(md: MessageDigest, buf: ByteArray) {
        var p = 0
        while (p < buf.size) {
            val n = minOf(CHUNK, buf.size - p)
            val h = MessageDigest.getInstance("SHA-256")
            h.update(0xa5.toByte())
            h.update(le32(n))
            h.update(buf, p, n)
            md.update(h.digest())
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

            val sigLen = (key.modulus.bitLength() + 7) / 8
            val digestsLen = 12 + 32
            val certsLen = 4 + cert.size

            val head = ByteArray(cdOff)
            raf.seek(0)
            raf.readFully(head)
            val cd = ByteArray(cdSize)
            raf.seek(cdOff.toLong())
            raf.readFully(cd)

            fun build(pad: Int, digest: ByteArray): ByteArray {
                val attrs = ByteArrayOutputStream().apply {
                    write(le64((12 + pad - 8).toLong())); write(le32(PAD_ID)); write(ByteArray(pad))
                }.toByteArray()
                val digests = ByteArrayOutputStream().apply {
                    write(le32(DIGEST_ALG)); write(le32(digest.size)); write(digest)
                }.toByteArray()
                val signed = ByteArrayOutputStream().apply {
                    write(le32(digests.size)); write(digests)
                    write(le32(certsLen)); write(le32(cert.size)); write(cert)
                    write(le32(attrs.size)); write(attrs)
                }.toByteArray()
                val toSign = ByteArrayOutputStream().apply { write(le32(signed.size)); write(signed) }.toByteArray()
                val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(toSign) }.sign()
                val signer = ByteArrayOutputStream().apply {
                    write(le32(signed.size)); write(signed)
                    write(le32(sig.size)); write(sig)
                    write(le32(pub.size)); write(pub)
                }.toByteArray()
                val value = ByteArrayOutputStream().apply { write(le32(signer.size)); write(signer) }.toByteArray()
                return ByteArrayOutputStream().apply {
                    write(le64((4 + value.size).toLong())); write(le32(BLOCK_ID)); write(value)
                }.toByteArray()
            }

            // pass one: settle the size so the padding to a 4 KiB boundary is known
            val skeleton = build(0, ByteArray(32))
            val fixed = 8 + skeleton.size + 8 + 16
            val pad = (4096 - (fixed % 4096)) % 4096
            val blockLen = 8 + skeleton.size + pad + 8 + 16

            // the EOCD is part of the digest, with the cd offset moved past the block
            val patchedEocd = tail.copyOfRange(eocd, tailLen)
            ByteBuffer.wrap(patchedEocd, 16, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(cdOff + blockLen)

            val outer = MessageDigest.getInstance("SHA-256")
            chunkInto(outer, head)
            chunkInto(outer, cd)
            chunkInto(outer, patchedEocd)
            val digest = outer.digest()

            val pair = build(pad, digest)
            check(8 + pair.size + 8 + 16 == blockLen) { "block length drifted" }

            val block = ByteArrayOutputStream().apply {
                write(le64((pair.size + 8 + 16).toLong()))
                write(pair)
                write(le64((pair.size + 8 + 16).toLong()))
                write(MAGIC.toByteArray(Charsets.US_ASCII))
            }.toByteArray()
            check(block.size == blockLen) { "block length drifted" }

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
