package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.apksig.ApkSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.DexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.io.FileDataStore
import org.jf.dexlib2.writer.pool.DexPool
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipFile

private const val GADGET = "unityext"
private const val GADGET_FILE = "lib/arm64-v8a/lib$GADGET.so"
private const val CFG_FILE = "lib/arm64-v8a/lib$GADGET.config.so"
private const val SCRIPT_FILE = "lib/arm64-v8a/libhook.so"
private const val ATTR_EXTRACT = 0x010104ea

private val Grey900 = Color(0xFF141414)
private val Grey850 = Color(0xFF1C1C1C)
private val Grey800 = Color(0xFF242424)
private val Grey700 = Color(0xFF303030)
private val Muted = Color(0xFF8A8A8A)
private val Ink = Color(0xFFEDEDED)
private val Gold = Color(0xFFD4AF37)

object Log {
    private val _l = MutableStateFlow<List<String>>(emptyList())
    val lines = _l
    fun d(t: String, m: String) { _l.value = (_l.value + "[$t] $m").takeLast(400) }
    fun clear() { _l.value = emptyList() }
}

data class Target(val pkg: String, val label: String, val apk: String)
data class Options(val target: Target, val script: String, val live: Boolean)

enum class Stage(val label: String) {
    PREPARE("preparing"), MANIFEST("patching manifest"), DEX("injecting loader"),
    LIB("embedding gadget"), BUILD("rebuilding"), SIGN("signing"), SAVE("saving"), DONE("done")
}

data class Progress(val stage: Stage, val fraction: Float, val note: String = "")

// ---------------- axml ----------------
object Axml {
    private fun i16(b: ByteArray, o: Int): Int =
        if (o >= 0 && o + 2 <= b.size) ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF else -1

    private fun i32(b: ByteArray, o: Int): Int =
        if (o >= 0 && o + 4 <= b.size) ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int else -1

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
            if (p < 0 || p + 2 > b.size) { out += ""; continue }
            runCatching {
                if (utf8) {
                    var i = p
                    var len = b[i].toInt() and 0xFF
                    if (len and 0x80 != 0) { if (i + 1 >= b.size) { out += ""; return@runCatching }; len = ((len and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF); i += 2 } else i += 1
                    if (i >= b.size) { out += ""; return@runCatching }
                    var bl = b[i].toInt() and 0xFF
                    if (bl and 0x80 != 0) { if (i + 1 >= b.size) { out += ""; return@runCatching }; bl = ((bl and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF); i += 2 } else i += 1
                    if (i + bl > b.size) { out += ""; return@runCatching }
                    out += String(b, i, bl, Charsets.UTF_8)
                } else {
                    val len = i16(b, p)
                    if (len < 0 || p + 2 + len * 2 > b.size) { out += ""; return@runCatching }
                    out += String(b, p + 2, len * 2, Charsets.UTF_16LE)
                }
            }.onFailure { out += "" }
        }
        return off to out
    }

    fun forceExtract(b: ByteArray): Pair<ByteArray, String> {
        val (poolOff, strings) = poolAt(b) ?: return b to "nopool"
        val poolSize = i32(b, poolOff + 4)
        val poolEnd = poolOff + poolSize
        if (poolSize <= 0 || poolEnd > b.size) return b to "nopool"

        var map: IntArray? = null
        var sawApp = false
        var i = poolEnd
        while (i + 8 <= b.size) {
            val type = i16(b, i)
            val size = i32(b, i + 4)
            if (type < 0 || size <= 0 || i + size > b.size) break
            if (type == 0x0180) {
                val n = (size - 8) / 4
                if (n > 0) map = IntArray(n) { k -> i32(b, i + 8 + k * 4) }
            } else if (type == 0x0002) {
                val el = strings.getOrNull(i32(b, i + 20)) ?: ""
                if (el == "application") sawApp = true
                val astart = i16(b, i + 24).let { if (it < 0) 20 else it }
                val asize = i16(b, i + 26).let { if (it <= 0) 20 else it }
                val acount = i16(b, i + 28).let { if (it < 0) 0 else it }
                var j = i + 16 + astart
                for (k in 0 until acount) {
                    if (j + 20 > b.size) break
                    val idx = i32(b, j + 4)
                    val m = map
                    val byMap = m != null && idx >= 0 && idx < m.size && m[idx] == ATTR_EXTRACT
                    val byName = !byMap && strings.getOrNull(idx) == "extractNativeLibs"
                    if (byMap || byName) {
                        val out = b.copyOf()
                        ByteBuffer.wrap(out, j + 16, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(-1)
                        return out to "flipped"
                    }
                    j += asize
                }
            }
            i += size
        }
        return b to if (sawApp) "absent" else "noapp"
    }
}

// ---------------- dex ----------------
object Dex {
    private fun load(f: File): DexFile = DexFileFactory.loadDexFile(f, Opcodes.forApi(34))

    fun injectLoad(bytes: ByteArray, lib: String): Pair<ByteArray, Int> {
        val f = File.createTempFile("gex", ".dex")
        f.writeBytes(bytes)
        val o = File.createTempFile("gexout", ".dex")
        var hits = 0
        try {
            val dex = load(f)
            val classes = ArrayList<ImmutableClassDef>()
            for (c in dex.classes) {
                val activity = c.type.endsWith("Activity;")
                val application = c.type.endsWith("Application;")
                val ms = ArrayList<Method>()
                for (m in c.methods) {
                    val impl = m.implementation
                    val want = impl != null &&
                        ((activity && (m.name == "onCreate" || m.name == "<clinit>")) ||
                            (application && m.name == "<clinit>"))
                    if (!want) { ms += m; continue }
                    val reg = impl!!.registerCount
                    val ins = ArrayList<Instruction>()
                    ins += ImmutableInstruction21c(Opcode.CONST_STRING, reg, ImmutableStringReference(lib))
                    ins += ImmutableInstruction35c(
                        Opcode.INVOKE_STATIC, 1, reg, 0, 0, 0, 0,
                        ImmutableMethodReference("Ljava/lang/System;", "loadLibrary", listOf("Ljava/lang/String;"), "V")
                    )
                    for (x in impl.instructions) ins += x
                    ms += object : Method by m {
                        override fun getImplementation(): ImmutableMethodImplementation =
                            ImmutableMethodImplementation(reg + 1, ins, null, null)
                    }
                    hits++
                }
                classes += ImmutableClassDef(
                    c.type, c.accessFlags, c.superclass, c.interfaces, c.sourceFile,
                    c.annotations, c.fields, ms
                )
            }
            if (hits == 0) return bytes to 0
            val pool = DexPool(Opcodes.forApi(34))
            classes.forEach { pool.internClass(it) }
            pool.writeTo(FileDataStore(o))
            return o.readBytes() to hits
        } finally {
            f.delete()
            o.delete()
        }
    }
}

// ---------------- der ----------------
object Der {
    fun wrap(tag: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(tag)
        when {
            body.size < 0x80 -> o.write(body.size)
            else -> {
                var v = body.size
                val st = ArrayList<Int>()
                while (v > 0) { st.add(v and 0xFF); v = v shr 8 }
                o.write(0x80 or st.size)
                for (k in st.indices.reversed()) o.write(st[k])
            }
        }
        o.write(body)
        return o.toByteArray()
    }

    fun seq(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        parts.forEach { o.write(it) }
        return wrap(0x30, o.toByteArray())
    }

    fun set(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        parts.forEach { o.write(it) }
        return wrap(0x31, o.toByteArray())
    }

    fun octet(b: ByteArray) = wrap(0x04, b)
    fun nullValue() = byteArrayOf(0x05, 0x00)
    fun explicit(n: Int, body: ByteArray) = wrap(0xA0 + n, body)
    fun time(s: String) = wrap(0x18, s.toByteArray())

    fun int(v: BigInteger): ByteArray {
        var b = v.toByteArray()
        if (b.size > 1 && b[0] == 0.toByte() && b[1].toInt() and 0x80 == 0) b = b.copyOfRange(1, b.size)
        return wrap(0x02, b)
    }

    fun oid(vararg arcs: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(arcs[0] * 40 + arcs[1])
        for (k in 2 until arcs.size) {
            var v = arcs[k]
            val st = ArrayList<Int>()
            st.add(v and 0x7F)
            v = v shr 7
            while (v > 0) { st.add((v and 0x7F) or 0x80); v = v shr 7 }
            for (x in st.indices.reversed()) o.write(st[x])
        }
        return wrap(0x06, o.toByteArray())
    }

    fun tlvLen(b: ByteArray, p: Int): Int {
        if (p < 0 || p + 2 > b.size) return -1
        var i = p + 1
        var len = b[i].toInt() and 0xFF
        if (len and 0x80 != 0) {
            val n = len and 0x7F
            if (n <= 0 || n > 3 || i + 1 + n > b.size) return -1
            len = 0
            for (k in 0 until n) { len = (len shl 8) or (b[i + 1 + k].toInt() and 0xFF) }
            i += n
        }
        val total = i + 1 - p + len
        return if (p + total <= b.size) total else -1
    }
}

// ---------------- signer ----------------
class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")

    fun identity(subject: ByteArray?): Triple<RSAPrivateKey, ByteArray, ByteArray> {
        val kfm = KeyFactory.getInstance("RSA")
        if (kf.exists() && cf.exists()) {
            val priv = kfm.generatePrivate(PKCS8EncodedKeySpec(kf.readBytes())) as RSAPrivateKey
            val cert = cf.readBytes()
            return Triple(priv, cert, spki(priv))
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val priv = kp.private as RSAPrivateKey
        val pub = kp.public.encoded
        val cert = cert(priv, pub, subject)
        kf.writeBytes(kp.private.encoded)
        cf.writeBytes(cert)
        return Triple(priv, cert, pub)
    }

    fun certOf(der: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    private fun spki(k: RSAPrivateKey): ByteArray {
        val crt = k as RSAPrivateCrtKey
        return KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)).encoded
    }

    private fun cert(priv: RSAPrivateKey, spki: ByteArray, subject: ByteArray?): ByteArray {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        val nb = fmt.format(Date(now - 86_400_000L))
        val na = fmt.format(Date(now + 10L * 365 * 86_400_000L))
        val name = subject ?: Der.seq(
            Der.set(Der.seq(Der.oid(2, 5, 4, 3), Der.octet("GoldenEyes".toByteArray()))),
            Der.set(Der.seq(Der.oid(2, 5, 4, 6), Der.octet("GE".toByteArray())))
        )
        val tbs = Der.seq(
            Der.explicit(0, Der.int(BigInteger.valueOf(2))),
            Der.int(BigInteger.ONE),
            Der.seq(Der.oid(1, 2, 840, 113549, 1, 1, 11), Der.nullValue()),
            name, Der.seq(Der.time(nb), Der.time(na)), name,
            Der.seq(Der.seq(Der.oid(1, 2, 840, 113549, 1, 1, 1), Der.nullValue()), Der.octet(spki))
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(priv); update(tbs) }.sign()
        return Der.seq(tbs, Der.seq(Der.oid(1, 2, 840, 113549, 1, 1, 11), Der.nullValue()), Der.wrap(0x03, byteArrayOf(0) + sig))
    }
}

// ---------------- original signature ----------------
fun originalCert(apk: File): ByteArray? = runCatching {
    val raf = RandomAccessFile(apk, "r")
    val len = raf.length().toInt()
    val tail = ByteArray(minOf(len, 66_000))
    raf.seek((len - tail.size).toLong())
    raf.readFully(tail)
    var eocd = -1
    for (i in tail.size - 22 downTo 0) {
        if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
            tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
        ) { eocd = i; break }
    }
    if (eocd < 0) { raf.close(); return@runCatching null }
    val cdOff = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
    if (cdOff < 24 || cdOff > len) { raf.close(); return@runCatching null }
    val foot = ByteArray(24)
    raf.seek((cdOff - 24).toLong()); raf.readFully(foot)
    if (String(foot, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") { raf.close(); return@runCatching null }
    val size = ByteBuffer.wrap(foot, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
    val start = cdOff - 8 - size.toInt()
    if (start < 0) { raf.close(); return@runCatching null }
    val blk = ByteArray(cdOff - start)
    raf.seek(start.toLong()); raf.readFully(blk)
    raf.close()

    fun i32(o: Int) = if (o >= 0 && o + 4 <= blk.size) ByteBuffer.wrap(blk, o, 4).order(ByteOrder.LITTLE_ENDIAN).int else -1
    var p = 8
    while (p + 12 <= blk.size - 24) {
        val pairLen = ByteBuffer.wrap(blk, p, 8).order(ByteOrder.LITTLE_ENDIAN).long.toInt()
        if (pairLen <= 4) break
        if (i32(p + 8) == 0x7109871a) {
            var q = p + 12
            if (i32(q) <= 0) return@runCatching null
            q += 4; q += 4
            val dg = i32(q)
            if (dg < 0) return@runCatching null
            q += 4 + dg
            if (i32(q) < 0) return@runCatching null
            q += 4
            val cl = i32(q)
            if (cl <= 0 || q + 4 + cl > blk.size) return@runCatching null
            q += 4
            return@runCatching blk.copyOfRange(q, q + cl)
        } else p += 8 + pairLen
    }
    null
}.getOrNull()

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
    if (q < cert.size && cert[q] == 0xA0.toByte()) { val l = Der.tlvLen(cert, q); if (l < 0) return@runCatching null; q += l }
    repeat(4) { val l = Der.tlvLen(cert, q); if (l < 0) return@runCatching null; q += l }
    val sl = Der.tlvLen(cert, q)
    if (sl < 0) return@runCatching null
    cert.copyOfRange(q, q + sl)
}.getOrNull()

fun hasV2(apk: File): Boolean = runCatching {
    val raf = RandomAccessFile(apk, "r")
    val len = raf.length().toInt()
    val tail = ByteArray(minOf(len, 66_000))
    raf.seek((len - tail.size).toLong()); raf.readFully(tail)
    raf.close()
    var eocd = -1
    for (i in tail.size - 22 downTo 0) {
        if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
            tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
        ) { eocd = i; break }
    }
    if (eocd < 0) return@runCatching false
    val cdOff = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
    val idx = cdOff - (len - tail.size) - 16
    if (idx < 0 || idx + 16 > tail.size) return@runCatching false
    String(tail, idx, 16, Charsets.US_ASCII) == "APK Sig Block 42"
}.getOrDefault(false)

fun verifyApk(ctx: Context, f: File): String? = runCatching {
    val n = ZipFile(f).use { it.size() }
    if (n < 10) return@runCatching "only $n entries"
    val man = ZipFile(f).use { z ->
        val e = z.getEntry("AndroidManifest.xml") ?: return@runCatching "manifest missing"
        z.getInputStream(e).use { it.readBytes() }
    }
    if (man.size < 8) return@runCatching "manifest empty"
    if (ByteBuffer.wrap(man, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int != 0x00080003) return@runCatching "manifest not binary xml"
    val pi = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0) ?: return@runCatching "parser rejected the package"
    if (pi.packageName.isNullOrEmpty()) return@runCatching "no package name"
    null
}.getOrElse { "verify threw: ${it.message}" }

// ---------------- v2 fallback ----------------
object SignV2 {
    private const val ID = 0x7109871a
    private const val MAGIC = "APK Sig Block 42"
    private const val ALG = 0x0103

    private class B : ByteArrayOutputStream() {
        fun l32(v: Int) { write(v and 0xFF); write((v shr 8) and 0xFF); write((v shr 16) and 0xFF); write((v shr 24) and 0xFF) }
        fun l64(v: Long) { for (i in 0 until 8) write(((v shr (8 * i)) and 0xFF).toInt()) }
    }

    fun sign(file: File, key: RSAPrivateKey, cert: ByteArray, spki: ByteArray) {
        val raf = RandomAccessFile(file, "rw")
        val len = raf.length().toInt()
        val tail = ByteArray(minOf(len, 66_000))
        raf.seek((len - tail.size).toLong())
        raf.readFully(tail)
        var eocd = -1
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) { eocd = len - tail.size + i; break }
        }
        require(eocd >= 0) { "no eocd" }
        val base = eocd - (len - tail.size)
        val cdSize = ByteBuffer.wrap(tail, base + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val cdOff = ByteBuffer.wrap(tail, base + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int

        val head = ByteArray(cdOff)
        raf.seek(0); raf.readFully(head)
        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong()); raf.readFully(cd)
        val eocdB = ByteArray(len - eocd)
        raf.seek(eocd.toLong()); raf.readFully(eocdB)
        ByteBuffer.wrap(eocdB).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff)

        val digests = B()
        listOf(head, cd, eocdB).forEach { s ->
            val d = MessageDigest.getInstance("SHA-256").digest(s)
            digests.write(0x5a); digests.l32(d.size); digests.write(d)
        }
        val signed = B().also { it.l32(digests.size()); it.write(digests.toByteArray()) }.toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(signed) }.sign()
        val signer = Der.seq(signed, Der.seq(Der.seq(Der.int(BigInteger.valueOf(ALG.toLong())), Der.octet(sig))), Der.octet(spki))
        val value = B().also { it.l32(signer.size); it.write(signer) }.toByteArray()
        val inner = B().also { it.l64(value.size.toLong() + 4L); it.l32(ID); it.write(value) }.toByteArray()
        val size = inner.size + 8 + 16
        val block = B().also {
            it.l64(size.toLong()); it.write(inner); it.l64(size.toLong()); it.write(MAGIC.toByteArray())
        }.toByteArray()

        raf.seek(cdOff.toLong())
        raf.write(block); raf.write(cd)
        val ne = eocdB.copyOf()
        ByteBuffer.wrap(ne).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff + block.size)
        raf.write(ne)
        raf.setLength(raf.filePointer)
        raf.close()
    }
}

// ---------------- apk builder ----------------
class ApkBuilder(private val src: File, private val out: File) {

    private data class E(val name: String, val method: Int, val crc: Int, val csize: Int, val usize: Int, val dataOff: Long, val extra: ByteArray)

    val replaced = linkedMapOf<String, ByteArray>()

    fun build() {
        val entries = readEntries(src)
        val known = entries.map { it.name }.toHashSet()
        val raf = RandomAccessFile(out, "rw")
        raf.setLength(0)
        val central = mutableListOf<ByteArray>()
        val srcRaf = RandomAccessFile(src, "r")

        for (e in entries) {
            val data = replaced[e.name]
            val native = e.name.endsWith(".so")
            val stored = native || e.name == "resources.arsc"
            val method: Int
            val crc: Int
            val csize: Int
            val usize: Int
            val payload: ByteArray?
            if (data != null) {
                payload = if (stored) data else deflate(data)
                method = if (stored) 0 else 8
                crc = crc32(data); csize = payload.size; usize = data.size
            } else {
                payload = null; method = e.method; crc = e.crc; csize = e.csize; usize = e.usize
            }

            val nameB = e.name.toByteArray()
            var extra = e.extra
            if (method == 0 && stored) extra = padding(raf.length(), 30 + nameB.size, if (native) 4096 else 4)

            val lho = raf.length().toInt()
            val hdr = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            hdr.putInt(0x04034b50); hdr.putShort(20); hdr.putShort(0)
            hdr.putShort(method.toShort()); hdr.putShort(0); hdr.putShort(0)
            hdr.putInt(crc); hdr.putInt(csize); hdr.putInt(usize)
            hdr.putShort(nameB.size.toShort()); hdr.putShort(extra.size.toShort())
            raf.write(hdr.array()); raf.write(nameB)
            if (extra.isNotEmpty()) raf.write(extra)
            if (payload != null) raf.write(payload) else copyRange(srcRaf, raf, e.dataOff, e.csize.toLong())

            central += cdEntry(nameB, extra, method, crc, csize, usize, lho)
        }

        for ((name, data) in replaced) {
            if (known.contains(name)) continue
            val nameB = name.toByteArray()
            val native = name.endsWith(".so")
            val stored = native || name == "resources.arsc"
            val payload = if (stored) data else deflate(data)
            val method = if (stored) 0 else 8
            val crc = crc32(data)
            var extra = ByteArray(0)
            if (stored) extra = padding(raf.length(), 30 + nameB.size, if (native) 4096 else 4)

            val lho = raf.length().toInt()
            val hdr = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            hdr.putInt(0x04034b50); hdr.putShort(20); hdr.putShort(0)
            hdr.putShort(method.toShort()); hdr.putShort(0); hdr.putShort(0)
            hdr.putInt(crc); hdr.putInt(payload.size); hdr.putInt(data.size)
            hdr.putShort(nameB.size.toShort()); hdr.putShort(extra.size.toShort())
            raf.write(hdr.array()); raf.write(nameB)
            if (extra.isNotEmpty()) raf.write(extra)
            raf.write(payload)
            central += cdEntry(nameB, extra, method, crc, payload.size, data.size, lho)
        }

        val cdOff = raf.length().toInt()
        central.forEach { raf.write(it) }
        val cdSize = raf.length().toInt() - cdOff
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50); eocd.putShort(0); eocd.putShort(0)
        eocd.putShort(central.size.toShort()); eocd.putShort(central.size.toShort())
        eocd.putInt(cdSize); eocd.putInt(cdOff); eocd.putShort(0)
        raf.write(eocd.array())
        raf.close(); srcRaf.close()
    }

    private fun cdEntry(nameB: ByteArray, extra: ByteArray, method: Int, crc: Int, csize: Int, usize: Int, lho: Int): ByteArray {
        val cd = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
        cd.putInt(0x02014b50); cd.putShort(20); cd.putShort(20); cd.putShort(0)
        cd.putShort(method.toShort()); cd.putShort(0); cd.putShort(0)
        cd.putInt(crc); cd.putInt(csize); cd.putInt(usize)
        cd.putShort(nameB.size.toShort()); cd.putShort(extra.size.toShort())
        cd.putShort(0); cd.putShort(0); cd.putShort(0); cd.putInt(0)
        cd.putInt(lho)
        return cd.array() + nameB + extra
    }

    private fun padding(pos: Long, headerAndName: Int, align: Int): ByteArray {
        var pad = align - ((pos + headerAndName) % align).toInt()
        if (pad < 8) pad += align
        val b = ByteArray(pad)
        b[0] = 0xD9.toByte(); b[1] = 0x35
        b[2] = ((pad - 4) and 0xFF).toByte(); b[3] = (((pad - 4) shr 8) and 0xFF).toByte()
        b[4] = (align and 0xFF).toByte(); b[5] = ((align shr 8) and 0xFF).toByte()
        b[6] = ((pad - 4) and 0xFF).toByte(); b[7] = (((pad - 4) shr 8) and 0xFF).toByte()
        return b
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(9, true)
        d.setInput(data); d.finish()
        val o = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        while (!d.finished()) { val n = d.deflate(buf); if (n > 0) o.write(buf, 0, n) }
        d.end()
        return o.toByteArray()
    }

    private fun crc32(data: ByteArray): Int {
        val c = CRC32(); c.update(data); return c.value.toInt()
    }

    private fun copyRange(src: RandomAccessFile, dst: RandomAccessFile, off: Long, len: Long) {
        src.seek(off)
        val buf = ByteArray(1 shl 15)
        var left = len
        while (left > 0) {
            val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            dst.write(buf, 0, n); left -= n
        }
    }

    private fun readEntries(file: File): List<E> {
        val raf = RandomAccessFile(file, "r")
        val len = raf.length().toInt()
        val tail = ByteArray(minOf(len, 66_000))
        raf.seek((len - tail.size).toLong())
        raf.readFully(tail)
        var eocd = -1
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) { eocd = i; break }
        }
        if (eocd < 0) { raf.close(); return emptyList() }
        val count = ByteBuffer.wrap(tail, eocd + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        val cdSize = ByteBuffer.wrap(tail, eocd + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val cdOff = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (cdOff < 0 || cdSize < 0 || cdOff + cdSize > len) { raf.close(); return emptyList() }
        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong()); raf.readFully(cd)
        val out = ArrayList<E>(count)
        var p = 0
        while (p + 46 <= cd.size && out.size < count) {
            if (ByteBuffer.wrap(cd, p, 4).order(ByteOrder.LITTLE_ENDIAN).int != 0x02014b50) break
            val method = ByteBuffer.wrap(cd, p + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val crc = ByteBuffer.wrap(cd, p + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val csize = ByteBuffer.wrap(cd, p + 20, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val usize = ByteBuffer.wrap(cd, p + 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val nl = ByteBuffer.wrap(cd, p + 28, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val el = ByteBuffer.wrap(cd, p + 30, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val cl = ByteBuffer.wrap(cd, p + 32, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            if (p + 46 + nl > cd.size) break
            val name = String(cd, p + 46, nl, Charsets.UTF_8)
            val extra = cd.copyOfRange(p + 46 + nl, minOf(p + 46 + nl + el, cd.size))
            val lho = ByteBuffer.wrap(cd, p + 42, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if (lho + 30 > len) { p += 46 + nl + el + cl; continue }
            raf.seek(lho)
            val lh = ByteArray(30)
            raf.readFully(lh)
            val lnl = ByteBuffer.wrap(lh, 26, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val lel = ByteBuffer.wrap(lh, 28, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            out += E(name, method, crc, csize, usize, lho + 30 + lnl + lel, extra)
            p += 46 + nl + el + cl
        }
        raf.close()
        return out
    }
}

// ---------------- presets ----------------
private val DUMP = """
const il2cpp = Process.getModuleByName("libil2cpp.so");
send("[ge] il2cpp base " + il2cpp.base);
const interesting = /player|cheat|network|room|score|ban|integrity|auth|session/i;
const seen = new Set();
const fromName = Module.getGlobalExportByName("il2cpp_class_from_name");
const className = Module.getGlobalExportByName("il2cpp_class_get_name");
const getName = new NativeFunction(className, "pointer", ["pointer"]);
Interceptor.attach(fromName, {
  onLeave(r) {
    if (r.isNull()) return;
    try {
      const n = getName(r).readUtf8String();
      if (!n || seen.has(n) || !interesting.test(n)) return;
      seen.add(n);
      send("[class] " + n);
    } catch (e) {}
  }
});
const imgName = Module.getGlobalExportByName("il2cpp_image_get_name");
Interceptor.attach(imgName, {
  onLeave(r) { try { const s = r.readUtf8String(); if (s) send("[asm] " + s); } catch (e) {} }
});
send("[ge] dumping hooks, open the game menu");
""".trimIndent()

private val UNBAN = """
const fromName = Module.getGlobalExportByName("il2cpp_class_from_name");
const clsName = Module.getGlobalExportByName("il2cpp_class_get_name");
const getMethods = Module.getGlobalExportByName("il2cpp_class_get_methods");
const mName = Module.getGlobalExportByName("il2cpp_method_get_name");
const retType = Module.getGlobalExportByName("il2cpp_method_get_return_type");
const tName = Module.getGlobalExportByName("il2cpp_type_get_name");

const fCls = new NativeFunction(clsName, "pointer", ["pointer"]);
const fMethods = new NativeFunction(getMethods, "pointer", ["pointer", "pointer"]);
const fName = new NativeFunction(mName, "pointer", ["pointer"]);
const fRet = new NativeFunction(retType, "pointer", ["pointer"]);
const fType = new NativeFunction(tName, "pointer", ["pointer"]);

const classHit = /ban|moderat|suspend|blocklist/i;
const seen = new Set();

function str(p) { try { return p.readUtf8String() || ""; } catch (e) { return ""; } }

Interceptor.attach(fromName, {
  onLeave(r) {
    if (r.isNull()) return;
    const cls = str(fCls(r));
    if (!cls || !classHit.test(cls) || seen.has(cls)) return;
    seen.add(cls);
    send("[yeeps] " + cls);
    const iter = Memory.alloc(Process.pointerSize);
    iter.writePointer(NULL);
    while (true) {
      const m = fMethods(r, iter);
      if (m.isNull()) break;
      const mn = str(fName(m));
      if (!mn || !/ban|suspend|block/i.test(mn)) continue;
      if (str(fType(fRet(m))) !== "System.Boolean") continue;
      try {
        Interceptor.attach(m, { onLeave(v) { v.replace(0); } });
        send("[yeeps] " + cls + "." + mn + " -> false");
      } catch (e) {}
    }
  }
});
send("[yeeps] armed, join a public server");
""".trimIndent()

fun presetDir(ctx: Context) = File(ctx.filesDir, "presets").apply { mkdirs() }

fun seedPresets(ctx: Context) {
    val d = presetDir(ctx)
    if (d.listFiles().isNullOrEmpty()) {
        File(d, "dump-hooks.js").writeText(DUMP)
        File(d, "yeeps-unban.js").writeText(UNBAN)
    }
}

// ---------------- pipeline ----------------
fun pipeline(ctx: Context, o: Options) = flow {
    val work = File(ctx.cacheDir, "ge_${System.currentTimeMillis()}").apply { mkdirs() }
    try {
        emit(Progress(Stage.PREPARE, 0.03f))
        Log.d("stage", "prepare")
        val src = File(work, "base.apk")
        val ok = withContext(Dispatchers.IO) { runCatching { File(o.target.apk).copyTo(src, true) }.isSuccess }
        require(ok && src.length() > 0) { "cannot read ${o.target.label}" }

        emit(Progress(Stage.MANIFEST, 0.12f))
        Log.d("stage", "manifest")
        val manEntry = ZipFile(src).use { z -> z.getEntry("AndroidManifest.xml") }
        require(manEntry != null) { "no AndroidManifest.xml" }
        val man = ZipFile(src).use { z -> z.getInputStream(manEntry).use { it.readBytes() } }
        Log.d("man", "manifest ${man.size} bytes")
        val (manOut, state) = Axml.forceExtract(man)
        when (state) {
            "flipped" -> Log.d("man", "extractNativeLibs set to true")
            "absent" -> Log.d("man", "extractNativeLibs absent, default is true — fine")
            "noapp" -> Log.d("man", "no application element matched")
            else -> Log.d("man", "manifest pool unreadable")
        }
        val b = ApkBuilder(src, File(work, "out.apk"))
        b.replaced["AndroidManifest.xml"] = manOut

        emit(Progress(Stage.DEX, 0.22f))
        Log.d("stage", "dex")
        val dexes = ZipFile(src).use { z ->
            z.entries().toList().map { it.name }.filter { it.matches(Regex("classes\\d*\\.dex")) }
        }
        var injected = false
        for (name in dexes) {
            val bytes = ZipFile(src).use { z -> z.getInputStream(z.getEntry(name)).use { it.readBytes() } }
            val (out, hits) = Dex.injectLoad(bytes, GADGET)
            if (hits > 0) {
                b.replaced[name] = out
                injected = true
                Log.d("dex", "$name: $hits load call(s)")
                break
            }
        }
        require(injected) { "no Activity or Application class found — cannot place the loader" }

        emit(Progress(Stage.LIB, 0.45f))
        Log.d("stage", "lib")
        val gadget = withContext(Dispatchers.IO) {
            runCatching { ctx.assets.open("unityext.so").use { it.readBytes() } }.getOrNull()
        } ?: error("gadget asset missing from the build")
        b.replaced[GADGET_FILE] = gadget

        val dir = "/sdcard/Android/data/${o.target.pkg}/files"
        val scriptPath = if (o.live) "$dir/ge.js" else "libhook.so"
        val cfg = """{"interaction":{"type":"script","path":"$scriptPath","on_change":"reload"},"log":{"level":"info","file":"$dir/ge.log"}}"""
        b.replaced[CFG_FILE] = cfg.toByteArray()
        b.replaced[SCRIPT_FILE] = o.script.toByteArray()
        Log.d("lib", "gadget + config + ${o.script.length} byte script embedded")

        emit(Progress(Stage.BUILD, 0.60f))
        Log.d("stage", "build")
        b.build()
        Log.d("stage", "build done")

        emit(Progress(Stage.SIGN, 0.72f))
        Log.d("stage", "sign")
        val origCert = runCatching { originalCert(src) }.getOrNull()
        if (origCert != null) {
            val d = MessageDigest.getInstance("SHA-256").digest(origCert).joinToString("") { "%02x".format(it) }
            Log.d("sig", "original cert sha256 $d")
        } else Log.d("sig", "no v2 block in source")

        val out = File(work, "out.apk")
        val signed = File(work, "signed.apk")
        val signer = Signer(ctx)
        val id = signer.identity(runCatching { certSubject(origCert ?: ByteArray(0)) }.getOrNull())
        var sigOk = false
        runCatching {
            val cert = signer.certOf(id.second)
            ApkSigner.Builder(listOf(ApkSigner.SignerConfig.Builder("goldeneyes", id.first, listOf(cert)).build()))
                .setInputApk(out).setOutputApk(signed)
                .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true)
                .setMinSdkVersion(32).build().sign()
            signed.copyTo(out, true)
            signed.delete()
            sigOk = true
            Log.d("sign", "apksig ok v2+v3")
        }.onFailure {
            Log.d("sign", "apksig FAILED: ${it.javaClass.simpleName}: ${it.message}")
            signed.delete()
            runCatching { SignV2.sign(out, id.first, id.second, id.third) }
                .onFailure { e -> Log.d("sign", "fallback FAILED: ${e.message}") }
        }
        if (hasV2(out)) Log.d("sign", "v2 block present")
        else Log.d("sign", "NO v2 BLOCK")

        val bad = verifyApk(ctx, out)
        if (bad == null) Log.d("verify", "package parses ok")
        else Log.d("verify", "BROKEN: $bad")

        emit(Progress(Stage.SAVE, 0.90f))
        Log.d("stage", "save")
        val saved = saveDownloads(ctx, out, "${o.target.pkg}-ge.apk")
        Log.d("save", saved ?: "save failed")
        if (o.live) runCatching {
            val f = File(work, "ge.js")
            f.writeText(o.script)
            saveDownloads(ctx, f, "ge.js")
        }

        if (saved != null) runCatching {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse(saved), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Log.d("install", "open failed: ${it.message}") }

        emit(Progress(Stage.DONE, 1f, saved ?: ""))
    } catch (t: Throwable) {
        Log.d("run", "FAILED ${t.javaClass.simpleName}: ${t.message}")
        throw t
    } finally {
        withContext(Dispatchers.IO) { work.deleteRecursively() }
    }
}.flowOn(Dispatchers.IO)

fun saveDownloads(ctx: Context, file: File, name: String): String? = runCatching {
    val v = android.content.ContentValues()
    v.put(MediaStore.Downloads.DISPLAY_NAME, name)
    v.put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".js")) "text/javascript" else "application/vnd.android.package-archive")
    v.put(MediaStore.Downloads.IS_PENDING, 1)
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return@runCatching null
    ctx.contentResolver.openOutputStream(uri)?.use { os -> file.inputStream().use { it.copyTo(os) } }
    v.clear(); v.put(MediaStore.Downloads.IS_PENDING, 0)
    ctx.contentResolver.update(uri, v, null, null)
    uri.toString()
}.getOrNull()

// ---------------- ui ----------------
private enum class Scr { HOME, EDIT, RUN, DONE }

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContent { Shell() }
    }
}

@Composable
private fun Shell() {
    val ctx = LocalContext.current
    var scr by remember { mutableStateOf(Scr.HOME) }
    var apps by remember { mutableStateOf<List<Target>?>(null) }
    var target by remember { mutableStateOf<Target?>(null) }
    var script by remember { mutableStateOf("") }
    var live by remember { mutableStateOf(false) }
    var prog by remember { mutableStateOf<Progress?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val logs by Log.lines.collectAsState()

    LaunchedEffect(Unit) {
        seedPresets(ctx)
        apps = withContext(Dispatchers.IO) { listTargets(ctx) }
    }

    LaunchedEffect(scr) {
        if (scr != Scr.RUN) return@LaunchedEffect
        val t = target ?: return@LaunchedEffect
        err = null
        runCatching { pipeline(ctx, Options(t, script, live)).collect { prog = it } }
            .onFailure { err = it.message }
        scr = Scr.DONE
    }

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        runCatching {
            val f = File(ctx.cacheDir, "picked.apk")
            ctx.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { i.copyTo(it) } }
            val pi = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)
            val pkg = pi?.packageName ?: "picked"
            val ai = pi?.applicationInfo
            if (ai != null) ai.sourceDir = f.absolutePath
            val label = if (ai != null) ctx.packageManager.getApplicationLabel(ai).toString() else pkg
            target = Target(pkg, label, f.absolutePath)
            scr = Scr.EDIT
        }.onFailure { err = it.message }
    }

    Box(Modifier.fillMaxSize().background(Grey900)) {
        Column(Modifier.fillMaxSize().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("goldeneye's", color = Gold, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text("script executor", color = Muted, fontSize = 11.sp)
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (scr) {
                    Scr.HOME -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("pick a game on this headset", color = Ink, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        val list = apps
                        if (list == null) Text("reading apps…", color = Muted, fontSize = 12.sp)
                        else if (list.isEmpty()) Text("nothing found", color = Muted, fontSize = 12.sp)
                        else list.forEach { t ->
                            Row(
                                Modifier.fillMaxWidth().clickable { target = t; scr = Scr.EDIT }.padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(t.label, color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                Text("arm64", color = Muted, fontSize = 10.sp)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Btn("apk file instead") { pickApk.launch(arrayOf("*/*")) }
                    }
                    Scr.EDIT -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(target?.label ?: "", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(target?.pkg ?: "", color = Muted, fontSize = 10.sp)
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = live, onCheckedChange = { live = it })
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("live script file", color = Ink, fontSize = 12.sp)
                                Text("reloads on save, needs adb push", color = Muted, fontSize = 10.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("presets", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        presetDir(ctx).listFiles()?.sortedBy { it.name }?.forEach { f ->
                            Row(Modifier.fillMaxWidth().clickable { script = f.readText() }.padding(vertical = 6.dp)) {
                                Text(f.name, color = Ink, fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = script,
                            onValueChange = { script = it },
                            label = { Text("script", fontSize = 11.sp) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Gold, unfocusedBorderColor = Grey700,
                                focusedTextColor = Ink, unfocusedTextColor = Ink,
                                focusedLabelColor = Gold, unfocusedLabelColor = Muted
                            )
                        )
                        Spacer(Modifier.height(10.dp))
                        Row {
                            Btn("save preset") {
                                runCatching {
                                    File(presetDir(ctx), "preset-${System.currentTimeMillis() % 100000}.js").writeText(script)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Btn("build apk") { prog = null; scr = Scr.RUN }
                        }
                    }
                    Scr.RUN -> Column {
                        Text(prog?.stage?.label ?: "starting", color = Gold, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { prog?.fraction ?: 0f },
                            modifier = Modifier.fillMaxWidth(), color = Gold, trackColor = Grey700
                        )
                        Spacer(Modifier.height(12.dp))
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            logs.takeLast(30).forEach { Text(it, color = Muted, fontSize = 10.sp) }
                        }
                    }
                    Scr.DONE -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(if (err == null) "apk built" else "failed", color = if (err == null) Gold else Color(0xFFCF6679), fontSize = 16.sp)
                        err?.let { Text(it, color = Ink, fontSize = 12.sp) }
                        Spacer(Modifier.height(8.dp))
                        Text("saved to Downloads. uninstall the store copy first.", color = Muted, fontSize = 11.sp)
                        Spacer(Modifier.height(10.dp))
                        Text("checks", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        logs.filter { it.startsWith("[verify]") || it.startsWith("[sign]") || it.startsWith("[man]") || it.startsWith("[stage]") || it.startsWith("[run]") }
                            .forEach { Text(it, color = Ink, fontSize = 10.sp) }
                        if (live) {
                            Spacer(Modifier.height(12.dp))
                            Text("live updates", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "1. adb tcpip 5555 (once, over usb)\n2. adb connect <quest-ip>:5555\n3. adb push ge.js /sdcard/Android/data/${target?.pkg}/files/ge.js",
                                color = Ink, fontSize = 10.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            Text("ge.js was also saved to Downloads so you can move it with a file manager instead.", color = Muted, fontSize = 10.sp)
                        }
                        Spacer(Modifier.height(14.dp))
                        Btn("done") { scr = Scr.HOME; Log.clear() }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row { Btn("back") { scr = Scr.HOME } }
        }
    }
}

private fun listTargets(ctx: Context): List<Target> {
    val pm = ctx.packageManager
    val res = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    val out = mutableListOf<Target>()
    for (ri in res) {
        val ai: ApplicationInfo = ri.activityInfo.applicationInfo
        if (ai.packageName == ctx.packageName) continue
        val apk = ai.sourceDir ?: continue
        if (!File(apk).canRead()) continue
        val arm = runCatching {
            ZipFile(apk).use { z -> z.getEntry("lib/arm64-v8a/libil2cpp.so") != null }
        }.getOrDefault(false)
        if (!arm) continue
        out += Target(ai.packageName, pm.getApplicationLabel(ai).toString(), apk)
    }
    return out.sortedBy { it.label.lowercase() }
}

@Composable
private fun Btn(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Grey800, contentColor = Gold)
    ) { Text(text, fontSize = 12.sp) }
}
