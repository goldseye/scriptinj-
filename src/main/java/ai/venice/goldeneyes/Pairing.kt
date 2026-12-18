package ai.venice.goldeneyes

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.Provider
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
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
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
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
    private const val KEY_GUID = 1
    private const val PEER_INFO = 8192
    private const val RSA_STRUCT_SIZE = 524
    private const val MAX_PAYLOAD = 16384
    private const val GCM_INFO = "adb pairing_auth aes-128-gcm key"
    private const val ALIAS = "goldeneyes"
    private const val CONNECT_MS = 5_000
    private const val READ_MS = 8_000

    // Android's ADB pairing profile uses the NUL-terminated TLS exporter label.
    private val LABELS = arrayOf("adb-label\u0000")

    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val D = BigInteger("-121665").mod(P).multiply(BigInteger("121666").modInverse(P)).mod(P)
    private val L = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val SQRT_M1 = BigInteger("19681161376707505956807079304988542015446066515923890162744021073123829784752")
    private val BX = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    private val BY = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")
    private val BASE = Pt(BX, BY)

    // BoringSSL's SPAKE2 mask points, as compressed Ed25519 points.
    private val M_PT = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))
    private val N_PT = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))

    private val CLIENT_NAME = "adb pair client\u0000".toByteArray()
    private val SERVER_NAME = "adb pair server\u0000".toByteArray()

    private val rnd = SecureRandom()

    /** ADB places its uint64 sequence counter little-endian at the start of the GCM IV. */
    private enum class Nonce { LE64 }

    // Building the Conscrypt provider loads native code, so do it once and
    // reuse it for pairing and for every wireless debugging connection.
    private val provider: Provider by lazy {
        Conscrypt.newProviderBuilder().setName("GoldeneyesConscrypt").build()
    }

    private val TRUST = object : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {}
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf<X509Certificate>()
    }

    private class Pt(val x: BigInteger, val y: BigInteger)

    private class Crypt(private val key: ByteArray, private val nonce: Nonce) {
        // AES-GCM sequence numbers are independent in each direction. The first
        // server response therefore uses sequence zero, just like our first send.
        private var encryptCounter = 0L
        private var decryptCounter = 0L

        @Synchronized
        fun run(plain: ByteArray, encrypt: Boolean): ByteArray {
            require(key.size == 16) { "AES-128 key must be 16 bytes" }
            val iv = ByteArray(12)
            val c = if (encrypt) encryptCounter else decryptCounter
            when (nonce) {
                Nonce.LE64 -> {
                    for (i in 0 until 8) {
                        iv[i] = (c ushr (i * 8)).toByte()
                    }
                }
            }
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(
                if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, iv)
            )
            val result = ci.doFinal(plain)
            // Do not consume a sequence number when authentication fails.
            if (encrypt) encryptCounter++ else decryptCounter++
            return result
        }
    }

    private class ClientKeyManager(
        private val priv: PrivateKey,
        private val chain: Array<X509Certificate>
    ) : X509ExtendedKeyManager() {
        private fun rsa(keyType: Array<String>?): Boolean =
            keyType?.any { it.equals("RSA", ignoreCase = true) } == true

        override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? =
            if (keyType.equals("RSA", ignoreCase = true)) arrayOf(ALIAS) else null

        override fun chooseClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, socket: Socket?): String? =
            if (rsa(keyType)) ALIAS else null

        override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null

        override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: Socket?): String? = null

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == ALIAS) chain else null

        override fun getPrivateKey(alias: String?): PrivateKey? =
            if (alias == ALIAS) priv else null

        override fun chooseEngineClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?): String? =
            if (rsa(keyType)) ALIAS else null

        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<Principal>?, engine: SSLEngine?): String? = null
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
        // Do not reduce mod L here. BoringSSL multiplies by unreduced cofactor
        // scalars so that small order components are cleared correctly.
        var k = k0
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
        require(b.size == 32) { "Ed25519 point must be 32 bytes" }
        val yb = b.copyOf()
        val sign = (yb[31].toInt() and 0x80) != 0
        yb[31] = (yb[31].toInt() and 0x7f).toByte()
        var y = BigInteger.ZERO
        for (i in 31 downTo 0) y = y.shiftLeft(8).or(BigInteger.valueOf((yb[i].toInt() and 0xff).toLong()))
        require(y < P) { "non-canonical Ed25519 point" }
        val y2 = y.multiply(y).mod(P)
        val denominator = D.multiply(y2).add(BigInteger.ONE).mod(P)
        require(denominator.signum() != 0) { "invalid Ed25519 point" }
        val uu = y2.subtract(BigInteger.ONE).mod(P)
            .multiply(denominator.modInverse(P)).mod(P)
        var x = uu.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).mod(P) != uu) x = x.multiply(SQRT_M1).mod(P)
        require(x.multiply(x).mod(P) == uu) { "point is not on Ed25519 curve" }
        if (x.testBit(0) != sign) x = P.subtract(x).mod(P)
        require(x.signum() != 0 || !sign) { "non-canonical Ed25519 sign bit" }
        return Pt(x, y)
    }

    private fun bytesToIntLE(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    /**
     * BoringSSL's password scalar: reduce SHA-512(password) mod L, then add
     * multiples of L until the low three bits are zero. The peer's scalar
     * multiplication clears the cofactor only when this is a multiple of 8.
     */
    private fun passwordScalar(passwordHash: ByteArray): BigInteger {
        var s = bytesToIntLE(passwordHash).mod(L)
        if (s.testBit(0)) s += L
        if (s.testBit(1)) s += L.shiftLeft(1)
        if (s.testBit(2)) s += L.shiftLeft(2)
        return s
    }

    /** BoringSSL's private key: reduce 64 random bytes mod L, then multiply by the cofactor 8. */
    private fun privateScalar(): BigInteger {
        val bytes = ByteArray(64).also { rnd.nextBytes(it) }
        return bytesToIntLE(bytes).mod(L).shiftLeft(3)
    }

    /** SHA-512 over the BoringSSL transcript, with 8 byte little-endian length prefixes. */
    private fun transcriptKey(passwordHash: ByteArray, myMsg: ByteArray, theirMsg: ByteArray, shared: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        fun field(data: ByteArray) {
            var len = data.size.toLong()
            val le = ByteArray(8)
            for (i in 0 until 8) {
                le[i] = (len and 0xff).toByte()
                len = len ushr 8
            }
            md.update(le)
            md.update(data)
        }
        field(CLIENT_NAME)
        field(SERVER_NAME)
        field(myMsg)
        field(theirMsg)
        field(shared)
        field(passwordHash)
        return md.digest()
    }

    private fun hkdf(ikm: ByteArray): ByteArray {
        val prk = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        }.doFinal(ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
        mac.update(GCM_INFO.toByteArray())
        mac.update(1.toByte())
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

    private fun peerInfo(rsa: ByteArray, name: String): ByteArray {
        require(rsa.size == RSA_STRUCT_SIZE) {
            "ADB RSA public key must be $RSA_STRUCT_SIZE bytes (was ${rsa.size})"
        }
        // adbd stores the public key as text: base64 of the 524 byte ADB key
        // structure, then a space and a label. It is not the binary structure.
        val keyLine = (Base64.getEncoder().encodeToString(rsa) + " " + name.ifBlank { "goldeneyes" })
            .toByteArray(Charsets.UTF_8)
        require(keyLine.size <= PEER_INFO - 1) { "ADB public key line is too long" }
        return ByteArray(PEER_INFO).also {
            it[0] = KEY_RSA.toByte()
            System.arraycopy(keyLine, 0, it, 1, keyLine.size)
        }
    }

    private fun selfSigned(priv: RSAPrivateKey, name: String, rsa: ByteArray): ByteArray {
        // The ADB public-key struct stores its exponent as a little-endian uint32
        // after the modulus and Montgomery RR values. Use it when constructing
        // the certificate instead of silently assuming 65537.
        require(rsa.size == RSA_STRUCT_SIZE) { "invalid ADB RSA public key size" }
        val encodedModulus = BigInteger(1, rsa.copyOfRange(8, 264).reversedArray())
        require(encodedModulus == priv.modulus) { "ADB public and private keys do not match" }
        val exponentValue = (rsa[520].toLong() and 0xff) or
            ((rsa[521].toLong() and 0xff) shl 8) or
            ((rsa[522].toLong() and 0xff) shl 16) or
            ((rsa[523].toLong() and 0xff) shl 24)
        require(exponentValue in 3..Int.MAX_VALUE.toLong() && exponentValue % 2L == 1L) {
            "invalid ADB RSA public exponent"
        }
        val exponent = BigInteger.valueOf(exponentValue)
        val crtExponent = (priv as? RSAPrivateCrtKey)?.publicExponent
        require(crtExponent == null || crtExponent == exponent) { "ADB RSA public exponent does not match private key" }
        val spki = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(priv.modulus, exponent)).encoded
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        val nb = fmt.format(Date(now - 86_400_000L))
        val na = fmt.format(Date(now + 9L * 365 * 86_400_000L))
        val cn = name.ifBlank { "goldeneyes" }
        val dn = Der.seq(
            Der.set(Der.seq(Der.oid(2, 5, 4, 3), Der.utf8String(cn))),
            Der.set(Der.seq(Der.oid(2, 5, 4, 6), Der.printableString("GE")))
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
        // Use our own bundled Conscrypt provider directly. This keeps the TLS
        // socket compatible with Conscrypt.exportKeyingMaterial even if the
        // platform has a provider with a similar name.
        val km = ClientKeyManager(priv, arrayOf(cert))
        val ctx = SSLContext.getInstance("TLSv1.3", provider)
        ctx.init(arrayOf<KeyManager>(km), arrayOf<TrustManager>(TRUST), SecureRandom())
        return ctx
    }

    /**
     * TLS 1.3 client socket over a connected plain socket, presenting the adb
     * key as a self-signed certificate. Pairing and the wireless debugging
     * connect port both check the identity by this same adb public key.
     */
    fun tlsSocket(
        plain: Socket,
        host: String,
        port: Int,
        priv: RSAPrivateKey,
        rsa: ByteArray,
        name: String
    ): SSLSocket {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(selfSigned(priv, name, rsa))) as X509Certificate
        val s = context(priv, cert).socketFactory
            .createSocket(plain, host, port, true) as SSLSocket
        s.useClientMode = true
        s.enabledProtocols = arrayOf("TLSv1.3")
        return s
    }

    /** Returns null on success, or a readable reason. */
    fun pair(host: String, port: Int, code: String, priv: RSAPrivateKey, rsa: ByteArray, name: String): String? {
        if (host.isBlank()) return "host is empty"
        if (port !in 1..65535) return "port must be between 1 and 65535"
        if (!code.matches(Regex("[0-9]{6}"))) return "pairing code must contain exactly six digits"
        if (rsa.size != RSA_STRUCT_SIZE) return "invalid ADB public key size: ${rsa.size}"
        return attempt(host, port, code, priv, rsa, name)
    }

    private fun attempt(
        host: String,
        port: Int,
        code: String,
        priv: RSAPrivateKey,
        rsa: ByteArray,
        name: String
    ): String? {
        var raw: Socket? = null
        var sock: SSLSocket? = null
        try {
            val plain = Socket()
            raw = plain
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(host, port), CONNECT_MS)
            plain.soTimeout = READ_MS

            val s = tlsSocket(plain, host, port, priv, rsa, name)
            sock = s
            if (!Conscrypt.isConscrypt(s)) return "secure socket is not conscrypt backed"

            s.soTimeout = READ_MS
            s.startHandshake()

            val material = Conscrypt.exportKeyingMaterial(s, LABELS[0], null, 64)
            if (material.size != 64) return "exporter returned ${material.size} bytes"

            val password = code.toByteArray() + material
            val mine = peerInfo(rsa, name)
            val passwordHash = sha512(password)
            val w = passwordScalar(passwordHash)
            val x = privateScalar()
            val myMsg = encode(add(mul(x, BASE), mul(w, M_PT)))

            val out = DataOutputStream(s.outputStream)
            val input = DataInputStream(s.inputStream)

            send(out, T_SPAKE, myMsg)

            val first = try {
                read(input)
            } catch (e: SocketTimeoutException) {
                return "the headset did not answer in time; keep the pair dialog open and try again"
            } catch (e: Exception) {
                return "the headset closed the pairing port; open pair with code again and use the port shown in the dialog"
            }
            if (first.first != T_SPAKE) return "expected handshake, got ${first.first}"
            if (first.second.size != 32) return "bad handshake length ${first.second.size}"
            val bigY = decode(first.second)

            val shared = mul(x, add(bigY, neg(mul(w, N_PT))))
            val keyMaterial = transcriptKey(passwordHash, myMsg, first.second, encode(shared))
            val crypt = Crypt(hkdf(keyMaterial), Nonce.LE64)

            send(out, T_PEER, crypt.run(mine, true))

            // A wrong code makes adbd fail to decrypt our key card and hang up.
            // adbd also hangs up when the pairing dialog closed or after a few
            // failed tries, so do not blame the digits for every close.
            val second = try {
                read(input)
            } catch (e: SocketTimeoutException) {
                return "the headset did not answer in time; keep the pair dialog open and try again"
            } catch (e: Exception) {
                return "wrong code, or the headset closed the pair dialog; close and reopen pair with code, then type the new six digits"
            }
            if (second.first != T_PEER) return "expected key card, got ${second.first}"
            val plainInfo = runCatching { crypt.run(second.second, false) }
                .getOrElse { return "wrong code, check the six digits; close and reopen pair with code to get a fresh code" }
            if (plainInfo.size != PEER_INFO) return "key card was ${plainInfo.size} bytes"
            // The headset sends its device GUID (type 1). Older peers may echo
            // an RSA key card (type 0), so accept that too.
            val peerType = plainInfo[0].toInt() and 0xff
            if (peerType != KEY_GUID && peerType != KEY_RSA) {
                return "unsupported peer key type $peerType"
            }
            return null
        } catch (t: InterruptedException) {
            Thread.currentThread().interrupt()
            return "pairing interrupted"
        } catch (t: ConnectException) {
            return "nothing is listening on that port; open pair with code and use the port shown there"
        } catch (t: SocketTimeoutException) {
            return "the headset did not answer; keep the pair dialog open and try again"
        } catch (t: SSLException) {
            return "that port is not a pairing port; use the port shown with the six digit code"
        } catch (t: Exception) {
            return "${t.javaClass.simpleName}: ${t.message ?: "pairing failed"}"
        } finally {
            runCatching { sock?.close() }
            runCatching { raw?.close() }
        }
    }
}
