package ai.venice.goldeneyes

import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Speaks the wireless-debugging pairing handshake adbd expects.
 * Ed25519 maths is done on BigInteger: slow, but it only runs once.
 */
object Pairing {

    private const val VERSION = 1
    private const val T_SPAKE = 0
    private const val T_PEER = 1
    private const val T_REQUEST = 2
    private const val T_RESPONSE = 3
    private const val KEY_RSA = 0
    private const val GCM_INFO = "adb pairing_auth aes-128-gcm key"

    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val D = BigInteger("-121665").mod(P).multiply(BigInteger("121666").modInverse(P)).mod(P)
    private val L = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val SQRT_M1 = BigInteger("19681161376707505956807079304988542015446066515923890162744021073123829784752")
    private val BX = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    private val BY = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")

    private val MASK = hex("6a4c93667d862b34647aeb18d9b08a4c2c1f7f2bb40f4b316a260c92f135c32f")
    private val MASK_N = hex("3022a03db038c04f1f20566a8c16951e96c4e597185a39cf041b29a90fdd293e")

    private val rnd = SecureRandom()

    private class Pt(val x: BigInteger, val y: BigInteger)

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte() }

    private fun add(a: Pt, b: Pt): Pt {
        val xx = a.x.multiply(b.x).mod(P)
        val yy = a.y.multiply(b.y).mod(P)
        val dxy = D.multiply(xx).multiply(yy).mod(P)
        val x = a.x.multiply(b.y).add(b.x.multiply(a.y)).mod(P)
            .multiply(BigInteger.ONE.add(dxy).mod(P).modInverse(P)).mod(P)
        val y = yy.add(xx).mod(P)
            .multiply(BigInteger.ONE.subtract(dxy).mod(P).modInverse(P)).mod(P)
        return Pt(x, y)
    }

    private fun mul(k0: BigInteger, p: Pt): Pt {
        var k = k0.mod(L)
        var acc = Pt(BigInteger.ZERO, BigInteger.ONE)
        var base = p
        while (k.signum() > 0) {
            if (k.testBit(0)) acc = add(acc, base)
            base = add(base, base)
            k = k.shiftRight(1)
        }
        return acc
    }

    private fun neg(p: Pt) = Pt(P.subtract(p.x).mod(P), p.y)

    private fun encode(p: Pt): ByteArray {
        val b = ByteArray(32)
        val yb = p.y.toByteArray()
        for (i in 0 until 32) {
            val idx = yb.size - 1 - i
            b[i] = if (idx >= 0) yb[idx] else 0
        }
        b[31] = (b[31].toInt() and 0x7f).toByte()
        if (p.x.testBit(0)) b[31] = (b[31].toInt() or 0x80).toByte()
        return b
    }

    private fun decode(b: ByteArray): Pt {
        val yb = b.copyOf()
        val sign = (yb[31].toInt() and 0x80) != 0
        yb[31] = (yb[31].toInt() and 0x7f).toByte()
        var y = BigInteger.ZERO
        for (i in 31 downTo 0) y = y.shiftLeft(8).or(BigInteger.valueOf((yb[i].toInt() and 0xff).toLong()))
        val uu = y.multiply(y).subtract(BigInteger.ONE).mod(P).multiply(
            D.multiply(y).multiply(y).add(BigInteger.ONE).mod(P).modInverse(P)
        ).mod(P)
        var x = uu.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).mod(P) != uu) x = x.multiply(SQRT_M1).mod(P)
        if (x.testBit(0) != sign) x = P.subtract(x)
        return Pt(x, y)
    }

    private fun sqrt(v: BigInteger): BigInteger? {
        if (v.signum() == 0) return BigInteger.ZERO
        var r = v.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (r.multiply(r).mod(P) != v.mod(P)) {
            r = r.multiply(SQRT_M1).mod(P)
            if (r.multiply(r).mod(P) != v.mod(P)) return null
        }
        return r
    }

    /** Elligator2, matching BoringSSL's hash-to-curve for this group. */
    private fun fromHash(h: ByteArray): Pt {
        val r = h.copyOf(32)
        r[31] = (r[31].toInt() and 0x7f).toByte()
        var u = BigInteger.ZERO
        for (i in 31 downTo 0) u = u.shiftLeft(8).or(BigInteger.valueOf((r[i].toInt() and 0xff).toLong()))
        val t = u.multiply(u).mod(P)
        val v = P.subtract(BigInteger.ONE.add(D.multiply(t)).mod(P)).mod(P)
        val v3 = v.multiply(v).mod(P).multiply(v).mod(P)
        var vxx = v3.multiply(v3).mod(P)
        vxx = vxx.multiply(v).mod(P).multiply(u).mod(P)
        var check = vxx.modPow(P.subtract(BigInteger.valueOf(5)).shiftRight(3), P)
        check = check.multiply(v3).mod(P).multiply(u).mod(P)
        val chk = check.multiply(check).mod(P).multiply(v).mod(P)
        if (chk != u) {
            if (P.subtract(chk).mod(P) == u) check = check.multiply(SQRT_M1).mod(P)
        }
        var x = check.multiply(v).mod(P)
        val num = BigInteger.ONE.subtract(x.multiply(x)).mod(P)
        val den = BigInteger.ONE.subtract(D.multiply(x).multiply(x)).mod(P)
        var y = sqrt(num.multiply(den.modInverse(P)).mod(P)) ?: BigInteger.ONE
        if (y.testBit(0)) y = P.subtract(y)
        if (y.signum() == 0 && x.signum() == 0) x = BigInteger.ONE
        return Pt(x, y)
    }

    private fun pointOf(label: ByteArray, torsion: ByteArray): Pt {
        val h = MessageDigest.getInstance("SHA-512").digest(label)
        return add(fromHash(h), decode(torsion))
    }

    private fun scalarOf(code: ByteArray): BigInteger {
        val h = MessageDigest.getInstance("SHA-512").digest(code)
        return BigInteger(1, h).mod(L)
    }

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    private fun hkdf(ikm: ByteArray): ByteArray {
        val prk: ByteArray = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        }.doFinal(ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
        mac.update(GCM_INFO.toByteArray())
        mac.update(1)
        return mac.doFinal().copyOf(16)
    }

    private class Crypt(private val key: ByteArray) {
        private var counter = 0
        fun run(plain: ByteArray, encrypt: Boolean): ByteArray {
            val iv = ByteArray(12)
            var c = counter++
            for (i in 0 until 4) {
                iv[i] = (c and 0xff).toByte()
                c = c shr 8
            }
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(
                if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, iv)
            )
            return ci.doFinal(plain)
        }
    }

    private fun peerInfo(name: String, rsa: ByteArray): ByteArray {
        val nb = name.toByteArray()
        val out = ByteArray(1 + rsa.size + 4 + nb.size)
        out[0] = KEY_RSA.toByte()
        System.arraycopy(rsa, 0, out, 1, rsa.size)
        var l = nb.size
        for (i in 0 until 4) {
            out[1 + rsa.size + i] = (l and 0xff).toByte()
            l = l shr 8
        }
        System.arraycopy(nb, 0, out, 1 + rsa.size + 4, nb.size)
        return out
    }

    /** Returns null on success, or a readable reason. */
    fun pair(host: String, port: Int, code: String, rsa: ByteArray, name: String): String? {
        val sock = Socket()
        try {
            sock.connect(InetSocketAddress(host, port), 12_000)
            sock.soTimeout = 20_000
            val input = DataInputStream(sock.getInputStream())
            val output = DataOutputStream(sock.getOutputStream())

            val mine = peerInfo(name, rsa)
            val password = code.toByteArray()

            output.write(("adb pair client").toByteArray().copyOf(16))
            output.flush()
            val greeting = ByteArray(16)
            input.readFully(greeting)
            if (String(greeting).trim('\u0000') != "adb pair server") return "unexpected greeting"

            fun send(type: Int, body: ByteArray) {
                output.write(VERSION)
                output.write(type)
                var n = body.size
                for (i in 0 until 4) {
                    output.write(n and 0xff)
                    n = n shr 8
                }
                output.write(body)
                output.flush()
            }

            fun read(): Pair<Int, ByteArray> {
                val v = input.readUnsignedByte()
                if (v != VERSION) throw IllegalStateException("bad packet version $v")
                val t = input.readUnsignedByte()
                var n = 0
                for (i in 0 until 4) n = n or (input.readUnsignedByte() shl (8 * i))
                if (n < 0 || n > 8192) throw IllegalStateException("bad packet size $n")
                val b = ByteArray(n)
                input.readFully(b)
                return t to b
            }

            send(T_REQUEST, ByteArray(0))
            val first = read()
            if (first.first != T_PEER) return "expected peer info, got ${first.first}"
            val theirPeer = first.second

            send(T_PEER, mine)

            val second = read()
            if (second.first != T_SPAKE) return "expected spake, got ${second.first}"
            val theirSpake = second.second.copyOfRange(theirPeer.size, second.second.size)
            if (theirSpake.size != 32) return "bad spake length"

            val w = scalarOf(password)
            val m = pointOf("M".toByteArray(), MASK)
            val nPt = pointOf("N".toByteArray(), MASK_N)
            val x = BigInteger(1, MessageDigest.getInstance("SHA-256").digest(ByteArray(32).also { rnd.nextBytes(it) })).mod(L)
            val bigX = add(mul(x, Pt(BX, BY)), mul(w, m))
            val bigY = decode(theirSpake)
            var k = mul(x, add(bigY, neg(mul(w, nPt))))
            repeat(3) { k = add(k, k) }

            val mySpake = encode(bigX)
            val theirSpakeBytes = theirSpake

            val material = MessageDigest.getInstance("SHA-512").let {
                it.update(password)
                it.update(mine)
                it.update(theirPeer)
                it.update(mySpake)
                it.update(theirSpakeBytes)
                it.update(encode(k))
                it.digest()
            }
            val crypt = Crypt(hkdf(material))
            val confirm = sha256(password, mine, theirPeer, mySpake, theirSpakeBytes)

            send(T_SPAKE, mine + mySpake)

            val third = read()
            if (third.first != T_REQUEST) return "expected request, got ${third.first}"
            val theirHash = runCatching { crypt.run(third.second, false) }
                .getOrElse { return "decrypt failed" }
            if (!theirHash.contentEquals(confirm)) return "confirmation mismatch"

            send(T_RESPONSE, crypt.run(confirm, true))
            return null
        } catch (t: Throwable) {
            return "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { sock.close() }
        }
    }
}
