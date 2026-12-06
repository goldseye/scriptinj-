package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.android.apksig.ApkSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.DexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.*
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.pool.DexPool
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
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

// ---------------- colors ----------------
private val Grey900 = Color(0xFF141414)
private val Grey850 = Color(0xFF1C1C1C)
private val Grey800 = Color(0xFF242424)
private val Grey700 = Color(0xFF303030)
private val Muted = Color(0xFF8A8A8A)
private val Ink = Color(0xFFEDEDED)
private val Gold = Color(0xFFD4AF37)

// ---------------- log ----------------
object Log {
    private val _l = MutableStateFlow<List<String>>(emptyList())
    val lines = _l
    fun d(t: String, m: String) { _l.value = (_l.value + "[$t] $m").takeLast(600) }
    fun clear() { _l.value = emptyList() }
}

// ---------------- model ----------------
data class App(val packageName: String, val label: String, val apkPath: String)
enum class Kind { LIB, DEX, MANIFEST, ASSET, LOADER }
enum class Mode(val label: String, val note: String) {
    BYPASS("bypass", "keep anti-cheat, fake the answers"),
    REMOVE("remove", "strip libs + assets, redirect loaders")
}
data class Finding(val id: String, val kind: Kind, val entry: String, val note: String, val severity: Int) { var enabled = true }
data class Report(val app: App, val findings: MutableList<Finding>)
data class Options(
    val mode: Mode,
    val forceAuth: Boolean,
    val menuSo: File?,
    val officialDigest: String?,
    val extra: String?
)

enum class Stage(val label: String) {
    PREPARE("preparing"), BACKUP("backing up"), LIBS("removing libs"), DEX("patching code"),
    MANIFEST("cleaning manifest"), ASSETS("removing assets"), INJECT("injecting"),
    BUILD("rebuilding"), SIGN("signing"), SAVE("saving"), INSTALL("installing"), DONE("done")
}

data class Progress(val stage: Stage, val fraction: Float, val note: String = "")

// ---------------- rules ----------------
class Rule(
    val pkgs: List<String>, val labels: List<Regex>, val libs: List<Regex>, val dex: List<Regex>,
    val man: List<Regex>, val assets: List<Regex>, val loaders: Set<String>, val bans: List<Regex>
)

val GENERIC = Rule(
    emptyList(), emptyList(),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)^ac$"), Regex("(?i)guard"), Regex("(?i)integrity")),
    listOf(Regex("(?i)^L.*(AntiCheat|CheatGuard|IntegrityCheck|SecureClient).*;$")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)integrity"), Regex("(?i)attestation")),
    listOf(Regex("(?i)integrity"), Regex("(?i)attest"), Regex("(?i)checksum")),
    setOf("ac", "anticheat", "guard", "integrity"),
    listOf(Regex("(?i)(isBanned|getBanned|banned)"))
)

val YEEPS = Rule(
    listOf("com.trassgames.yeeps", "com.TrassGames.Yeeps"), listOf(Regex("(?i)^yeeps")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)^ac"), Regex("(?i)guard"), Regex("(?i)integrity"), Regex("(?i)hermes")),
    listOf(Regex("(?i)^L.*(AntiCheat|CheatDetect|Integrity|Attestation|BanManager|BanState).*;$")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)integrity"), Regex("(?i)attestation")),
    listOf(Regex("(?i)anticheat"), Regex("(?i)integrity"), Regex("(?i)attest"), Regex("(?i)checksum")),
    setOf("ac", "anticheat", "guard", "yeepsac"),
    listOf(Regex("(?i)(isBanned|getBanned|isAccountBanned|checkBan|banned)"))
)

fun pickRule(app: App): Rule =
    listOf(YEEPS).firstOrNull { app.packageName in it.pkgs || it.labels.any { l -> l.containsMatchIn(app.label) } } ?: GENERIC

// ---------------- axml ----------------
object Axml {
    private fun u16(b: ByteArray, o: Int) = ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
    private fun u32(b: ByteArray, o: Int) = ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun pool(b: ByteArray): List<String> {
        if (b.size < 32 || u16(b, 8) != 0x0001) return emptyList()
        val hdr = u16(b, 10)
        val count = u32(b, 16)
        val flags = u32(b, 20)
        val stringsStart = u32(b, 20 + 8)
        val utf8 = flags and 0x100 != 0
        val offs = IntArray(count) { u32(b, hdr + it * 4) }
        val out = ArrayList<String>(count)
        for (off in offs) {
            val p = stringsStart + off
            if (p < 0 || p >= b.size) { out += ""; continue }
            runCatching {
                if (utf8) {
                    var i = p
                    i += if (b[i].toInt() and 0x80 != 0) 2 else 1
                    val len = if (b[i].toInt() and 0x80 != 0) {
                        ((b[i].toInt() and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
                    } else b[i].toInt() and 0xFF
                    i += if (b[i].toInt() and 0x80 != 0) 2 else 1
                    out += String(b, i, len, Charsets.UTF_8)
                } else {
                    val len = u16(b, p)
                    out += String(b, p + 2, len * 2, Charsets.UTF_16LE)
                }
            }.onFailure { out += "" }
        }
        return out
    }

    fun components(b: ByteArray): Set<String> {
        val out = mutableSetOf<String>()
        val p = pool(b)
        var i = 0
        while (i + 8 <= b.size) {
            val type = u16(b, i)
            val size = u32(b, i + 4)
            if (size <= 0) break
            if (type == 0x0001) {
                val name = p.getOrNull(u32(b, i + 20)) ?: ""
                if (name == "component") {
                    var j = i + u16(b, i + 2)
                    val end = i + size
                    while (j + 20 <= end) {
                        val t2 = u16(b, j)
                        val s2 = u32(b, j + 4)
                        if (s2 <= 0) break
                        if (t2 == 0x0003) {
                            val attr = p.getOrNull(u32(b, j + 4)) ?: ""
                            if (attr == "name") {
                                val raw = u32(b, j + 8)
                                val v = p.getOrNull(raw) ?: p.getOrNull(u32(b, j + 16)) ?: ""
                                if (v.isNotEmpty()) out += v
                            }
                        }
                        j += s2
                    }
                }
            }
            i += size
        }
        return out
    }

    fun remove(b: ByteArray, drop: (String) -> Boolean): ByteArray {
        val p = pool(b)
        val kill = mutableListOf<IntRange>()
        var i = 0
        while (i + 8 <= b.size) {
            val type = u16(b, i)
            val size = u32(b, i + 4)
            if (size <= 0) break
            if (type == 0x0001) {
                val name = p.getOrNull(u32(b, i + 20)) ?: ""
                if (drop(name)) {
                    var j = i + u16(b, i + 2)
                    val end = i + size
                    var close = end
                    while (j + 20 <= end) {
                        val t2 = u16(b, j)
                        val s2 = u32(b, j + 4)
                        if (s2 <= 0) break
                        if (t2 == 0x0003) {
                            val attr = p.getOrNull(u32(b, j + 4)) ?: ""
                            if (attr == "name") {
                                val v = p.getOrNull(u32(b, j + 8)) ?: p.getOrNull(u32(b, j + 16)) ?: ""
                                if (v.isNotEmpty() && drop(v)) { close = j + s2; break }
                            }
                        }
                        j += s2
                    }
                    kill += i until close
                }
            }
            i += size
        }
        if (kill.isEmpty()) return b
        val dead = BooleanArray(b.size)
        kill.forEach { r -> for (k in r) if (k in 0 until b.size) dead[k] = true }
        val o = ByteArrayOutputStream()
        for (k in b.indices) if (!dead[k]) o.write(b[k].toInt())
        val res = o.toByteArray()
        ByteBuffer.wrap(res).order(ByteOrder.LITTLE_ENDIAN).putInt(4, res.size)
        return res
    }
}

// ---------------- dex ----------------
object Dex {
    private fun load(f: File) = DexFileFactory.loadDexFile(f, Opcodes.forApi(34))

    private fun <T> temp(bytes: ByteArray, block: (DexFile) -> T): T {
        val f = File.createTempFile("ge", ".dex")
        try {
            f.writeBytes(bytes)
            return block(load(f))
        } finally {
            f.delete()
        }
    }

    val bypassMethods = listOf(
        Regex("(?i)(isBanned|getBanned|isAccountBanned|checkBan|banned)"),
        Regex("(?i)(integrity|attest|tamper|genuine|official)"),
        Regex("(?i)(validat|verif|isValid)"),
        Regex("(?i)(installer|installsource|installingsource)"),
        Regex("(?i)(check|pass|allowed|trusted)")
    )

    // class descriptors whose code mentions the given literal
    fun hotClasses(bytes: ByteArray, needle: String): Set<String> = runCatching {
        temp(bytes) { d ->
            val out = mutableSetOf<String>()
            d.classes.forEach { c ->
                var found = false
                for (m in c.methods) {
                    if (found) break
                    val insns = m.implementation?.instructions ?: continue
                    for (i in insns) {
                        if (i.opcode == Opcode.CONST_STRING) {
                            val s = (i as? ReferenceInstruction)?.reference as? StringReference
                            if (s != null && s.string.contains(needle)) { found = true; break }
                        }
                    }
                }
                if (found) out += c.type
            }
            out
        }
    }.getOrElse { emptySet() }

    class Cfg(
        val classPatterns: List<Regex>,
        val methodPatterns: List<Regex>,
        val strings: Map<String, String>,
        val hot: Set<String>
    ) { var hits = 0 }

    private val ban = Regex("(?i)(isBanned|getBanned|isAccountBanned|checkBan|banned)")
    private val installerish = Regex("(?i)(installer|installsource|installingsource|installorigin)")
    private val trueish = Regex("(?i)(isValid|valid|verify|verified|integrity|pass|passed|allowed|trusted|genuine|official|signed|tamper|mod|attest)")
    private val emptyish = Regex("(?i)(error|reason|message|errmsg|token|nonce|hash|digest|fingerprint|status|code)")
    private val hotish = Regex("(?i)(valid|verif|check|integrity|pass|ok|allow|trusted|genuine|official|signed|tamper|mod|attest)")

    private fun verdict(name: String, ret: String): String? {
        if (ret == "Z" && ban.containsMatchIn(name)) return "false"
        if (ret == "Ljava/lang/String;" && installerish.containsMatchIn(name)) return "playstore"
        if (ret == "Z" && trueish.containsMatchIn(name)) return "true"
        if (ret == "Ljava/lang/String;" && emptyish.containsMatchIn(name)) return "empty"
        return null
    }

    private fun hotVerdict(name: String, ret: String): String? =
        if (ret == "Z" && hotish.containsMatchIn(name)) "true" else null

    private fun insSize(m: Method): Int {
        var n = if (AccessFlags.STATIC.isSet(m.accessFlags)) 0 else 1
        m.parameterTypes.forEach { n += if (it.toString() == "J" || it.toString() == "D") 2 else 1 }
        return n
    }

    private fun stub(m: Method, value: String): MethodImplementation {
        val wide = m.returnType == "J" || m.returnType == "D"
        val obj = m.returnType.startsWith("L") || m.returnType.startsWith("[")
        val insns: List<Instruction> = when {
            value == "empty" -> listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("")),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)
            )
            value == "playstore" -> listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("com.android.vending")),
                ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)
            )
            wide -> listOf(ImmutableInstruction21s(Opcode.CONST_WIDE_16, 0, 0), ImmutableInstruction11x(Opcode.RETURN_WIDE, 0))
            obj -> listOf(ImmutableInstruction11n(Opcode.CONST_4, 0, 0), ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0))
            m.returnType == "Z" -> {
                val lit = if (value == "true") 1 else 0
                listOf(ImmutableInstruction11n(Opcode.CONST_4, 0, lit), ImmutableInstruction11x(Opcode.RETURN, 0))
            }
            else -> listOf(ImmutableInstruction11n(Opcode.CONST_4, 0, 0), ImmutableInstruction11x(Opcode.RETURN, 0))
        }
        val regs = maxOf(insSize(m), if (wide) 2 else 1)
        return ImmutableMethodImplementation(regs, insns, null, null)
    }

    private fun wrap(m: Method, impl: MethodImplementation): Method = object : Method by m {
        override fun getImplementation(): MethodImplementation = impl
    }

    private fun patchMethod(m: Method, cfg: Cfg): Method? {
        val impl = m.implementation ?: return null
        val inHot = m.definingClass in cfg.hot
        val nameOk = cfg.methodPatterns.isEmpty() || cfg.methodPatterns.any { it.containsMatchIn(m.name) }
        val classOk = cfg.classPatterns.any { it.containsMatchIn(m.definingClass) }
        if (nameOk && (classOk || inHot)) {
            var v = verdict(m.name, m.returnType)
            if (v == null && inHot) v = hotVerdict(m.name, m.returnType)
            if (v != null) {
                cfg.hits++
                Log.d("dex", "stub ${m.definingClass}->${m.name} = $v")
                return wrap(m, stub(m, v))
            }
        }
        if (cfg.strings.isEmpty()) return null
        var hit = false
        val out = impl.instructions.map { i ->
            val s = ((i as? ReferenceInstruction)?.reference as? StringReference)?.string
            val nv = if (s != null) cfg.strings[s] else null
            if (nv != null) {
                hit = true
                val reg = (i as OneRegisterInstruction).registerA
                if (i.opcode == Opcode.CONST_STRING_JUMBO) {
                    ImmutableInstruction31c(Opcode.CONST_STRING_JUMBO, reg, ImmutableStringReference(nv))
                } else {
                    ImmutableInstruction21c(Opcode.CONST_STRING, reg, ImmutableStringReference(nv))
                }
            } else i
        }
        if (!hit) return null
        cfg.hits++
        Log.d("dex", "digest ${m.definingClass}->${m.name}")
        return wrap(m, ImmutableMethodImplementation(impl.registerCount, out, null, null))
    }

    fun patch(bytes: ByteArray, cfg: Cfg): ByteArray {
        if (cfg.classPatterns.isEmpty() && cfg.strings.isEmpty() && cfg.hot.isEmpty()) return bytes
        val f = File.createTempFile("ge", ".dex")
        f.writeBytes(bytes)
        try {
            val dex = load(f)
            val out = ArrayList<ImmutableClassDef>(dex.classes.size)
            for (c in dex.classes) {
                val ms = ArrayList<Method>(c.methods.size)
                for (m in c.methods) ms += patchMethod(m, cfg) ?: m
                out += ImmutableClassDef(
                    c.type, c.accessFlags, c.superclass, c.interfaces, c.sourceFile,
                    c.annotations, c.fields, ms
                )
            }
            if (cfg.hits == 0) return bytes
            val pool = DexPool(Opcodes.forApi(34))
            out.forEach { pool.internClass(it) }
            val o = ByteArrayOutputStream()
            pool.writeTo(o)
            return o.toByteArray()
        } finally {
            f.delete()
        }
    }
}

// ---------------- byte search ----------------
private fun findBytes(h: ByteArray, n: ByteArray): Int {
    if (n.isEmpty() || h.size < n.size) return -1
    outer@ for (i in 0..h.size - n.size) {
        for (j in n.indices) if (h[i + j] != n[j]) continue@outer
        return i
    }
    return -1
}

private fun streamContains(input: InputStream, needle: ByteArray): Boolean {
    val buf = ByteArray(1 shl 16)
    var carry = ByteArray(0)
    while (true) {
        val n = input.read(buf)
        if (n < 0) return false
        if (n == 0) continue
        val hay = ByteArray(carry.size + n)
        System.arraycopy(carry, 0, hay, 0, carry.size)
        System.arraycopy(buf, 0, hay, carry.size, n)
        if (findBytes(hay, needle) >= 0) return true
        val keep = needle.size - 1
        carry = if (hay.size >= keep) hay.copyOfRange(hay.size - keep, hay.size) else hay
    }
}

// ---------------- der ----------------
object Der {
    private fun wrap(tag: Int, body: ByteArray): ByteArray {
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
    fun bool(v: Boolean) = byteArrayOf(0x01, 0x01, if (v) 0xFF.toByte() else 0x00)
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
}

// ---------------- signer ----------------
class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")

    fun identity(): Triple<RSAPrivateKey, ByteArray, ByteArray> {
        val kfm = KeyFactory.getInstance("RSA")
        if (kf.exists() && cf.exists()) {
            val priv = kfm.generatePrivate(PKCS8EncodedKeySpec(kf.readBytes())) as RSAPrivateKey
            val cert = cf.readBytes()
            return Triple(priv, cert, spki(priv))
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val priv = kp.private as RSAPrivateKey
        val pub = kp.public.encoded
        val cert = cert(priv, pub)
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

    private fun cert(priv: RSAPrivateKey, spki: ByteArray): ByteArray {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis()
        val nb = fmt.format(Date(now - 86_400_000L))
        val na = fmt.format(Date(now + 10L * 365 * 86_400_000L))
        val name = Der.seq(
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
        return Der.seq(
            tbs,
            Der.seq(Der.oid(1, 2, 840, 113549, 1, 1, 11), Der.nullValue()),
            Der.wrap(0x03, byteArrayOf(0) + sig)
        )
    }
}

// ---------------- v2 signing (fallback) ----------------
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
        var eocd = -1
        val tail = ByteArray(minOf(len, 66_000))
        raf.seek((len - tail.size).toLong())
        raf.readFully(tail)
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) { eocd = len - tail.size + i; break }
        }
        require(eocd >= 0) { "no end of central directory" }
        val cdSize = ByteBuffer.wrap(tail, eocd - (len - tail.size) + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val cdOff = ByteBuffer.wrap(tail, eocd - (len - tail.size) + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int

        val sections = mutableListOf<ByteArray>()
        val head = ByteArray(cdOff)
        raf.seek(0); raf.readFully(head)
        sections += head
        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong()); raf.readFully(cd)
        sections += cd
        val eocdB = ByteArray(len - eocd)
        raf.seek(eocd.toLong()); raf.readFully(eocdB)
        ByteBuffer.wrap(eocdB).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff)
        sections += eocdB

        val digests = B()
        sections.forEach { s ->
            val d = MessageDigest.getInstance("SHA-256").digest(s)
            digests.write(0x5a)
            digests.l32(d.size)
            digests.write(d)
        }
        val signed = B().also { it.l32(digests.size()); it.write(digests.toByteArray()) }.toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(signed) }.sign()
        val sigs = Der.seq(Der.seq(Der.int(BigInteger.valueOf(ALG.toLong())), Der.octet(sig)))
        val signer = Der.seq(signed, sigs, Der.octet(spki))
        val value = B().also { it.l32(signer.size); it.write(signer) }.toByteArray()
        val inner = B().also { it.l64(value.size.toLong() + 4L); it.l32(ID); it.write(value) }.toByteArray()
        val size = inner.size + 8 + 16
        val block = B().also {
            it.l64(size.toLong()); it.write(inner); it.l64(size.toLong()); it.write(MAGIC.toByteArray())
        }.toByteArray()

        raf.seek(cdOff.toLong())
        raf.write(block)
        raf.write(cd)
        val ne = eocdB.copyOf()
        ByteBuffer.wrap(ne).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff + block.size)
        raf.write(ne)
        raf.setLength(raf.filePointer)
        raf.close()
    }
}

// ---------------- apk builder ----------------
class ApkBuilder(private val src: File, private val out: File) {

    private data class E(
        val name: String, val method: Int, val crc: Int, val csize: Int,
        val usize: Int, val dataOff: Long, val extra: ByteArray
    )

    val dropped = mutableSetOf<String>()
    val replaced = linkedMapOf<String, ByteArray>()
    var storeAs: (String) -> Boolean = { false }

    fun build() {
        val entries = readEntries(src)
        val raf = RandomAccessFile(out, "rw")
        raf.setLength(0)
        val central = mutableListOf<ByteArray>()
        val srcRaf = RandomAccessFile(src, "r")

        for (e in entries) {
            if (e.name in dropped) continue
            val data = replaced[e.name]
            val method: Int
            val crc: Int
            val csize: Int
            val usize: Int
            val payload: ByteArray?
            if (data != null) {
                payload = if (storeAs(e.name)) data else deflate(data)
                method = if (storeAs(e.name)) 0 else 8
                crc = crc32(data)
                csize = payload.size
                usize = data.size
            } else {
                payload = null
                method = e.method
                crc = e.crc
                csize = e.csize
                usize = e.usize
            }

            val nameB = e.name.toByteArray()
            var extra = e.extra
            if (method == 0 && storeAs(e.name)) {
                val pad = (4 - ((raf.length() + 30 + nameB.size) % 4).toInt()) % 4
                extra = if (pad > 0) padding(pad) else ByteArray(0)
            }

            val hdr = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            hdr.putInt(0x04034b50)
            hdr.putShort(20)
            hdr.putShort(0)
            hdr.putShort(method.toShort())
            hdr.putShort(0)
            hdr.putShort(0)
            hdr.putInt(crc)
            hdr.putInt(csize)
            hdr.putInt(usize)
            hdr.putShort(nameB.size.toShort())
            hdr.putShort(extra.size.toShort())
            raf.write(hdr.array())
            raf.write(nameB)
            if (extra.isNotEmpty()) raf.write(extra)

            if (payload != null) raf.write(payload) else copyRange(srcRaf, raf, e.dataOff, e.csize.toLong())

            val cd = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            cd.putInt(0x02014b50)
            cd.putShort(20)
            cd.putShort(20)
            cd.putShort(0)
            cd.putShort(method.toShort())
            cd.putShort(0)
            cd.putShort(0)
            cd.putInt(crc)
            cd.putInt(csize)
            cd.putInt(usize)
            cd.putShort(nameB.size.toShort())
            cd.putShort(extra.size.toShort())
            cd.putShort(0)
            cd.putShort(0)
            cd.putShort(0)
            cd.putInt(0)
            cd.putInt(0)
            central += cd.array() + nameB + extra
        }

        val cdOff = raf.length().toInt()
        central.forEach { raf.write(it) }
        val cdSize = raf.length().toInt() - cdOff
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50)
        eocd.putShort(0); eocd.putShort(0)
        eocd.putShort(central.size.toShort()); eocd.putShort(central.size.toShort())
        eocd.putInt(cdSize); eocd.putInt(cdOff); eocd.putShort(0)
        raf.write(eocd.array())
        raf.close()
        srcRaf.close()
    }

    private fun padding(pad: Int): ByteArray {
        val b = ByteArray(pad)
        b[0] = 0xD9.toByte(); b[1] = 0x35
        b[2] = ((pad - 4) and 0xFF).toByte()
        b[3] = (((pad - 4) shr 8) and 0xFF).toByte()
        return b
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(9, true)
        d.setInput(data); d.finish()
        val o = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        while (!d.finished()) {
            val n = d.deflate(buf)
            if (n > 0) o.write(buf, 0, n)
        }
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
            dst.write(buf, 0, n)
            left -= n
        }
    }

    // central directory walk, sizes from CD, data offset resolved from the local header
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
        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong())
        raf.readFully(cd)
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

// ---------------- scan ----------------
fun scan(app: App, r: Rule): Report {
    val out = mutableListOf<Finding>()
    var n = 0
    ZipFile(File(app.apkPath)).use { z ->
        for (e in z.entries()) {
            val name = e.name
            val base = name.substringAfterLast('/').removePrefix("lib").removeSuffix(".so")
            when {
                name.startsWith("lib/") && name.endsWith(".so") ->
                    if (r.libs.any { it.containsMatchIn(base) }) out += Finding("f${n++}", Kind.LIB, name, "anti-cheat library", 90)
                name.matches(Regex("classes\\d*\\.dex")) ->
                    if (r.dex.any { it.containsMatchIn(name) }) out += Finding("f${n++}", Kind.DEX, name, "code container", 60)
                name == "AndroidManifest.xml" ->
                    if (r.man.any { it.containsMatchIn(name) }) out += Finding("f${n++}", Kind.MANIFEST, name, "manifest", 50)
                name.startsWith("assets/") ->
                    if (r.assets.any { it.containsMatchIn(name) }) out += Finding("f${n++}", Kind.ASSET, name, "integrity asset", 40)
            }
        }
    }
    return Report(app, out)
}

// ---------------- downloads ----------------
fun saveDownloads(ctx: Context, file: File, name: String): String? = runCatching {
    val values = android.content.ContentValues()
    values.put(MediaStore.Downloads.DISPLAY_NAME, name)
    values.put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
    values.put(MediaStore.Downloads.IS_PENDING, 1)
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
    ctx.contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
    values.clear()
    values.put(MediaStore.Downloads.IS_PENDING, 0)
    ctx.contentResolver.update(uri, values, null, null)
    uri.toString()
}.getOrNull()

// ---------------- digest helpers ----------------
fun hexToBytes(s: String): ByteArray? {
    val c = s.filter { it.isLetterOrDigit() }
    if (c.length != 64) return null
    return runCatching { ByteArray(32) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
}

fun digestForms(d: ByteArray): List<String> {
    val hex = d.joinToString("") { "%02x".format(it) }
    val b64 = android.util.Base64.encodeToString(d, android.util.Base64.NO_WRAP)
    return listOf(hex, hex.uppercase(), b64, b64.trimEnd('='))
}

fun originalCertDigest(apk: File): ByteArray? = runCatching {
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
    if (cdOff < 24) { raf.close(); return@runCatching null }
    val foot = ByteArray(24)
    raf.seek((cdOff - 24).toLong())
    raf.readFully(foot)
    if (String(foot, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") { raf.close(); return@runCatching null }
    val size = ByteBuffer.wrap(foot, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
    val start = cdOff - 8 - size.toInt()
    if (start < 0) { raf.close(); return@runCatching null }
    val blk = ByteArray(cdOff - start)
    raf.seek(start.toLong())
    raf.readFully(blk)
    raf.close()
    var p = 8
    while (p + 12 <= blk.size - 24) {
        val pairLen = ByteBuffer.wrap(blk, p, 8).order(ByteOrder.LITTLE_ENDIAN).long.toInt()
        if (pairLen <= 4) break
        val id = ByteBuffer.wrap(blk, p + 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (id == 0x7109871a) {
            var q = p + 12
            val end = p + 8 + pairLen
            val signersLen = ByteBuffer.wrap(blk, q, 4).order(ByteOrder.LITTLE_ENDIAN).int
            q += 4
            if (signersLen <= 0) return@runCatching null
            val sLen = ByteBuffer.wrap(blk, q, 4).order(ByteOrder.LITTLE_ENDIAN).int
            q += 4
            val sdLen = ByteBuffer.wrap(blk, q, 4).order(ByteOrder.LITTLE_ENDIAN).int
            q += 4
            q += sdLen
            val sigsLen = ByteBuffer.wrap(blk, q, 4).order(ByteOrder.LITTLE_ENDIAN).int
            q += 4
            val s2 = ByteBuffer.wrap(blk, q, 4).order(ByteOrder.LITTLE_ENDIAN).int
            q += 4
            q += s2
            val pkLen = ByteBuffer.wrap(blk, q, 4).order(ByteOrder.LITTLE_ENDIAN).int
            q += 4
            if (q + pkLen > blk.size || q + pkLen > end) return@runCatching null
            val spki = blk.copyOfRange(q, q + pkLen)
            val kf = KeyFactory.getInstance("RSA")
            val pub = kf.generatePublic(java.security.spec.X509EncodedKeySpec(spki))
            MessageDigest.getInstance("SHA-256").digest(pub.encoded)
        } else p += 8 + pairLen
    }
    null
}.getOrNull()

// ---------------- pipeline ----------------
fun pipeline(ctx: Context, r: Report, o: Options) = flow {
    val work = File(ctx.cacheDir, "ge_${System.currentTimeMillis()}").apply { mkdirs() }
    val bypass = o.mode == Mode.BYPASS
    try {
        emit(Progress(Stage.PREPARE, 0.02f))
        val src = File(work, "base.apk")
        val read = withContext(Dispatchers.IO) { runCatching { File(r.app.apkPath).copyTo(src, true) }.isSuccess }
        require(read && src.length() > 0) { "could not read the apk — pick it with pick apk instead" }

        emit(Progress(Stage.BACKUP, 0.08f))
        runCatching { src.copyTo(File(File(ctx.filesDir, "backups").apply { mkdirs() }, "${r.app.packageName}.apk"), true) }

        val signer = Signer(ctx)
        val id = signer.identity()
        val strings = HashMap<String, String>()
        runCatching {
            val orig = o.officialDigest?.let { hexToBytes(it) } ?: originalCertDigest(src)
            if (orig != null) {
                val ours = digestForms(MessageDigest.getInstance("SHA-256").digest(id.second))
                digestForms(orig).forEachIndexed { i, s -> if (i < ours.size) strings[s] = ours[i] }
                Log.d("sig", "spoofing ${strings.size} digest strings")
            } else Log.d("sig", "no original digest — paste the official sha256")
        }

        val words = o.extra.orEmpty().split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }

        val b = ApkBuilder(src, File(work, "out.apk"))
        b.storeAs = { it.endsWith(".so") || it == "resources.arsc" }
        val on = r.findings.filter { it.enabled }

        if (!bypass) {
            emit(Progress(Stage.LIBS, 0.14f))
            on.filter { it.kind == Kind.LIB }.forEach { b.dropped += it.entry }
            emit(Progress(Stage.ASSETS, 0.20f))
            on.filter { it.kind == Kind.ASSET }.forEach { b.dropped += it.entry }
            emit(Progress(Stage.MANIFEST, 0.26f))
            val man = on.filter { it.kind == Kind.MANIFEST }.map { it.entry }.toSet()
            if (man.isNotEmpty()) runCatching {
                b.replaced["AndroidManifest.xml"] =
                    Axml.remove(ZipFile(src).use { z -> z.getInputStream(z.getEntry("AndroidManifest.xml")).use { it.readBytes() } }) { it in man }
            }.onFailure { Log.d("man", "skipped: ${it.message}") }
        }

        emit(Progress(Stage.DEX, 0.32f))
        val names = ZipFile(src).use { z -> z.entries().toList().map { it.name } }
        if (o.menuSo != null) on.filter { it.kind == Kind.LOADER }.forEach { strings[it.entry] = "ge_payload" }
        val classes = on.filter { it.kind == Kind.DEX }.map { it.entry }
        val dexes = names.filter { it.matches(Regex("classes\\d*\\.dex")) }

        val needle = "ERR-500D"
        val needleBytes = needle.toByteArray()

        // one read per dex: detect the hot class, then patch from the same bytes
        val hot = mutableSetOf<String>()
        val cache = HashMap<String, ByteArray>()
        dexes.forEach { name ->
            val bytes = runCatching {
                ZipFile(src).use { z -> z.getInputStream(z.getEntry(name)).use { it.readBytes() } }
            }.getOrNull()
            if (bytes != null) {
                cache[name] = bytes
                hot += Dex.hotClasses(bytes, needle)
            }
        }
        hot.forEach { Log.d("hot", "class $it") }
        if (hot.isEmpty()) Log.d("hot", "no class mentions $needle")

        ZipFile(src).use { z ->
            z.entries().toList().filter { it.name.endsWith(".so") }.forEach { e ->
                if (e.size > 100L * 1024 * 1024) {
                    Log.d("hot", "skipped ${e.name} (too big)")
                    return@forEach
                }
                val found = runCatching { z.getInputStream(e).use { streamContains(it, needleBytes) } }.getOrDefault(false)
                if (found) Log.d("hot", "$needle inside ${e.name} — check is native")
            }
        }

        val classPats = (if (classes.isEmpty()) listOf(Regex(".*")) else classes.map { Regex(Regex.escape(it)) }) +
            words.map { Regex(Regex.escape(it)) }
        val methodPats = (if (bypass) Dex.bypassMethods else pickRule(r.app).bans) +
            words.map { Regex(Regex.escape(it)) }

        dexes.forEachIndexed { i, name ->
            val bytes = cache[name] ?: return@forEachIndexed
            val patched = Dex.patch(
                bytes,
                Dex.Cfg(
                    classPatterns = classPats,
                    methodPatterns = methodPats,
                    strings = strings,
                    hot = hot
                )
            )
            if (!patched.contentEquals(bytes)) b.replaced[name] = patched
            cache[name] = ByteArray(0)
            emit(Progress(Stage.DEX, 0.32f + 0.22f * (i + 1) / dexes.size))
        }

        if (o.menuSo != null) {
            emit(Progress(Stage.INJECT, 0.58f))
            b.replaced["lib/arm64-v8a/libge_payload.so"] = o.menuSo.readBytes()
        }

        emit(Progress(Stage.BUILD, 0.66f))
        b.build()

        emit(Progress(Stage.SIGN, 0.80f))
        val out = File(work, "out.apk")
        val signed = File(work, "signed.apk")
        var sigOk = false
        runCatching {
            val cert = signer.certOf(id.second)
            ApkSigner.Builder(listOf(ApkSigner.SignerConfig.Builder("goldeneyes", id.first, listOf(cert)).build()))
                .setInputApk(out)
                .setOutputApk(signed)
                .setV1SigningEnabled(false)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(false)
                .setMinSdkVersion(32)
                .build()
                .sign()
            signed.copyTo(out, true)
            signed.delete()
            sigOk = true
            Log.d("sign", "apksig ok")
        }.onFailure {
            Log.d("sign", "apksig failed: ${it.message}")
            signed.delete()
            runCatching { SignV2.sign(out, id.first, id.second, id.third) }
                .onFailure { e -> Log.d("sign", "fallback failed: ${e.message}") }
        }
        if (!sigOk) Log.d("sign", "WARNING signed with fallback — install may be rejected")

        emit(Progress(Stage.SAVE, 0.90f))
        val name = "${r.app.packageName}-ge.apk"
        val saved = saveDownloads(ctx, out, name)
        Log.d("save", saved ?: "save failed")

        emit(Progress(Stage.INSTALL, 0.95f))
        if (saved != null) runCatching {
            val uri = Uri.parse(saved)
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }.onFailure { Log.d("install", "open failed: ${it.message}") }

        emit(Progress(Stage.DONE, 1f, saved ?: out.absolutePath))
    } catch (t: Throwable) {
        Log.d("pipeline", "FAILED ${t.message}")
        throw t
    } finally {
        withContext(Dispatchers.IO) { work.deleteRecursively() }
    }
}.flowOn(Dispatchers.IO)

// ---------------- ui ----------------
private enum class Scr { HOME, FOUND, OPT, RUN, DONE }

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContent { GoldenEyes() }
    }
}

@Composable
private fun GoldenEyes() {
    val ctx = LocalContext.current
    var scr by remember { mutableStateOf(Scr.HOME) }
    var rep by remember { mutableStateOf<Report?>(null) }
    var mode by remember { mutableStateOf(Mode.BYPASS) }
    var force by remember { mutableStateOf(true) }
    var digest by remember { mutableStateOf("") }
    var extra by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<File?>(null) }
    var prog by remember { mutableStateOf<Progress?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val logs by Log.lines.collectAsState()

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        runCatching {
            val name = u.lastPathSegment?.substringAfterLast('/') ?: "base.apk"
            val f = File(ctx.cacheDir, name)
            ctx.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { i.copyTo(it) } }
            val pkg = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)?.packageName ?: name
            val label = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)
                ?.applicationInfo?.let { ai ->
                    ai.sourceDir = f.absolutePath
                    ctx.packageManager.getApplicationLabel(ai).toString()
                } ?: pkg
            rep = scan(App(pkg, label, f.absolutePath), pickRule(App(pkg, label, f.absolutePath)))
            scr = Scr.FOUND
        }.onFailure { err = it.message }
    }

    val pickSo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        runCatching {
            val f = File(ctx.cacheDir, "payload.so")
            ctx.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { i.copyTo(it) } }
            menu = f
        }.onFailure { err = it.message }
    }

    LaunchedEffect(scr) {
        if (scr != Scr.RUN) return@LaunchedEffect
        val r = rep ?: return@LaunchedEffect
        err = null
        runCatching {
            pipeline(ctx, r, Options(mode, force, menu, digest.ifBlank { null }, extra.ifBlank { null }))
                .collect { prog = it }
        }.onFailure { err = it.message }
        scr = Scr.DONE
    }

    Box(Modifier.fillMaxSize().background(Grey900)) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("goldeneyes", color = Gold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Text("offline", color = Muted, fontSize = 11.sp)
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                when (scr) {
                    Scr.HOME -> Column {
                        Text("pick an apk, choose a mode, patch and sign.", color = Ink, fontSize = 13.sp)
                        Spacer(Modifier.height(16.dp))
                        GoldBtn("pick apk") { pickApk.launch(arrayOf("application/vnd.android.package-archive", "*/*")) }
                        Spacer(Modifier.height(10.dp))
                        Text("nothing is uploaded. backups go to app storage.", color = Muted, fontSize = 11.sp)
                    }
                    Scr.FOUND -> Column {
                        val r = rep
                        if (r == null) Text("no report", color = Muted)
                        else {
                            Text(r.app.label, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(r.app.packageName, color = Muted, fontSize = 11.sp)
                            Spacer(Modifier.height(12.dp))
                            if (r.findings.isEmpty()) Text("nothing matched — generic sweep only", color = Muted, fontSize = 12.sp)
                            r.findings.forEach { f ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = f.enabled,
                                        onCheckedChange = { v -> f.enabled = v },
                                        colors = CheckboxDefaults.colors(checkedColor = Gold, uncheckedColor = Muted)
                                    )
                                    Column {
                                        Text(f.entry, color = Ink, fontSize = 11.sp)
                                        Text("${f.kind.name.lowercase()} · ${f.note}", color = Muted, fontSize = 10.sp)
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            GoldBtn("next") { scr = Scr.OPT }
                        }
                    }
                    Scr.OPT -> Column {
                        Text("mode", color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Mode.values().forEach { m ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = mode == m,
                                    onClick = { mode = m },
                                    colors = RadioButtonDefaults.colors(selectedColor = Gold, unselectedColor = Muted)
                                )
                                Column {
                                    Text(m.label, color = Ink, fontSize = 13.sp)
                                    Text(m.note, color = Muted, fontSize = 10.sp)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = force, onCheckedChange = { force = it })
                            Spacer(Modifier.width(8.dp))
                            Text("force auth + signature spoof", color = Ink, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        Field(digest, { digest = it }, "official sha256 (optional)")
                        Spacer(Modifier.height(8.dp))
                        Field(extra, { extra = it }, "extra class/method words (optional)")
                        Spacer(Modifier.height(10.dp))
                        GoldBtn(if (menu == null) "add menu .so (optional)" else "menu .so added") {
                            pickSo.launch(arrayOf("*/*"))
                        }
                        Spacer(Modifier.height(14.dp))
                        GoldBtn("start patch") { prog = null; scr = Scr.RUN }
                    }
                    Scr.RUN -> Column {
                        val p = prog
                        Text(p?.stage?.label ?: "starting", color = Gold, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { p?.fraction ?: 0f },
                            modifier = Modifier.fillMaxWidth(),
                            color = Gold,
                            trackColor = Grey700
                        )
                        Spacer(Modifier.height(14.dp))
                        logs.takeLast(40).forEach { Text(it, color = Muted, fontSize = 10.sp) }
                    }
                    Scr.DONE -> Column {
                        Text(if (err == null) "done" else "failed", color = if (err == null) Gold else Color(0xFFCF6679), fontSize = 16.sp)
                        err?.let { Text(it, color = Ink, fontSize = 12.sp) }
                        Spacer(Modifier.height(10.dp))
                        Text("apk saved to Downloads. uninstall the store version first.", color = Muted, fontSize = 11.sp)
                        Spacer(Modifier.height(14.dp))
                        GoldBtn("log") { Log.clear(); scr = Scr.HOME }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row {
                GoldBtn("back") {
                    scr = when (scr) {
                        Scr.FOUND -> Scr.HOME
                        Scr.OPT -> Scr.FOUND
                        else -> Scr.HOME
                    }
                }
            }
        }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(hint, fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Gold,
            unfocusedBorderColor = Grey700,
            focusedTextColor = Ink,
            unfocusedTextColor = Ink,
            focusedLabelColor = Gold,
            unfocusedLabelColor = Muted
        )
    )
}

@Composable
private fun GoldBtn(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Grey800, contentColor = Gold)
    ) { Text(text, fontSize = 12.sp) }
}
