package ai.venice.goldeneyes

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt

/**
 * Wireless-debugging pairing.
 *
 * The pairing port is a TLS 1.3 tunnel. We present the adb keypair as a
 * self-signed certificate, finish the handshake, export 64 bytes under the
 * "adb-label" label and append them to the six digit code. That 70 byte blob
 * is the SPAKE2 password. Everything after that runs inside the tunnel.
 *
 * Envelope type numbers matter: the headset's server only accepts 0 for the
 * handshake message and 1 for the key card. Getting those backwards makes the
 * server hang up on the first packet.
 */
object Pairing {

    private const val VERSION = 1
    private const val T_SPAKE = 0
    private const val T_PEER = 1
    private const val KEY_RSA = 0
    private const val PEER_INFO = 8192
    private const val MAX_PAYLOAD = 16384
    private const val GCM_INFO = "adb pairing_auth aes-128-gcm key"
    private const val ALIAS = "goldeneyes"
    private const val DEFAULT_EXPONENT = 65537L
    private const val CONNECT_MS = 5_000
    private const val READ_MS = 5_000
    private const val GAP_MS = 120L

    private val LABELS = arrayOf("adb-label\u0000", "adb-label")

    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val D = BigInteger("-121665").mod(P).multiply(BigInteger("121666").modInverse(P)).mod(P)
    private val L = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val SQRT_M1 = BigInteger("19681161376707505956807079304988542015446066515923890162744021073123829784752")
    private val BX = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    private val BY = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")
    private val BASE = Pt(BX, BY)

    private val MASK = hex("6a4c93667d862b34647aeb18d9b08a4c2c1f7f2bb40f4b316a260c92f135c32f")
    private val MASK_N = hex("3022a03db038c04f1f20566a8c16951e96c4e597185a39cf041b29a90fdd293e")
    private val LABEL_M = ByteArray(32).also { it[0] = 'M'.code.toByte() }
    private val LABEL_N = ByteArray(32).also { it[0] = 'N'.code.toByte() }

    private val CLIENT_NAME = "adb pair client\u0000".toByteArray()
    private val SERVER_NAME = "adb pair server\u0000".toByteArray()

    private val rnd = SecureRandom()

    private var remembered: RSAPrivateKey? = null

    /** AUTHOR: mask added as a decoded point. HASHED: mask folded into the hash. */
    private enum class Mode { HASHED, AUTHOR }

    /** The counter runs little endian from byte 0, which is what the server does. */
    private enum class Nonce { LE32, BE64, BE64_OFF4 }

    /**
     * Ordered by evidence: the server passes party names, so the named
     * derivation is tried before the bare one, and the little endian counter
     * before the odd ones.
     */
    private val TRIES: List<Triple<Mode, String, Nonce>> = buildList {
        for (m in listOf(Mode.HASHED, Mode.AUTHOR)) {
            for (l in LABELS) {
                for (n in Nonce.values()) add(Triple(m, l, n))
            }
        }
    }

    private val TRUST = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf<X509Certificate>()
    }

    private class Pt(val x: BigInteger, val y: BigInteger)

    private class Crypt(private val key: ByteArray, private val nonce: Nonce) {
        private var counter = 0L

        fun run(plain: ByteArray, encrypt: Boolean): ByteArray {
            val iv = ByteArray(12)
            val c = counter++
            when (nonce) {
                Nonce.LE32 -> {
                    var v = c.toInt()
                    for (i in 0 until 4) {
                        iv[i] = (v and 0xff).toByte()
                        v = v ushr 8
                    }
                }
                Nonce.BE64 -> {
                    var v = c
                    for (i in 7 downTo 0) {
                        iv[i] = (v and 0xff).toByte()
                        v = v ushr 8
                    }
                }
                Nonce.BE64_OFF4 -> {
                    var v = c
                    for (i in 11 downTo 4) {
                        iv[i] = (v and 0xff).toByte()
                        v = v ushr 8
                    }
                }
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

    private class ClientKeyManager(
        private val priv: PrivateKey,
        private val chain: Array<X509Certificate>
    ) : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String> = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, socket: Socket?): String = ALIAS
        override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String> = arrayOf(ALIAS)
        override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: Socket?): String = ALIAS
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = chain
        override fun getPrivateKey(alias: String?): PrivateKey = priv
        override fun chooseEngineClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?): String = ALIAS
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<Principal>?, engine: SSLEngine?): String = ALIAS
    }

    /** Lets a caller that already holds the key use the short call shape. */
    fun remember(priv: RSAPrivateKey) {
        remembered = priv
    }

    /** Switches the good crypto engine on and leaves it on. */
    private fun installProvider() {
        if (Security.getProvider("Conscrypt") != null) return
        runCatching { Security.insertProviderAt(Conscrypt.newProvider(), 1) }
    }

    fun pair(host: String, port: Int, code: String, rsa: ByteArray, name: String): String? {
        val priv = remembered ?: return "no key loaded, connect once first"
        return pair(host, port, code, priv, rsa, name)
    }

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte() }

    private fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        for (p in parts) md.update(p)
        return md.digest()
    }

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
    private fun fromHash(h0: ByteArray): Pt {
        val r = h0.copyOf(32)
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

    private fun pointOf(mode: Mode, label: ByteArray, mask: ByteArray): Pt =
        if (mode == Mode.AUTHOR) add(fromHash(sha512(label)), decode(mask))
        else fromHash(sha512(label, mask))

    private fun scalarOf(mode: Mode, password: ByteArray): BigInteger =
        if (mode == Mode.AUTHOR) BigInteger(1, sha512(password)).mod(L)
        else BigInteger(1, sha512(sha512(CLIENT_NAME).copyOf(32), sha512(SERVER_NAME).copyOf(32), password)).mod(L)

    private fun hkdf(ikm: ByteArray): ByteArray {
        val prk = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        }.doFinal(ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
        mac.update(GCM_INFO.toByteArray())
        mac.update(1)
        return mac.doFinal().copyOf(16)
    }

    private fun send(out: DataOutputStream, type: Int, body: ByteArray) {
        out.writeByte(VERSION)
        out.writeByte(type)
        out.writeInt(body.size)
        out.write(body)
        out.flush()
    }

    private fun read(input: DataInputStream): Pair<Int, ByteArray> {
        val v = input.readUnsignedByte()
        if (v != VERSION) throw IllegalStateException("bad packet version $v")
        val t = input.readUnsignedByte()
        val n = input.readInt()
        if (n <= 0 || n > MAX_PAYLOAD) throw IllegalStateException("bad packet size $n")
        val b = ByteArray(n)
        input.readFully(b)
        return t to b
    }

    private fun peerInfo(rsa: ByteArray): ByteArray {
        val b = ByteArray(PEER_INFO)
        b[0] = KEY_RSA.toByte()
        System.arraycopy(rsa, 0, b, 1, minOf(rsa.size, PEER_INFO - 1))
        return b
    }

    private fun selfSigned(priv: RSAPrivateKey, name: String): ByteArray {
        // Android's RSAKey has no getPublicExponent, only the CRT interface does.
        val exponent = (priv as? RSAPrivateCrtKey)?.publicExponent ?: BigInteger.valueOf(DEFAULT_EXPONENT)
        val spki = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(priv.modulus, exponent)).encoded
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        val nb = fmt.format(Date(now - 86_400_000L))
        val na = fmt.format(Date(now + 9L * 365 * 86_400_000L))
        val cn = name.ifBlank { "goldeneyes" }
        val dn = Der.seq(
            Der.set(Der.seq(Der.oid(2, 5, 4, 3), Der.octet(cn.toByteArray()))),
            Der.set(Der.seq(Der.oid(2, 5, 4, 6), Der.octet("GE".toByteArray())))
        )
        val sigOid = Der.seq(Der.oid(1, 2, 840, 113549, 1, 1, 11), Der.nullValue())
        val tbs = Der.seq(
            Der.explicit(0, Der.int(BigInteger.valueOf(2))),
            Der.int(BigInteger.ONE),
            sigOid,
            dn,
            Der.seq(Der.utcTime(nb), Der.utcTime(na)),
            dn,
            spki
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(priv); update(tbs) }.sign()
        return Der.seq(tbs, sigOid, Der.bitString(sig))
    }

    private fun context(priv: RSAPrivateKey, cert: X509Certificate): SSLContext {
        installProvider()
        val km = ClientKeyManager(priv, arrayOf(cert))
        val ctx = SSLContext.getInstance("TLSv1.3")
        ctx.init(arrayOf<KeyManager>(km), arrayOf<TrustManager>(TRUST), SecureRandom())
        return ctx
    }

    /** Returns null on success, or a readable reason. */
    fun pair(host: String, port: Int, code: String, priv: RSAPrivateKey, rsa: ByteArray, name: String): String? {
        var last = "no attempt"
        var wrongCode = false
        var tries = 0
        for ((mode, label, nonce) in TRIES) {
            if (tries > 0) Thread.sleep(GAP_MS)
            tries++
            val r = attempt(host, port, code, priv, rsa, name, mode, label, nonce)
            if (r == null) return null
            if (r == "wrong code") wrongCode = true
            last = r
        }
        return if (wrongCode) "wrong code, check the six digits" else last
    }

    private fun attempt(
        host: String,
        port: Int,
        code: String,
        priv: RSAPrivateKey,
        rsa: ByteArray,
        name: String,
        mode: Mode,
        label: String,
        nonce: Nonce
    ): String? {
        var raw: Socket? = null
        var sock: SSLSocket? = null
        try {
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(selfSigned(priv, name))) as X509Certificate

            val plain = Socket()
            raw = plain
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(host, port), CONNECT_MS)
            plain.soTimeout = READ_MS

            val s = context(priv, cert).socketFactory
                .createSocket(plain, host, port, true) as SSLSocket
            sock = s
            if (!Conscrypt.isConscrypt(s)) return "secure socket is not conscrypt backed"

            s.enabledProtocols = arrayOf("TLSv1.3")
            val params = s.sslParameters
            params.applicationProtocols = arrayOf("adb")
            s.sslParameters = params
            s.soTimeout = READ_MS
            s.startHandshake()

            val material = Conscrypt.exportKeyingMaterial(s, label, null, 64)
            if (material.size != 64) return "exporter returned ${material.size} bytes"

            val password = code.toByteArray() + material
            val mine = peerInfo(rsa)
            val w = scalarOf(mode, password)
            val m = pointOf(mode, LABEL_M, MASK)
            val nPt = pointOf(mode, LABEL_N, MASK_N)
            val x = BigInteger(1, sha512(ByteArray(32).also { rnd.nextBytes(it) }).copyOf(32)).mod(L)
            val bigX = add(mul(x, BASE), mul(w, m))

            val out = DataOutputStream(s.outputStream)
            val input = DataInputStream(s.inputStream)

            send(out, T_SPAKE, encode(bigX))

            val first = read(input)
            if (first.first != T_SPAKE) return "expected handshake, got ${first.first}"
            if (first.second.size != 32) return "bad handshake length ${first.second.size}"
            val bigY = decode(first.second)

            var k = mul(x, add(bigY, neg(mul(w, nPt))))
            repeat(3) { k = add(k, k) }
            val crypt = Crypt(hkdf(sha512(encode(k)).copyOf(32)), nonce)

            send(out, T_PEER, crypt.run(mine, true))

            val second = read(input)
            if (second.first != T_PEER) return "expected key card, got ${second.first}"
            val plainInfo = runCatching { crypt.run(second.second, false) }
                .getOrElse { return "wrong code" }
            if (plainInfo.size != PEER_INFO) return "key card was ${plainInfo.size} bytes"
            return null
        } catch (t: Throwable) {
            return "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { sock?.close() }
            runCatching { raw?.close() }
        }
    }
}
