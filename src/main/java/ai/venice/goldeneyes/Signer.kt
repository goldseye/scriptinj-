package ai.venice.goldeneyes

import android.content.Context
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// ------------------------------------------------------------------ signer
class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")
    private val vf = File(ctx.filesDir, "ge.keyver")

    private fun valid(priv: RSAPrivateKey, certBytes: ByteArray): Boolean = runCatching {
        val c = certOf(certBytes)
        val pub = c.publicKey as RSAPublicKey
        val crt = priv as RSAPrivateCrtKey
        if (pub.modulus != crt.modulus || pub.publicExponent != crt.publicExponent) return false
        c.verify(pub)
        Signature.getInstance("SHA256withRSA").apply { initSign(priv); update(byteArrayOf(1)) }.sign()
        true
    }.getOrDefault(false)

    fun identity(subject: ByteArray?): Triple<RSAPrivateKey, ByteArray, ByteArray> {
        if (runCatching { vf.readText() }.getOrNull() != "3") {
            kf.delete()
            cf.delete()
            vf.writeText("3")
        }
        if (kf.exists() && cf.exists()) {
            runCatching {
                val priv = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(kf.readBytes())) as RSAPrivateKey
                val cert = cf.readBytes()
                if (valid(priv, cert)) return Triple(priv, cert, spki(priv))
            }
            kf.delete()
            cf.delete()
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val priv = kp.private as RSAPrivateKey
        val cert = cert(priv, kp.public.encoded, subject)
        kf.writeBytes(kp.private.encoded)
        cf.writeBytes(cert)
        return Triple(priv, cert, kp.public.encoded)
    }

    fun certOf(der: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

    private fun spki(k: RSAPrivateKey): ByteArray {
        val crt = k as RSAPrivateCrtKey
        return KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)).encoded
    }

    private fun cert(priv: RSAPrivateKey, spki: ByteArray, subject: ByteArray?): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        val nb = fmt.format(Date(now - 86_400_000L))
        val na = fmt.format(Date(now + 10L * 365 * 86_400_000L))
        val name = subject ?: Der.seq(
            Der.set(Der.seq(Der.oid(2, 5, 4, 3), Der.utf8String("GoldenEyes"))),
            Der.set(Der.seq(Der.oid(2, 5, 4, 6), Der.printableString("GE")))
        )
        val sigOid = Der.seq(Der.oid(1, 2, 840, 113549, 1, 1, 11), Der.nullValue())
        val tbs = Der.seq(
            Der.explicit(0, Der.int(BigInteger.valueOf(2))),
            Der.int(BigInteger.ONE),
            sigOid,
            name,
            Der.seq(Der.utcTime(nb), Der.utcTime(na)),
            name,
            spki
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(priv); update(tbs) }.sign()
        return Der.seq(tbs, sigOid, Der.bitString(sig))
    }
}

