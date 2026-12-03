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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.DexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.*
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.rewriter.*
import org.jf.dexlib2.writer.io.FileDataStore
import org.jf.dexlib2.writer.pool.DexPool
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
    fun d(t: String, m: String) { _l.value = (_l.value + "[$t] $m").takeLast(600) }
    fun clear() { _l.value = emptyList() }
}

data class App(val packageName: String, val label: String, val apkPath: String)
enum class Kind { LIB, DEX, MANIFEST, ASSET, LOADER }
data class Finding(val id: String, val kind: Kind, val entry: String, val note: String, val severity: Int) { var enabled = true }
data class Report(val app: App, val findings: MutableList<Finding>)
data class Options(val forceAuth: Boolean, val menuSo: File?, val source: File?)
enum class Stage(val label: String) {
    PREPARE("preparing"), BACKUP("backing up"), LIBS("removing libs"), DEX("patching code"),
    MANIFEST("cleaning manifest"), ASSETS("removing assets"), INJECT("injecting"),
    BUILD("rebuilding"), SIGN("signing"), SAVE("saving to Downloads"), INSTALL("installing"), DONE("done")
}
data class Progress(val stage: Stage, val fraction: Float, val note: String = "")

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
    listOf(Regex("(?i)^L.*(AntiCheat|CheatDetect|Integrity|Attestation|BanManager|BanState|Signature|Validation|Security|Licen[cs]e).*;$")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)integrity"), Regex("(?i)attestation")),
    listOf(Regex("(?i)anticheat"), Regex("(?i)integrity"), Regex("(?i)attest"), Regex("(?i)checksum")),
    setOf("ac", "anticheat", "guard", "yeepsac"),
    listOf(
        Regex("(?i)(isBanned|getBanned|isAccountBanned|checkBan|banned)"),
        Regex("(?i)(isSignatureValid|validateSignature|checkSignature|verifySignature|isSignedCorrectly|isSigned)"),
        Regex("(?i)(isIntegrityValid|validateIntegrity|checkIntegrity|verifyIntegrity|isValid|isValidSignature)"),
        Regex("(?i)(validate|verify|check)$")
    )
)

fun rule(a: App): Rule =
    if (a.packageName in YEEPS.pkgs || YEEPS.labels.any { it.containsMatchIn(a.label) }) YEEPS else GENERIC

object Axml {
    private fun u16(b: ByteArray, o: Int) = ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
    private fun u32(b: ByteArray, o: Int) = ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun pool(b: ByteArray): List<String> {
        if (b.size < 32 || u16(b, 8) != 0x0001) return emptyList()
        val h = u16(b, 10); val c = u32(b, 16); val f = u32(b, 24); val s = u32(b, 28)
        val utf = f and 0x100 != 0
        val base = 8 + s
        val out = ArrayList<String>(c)
        for (i in 0 until c) {
            var p = base + u32(b, 8 + h + i * 4)
            if (utf) {
                var n = b[p].toInt() and 0xFF; p++
                if (n and 0x80 != 0) { n = ((n and 0x7F) shl 8) or (b[p].toInt() and 0xFF); p++ }
                out += String(b, p, n, Charsets.UTF_8)
            } else {
                var n = u16(b, p); p += 2
                if (n and 0x8000 != 0) { n = ((n and 0x7FFF) shl 16) or u16(b, p); p += 2 }
                out += String(b, p, n * 2, Charsets.UTF_16LE)
            }
        }
        return out
    }

    private fun body(b: ByteArray): Int {
        var o = 8
        while (o + 8 <= b.size) {
            val t = u16(b, o); val s = u32(b, o + 4)
            if (s <= 0) break
            o += s
            if (t == 0x0180) break
            if (t != 0x0001) break
        }
        return o
    }

    private class N(val off: Int, val attrEnd: Int, var end: Int) { val kids = mutableListOf<N>() }

    private fun parse(b: ByteArray): Pair<List<N>, Int> {
        var o = body(b)
        val roots = mutableListOf<N>()
        fun build(): N? {
            while (o + 8 <= b.size) {
                val t = u16(b, o); val s = u32(b, o + 4)
                if (s <= 0) return null
                if (t != 0x0102) { o += s; continue }
                val as0 = u16(b, o + 24); val asz = u16(b, o + 26); val ac = u16(b, o + 28)
                val n = N(o, o + 16 + as0 + ac * asz, o + s)
                o = n.attrEnd
                while (o + 8 <= b.size) {
                    val ct = u16(b, o); val cs = u32(b, o + 4)
                    if (cs <= 0) return n
                    if (ct == 0x0103) { n.end = o + cs; o += cs; return n }
                    if (ct == 0x0102) build()?.let { n.kids += it } else o += cs
                }
                return n
            }
            return null
        }
        while (o + 8 <= b.size) roots += (build() ?: break)
        return roots to o
    }

    fun components(x: ByteArray): List<Pair<String, String>> {
        val p = pool(x)
        if (p.isEmpty()) return emptyList()
        val (roots, _) = parse(x)
        val out = mutableListOf<Pair<String, String>>()
        fun walk(n: N) {
            val tag = p.getOrNull(u32(x, n.off + 20))
            val cnt = u16(x, n.off + 28)
            val st = n.off + 16 + u16(x, n.off + 24)
            if (tag in setOf("receiver", "service", "provider", "meta-data", "activity")) {
                for (i in 0 until cnt) {
                    val a = st + i * 20
                    if (p.getOrNull(u32(x, a + 4)) == "name") p.getOrNull(u32(x, a + 8))?.let { out += tag!! to it }
                }
            }
            n.kids.forEach(::walk)
        }
        roots.forEach(::walk)
        return out
    }

    fun remove(x: ByteArray, hit: (String) -> Boolean): ByteArray {
        val p = pool(x)
        val (roots, tail) = parse(x)
        val head = x.copyOfRange(0, body(x))

        fun keep(n: N): Boolean {
            val tag = p.getOrNull(u32(x, n.off + 20)) ?: return true
            if (tag !in setOf("receiver", "service", "provider", "meta-data")) return true
            val cnt = u16(x, n.off + 28)
            val st = n.off + 16 + u16(x, n.off + 24)
            for (i in 0 until cnt) {
                val a = st + i * 20
                if (p.getOrNull(u32(x, a + 4)) == "name") {
                    val v = p.getOrNull(u32(x, a + 8)) ?: continue
                    if (hit(v)) return false
                }
            }
            return true
        }

        fun emit(n: N): ByteArray {
            val open = x.copyOfRange(n.off, n.attrEnd)
            val kids = n.kids.map { emit(it) }
            val close = x.copyOfRange(n.end - 24, n.end)
            ByteBuffer.wrap(open).order(ByteOrder.LITTLE_ENDIAN).putInt(4, open.size + kids.sumOf { it.size } + close.size)
            return open + kids.fold(ByteArray(0)) { a, b -> a + b } + close
        }

        val o = ByteArrayOutputStream()
        o.write(head)
        roots.filter(::keep).forEach { o.write(emit(it)) }
        o.write(x, tail, x.size - tail)
        val r = o.toByteArray()
        ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN).putInt(4, r.size)
        return r
    }
}

object Dex {
    private fun open(f: File): DexFile =
        DexBackedDexFile(Opcodes.getDefault(), f.readBytes())

    fun inspect(f: File, dexPat: List<Regex>, loaderNames: Set<String>): Pair<List<String>, List<String>> {
        val d = open(f)
        val classes = mutableListOf<String>()
        val libs = mutableListOf<String>()
        d.classes.forEach { c ->
            if (dexPat.any { it.containsMatchIn(c.type) }) classes += c.type
            c.methods.forEach { m ->
                var pend: String? = null
                m.implementation?.instructions?.forEach { i ->
                    val ri = i as? org.jf.dexlib2.iface.instruction.ReferenceInstruction
                    when {
                        i.opcode == Opcode.CONST_STRING -> pend = (ri?.reference as? StringReference)?.string
                        i.opcode == Opcode.INVOKE_STATIC || i.opcode == Opcode.INVOKE_STATIC_RANGE -> {
                            val r = ri?.reference as? MethodReference
                            if (r != null && r.definingClass == "Ljava/lang/System;" && r.name == "loadLibrary") {
                                val s = pend
                                if (s != null && s in loaderNames) libs += s
                            }
                            pend = null
                        }
                    }
                }
            }
        }
        return classes to libs.distinct()
    }

    class Cfg(val classes: List<Regex>, val methods: List<Regex>, val force: String?, val loaders: Set<String>, val replace: String?)

    fun patch(inFile: File, outFile: File, cfg: Cfg) {
        val file = open(inFile)
        val mod = object : RewriterModule() {
            override fun getMethodRewriter(rw: Rewriters): MethodRewriter = object : MethodRewriter(rw) {
                override fun rewrite(m: Method): Method {
                    val impl0 = m.implementation
                    val matched = impl0 != null && cfg.classes.any { it.containsMatchIn(m.definingClass) } &&
                        cfg.methods.any { it.containsMatchIn(m.name) }
                    if (matched) {
                        return object : Method by m {
                            override fun getImplementation(): MethodImplementation = stub(m, cfg.force)
                        }
                    }
                    if (cfg.replace == null || cfg.loaders.isEmpty()) return m
                    val impl = impl0 ?: return m
                    var has = false
                    impl.instructions.forEach { i ->
                        if (i.opcode == Opcode.CONST_STRING) {
                            val ri = i as? org.jf.dexlib2.iface.instruction.ReferenceInstruction
                            val s = (ri?.reference as? StringReference)?.string
                            if (s != null && s in cfg.loaders) has = true
                        }
                    }
                    if (!has) return m
                    val ins = impl.instructions.map { i ->
                        val ri = i as? org.jf.dexlib2.iface.instruction.ReferenceInstruction
                        if (i.opcode != Opcode.CONST_STRING || ri == null) return@map i
                        val s = (ri.reference as? StringReference)?.string ?: return@map i
                        val reg = i as? OneRegisterInstruction ?: return@map i
                        if (s in cfg.loaders) ImmutableInstruction21c(Opcode.CONST_STRING, reg.registerA, ImmutableStringReference(cfg.replace))
                        else i
                    }
                    return object : Method by m {
                        override fun getImplementation(): MethodImplementation =
                            ImmutableMethodImplementation(impl.registerCount, ins, impl.tryBlocks, impl.debugItems)
                    }
                }
            }
        }
        val rw = DexRewriter(mod)
        val pool = DexPool(Opcodes.getDefault())
        for (c in file.classes) pool.internClass(rw.classDefRewriter.rewrite(c))
        val store = FileDataStore(outFile)
        try { pool.writeTo(store) } finally { store.close() }
    }

    private fun stub(m: Method, force: String?): MethodImplementation {
        val rt = m.returnType
        val mode = force ?: when {
            rt == "V" -> "void"
            rt in setOf("B", "S", "C", "I", "J", "F", "D", "Z") -> "zero"
            else -> "null"
        }
        val ins = mutableListOf<Instruction>()
        when (mode) {
            "void" -> ins += ImmutableInstruction10x(Opcode.RETURN_VOID)
            "null" -> { ins += ImmutableInstruction11n(Opcode.CONST_4, 0, 0); ins += ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0) }
            else -> { ins += ImmutableInstruction11n(Opcode.CONST_4, 0, 0); ins += ImmutableInstruction11x(Opcode.RETURN, 0) }
        }
        return ImmutableMethodImplementation(1, ins, null, null)
    }
}

object Scanner {
    fun scan(a: App, apk: File): Report {
        val r = rule(a)
        val found = mutableListOf<Finding>()
        ZipFile(apk).use { z ->
            for (e in z.entries()) {
                val n = e.name
                if (n.startsWith("lib/") && n.endsWith(".so")) {
                    val base = n.substringAfterLast('/').removeSuffix(".so").removePrefix("lib")
                    if (r.libs.any { it.containsMatchIn(base) } || r.loaders.any { base.equals(it, true) })
                        found += Finding("lib:$n", Kind.LIB, n, "native anti-cheat", if (base.contains("cheat", true)) 85 else 55)
                } else if (n.startsWith("assets/") && r.assets.any { it.containsMatchIn(n) })
                    found += Finding("asset:$n", Kind.ASSET, n, "integrity data", 40)
            }
            z.getEntry("AndroidManifest.xml")?.let { e ->
                Axml.components(z.getInputStream(e).use { it.readBytes() }).forEach { (tag, cls) ->
                    if (r.man.any { it.containsMatchIn(cls) }) found += Finding("man:$cls", Kind.MANIFEST, cls, "<$tag>", 65)
                }
            }
            for (e in z.entries()) {
                if (!e.name.matches(Regex("classes\\d*\\.dex"))) continue
                val tmp = File.createTempFile("geyes", ".dex")
                try {
                    z.getInputStream(e).use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                    val (cls, libs) = Dex.inspect(tmp, r.dex, r.loaders)
                    cls.forEach { d -> found += Finding("dex:$d", Kind.DEX, d, "anti-cheat class", 60) }
                    libs.forEach { l -> found += Finding("load:$l", Kind.LOADER, l, "loadLibrary(\"$l\")", 70) }
                } finally { tmp.delete() }
            }
        }
        return Report(a, found.distinctBy { it.id }.toMutableList())
    }
}

object Der {
    private fun len(o: ByteArrayOutputStream, n: Int) {
        if (n < 0x80) { o.write(n); return }
        val r = BigInteger.valueOf(n.toLong()).toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        o.write(0x80 or r.size); o.write(r)
    }
    private fun wrap(t: Int, b: ByteArray) = ByteArrayOutputStream().also { o -> o.write(t); len(o, b.size); o.write(b) }.toByteArray()
    fun seq(vararg p: ByteArray) = wrap(0x30, p.fold(ByteArray(0)) { a, b -> a + b })
    fun set(vararg p: ByteArray) = wrap(0x31, p.fold(ByteArray(0)) { a, b -> a + b })
    fun int(v: BigInteger) = wrap(0x02, v.toByteArray())
    fun octet(v: ByteArray) = wrap(0x04, v)
    fun bits(v: ByteArray) = wrap(0x03, byteArrayOf(0) + v)
    fun utf8(v: String) = wrap(0x0C, v.toByteArray())
    fun time(v: String) = wrap(0x18, v.toByteArray())
    fun nul() = byteArrayOf(0x05, 0x00)
    fun exp(n: Int, v: ByteArray) = wrap(0xA0 + n, v)
    fun oid(s: String): ByteArray {
        val p = s.split(".").map { it.toInt() }
        val b = ByteArrayOutputStream()
        b.write(p[0] * 40 + p[1])
        for (x in p.drop(2)) {
            val st = ArrayDeque<Int>()
            var v = x
            st.addFirst(v and 0x7F); v = v shr 7
            while (v > 0) { st.addFirst((v and 0x7F) or 0x80); v = v shr 7 }
            st.forEach { b.write(it) }
        }
        return wrap(0x06, b.toByteArray())
    }
}

class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")

    fun id(): Triple<RSAPrivateKey, ByteArray, ByteArray> {
        val f = KeyFactory.getInstance("RSA")
        if (kf.exists() && cf.exists()) {
            val p = f.generatePrivate(PKCS8EncodedKeySpec(kf.readBytes())) as RSAPrivateKey
            val c = p as RSAPrivateCrtKey
            return Triple(p, cf.readBytes(), f.generatePublic(RSAPublicKeySpec(c.modulus, c.publicExponent)).encoded)
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val priv = kp.private as RSAPrivateKey
        val spki = kp.public.encoded
        val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val name = Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8("GoldenEyes"))))
        val alg = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.nul())
        val tbs = Der.seq(
            Der.exp(0, Der.int(BigInteger.ONE)), Der.int(BigInteger.valueOf(System.currentTimeMillis())),
            alg, name,
            Der.seq(Der.time(fmt.format(Date())), Der.time(fmt.format(Date(System.currentTimeMillis() + 315360000000L)))),
            name, spki
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(priv); update(tbs) }.sign()
        val cert = Der.seq(tbs, alg, Der.bits(sig))
        kf.writeBytes(kp.private.encoded); cf.writeBytes(cert)
        return Triple(priv, cert, spki)
    }
}

object SignV2 {
    private const val ID = 0x7109871a
    private const val MAGIC = "APK Sig Block 42"
    private const val CH = 1024 * 1024
    private const val ALG = 0x0103

    private class B : ByteArrayOutputStream() {
        fun l32(v: Int) = write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun l64(v: Long) = write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
    }

    private fun chunk(buf: ByteArray, off: Int, len: Int): ByteArray {
        val h = B()
        h.write(0xA5)
        h.l32(len)
        h.write(buf, off, len)
        return MessageDigest.getInstance("SHA-256").digest(h.toByteArray())
    }

    fun sign(apk: File, key: RSAPrivateKey, cert: ByteArray, spki: ByteArray) {
        val raf = RandomAccessFile(apk, "rw")
        val len = raf.length().toInt()
        val tail = ByteArray(minOf(len, 66000))
        raf.seek((len - tail.size).toLong()); raf.readFully(tail)
        var eo = -1
        for (i in tail.size - 22 downTo 0)
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() && tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()) { eo = len - tail.size + i; break }
        require(eo >= 0) { "EOCD not found" }
        val eocd = ByteArray(len - eo)
        raf.seek(eo.toLong()); raf.readFully(eocd)
        val cdSize = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
        val cdOff = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN).getInt(16)

        val md = MessageDigest.getInstance("SHA-256")

        fun range(off: Int, size: Int) {
            val n = (size + CH - 1) / CH
            val top = B()
            top.write(0x5A)
            top.l32(n)
            val buf = ByteArray(CH)
            var done = 0
            raf.seek(off.toLong())
            while (done < size) {
                val k = minOf(CH, size - done)
                raf.readFully(buf, 0, k)
                top.write(chunk(buf, 0, k))
                done += k
            }
            md.update(top.toByteArray())
        }
        range(0, cdOff)
        range(cdOff, cdSize)

        val patched = eocd.copyOf()
        ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff)
        val n3 = (patched.size + CH - 1) / CH
        val t3 = B()
        t3.write(0x5A)
        t3.l32(n3)
        var o3 = 0
        while (o3 < patched.size) {
            val k = minOf(CH, patched.size - o3)
            t3.write(chunk(patched, o3, k))
            o3 += k
        }
        md.update(t3.toByteArray())

        val signed = Der.seq(
            Der.seq(Der.seq(Der.int(BigInteger.valueOf(ALG.toLong())), Der.octet(md.digest()))),
            Der.seq(Der.octet(cert)), Der.seq()
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(signed) }.sign()
        val signer = Der.seq(signed,
            Der.seq(Der.seq(Der.int(BigInteger.valueOf(ALG.toLong())), Der.octet(sig))),
            Der.octet(spki)
        )
        val value = B().also { it.l32(signer.size); it.write(signer) }.toByteArray()
        val inner = B()
        inner.l64(value.size.toLong() + 4); inner.l32(ID); inner.write(value)
        val body = inner.toByteArray()
        val block = B().also { b ->
            b.l64(body.size + 24L); b.write(body); b.l64(body.size + 24L); b.write(MAGIC.toByteArray())
        }.toByteArray()

        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong()); raf.readFully(cd)
        raf.seek(cdOff.toLong()); raf.write(block); raf.write(cd)
        val ne = eocd.copyOf()
        ByteBuffer.wrap(ne).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff + block.size)
        raf.write(ne); raf.setLength(raf.filePointer); raf.close()
    }
}

class ApkBuilder(private val src: File, private val out: File) {
    val dropped = mutableSetOf<String>()
    val replaced = linkedMapOf<String, ByteArray>()
    val replacedFiles = linkedMapOf<String, File>()
    val added = linkedMapOf<String, ByteArray>()

    private data class E(val name: String, val method: Int, val crc: Int, val cs: Int, val us: Int, val off: Long, val extra: ByteArray)

    fun build() {
        val entries = read()
        val raf = RandomAccessFile(out, "rw").also { it.setLength(0) }
        val s = RandomAccessFile(src, "r")
        val central = mutableListOf<ByteArray>()
        for (e in entries) {
            if (e.name in dropped) continue
            val file = replacedFiles[e.name]
            if (file != null) {
                writeStream(raf, central, e.name, file)
                continue
            }
            s.seek(e.off)
            val raw = ByteArray(e.cs).also { s.readFully(it) }
            write(raf, central, e.name, e.method, e.crc, e.cs, e.us, raw, e.extra)
        }
        for ((n, d) in added) {
            if (n in dropped) continue
            val store = n.endsWith(".so") || n == "resources.arsc"
            val raw = if (store) d else deflate(d)
            write(raf, central, n, if (store) 0 else 8, crc(d), raw.size, d.size, raw, ByteArray(0))
        }
        val cdOff = raf.filePointer.toInt()
        central.forEach { raf.write(it) }
        val cdSize = raf.filePointer.toInt() - cdOff
        val eo = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eo.putInt(0x06054b50); eo.putShort(0); eo.putShort(0)
        eo.putShort(central.size.toShort()); eo.putShort(central.size.toShort())
        eo.putInt(cdSize); eo.putInt(cdOff); eo.putShort(0)
        raf.write(eo.array()); raf.close(); s.close()
    }

    private fun writeStream(raf: RandomAccessFile, central: MutableList<ByteArray>, name: String, data: File) {
        val nb = name.toByteArray()
        val off = raf.filePointer.toInt()
        var extra = ByteArray(0)
        var pad = 4 - ((off + 30 + nb.size) % 4)
        if (pad == 4) pad = 0
        if (pad in 1..3) pad += 4
        if (pad > 0) {
            val p = ByteArray(pad)
            p[0] = 0xD9.toByte(); p[1] = 0x35
            p[2] = ((pad - 4) and 0xFF).toByte(); p[3] = (((pad - 4) shr 8) and 0xFF).toByte()
            extra = p
        }
        val size = data.length().toInt()
        val c = CRC32()
        data.inputStream().use { i ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = i.read(buf); if (n <= 0) break; c.update(buf, 0, n) }
        }
        val sum = c.value.toInt()

        val l = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        l.putInt(0x04034b50); l.putShort(20); l.putShort(0); l.putShort(0)
        l.putShort(0); l.putShort(0x21); l.putInt(sum); l.putInt(size); l.putInt(size)
        l.putShort(nb.size.toShort()); l.putShort(extra.size.toShort())
        raf.write(l.array()); raf.write(nb); raf.write(extra)
        data.inputStream().use { i ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = i.read(buf); if (n <= 0) break; raf.write(buf, 0, n) }
        }

        val c2 = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
        c2.putInt(0x02014b50); c2.putShort(20); c2.putShort(20); c2.putShort(0); c2.putShort(0)
        c2.putShort(0); c2.putShort(0x21); c2.putInt(sum); c2.putInt(size); c2.putInt(size)
        c2.putShort(nb.size.toShort()); c2.putShort(extra.size.toShort())
        c2.putShort(0); c2.putShort(0); c2.putShort(0); c2.putInt(0); c2.putInt(off)
        central += c2.array() + nb + extra
    }

    private fun write(raf: RandomAccessFile, central: MutableList<ByteArray>, name: String, method: Int, crc: Int, cs: Int, us: Int, payload: ByteArray, orig: ByteArray) {
        val nb = name.toByteArray()
        val off = raf.filePointer.toInt()
        val align = if (method == 0 && name.endsWith(".so")) 4096 else if (method == 0) 4 else 1
        var extra = orig
        if (align > 1) {
            var pad = align - ((off + 30 + nb.size + extra.size) % align)
            if (pad == align) pad = 0
            if (pad in 1..3) pad += align
            if (pad > 0) {
                val p = ByteArray(pad)
                p[0] = 0xD9.toByte(); p[1] = 0x35
                p[2] = ((pad - 4) and 0xFF).toByte(); p[3] = (((pad - 4) shr 8) and 0xFF).toByte()
                extra += p
            }
        }
        val l = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        l.putInt(0x04034b50); l.putShort(20); l.putShort(0); l.putShort(method.toShort())
        l.putShort(0); l.putShort(0x21); l.putInt(crc); l.putInt(cs); l.putInt(us)
        l.putShort(nb.size.toShort()); l.putShort(extra.size.toShort())
        raf.write(l.array()); raf.write(nb); raf.write(extra); raf.write(payload)
        val c = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
        c.putInt(0x02014b50); c.putShort(20); c.putShort(20); c.putShort(0); c.putShort(method.toShort())
        c.putShort(0); c.putShort(0x21); c.putInt(crc); c.putInt(cs); c.putInt(us)
        c.putShort(nb.size.toShort()); c.putShort(extra.size.toShort())
        c.putShort(0); c.putShort(0); c.putShort(0); c.putInt(0); c.putInt(off)
        central += c.array() + nb + extra
    }

    private fun deflate(d: ByteArray): ByteArray {
        val x = Deflater(9, true); x.setInput(d); x.finish()
        val o = ByteArrayOutputStream(); val b = ByteArray(65536)
        while (!x.finished()) { val n = x.deflate(b); if (n > 0) o.write(b, 0, n) }
        x.end(); return o.toByteArray()
    }

    private fun crc(d: ByteArray): Int { val c = CRC32(); c.update(d); return c.value.toInt() }

    private fun read(): List<E> {
        val raf = RandomAccessFile(src, "r")
        val list = mutableListOf<E>()
        var p = 0L
        val len = raf.length()
        val b = ByteArray(30)
        while (p + 30 <= len) {
            raf.seek(p); raf.readFully(b)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            if (bb.getInt(0) != 0x04034b50) break
            val fl = bb.getShort(6).toInt(); val m = bb.getShort(8).toInt()
            val crc = bb.getInt(14); val cs = bb.getInt(18); val us = bb.getInt(22)
            val nl = bb.getShort(26).toInt(); val el = bb.getShort(28).toInt()
            val nb = ByteArray(nl).also { raf.readFully(it) }
            val ex = ByteArray(el).also { raf.readFully(it) }
            val off = p + 30 + nl + el
            val name = String(nb)
            val sig = name.startsWith("META-INF/") && (name.endsWith(".RSA") || name.endsWith(".SF") || name.endsWith(".DSA") || name.endsWith(".EC"))
            if (!sig) list += E(name, m, crc, cs, us, off, ex)
            p = off + cs + (if (fl and 8 != 0) 16 else 0)
        }
        raf.close()
        return list
    }
}

fun saveDownloads(ctx: Context, file: File, name: String): String? = runCatching {
    val values = android.content.ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
    resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
    values.clear()
    values.put(MediaStore.Downloads.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    uri.toString()
}.getOrNull()

fun pipeline(ctx: Context, r: Report, o: Options) = flow {
    val work = File(ctx.cacheDir, "ge_${System.currentTimeMillis()}").apply { mkdirs() }
    try {
        emit(Progress(Stage.PREPARE, 0.02f))
        val src = File(work, "base.apk")
        val read = withContext(Dispatchers.IO) {
            runCatching {
                if (o.source != null) o.source.copyTo(src, true)
                else File(r.app.apkPath).copyTo(src, true)
            }.isSuccess
        }
        require(read && src.length() > 0) { "could not read the apk — go back and tap pick apk" }

        emit(Progress(Stage.BACKUP, 0.08f))
        src.copyTo(File(File(ctx.filesDir, "backups").apply { mkdirs() }, "${r.app.packageName}.apk"), true)

        val b = ApkBuilder(src, File(work, "out.apk"))
        val on = r.findings.filter { it.enabled }

        emit(Progress(Stage.LIBS, 0.15f))
        on.filter { it.kind == Kind.LIB }.forEach { b.dropped += it.entry }
        emit(Progress(Stage.ASSETS, 0.22f))
        on.filter { it.kind == Kind.ASSET }.forEach { b.dropped += it.entry }

        emit(Progress(Stage.MANIFEST, 0.28f))
        val man = on.filter { it.kind == Kind.MANIFEST }.map { it.entry }.toSet()
        if (man.isNotEmpty()) b.replaced["AndroidManifest.xml"] =
            Axml.remove(ZipFile(src).use { z -> z.getInputStream(z.getEntry("AndroidManifest.xml")).use { it.readBytes() } }) { it in man }

        emit(Progress(Stage.DEX, 0.34f))
        val names = ZipFile(src).use { z -> z.entries().toList().map { it.name } }
        val loaders = on.filter { it.kind == Kind.LOADER }.map { it.entry }.toSet()
        val classes = on.filter { it.kind == Kind.DEX }.map { it.entry }
        val dexes = names.filter { it.matches(Regex("classes\\d*\\.dex")) }

        dexes.forEachIndexed { i, name ->
            val din = File(work, "in_$i.dex")
            val dout = File(work, "out_$i.dex")
            withContext(Dispatchers.IO) {
                ZipFile(src).use { z ->
                    z.getInputStream(z.getEntry(name)).use { inp ->
                        din.outputStream().use { inp.copyTo(it, 1 shl 16) }
                    }
                }
            }
            Dex.patch(din, dout, Dex.Cfg(
                if (classes.isEmpty()) listOf(Regex(".*")) else classes.map { Regex(Regex.escape(it)) },
                rule(r.app).bans, if (o.forceAuth) "false" else null, loaders,
                if (o.menuSo != null) "ge_payload" else null
            ))
            b.replacedFiles[name] = dout
            din.delete()
            emit(Progress(Stage.DEX, 0.34f + 0.14f * (i + 1) / dexes.size))
        }

        if (o.menuSo != null) {
            emit(Progress(Stage.INJECT, 0.52f))
            b.added["lib/arm64-v8a/libge_payload.so"] = o.menuSo.readBytes()
        }

        emit(Progress(Stage.BUILD, 0.64f))
        b.build()

        emit(Progress(Stage.SIGN, 0.78f))
        val out = File(work, "out.apk")
        val (k, c, s) = Signer(ctx).id()
        SignV2.sign(out, k, c, s)

        val final = File(File(ctx.filesDir, "patched").apply { mkdirs() }, "${r.app.packageName}.apk")
        out.copyTo(final, true)

        emit(Progress(Stage.SAVE, 0.88f))
        val saved = withContext(Dispatchers.IO) {
            saveDownloads(ctx, final, "${r.app.label.replace(" ", "")}-goldeneyes.apk")
        }
        emit(Progress(Stage.SAVE, 0.90f, if (saved != null) "saved to Downloads" else "could not reach Downloads"))

        emit(Progress(Stage.INSTALL, 0.94f))
        withContext(Dispatchers.IO) {
            runCatching {
                ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${r.app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            delay(3000)
            runCatching {
                val uri = FileProvider.getUriForFile(ctx, "ai.venice.goldeneyes.files", final)
                ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
        emit(Progress(Stage.DONE, 1f, if (saved != null) "apk is in Downloads" else "apk saved internally"))
    } catch (t: Throwable) {
        Log.d("run", t.message ?: "failed")
        throw t
    } finally { work.deleteRecursively() }
}.flowOn(Dispatchers.IO)

private sealed interface S {
    data object Home : S
    data object Apps : S
    data class Rev(val r: Report, val src: File?) : S
    data class Go(val r: Report, val o: Options) : S
    data object Logs : S
}

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val crash = File(getExternalFilesDir(null), "crash.txt")
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            runCatching { crash.writeText(android.util.Log.getStackTraceString(e)) }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        if (crash.exists()) { show(crash.readText()); return }
        try {
            setContent {
                MaterialTheme(colorScheme = darkColorScheme(
                    primary = Gold, onPrimary = Grey900, background = Grey900, onBackground = Ink,
                    surface = Grey850, onSurface = Ink, surfaceVariant = Grey800, outline = Grey700
                )) {
                    var s by remember { mutableStateOf<S>(S.Home) }
                    Surface(Modifier.fillMaxSize(), color = Grey900) {
                        Box(Modifier.fillMaxSize().padding(20.dp), Alignment.TopCenter) {
                            Column(Modifier.widthIn(max = 900.dp).fillMaxHeight()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("GOLDENEYES", color = Gold, fontWeight = FontWeight.Black, fontSize = 20.sp, letterSpacing = 4.sp)
                                    Spacer(Modifier.weight(1f))
                                    if (s != S.Home) TextButton({ s = S.Home }) { Text("home", color = Gold, fontSize = 12.sp) }
                                }
                                HorizontalDivider(color = Grey700)
                                Spacer(Modifier.height(14.dp))
                                when (val x = s) {
                                    S.Home -> Home({ s = S.Apps }, { s = S.Logs })
                                    S.Apps -> Apps { s = S.Rev(it, null) }
                                    is S.Rev -> Rev(x.r) { s = S.Go(x.r, it) }
                                    is S.Go -> Go(x.r, x.o) { s = S.Home }
                                    S.Logs -> Logs { s = S.Home }
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            show(android.util.Log.getStackTraceString(t))
        }
    }

    private fun show(s: String) {
        val box = android.widget.LinearLayout(this)
        box.orientation = android.widget.LinearLayout.VERTICAL
        box.setBackgroundColor(0xFF141414.toInt())
        val scroll = android.widget.ScrollView(this)
        scroll.addView(android.widget.TextView(this).apply {
            text = s
            setTextColor(0xFFFF8888.toInt())
            textSize = 9f
            setPadding(32, 32, 32, 32)
        })
        box.addView(scroll, android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
        box.addView(android.widget.Button(this).apply {
            text = "copy"
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", s))
            }
        })
        box.addView(android.widget.Button(this).apply {
            text = "clear and retry"
            setOnClickListener {
                File(getExternalFilesDir(null), "crash.txt").delete()
                recreate()
            }
        })
        setContentView(box)
    }
}

@Composable
private fun Panel(c: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Grey850, RoundedCornerShape(12.dp)).padding(16.dp), content = c)
}

@Composable
private fun GoldBtn(t: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, shape = RoundedCornerShape(9.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Grey900, disabledContainerColor = Grey700)
    ) { Text(t, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
}

@Composable
private fun Line(a: String, b: String, right: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(a, color = Ink, fontSize = 14.sp)
            Text(b, color = Muted, fontSize = 11.sp)
        }
        right()
    }
}

@Composable
private fun Home(apps: () -> Unit, logs: () -> Unit) {
    Panel {
        Text("GoldenEyes Anti Cheat Remover", color = Gold, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text("strips anti-cheat, injects your menu, saves the apk to Downloads", color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(14.dp))
        GoldBtn("select app") { apps() }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(logs) { Text("log", color = Gold, fontSize = 12.sp) }
    }
}

@Composable
private fun Apps(go: (Report) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<App>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val f = File(ctx.cacheDir, "picked.apk")
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                }
                val info = withContext(Dispatchers.IO) { ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0) }
                    ?: run { note = "not an apk"; return@launch }
                info.applicationInfo?.sourceDir = f.absolutePath
                val a = App(
                    info.packageName,
                    runCatching { ctx.packageManager.getApplicationLabel(info.applicationInfo).toString() }.getOrDefault(info.packageName),
                    f.absolutePath
                )
                go(withContext(Dispatchers.IO) { Scanner.scan(a, f) })
            } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) {
        list = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledApplications(0)
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
                .mapNotNull { i -> i.sourceDir?.let { App(i.packageName, runCatching { pm.getApplicationLabel(i).toString() }.getOrDefault(i.packageName), it) } }
                .sortedBy { it.label.lowercase() }
        }
    }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(filter, { filter = it }, label = { Text("find a game") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            OutlinedButton({ picker.launch(arrayOf("*/*")) }) { Text("pick apk", color = Gold, fontSize = 12.sp) }
        }
        if (note.isNotBlank()) Text(note, color = Muted, fontSize = 11.sp)
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(list.filter { filter.isBlank() || it.label.contains(filter, true) || it.packageName.contains(filter, true) }) { a ->
                Line(a.label, a.packageName, {
                    TextButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val tmp = File(ctx.cacheDir, "scan.apk")
                                    val ok = withContext(Dispatchers.IO) {
                                        runCatching {
                                            File(a.apkPath).inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                                        }.isSuccess
                                    }
                                    if (!ok) { note = "tap pick apk instead"; return@launch }
                                    go(withContext(Dispatchers.IO) { Scanner.scan(a, tmp) })
                                } finally { busy = false }
                            }
                        },
                        enabled = !busy
                    ) { Text("scan", color = Gold) }
                })
                HorizontalDivider(color = Grey800)
            }
        }
    }
}

@Composable
private fun Rev(r: Report, next: (Options) -> Unit) {
    val ctx = LocalContext.current
    var force by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf<File?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val f = File(ctx.cacheDir, "menu.so")
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
        menu = f
    }
    Panel {
        Text(r.app.label, color = Gold, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text("${r.findings.size} things found", color = Muted, fontSize = 11.sp)
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(r.findings) { f ->
                Line(f.entry.substringAfterLast('/'), f.kind.name.lowercase(), {
                    Switch(f.enabled, { on -> f.enabled = on },
                        colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Grey900))
                })
                HorizontalDivider(color = Grey800)
            }
        }
        Spacer(Modifier.height(8.dp))
        Line("force auth", "get past bans", {
            Switch(force, { force = it }, colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Grey900))
        })
        Spacer(Modifier.height(8.dp))
        Row {
            OutlinedButton({ picker.launch(arrayOf("*/*")) }) {
                Text(if (menu == null) "menu .so (optional)" else "menu added", color = Gold, fontSize = 12.sp)
            }
            Spacer(Modifier.width(8.dp))
            GoldBtn("patch") {
                next(Options(force, menu, r.app.apkPath.takeIf { it.contains("cache") }?.let { File(it) }))
            }
        }
    }
}

@Composable
private fun Go(r: Report, o: Options, done: () -> Unit) {
    val ctx = LocalContext.current
    var p by remember { mutableStateOf(Progress(Stage.PREPARE, 0f)) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try { pipeline(ctx, r, o).collect { p = it } } catch (t: Throwable) { err = t.message }
    }
    Panel {
        Text(p.stage.label, color = Gold, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth(), color = Gold, trackColor = Grey700)
        if (p.note.isNotBlank()) Text(p.note, color = Muted, fontSize = 11.sp)
        err?.let { Text("failed: $it", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        if (p.stage == Stage.DONE || err != null) {
            Spacer(Modifier.height(8.dp))
            Row {
                OutlinedButton({
                    runCatching {
                        ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Text("open Downloads", color = Gold, fontSize = 12.sp) }
                Spacer(Modifier.width(8.dp))
                GoldBtn("home") { done() }
            }
        }
    }
}

@Composable
private fun Logs(back: () -> Unit) {
    val lines by Log.lines.collectAsStateWithLifecycle()
    Panel {
        Text("Log", color = Gold, fontWeight = FontWeight.Bold)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            lines.takeLast(300).forEach { Text(it, color = Muted, fontSize = 10.sp) }
        }
        Spacer(Modifier.height(8.dp))
        Row {
            OutlinedButton({ Log.clear() }) { Text("clear", color = Gold, fontSize = 12.sp) }
            Spacer(Modifier.width(8.dp))
            GoldBtn("back") { back() }
        }
    }
}
