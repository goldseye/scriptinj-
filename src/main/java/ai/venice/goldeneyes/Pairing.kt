package ai.venice.goldeneyes

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * Speaks the Android 12+ wireless-debugging pairing handshake.
 * The port is a TLS 1.3 tunnel; the 6 digit code is only half the password,
 * the other 64 bytes come out of the finished handshake.
 * Ed25519 maths is on BigInteger: slow, but it runs once.
 */
object Pairing {

    private const val VERSION = 1
    private const val T_SPAKE = 1
    private const val T_PEER = 2
    private const val KEY_RSA = 0
    private const val PEER_SIZE = 8192
    private const val GCM_INFO = "adb pairing_auth aes-128-gcm key"
    private const val EXPORT_LABEL = "adb-label\u0000"
    private const val CLIENT_NAME = "adb pair client\u0000"
    private const val SERVER_NAME = "adb pair server\u0000"
    private const val ALIAS = "adb"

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

    private fun decode(b: ByteArray): Pt? {
        if (b.size != 32) return null
        val yb = b.copyOf()
        val sign = (yb[31].toInt() and 0x80) != 0
        yb[31] = (yb[31].toInt() and 0x7f).toByte()
        var y = BigInteger.ZERO
        for (i in 31 downTo 0) y = y.shiftLeft(8).or(BigInteger.valueOf((yb[i].toInt() and 0xff).toLong()))
        if (y >= P) return null
        val den = D.multiply(y).multiply(y).add(BigInteger.ONE).mod(P)
        if (den.signum() == 0) return null
        val uu = y.multiply(y).subtract(BigInteger.ONE).mod(P)
            .multiply(runCatching { den.modInverse(P) }.getOrElse { return null }).mod(P)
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

    /** Elligator2, matching BoringSSL's hash-to-curve. */
    private fun fromHash(h: ByteArray): Pt? {
        val r = h.copyOf(32)
        r[31] = (r[31].toInt() and 0x7f).toByte()
        var u = BigInteger.ZERO
        for (i in 31 downTo 0) u = u.shiftLeft(8).or(BigInteger.valueOf((r[i].toInt() and 0xff).toLong()))
        val t = u.multiply(u).mod(P)
        val v = P.subtract(BigInteger.ONE.add(D.multiply(t)).mod(P)).mod(P)
        if (v.signum() == 0) return null
        val v3 = v.multiply(v).mod(P).multiply(v).mod(P)
        var vxx = v3.multiply(v3).mod(P)
        vxx = vxx.multiply(v).mod(P).multiply(u).mod(P)
        var check = vxx.modPow(P.subtract(BigInteger.valueOf(5)).shiftRight(3), P)
        check = check.multiply(v3).mod(P).multiply(u).mod(P)
        val chk = check.multiply(check).mod(P).multiply(v).mod(P)
        if (chk != u) {
            if (P.subtract(chk).mod(P) != u) return null
            check = check.multiply(SQRT_M1).mod(P)
        }
        var x = check.multiply(v).mod(P)
        val num = BigInteger.ONE.subtract(x.multiply(x)).mod(P)
        val den = BigInteger.ONE.subtract(D.multiply(x).multiply(x)).mod(P)
        if (den.signum() == 0) return null
        var y = sqrt(num.multiply(runCatching { den.modInverse(P) }.getOrElse { return null }).mod(P))
            ?: return null
        if (y.testBit(0)) y = P.subtract(y)
        if (y.signum() == 0 && x.signum() == 0) x = BigInteger.ONE
        return Pt(x, y)
    }

    /** my_name || their_name || label, both names carrying their trailing NUL. */
    private fun pointOf(myName: String, theirName: String, label: String, torsion: ByteArray): Pt {
        val md = MessageDigest.getInstance("SHA-512")
        md.update(myName.toByteArray(Charsets.US_ASCII))
        md.update(theirName.toByteArray(Charsets.US_ASCII))
        md.update(label.toByteArray(Charsets.US_ASCII))
        val base = fromHash(md.digest()) ?: throw IllegalStateException("hash to curve failed")
        val tor = decode(torsion) ?: throw IllegalStateException("bad torsion point")
        return add(base, tor)
    }

    private fun scalarOf(password: ByteArray): BigInteger =
        BigInteger(1, MessageDigest.getInstance("SHA-512").digest(password)).mod(L)

    private fun hkdf(ikm: ByteArray): ByteArray {
        val prk: ByteArray = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        }.doFinal(ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
        mac.update(GCM_INFO.toByteArray())
        mac.update(1)
        return mac.doFinal().copyOf(16)
    }

    /** Counter is big-endian and starts at 1, as adbd's aes_128_gcm does. */
    private class Crypt(key: ByteArray) {
        private var counter = 0
        fun run(plain: ByteArray, encrypt: Boolean): ByteArray {
            val iv = ByteArray(12)
            val c = ++counter
            iv[0] = ((c shr 24) and 0xff).toByte()
            iv[1] = ((c shr 16) and 0xff).toByte()
            iv[2] = ((c shr 8) and 0xff).toByte()
            iv[3] = (c and 0xff).toByte()
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(
                if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, iv)
            )
            return ci.doFinal(plain)
        }
    }

    private fun peerInfo(rsa: ByteArray): ByteArray {
        val out = ByteArray(PEER_SIZE)
        out[0] = KEY_RSA.toByte()
        System.arraycopy(rsa, 0, out, 1, rsa.size)
        return out
    }

    private fun keyMaterial(sock: Socket): ByteArray {
        val label = EXPORT_LABEL.toByteArray(Charsets.US_ASCII)
        val c = Class.forName("org.conscrypt.Conscrypt")
        for (m in c.methods) {
            if (m.name != "exportKeyingMaterial") continue
            val ps = m.parameterTypes
            if (ps.size != 4 || ps[0] != Socket::class.java || ps[1] != String::class.java) continue
            val out = m.invoke(null, sock, String(label, Charsets.US_ASCII), null, 64)
            if (out is ByteArray && out.size == 64) return out
        }
        throw IllegalStateException("no keying material export, conscrypt missing")
    }

    private class KeyManager(private val priv: PrivateKey, private val chain: Array<X509Certificate>) :
        X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String> = arrayOf(ALIAS)
        override fun chooseClientAlias(
            keyType: Array<out String>?, issuers: Array<Principal>?, socket: Socket?
        ): String = ALIAS

        override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null
        override fun chooseServerAlias(
            keyType: String?, issuers: Array<Principal>?, socket: Socket?
        ): String? = null

        override fun getCertificateChain(alias: String?): Array<X509Certificate> = chain
        override fun getPrivateKey(alias: String?): PrivateKey = priv

        override fun chooseEngineClientAlias(
            keyType: Array<out String>?, issuers: Array<Principal>?, engine: SSLEngine?
        ): String = ALIAS

        override fun chooseEngineServerAlias(
            keyType: String?, issuers: Array<Principal>?, engine: SSLEngine?
        ): String? = null
    }

    private object TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun tls(ctx: Context, host: String, port: Int): SSLSocket {
        val id = Signer(ctx).identity(null)
        val chain = arrayOf(Signer(ctx).certOf(id.second))
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, id.first, CharArray(0), chain)
        }
        val km = KeyManager(id.first, chain)
        val tm = TrustAll
        val c = SSLContext.getInstance("TLSv1.3")
        c.init(arrayOf(km), arrayOf(tm), rnd)
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), 12_000)
        raw.soTimeout = 25_000
        val s = c.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        s.sslParameters = s.sslParameters.apply {
            protocols = arrayOf("TLSv1.3")
            applicationProtocols = arrayOf("adb")
        }
        s.startHandshake()
        return s
    }

    /** Returns null on success, or a readable reason. */
    fun pair(ctx: Context, host: String, port: Int, code: String, name: String): String? {
        var sock: Socket? = null
        try {
            // the keypair must exist before anything reads the public half
            val key = Wireless.keys(ctx) ?: return "could not make an adb key"
            val pub = Wireless.pubStruct(ctx) ?: return "could not read the adb key"

            sock = tls(ctx, host, port)
            val input = DataInputStream(sock.getInputStream())
            val output = DataOutputStream(sock.getOutputStream())

            val password = code.toByteArray() + keyMaterial(sock)

            fun send(type: Int, body: ByteArray) {
                output.write(VERSION)
                output.write(type)
                output.write((body.size shr 24) and 0xff)
                output.write((body.size shr 16) and 0xff)
                output.write((body.size shr 8) and 0xff)
                output.write(body.size and 0xff)
                output.write(body)
                output.flush()
            }

            fun read(): Pair<Int, ByteArray> {
                val v = input.readUnsignedByte()
                if (v != VERSION) throw IllegalStateException("bad packet version $v")
                val t = input.readUnsignedByte()
                val n = (input.readUnsignedByte() shl 24) or (input.readUnsignedByte() shl 16) or
                    (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                if (n < 0 || n > PEER_SIZE + 64) throw IllegalStateException("bad packet size $n")
                val b = ByteArray(n)
                input.readFully(b)
                return t to b
            }

            val w = scalarOf(password)
            val m = pointOf(CLIENT_NAME, SERVER_NAME, "M", MASK)
            val nPt = pointOf(CLIENT_NAME, SERVER_NAME, "N", MASK_N)
            val x = BigInteger(1, MessageDigest.getInstance("SHA-256").digest(ByteArray(32).also { rnd.nextBytes(it) })).mod(L)
            val bigX = add(mul(x, Pt(BX, BY)), mul(w, m))

            send(T_SPAKE, encode(bigX))

            val first = read()
            if (first.first != T_SPAKE) return "expected spake, got ${first.first}"
            if (first.second.size != 32) return "bad spake length ${first.second.size}"

            val bigY = decode(first.second) ?: return "spake point not on the curve"
            var k = mul(x, add(bigY, neg(mul(w, nPt))))
            repeat(3) { k = add(k, k) }

            val crypt = Crypt(hkdf(encode(k)))

            send(T_PEER, crypt.run(peerInfo(pub), true))

            val second = read()
            if (second.first != T_PEER) return "expected peer info, got ${second.first}"
            val plain = runCatching { crypt.run(second.second, false) }
                .getOrElse { return "peer info decrypt failed" }
            if (plain.size != PEER_SIZE) return "bad peer info size ${plain.size}"
            if (plain[0].toInt() != KEY_RSA) return "peer info is not an rsa key"

            return null
        } catch (t: Throwable) {
            return "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { sock?.close() }
        }
    }
}
