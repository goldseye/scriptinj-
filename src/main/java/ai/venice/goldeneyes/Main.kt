package ai.venice.goldeneyes

import android.content.ClipData
import android.content.ClipboardManager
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
import org.jf.dexlib2.writer.io.FileDataStore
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
import java.security.spec.X509EncodedKeySpec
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

val GILLA = Rule(
    emptyList(), listOf(Regex("(?i)gilla")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)^ac"), Regex("(?i)guard"), Regex("(?i)integrity")),
    listOf(Regex("(?i)^L.*(AntiCheat|CheatGuard|Integrity|Attestation|License|Ban).*;$")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)integrity"), Regex("(?i)attestation")),
    listOf(Regex("(?i)anticheat"), Regex("(?i)integrity"), Regex("(?i)attest"), Regex("(?i)checksum")),
    setOf("ac", "anticheat", "guard"),
    listOf(Regex("(?i)(isBanned|getBanned|isValid|checkBan|banned)"))
)

val YEEPS = Rule(
    listOf("com.trassgames.yeeps", "com.TrassGames.Yeeps"),
    listOf(Regex("(?i)^yeeps")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)^ac"), Regex("(?i)guard"), Regex("(?i)integrity"), Regex("(?i)hermes")),
    listOf(Regex("(?i)^L.*(AntiCheat|CheatDetect|Integrity|Attestation|BanManager|BanState).*;$")),
    listOf(Regex("(?i)anti.?cheat"), Regex("(?i)integrity"), Regex("(?i)attestation")),
    listOf(Regex("(?i)anticheat"), Regex("(?i)integrity"), Regex("(?i)attest"), Regex("(?i)checksum")),
    setOf("ac", "anticheat", "guard", "yeepsac"),
    listOf(Regex("(?i)(isBanned|getBanned|isAccountBanned|checkBan|banned)"))
)

fun rule(app: App): Rule =
    listOf(YEEPS, GILLA).firstOrNull {
        app.packageName in it.pkgs || it.labels.any { l -> l.containsMatchIn(app.label) }
    } ?: GENERIC

// ---------------- installed apps ----------------
fun installedApps(ctx: Context): List<App> {
    val pm = ctx.packageManager
    val out = mutableListOf<App>()
    pm.getInstalledApplications(PackageManager.GET_META_DATA).forEach { info ->
        if (info.packageName == ctx.packageName) return@forEach
        val dir = info.sourceDir ?: return@forEach
        if (!File(dir).exists()) return@forEach
        val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
        out += App(info.packageName, label, dir)
    }
    return out.sortedBy { it.label.lowercase() }
}

// ---------------- byte search ----------------
fun findBytes(h: ByteArray, n: ByteArray): Int {
    if (n.isEmpty() || h.size < n.size) return -1
    outer@ for (i in 0..h.size - n.size) {
        for (j in n.indices) if (h[i + j] != n[j]) continue@outer
        return i
    }
    return -1
}

fun streamContains(input: InputStream, needle: ByteArray): Boolean {
    val buf = ByteArray(1 shl 16)
    var carry = ByteArray(0)
    while (true) {
        val n = input.read(buf)
        if (n <= 0) return false
        val hay = carry + buf.copyOf(n)
        if (findBytes(hay, needle) >= 0) return true
        carry = if (hay.size >= needle.size) hay.copyOfRange(hay.size - needle.size + 1, hay.size) else hay
    }
}

// ---------------- axml ----------------
object Axml {
    private fun u16(b: ByteArray, o: Int) = ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
    private fun u32(b: ByteArray, o: Int) = ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int

    class Node(val type: Int, val off: Int) {
        var attrEnd = 0
        var end = 0
        val kids = mutableListOf<Node>()
    }

    private fun find(b: ByteArray, type: Int, from: Int): Int {
        var o = from
        while (o + 8 <= b.size) {
            val t = u16(b, o)
            val size = u32(b, o + 4)
            if (t == type) return o
            if (size <= 0) return -1
            o += size
        }
        return -1
    }

    private fun strings(b: ByteArray): Pair<Int, List<String>> {
        val po = find(b, 0x0001, 8)
        require(po > 0) { "no string pool" }
        val count = u32(b, po + 8)
        val flags = u32(b, po + 16)
        var o = po + u32(b, po + 20)
        val utf8 = flags and 0x100 != 0
        val out = mutableListOf<String>()
        repeat(count) {
            if (utf8) {
                var len = b[o].toInt() and 0xFF; o += 1
                if (len and 0x80 != 0) { len = ((len and 0x7F) shl 8) or (b[o].toInt() and 0xFF); o += 1 }
                o += 1
                out += String(b, o, len, Charsets.UTF_8); o += len
            } else {
                var len = u16(b, o); o += 2
                if (len and 0x8000 != 0) { len = ((len and 0x7FFF) shl 16) or u16(b, o); o += 2 }
                out += String(b, o, len * 2, Charsets.UTF_16LE); o += len * 2
            }
        }
        return po to out
    }

    private fun parse(b: ByteArray): Pair<List<Node>, Int> {
        val pool = strings(b).first
        var o = pool + u32(b, pool + 4)
        if (o + 8 <= b.size && u16(b, o) == 0x0180) o += u32(b, o + 4)
        val roots = mutableListOf<Node>()
        val stack = ArrayDeque<Node>()
        while (o + 8 <= b.size) {
            val t = u16(b, o)
            val size = u32(b, o + 4)
            if (size <= 0) break
            if (t == 0x0102) {
                val n = Node(t, o)
                var a = o + 36
                repeat(u16(b, o + 30)) { a += 20 }
                n.attrEnd = a
                if (stack.isEmpty()) roots += n else stack.last().kids += n
                stack.addLast(n)
            } else if (t == 0x0103) {
                stack.removeLastOrNull()?.end = o + size
                if (stack.isEmpty()) { o += size; break }
            }
            o += size
        }
        return roots to o
    }

    private fun attrName(xml: ByteArray, p: List<String>, n: Node, index: Int): String? =
        p.getOrNull(u32(xml, n.off + 36 + index * 20 + 4))

    private fun attrValue(xml: ByteArray, p: List<String>, n: Node, index: Int): String? =
        p.getOrNull(u32(xml, n.off + 36 + index * 20 + 8))

    fun components(xml: ByteArray): List<Pair<String, String>> {
        val (roots, _) = parse(xml)
        val p = strings(xml).second
        val out = mutableListOf<Pair<String, String>>()
        fun walk(n: Node) {
            val tag = p.getOrNull(u32(xml, n.off + 20)) ?: ""
            repeat(u16(xml, n.off + 30)) { i ->
                if (attrName(xml, p, n, i) == "name") attrValue(xml, p, n, i)?.let { out += tag to it }
            }
            n.kids.forEach(::walk)
        }
        roots.forEach(::walk)
        return out
    }

    fun remove(xml: ByteArray, hit: (String) -> Boolean): ByteArray {
        val (roots, tail) = parse(xml)
        val p = strings(xml).second
        fun keep(n: Node): Boolean {
            repeat(u16(xml, n.off + 30)) { i ->
                if (attrName(xml, p, n, i) == "name") {
                    val v = attrValue(xml, p, n, i)
                    if (v != null && hit(v)) return false
                }
            }
            n.kids.removeAll { !keep(it) }
            return true
        }
        fun emit(n: Node): ByteArray {
            val open = xml.copyOfRange(n.off, n.attrEnd)
            val kids = n.kids.map { emit(it) }
            val close = xml.copyOfRange(n.end - 24, n.end)
            ByteBuffer.wrap(open).order(ByteOrder.LITTLE_ENDIAN).putInt(4, open.size + kids.sumOf { it.size } + close.size)
            return open + kids.fold(ByteArray(0)) { a, b -> a + b } + close
        }
        val head = roots.firstOrNull()?.off ?: return xml
        val o = ByteArrayOutputStream()
        o.write(xml, 0, head)
        roots.filter(::keep).forEach { o.write(emit(it)) }
        o.write(xml, tail, xml.size - tail)
        val res = o.toByteArray()
        ByteBuffer.wrap(res).order(ByteOrder.LITTLE_ENDIAN).putInt(4, res.size)
        return res
    }
}

// ---------------- dex ----------------
object Dex {
    private val api = Opcodes.forApi(34)

    private val trueish = Regex("(?i)(valid|integrity|attest|licen|genuine|trust|verif|pass|offic)")
    private val falseish = Regex("(?i)(ban|tamper|modif|debug|root|emul|hack|cheat|jailbr|detect|fail)")
    private val nullish = Regex("(?i)(reason|message|msg|state|status)")
    private val installerish = Regex("(?i)(installer|installsource|installingsource|installorigin)")

    val bypassMethods = listOf(
        Regex("(?i)(ban|valid|integrity|attest|licen|genuine|trust|verif|validat|tamper|modif|debug|root|emul|hack|cheat|jailbr|detect|reason|message|offic|installer)")
    )

    private fun load(f: File) = DexFileFactory.loadDexFile(f, api)

    private fun <T> temp(bytes: ByteArray, block: (DexFile) -> T): T {
        val f = File.createTempFile("geyes", ".dex")
        try { f.writeBytes(bytes); return block(load(f)) } finally { f.delete() }
    }

    fun inspect(bytes: ByteArray): Pair<List<String>, List<String>> = temp(bytes) { d ->
        val cls = d.classes.map { it.type }
        val ld = mutableListOf<String>()
        d.classes.forEach { c ->
            c.methods.forEach { m ->
                var pending: String? = null
                m.implementation?.instructions?.forEach { i ->
                    if (i.opcode == Opcode.CONST_STRING) {
                        pending = (i as? ReferenceInstruction)?.reference?.let { (it as? StringReference)?.string }
                    } else if (i.opcode == Opcode.INVOKE_STATIC || i.opcode == Opcode.INVOKE_STATIC_RANGE) {
                        val r = (i as? ReferenceInstruction)?.reference as? MethodReference
                        if (r != null && r.definingClass == "Ljava/lang/System;" && r.name == "loadLibrary") pending?.let { ld += it }
                        pending = null
                    }
                }
            }
        }
        cls to ld.distinct()
    }

    // classes that mention the error string
    fun hotClasses(bytes: ByteArray, needle: String): Set<String> = runCatching {
        temp(bytes) { d ->
            val out = mutableSetOf<String>()
            d.classes.forEach { c ->
                var found = false
                c.methods.forEach { m ->
                    if (!found) m.implementation?.instructions?.forEach { i ->
                        if (!found && i.opcode == Opcode.CONST_STRING) {
                            val s = (i as? ReferenceInstruction)?.reference as? StringReference
                            if (s != null && s.string.contains(needle)) found = true
                        }
                    }
                }
                if (found) out += c.type
            }
            out
        }
    }.getOrDefault(emptySet())

    class Cfg(
        val classPatterns: List<Regex>,
        val methodPatterns: List<Regex> = emptyList(),
        val strings: Map<String, String> = emptyMap(),
        val hot: Set<String> = emptySet()
    ) { var hits = 0 }

    private fun insSize(m: Method): Int {
        var n = if (AccessFlags.STATIC.isSet(m.accessFlags)) 0 else 1
        m.parameterTypes.forEach { n += if (it == "J" || it == "D") 2 else 1 }
        return n
    }

    private fun verdict(name: String, ret: String): String? {
        if (ret == "V") return null
        if (installerish.containsMatchIn(name) && ret == "Ljava/lang/String;") return "playstore"
        if (ret == "Z") {
            if (falseish.containsMatchIn(name)) return "false"
            if (trueish.containsMatchIn(name)) return "true"
            return null
        }
        if (ret == "Ljava/lang/String;") return "empty"
        if (nullish.containsMatchIn(name)) return "null"
        return null
    }

    private fun stub(m: Method, value: String): MethodImplementation {
        val t = m.returnType
        val wide = t == "J" || t == "D"
        val obj = t.startsWith("L") || t.startsWith("[")
        val insns: List<Instruction> = when {
            t == "V" -> listOf(ImmutableInstruction10x(Opcode.RETURN_VOID))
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
            t == "Z" -> {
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
        val matched = inHot || (cfg.classPatterns.any { it.containsMatchIn(m.definingClass) } &&
            (cfg.methodPatterns.isEmpty() || cfg.methodPatterns.any { it.containsMatchIn(m.name) }))
        if (matched) {
            var v = verdict(m.name, m.returnType)
            if (v == null && inHot && m.returnType == "Z") v = "true"
            if (v != null) {
                cfg.hits++
                Log.d("dex", "stub ${m.definingClass}->${m.name} = $v")
                return wrap(m, stub(m, v))
            }
        }
        if (cfg.strings.isEmpty()) return null
        var hit = false
        val out = impl.instructions.map { i ->
            val r = (i as? ReferenceInstruction)?.reference
            val s = (r as? StringReference)?.string
            val nv = if (s != null) cfg.strings[s] else null
            if (nv != null) {
                hit = true
                val reg = (i as OneRegisterInstruction).registerA
                if (i.opcode == Opcode.CONST_STRING_JUMBO)
                    ImmutableInstruction31c(i.opcode, reg, ImmutableStringReference(nv))
                else
                    ImmutableInstruction21c(i.opcode, reg, ImmutableStringReference(nv))
            } else i
        }.toList()
        if (!hit) return null
        cfg.hits++
        Log.d("dex", "string ${m.definingClass}->${m.name}")
        return wrap(m, ImmutableMethodImplementation(impl.registerCount, out, null, null))
    }

    fun patch(bytes: ByteArray, cfg: Cfg): ByteArray {
        if (cfg.classPatterns.isEmpty() && cfg.strings.isEmpty() && cfg.hot.isEmpty()) return bytes
        return runCatching { rewrite(bytes, cfg) }.getOrElse {
            Log.d("dex", "patch failed: ${it.message}")
            bytes
        }
    }

    private fun rewrite(bytes: ByteArray, cfg: Cfg): ByteArray {
        val f = File.createTempFile("geyes", ".dex")
        val outFile = File.createTempFile("geyes-out", ".dex")
        f.writeBytes(bytes)
        try {
            val file = load(f)
            val pool = DexPool(api)
            file.classes.forEach { c ->
                val direct = c.directMethods.map { patchMethod(it, cfg) ?: it }
                val virtual = c.virtualMethods.map { patchMethod(it, cfg) ?: it }
                pool.internClass(
                    ImmutableClassDef(
                        c.type, c.accessFlags, c.superclass, c.interfaces, c.sourceFile,
                        c.annotations, c.staticFields, c.instanceFields, direct, virtual
                    )
                )
            }
            if (cfg.hits == 0) return bytes
            val store = FileDataStore(outFile)
            pool.writeTo(store)
            store.close()
            return outFile.readBytes()
        } finally {
            f.delete()
            outFile.delete()
        }
    }
}

// ---------------- signature digests ----------------
fun digestForms(d: ByteArray): List<String> {
    val hex = d.joinToString("") { "%02x".format(it) }
    val b64 = android.util.Base64.encodeToString(d, android.util.Base64.NO_WRAP)
    return listOf(hex, hex.uppercase(), b64, b64.trimEnd('='))
}

fun hexToBytes(s: String): ByteArray? {
    val c = s.filter { !it.isWhitespace() && it != ':' }
    if (c.length != 64) return null
    return runCatching { ByteArray(32) { c.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
}

fun originalCertDigest(apk: File): ByteArray? = runCatching {
    RandomAccessFile(apk, "r").use { raf ->
        val len = raf.length().toInt()
        val tail = ByteArray(minOf(len, 66000))
        raf.seek((len - tail.size).toLong()); raf.readFully(tail)
        var eo = -1
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) { eo = len - tail.size + i; break }
        }
        if (eo < 0) return@use null
        val eocd = ByteArray(22)
        raf.seek(eo.toLong()); raf.readFully(eocd)
        val cdOff = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN).getInt(16)
        if (cdOff < 32) return@use null
        val foot = ByteArray(24)
        raf.seek((cdOff - 24).toLong()); raf.readFully(foot)
        if (String(foot, 8, 16) != "APK Sig Block 42") return@use null
        val blockSize = ByteBuffer.wrap(foot).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
        val start = (cdOff - 8 - blockSize).toInt()
        if (start < 0) return@use null
        var p = start + 8L
        while (p + 12 <= cdOff - 24) {
            raf.seek(p)
            val hdr = ByteArray(12)
            raf.readFully(hdr)
            val hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val plen = hb.getLong(0)
            val id = hb.getInt(8)
            if (plen < 4) break
            if (id == 0x7109871a) {
                val value = ByteArray((plen - 4).toInt())
                raf.readFully(value)
                fun i32(at: Int) = ByteBuffer.wrap(value, at, 4).order(ByteOrder.LITTLE_ENDIAN).getInt()
                var q = 12
                val signedLen = i32(q); q += 4 + signedLen
                val certsLen = i32(q); q += 4
                if (certsLen < 4) return@use null
                val certLen = i32(q); q += 4
                if (certLen <= 0 || q + certLen > value.size) return@use null
                return@use MessageDigest.getInstance("SHA-256").digest(value.copyOfRange(q, q + certLen))
            }
            p += 8 + plen
        }
        null
    }
}.getOrNull()

// ---------------- der (certificate only) ----------------
object Der {
    private fun wrap(tag: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(tag)
        if (body.size < 0x80) o.write(body.size)
        else {
            val b = BigInteger.valueOf(body.size.toLong()).toByteArray()
            val v = if (b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b
            o.write(0x80 or v.size)
            o.write(v)
        }
        o.write(body)
        return o.toByteArray()
    }

    fun seq(vararg p: ByteArray) = wrap(0x30, p.fold(ByteArray(0)) { a, b -> a + b })
    fun set(vararg p: ByteArray) = wrap(0x31, p.fold(ByteArray(0)) { a, b -> a + b })
    fun int(v: BigInteger) = wrap(0x02, v.toByteArray())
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

// ---------------- signer ----------------
class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")

    fun identity(): Triple<RSAPrivateKey, ByteArray, ByteArray> {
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
            Der.exp(0, Der.int(BigInteger.valueOf(2))),
            Der.int(BigInteger.valueOf(System.currentTimeMillis())),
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

// ---------------- apksig ----------------
fun apkSign(input: File, output: File, key: RSAPrivateKey, certDer: ByteArray) {
    val cert = CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    val cfg = ApkSigner.SignerConfig.Builder("goldeneyes", key, listOf(cert)).build()
    ApkSigner.Builder(listOf(cfg))
        .setInputApk(input)
        .setOutputApk(output)
        .setV1SigningEnabled(false)
        .setV2SigningEnabled(true)
        .setV3SigningEnabled(false)
        .setMinSdkVersion(32)
        .build()
        .sign()
}

// ---------------- v2 fallback ----------------
object SignV2 {
    private const val ID = 0x7109871a
    private const val MAGIC = "APK Sig Block 42"
    private const val CH = 1024 * 1024
    private const val ALG = 0x0103

    private class B : ByteArrayOutputStream() {
        fun l32(v: Int) = write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun l64(v: Long) = write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun lp(b: ByteArray) { l32(b.size); write(b) }
    }

    private fun lp(b: ByteArray): ByteArray = B().also { it.lp(b) }.toByteArray()

    private fun chunkDigest(buf: ByteArray, off: Int, len: Int): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(0xA5.toByte())
        md.update((len ushr 24).toByte())
        md.update((len ushr 16).toByte())
        md.update((len ushr 8).toByte())
        md.update(len.toByte())
        md.update(buf, off, len)
        return md.digest()
    }

    private fun findEocd(raf: RandomAccessFile): Int {
        val len = raf.length().toInt()
        val tail = ByteArray(minOf(len, 66000))
        raf.seek((len - tail.size).toLong()); raf.readFully(tail)
        for (i in tail.size - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) return len - tail.size + i
        }
        return -1
    }

    private fun contentDigest(
        raf: RandomAccessFile, sec1End: Int, cdOff: Int, cdSize: Int, eocd: ByteArray, patch: Int
    ): ByteArray {
        val digests = ArrayList<ByteArray>()

        fun feed(off: Int, size: Int) {
            val buf = ByteArray(CH)
            var done = 0
            raf.seek(off.toLong())
            while (done < size) {
                val k = minOf(CH, size - done)
                raf.readFully(buf, 0, k)
                digests += chunkDigest(buf, 0, k)
                done += k
            }
        }

        feed(0, sec1End)
        feed(cdOff, cdSize)

        val patched = eocd.copyOf()
        ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN).putInt(16, patch)
        var o3 = 0
        while (o3 < patched.size) {
            val k = minOf(CH, patched.size - o3)
            digests += chunkDigest(patched, o3, k)
            o3 += k
        }

        val md = MessageDigest.getInstance("SHA-256")
        md.update(0x5A.toByte())
        val count = digests.size
        md.update((count ushr 24).toByte())
        md.update((count ushr 16).toByte())
        md.update((count ushr 8).toByte())
        md.update(count.toByte())
        digests.forEach { md.update(it) }
        return md.digest()
    }

    fun sign(apk: File, key: RSAPrivateKey, cert: ByteArray, spki: ByteArray) {
        val raf = RandomAccessFile(apk, "rw")
        val len = raf.length().toInt()
        val eo = findEocd(raf)
        require(eo >= 0) { "EOCD not found" }
        val eocd = ByteArray(len - eo)
        raf.seek(eo.toLong()); raf.readFully(eocd)
        val bb = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN)
        val cdSize = bb.getInt(12)
        val cdOff = bb.getInt(16)

        val contentDigest = contentDigest(raf, cdOff, cdOff, cdSize, eocd, cdOff)

        val digestItem = B().also { it.l32(ALG); it.lp(contentDigest) }.toByteArray()
        val digestsSeq = lp(lp(digestItem))
        val certsSeq = lp(lp(cert))
        val attrsSeq = lp(ByteArray(0))
        val signedData = digestsSeq + certsSeq + attrsSeq

        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(signedData) }.sign()
        val sigItem = B().also { it.l32(ALG); it.lp(sig) }.toByteArray()
        val sigsSeq = lp(lp(sigItem))
        val signer = lp(signedData) + sigsSeq + lp(spki)

        val value = lp(lp(signer))

        val inner = B().also { it.l64(value.size.toLong() + 4); it.l32(ID); it.write(value) }.toByteArray()
        val size = inner.size + 8 + 16
        val block = B().also {
            it.l64(size.toLong()); it.write(inner); it.l64(size.toLong()); it.write(MAGIC.toByteArray())
        }.toByteArray()

        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong()); raf.readFully(cd)
        raf.seek(cdOff.toLong())
        raf.write(block)
        raf.write(cd)
        val newEocd = eocd.copyOf()
        ByteBuffer.wrap(newEocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff + block.size)
        raf.write(newEocd)
        raf.setLength(raf.filePointer)
        raf.close()
    }

    fun selfCheck(apk: File): String = runCatching {
        RandomAccessFile(apk, "r").use { raf ->
            val len = raf.length().toInt()
            val eo = findEocd(raf)
            if (eo < 0) return@use "no eocd"
            val eocd = ByteArray(len - eo)
            raf.seek(eo.toLong()); raf.readFully(eocd)
            val bb = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN)
            val cdSize = bb.getInt(12)
            val cdOff = bb.getInt(16)
            if (cdOff < 24) return@use "no block"
            val foot = ByteArray(24)
            raf.seek((cdOff - 24).toLong()); raf.readFully(foot)
            if (String(foot, 8, 16) != MAGIC) return@use "bad magic"
            val blockSize = ByteBuffer.wrap(foot).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
            val start = (cdOff - 8 - blockSize).toInt()
            if (start < 0) return@use "bad block size"
            raf.seek(start.toLong())
            val hdr = ByteArray(12)
            raf.readFully(hdr)
            val hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val plen = hb.getLong(0)
            val id = hb.getInt(8)
            if (id != ID) return@use "no v2 pair"
            val value = ByteArray((plen - 4).toInt())
            raf.readFully(value)
            fun i32(at: Int) = ByteBuffer.wrap(value, at, 4).order(ByteOrder.LITTLE_ENDIAN).getInt()
            var q = 12
            val signedLen = i32(q); q += 4
            val signedData = value.copyOfRange(q, q + signedLen); q += signedLen
            q += 4
            q += 4
            q += 4
            val sigLen = i32(q); q += 4
            val sig = value.copyOfRange(q, q + sigLen); q += sigLen
            val pkLen = i32(q); q += 4
            val spki = value.copyOfRange(q, q + pkLen)

            val pub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(spki))
            val sigOk = Signature.getInstance("SHA256withRSA").run {
                initVerify(pub); update(signedData); verify(sig)
            }

            var w = 4
            w += 4
            w += 4
            val dl = i32(w); w += 4
            val expected = value.copyOfRange(w, w + dl)
            val actual = contentDigest(raf, start, cdOff, cdSize, eocd, start)
            "sig=$sigOk digest=${expected.contentEquals(actual)}"
        }
    }.getOrElse { "selfcheck threw: ${it.message}" }
}

// ---------------- apk builder ----------------
class ApkBuilder(private val src: File, private val out: File) {

    private data class E(val name: String, val method: Int, val crc: Int, val csize: Int, val usize: Int, val dataOff: Long, val extra: ByteArray)

    val dropped = mutableSetOf<String>()
    val replaced = linkedMapOf<String, ByteArray>()
    var storeAs: (String) -> Boolean = { false }

    fun build() {
        val entries = readEntries(src)
        val present = entries.mapTo(HashSet()) { it.name }
        val raf = RandomAccessFile(out, "rw")
        raf.setLength(0)
        val central = mutableListOf<ByteArray>()
        val srcRaf = RandomAccessFile(src, "r")
        val zip = ZipFile(src)

        for (e in entries) {
            if (e.name in dropped) continue
            write(raf, zip, srcRaf, central, e.name, e, replaced[e.name])
        }
        for ((name, data) in replaced) {
            if (name in present || name in dropped) continue
            write(raf, zip, srcRaf, central, name, null, data)
        }

        val cdOff = raf.filePointer.toInt()
        central.forEach { raf.write(it) }
        val cdSize = raf.filePointer.toInt() - cdOff

        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50); eocd.putShort(0); eocd.putShort(0)
        eocd.putShort(central.size.toShort()); eocd.putShort(central.size.toShort())
        eocd.putInt(cdSize); eocd.putInt(cdOff); eocd.putShort(0)
        raf.write(eocd.array())
        raf.close()
        srcRaf.close()
        zip.close()
    }

    private fun write(
        out: RandomAccessFile, zip: ZipFile, src: RandomAccessFile,
        central: MutableList<ByteArray>, name: String, e: E?, data: ByteArray?
    ) {
        val stored = storeAs(name)
        val ze = if (data == null && stored) zip.getEntry(name) else null
        val method: Int
        val crc: Int
        val csize: Int
        val usize: Int
        var payload: ByteArray? = null
        if (data != null) {
            payload = if (stored) data else deflate(data)
            method = if (stored) 0 else 8
            crc = crc32(data)
            csize = payload.size
            usize = data.size
        } else if (ze != null) {
            method = 0
            crc = ze.crc.toInt()
            csize = ze.size.toInt()
            usize = ze.size.toInt()
        } else {
            method = e!!.method
            crc = e.crc
            csize = e.csize
            usize = e.usize
        }

        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val offset = out.filePointer.toInt()
        val align = if (stored && name.endsWith(".so")) 4096 else if (stored) 4 else 1
        var extra = e?.extra ?: ByteArray(0)
        if (align > 1) {
            var pad = align - ((offset + 30 + nameBytes.size) % align)
            if (pad == align) pad = 0
            if (pad in 1..3) pad += align
            if (pad > 0) {
                val ex = ByteArray(4 + pad)
                ByteBuffer.wrap(ex).order(ByteOrder.LITTLE_ENDIAN).putShort(0xD9.toShort()).putShort((pad - 4).toShort())
                extra = ex
            }
        }

        val head = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        head.putInt(0x04034b50)
        head.putShort(20); head.putShort(0); head.putShort(method.toShort())
        head.putShort(0); head.putShort(0)
        head.putInt(crc); head.putInt(csize); head.putInt(usize)
        head.putShort(nameBytes.size.toShort()); head.putShort(extra.size.toShort())
        out.write(head.array())
        out.write(nameBytes)
        out.write(extra)
        when {
            payload != null -> out.write(payload)
            ze != null -> zip.getInputStream(ze).use { copyStream(it, out) }
            else -> copy(src, out, e!!.dataOff, csize.toLong())
        }

        val ch = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
        ch.putInt(0x02014b50)
        ch.putShort(20); ch.putShort(20); ch.putShort(0); ch.putShort(method.toShort())
        ch.putShort(0); ch.putShort(0)
        ch.putInt(crc); ch.putInt(csize); ch.putInt(usize)
        ch.putShort(nameBytes.size.toShort()); ch.putShort(extra.size.toShort()); ch.putShort(0)
        ch.putShort(0); ch.putShort(0); ch.putInt(0)
        ch.putInt(offset)
        central += ch.array() + nameBytes + extra
    }

    private fun copy(src: RandomAccessFile, dst: RandomAccessFile, off: Long, len: Long) {
        src.seek(off)
        val buf = ByteArray(64 * 1024)
        var left = len
        while (left > 0) {
            val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) break
            dst.write(buf, 0, n)
            left -= n
        }
    }

    private fun copyStream(i: InputStream, dst: RandomAccessFile) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = i.read(buf)
            if (n <= 0) break
            dst.write(buf, 0, n)
        }
    }

    private fun deflate(d: ByteArray): ByteArray {
        val def = Deflater(9, true)
        def.setInput(d); def.finish()
        val o = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!def.finished()) {
            val n = def.deflate(buf)
            if (n > 0) o.write(buf, 0, n)
        }
        def.end()
        return o.toByteArray()
    }

    private fun crc32(d: ByteArray): Int {
        val c = CRC32()
        c.update(d)
        return c.value.toInt()
    }

    private fun readEntries(f: File): List<E> {
        val list = mutableListOf<E>()
        val raf = RandomAccessFile(f, "r")
        val len = raf.length().toInt()
        val tailLen = minOf(len, 66000)
        val tail = ByteArray(tailLen)
        raf.seek((len - tailLen).toLong()); raf.readFully(tail)
        var eo = -1
        for (i in tailLen - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) { eo = len - tailLen + i; break }
        }
        if (eo < 0) { raf.close(); return list }
        val eocd = ByteArray(22)
        raf.seek(eo.toLong()); raf.readFully(eocd)
        val eb = ByteBuffer.wrap(eocd).order(ByteOrder.LITTLE_ENDIAN)
        val count = eb.getShort(10).toInt() and 0xFFFF
        val cdSize = eb.getInt(12)
        val cdOff = eb.getInt(16)
        if (count == 0 || cdOff <= 0 || cdSize <= 0 || cdOff + cdSize > len) { raf.close(); return list }
        val cd = ByteArray(cdSize)
        raf.seek(cdOff.toLong()); raf.readFully(cd)
        val b = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        var p = 0
        var seen = 0
        while (seen < count && p + 46 <= cd.size) {
            if (b.getInt(p) != 0x02014b50) break
            val m = b.getShort(p + 10).toInt()
            val crc = b.getInt(p + 16)
            val cs = b.getInt(p + 20)
            val us = b.getInt(p + 24)
            val nl = b.getShort(p + 28).toInt() and 0xFFFF
            val el = b.getShort(p + 30).toInt() and 0xFFFF
            val cl = b.getShort(p + 32).toInt() and 0xFFFF
            val lo = b.getInt(p + 42)
            if (p + 46 + nl > cd.size) break
            val name = String(cd, p + 46, nl)
            p += 46 + nl + el + cl
            seen++

            val lh = ByteArray(30)
            raf.seek(lo.toLong()); raf.readFully(lh)
            val lb = ByteBuffer.wrap(lh).order(ByteOrder.LITTLE_ENDIAN)
            val lnl = lb.getShort(26).toInt() and 0xFFFF
            val lel = lb.getShort(28).toInt() and 0xFFFF
            val extra = ByteArray(lel)
            raf.seek((lo + 30 + lnl).toLong()); raf.readFully(extra)
            val dataOff = (lo + 30 + lnl + lel).toLong()

            val sig = name.startsWith("META-INF/") &&
                (name.endsWith(".RSA") || name.endsWith(".SF") || name.endsWith(".DSA") || name.endsWith(".EC"))
            if (!sig) list += E(name, m, crc, cs, us, dataOff, extra)
        }
        raf.close()
        return list
    }
}

// ---------------- scan ----------------
fun scan(app: App, r: Rule): Report {
    val out = mutableListOf<Finding>()
    var n = 0
    ZipFile(File(app.apkPath)).use { z ->
        for (e in z.entries()) {
            val name = e.name
            when {
                name.startsWith("lib/") && name.endsWith(".so") -> {
                    val base = name.substringAfterLast('/').removeSuffix(".so").removePrefix("lib")
                    if (r.libs.any { it.containsMatchIn(base) })
                        out += Finding("f${n++}", Kind.LIB, name, "native anti-cheat library", 90)
                }
                name.matches(Regex("classes\\d*\\.dex")) -> {
                    val bytes = runCatching { z.getInputStream(e).use { it.readBytes() } }.getOrNull() ?: continue
                    val hit = runCatching { Dex.inspect(bytes) }.getOrNull() ?: continue
                    hit.first.forEach { c ->
                        if (r.dex.any { it.containsMatchIn(c) })
                            out += Finding("f${n++}", Kind.DEX, c, "suspect class in $name", 60)
                    }
                    hit.second.forEach { l ->
                        if (l in r.loaders) out += Finding("f${n++}", Kind.LOADER, l, "native loader call", 70)
                    }
                }
                name == "AndroidManifest.xml" -> {
                    val bytes = runCatching { z.getInputStream(e).use { it.readBytes() } }.getOrNull() ?: continue
                    val comps = runCatching { Axml.components(bytes) }.getOrNull() ?: continue
                    comps.forEach { (tag, v) ->
                        if (r.man.any { it.containsMatchIn(v) })
                            out += Finding("f${n++}", Kind.MANIFEST, v, "$tag component", 50)
                    }
                }
                else -> if (r.assets.any { it.containsMatchIn(name) })
                    out += Finding("f${n++}", Kind.ASSET, name, "integrity asset", 40)
            }
        }
    }
    return Report(app, out)
}

// ---------------- downloads ----------------
fun saveDownloads(ctx: Context, file: File, name: String): String? = runCatching {
    val values = android.content.ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
    resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
    values.clear()
    values.put(MediaStore.Downloads.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    uri.toString()
}.getOrNull()

// ---------------- pipeline ----------------
fun pipeline(ctx: Context, r: Report, o: Options) = flow {
    val work = File(ctx.cacheDir, "ge_${System.currentTimeMillis()}").apply { mkdirs() }
    val bypass = o.mode == Mode.BYPASS
    try {
        emit(Progress(Stage.PREPARE, 0.02f))
        val src = File(work, "base.apk")
        val read = withContext(Dispatchers.IO) {
            runCatching { File(r.app.apkPath).copyTo(src, true) }.isSuccess
        }
        require(read && src.length() > 0) { "could not read the apk — pick it with pick apk instead" }

        emit(Progress(Stage.BACKUP, 0.08f))
        src.copyTo(File(File(ctx.filesDir, "backups").apply { mkdirs() }, "${r.app.packageName}.apk"), true)

        val id = Signer(ctx).identity()
        val strings = HashMap<String, String>()
        runCatching {
            val orig = o.officialDigest?.let { hexToBytes(it) } ?: originalCertDigest(src)
            if (orig != null) {
                val ours = digestForms(MessageDigest.getInstance("SHA-256").digest(id.second))
                digestForms(orig).forEachIndexed { i, s -> if (i < ours.size) strings[s] = ours[i] }
                Log.d("sig", "spoofing ${strings.size} digest strings")
            } else Log.d("sig", "no original digest — paste the official sha256")
        }

        val words = o.extra.orEmpty()
            .split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val needle = "ERR-500D"
        val needleBytes = needle.toByteArray()

        val b = ApkBuilder(src, File(work, "out.apk"))
        b.storeAs = { it.endsWith(".so") || it == "resources.arsc" }
        val on = r.findings.filter { it.enabled }

        if (!bypass) {
            emit(Progress(Stage.LIBS, 0.15f))
            on.filter { it.kind == Kind.LIB }.forEach { b.dropped += it.entry }
            emit(Progress(Stage.ASSETS, 0.22f))
            on.filter { it.kind == Kind.ASSET }.forEach { b.dropped += it.entry }

            emit(Progress(Stage.MANIFEST, 0.28f))
            val man = on.filter { it.kind == Kind.MANIFEST }.map { it.entry }.toSet()
            if (man.isNotEmpty()) runCatching {
                b.replaced["AndroidManifest.xml"] =
                    Axml.remove(ZipFile(src).use { z -> z.getInputStream(z.getEntry("AndroidManifest.xml")).use { it.readBytes() } }) { it in man }
            }.onFailure { Log.d("man", "skipped: ${it.message}") }
        }

        emit(Progress(Stage.DEX, 0.34f))
        val names = ZipFile(src).use { z -> z.entries().toList().map { it.name } }
        if (o.menuSo != null) on.filter { it.kind == Kind.LOADER }.forEach { strings[it.entry] = "ge_payload" }
        val classes = on.filter { it.kind == Kind.DEX }.map { it.entry }
        val dexes = names.filter { it.matches(Regex("classes\\d*\\.dex")) }

        // locate the integrity error string
        val hot = mutableSetOf<String>()
        dexes.forEach { name ->
            runCatching { ZipFile(src).use { z -> z.getInputStream(z.getEntry(name)).use { it.readBytes() } } }
                .getOrNull()?.let { hot += Dex.hotClasses(it, needle) }
        }
        hot.forEach { Log.d("hot", "class $it") }
        if (hot.isEmpty()) Log.d("hot", "no class mentions $needle")
        ZipFile(src).use { z ->
            z.entries().toList().filter { it.name.endsWith(".so") }.forEach { e ->
                val found = runCatching { z.getInputStream(e).use { streamContains(it, needleBytes) } }.getOrDefault(false)
                if (found) Log.d("hot", "$needle inside ${e.name}")
            }
        }

        val classPats = (if (classes.isEmpty()) listOf(Regex(".*")) else classes.map { Regex(Regex.escape(it)) }) +
            words.map { Regex(Regex.escape(it)) }
        val methodPats = (if (bypass) Dex.bypassMethods else rule(r.app).bans) +
            words.map { Regex(Regex.escape(it)) }

        dexes.forEachIndexed { i, name ->
            val bytes = ZipFile(src).use { z -> z.getInputStream(z.getEntry(name)).use { it.readBytes() } }
            val patched = Dex.patch(bytes, Dex.Cfg(classPats, methodPats, strings, hot))
            if (!patched.contentEquals(bytes)) b.replaced[name] = patched
            emit(Progress(Stage.DEX, 0.34f + 0.2f * (i + 1) / dexes.size))
        }

        if (o.menuSo != null) {
            emit(Progress(Stage.INJECT, 0.56f))
            b.replaced["lib/arm64-v8a/libge_payload.so"] = o.menuSo.readBytes()
        }

        emit(Progress(Stage.BUILD, 0.64f))
        b.build()

        emit(Progress(Stage.SIGN, 0.78f))
        val out = File(work, "out.apk")
        val signed = File(work, "signed.apk")
        runCatching {
            apkSign(out, signed, id.first, id.second)
            signed.copyTo(out, true)
            signed.delete()
            Log.d("sign", "apksig ok")
        }.onFailure {
            Log.d("sign", "apksig failed: ${it.message} — falling back")
            SignV2.sign(out, id.first, id.second, id.third)
        }
        Log.d("sign", SignV2.selfCheck(out))

        val final = File(File(ctx.filesDir, "patched").apply { mkdirs() }, "${r.app.packageName}.apk")
        out.copyTo(final, true)

        emit(Progress(Stage.SAVE, 0.88f))
        saveDownloads(ctx, final, "${r.app.label.replace(" ", "")}-goldeneyes.apk")

        emit(Progress(Stage.INSTALL, 0.93f))
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = FileProvider.getUriForFile(ctx, "ai.venice.goldeneyes.files", final)
                ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${r.app.packageName}")))
                Thread.sleep(2000)
                ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
        emit(Progress(Stage.DONE, 1f, final.absolutePath))
    } catch (t: Throwable) {
        Log.d("run", "failed: ${t.message}")
        throw t
    } finally {
        withContext(Dispatchers.IO) { work.deleteRecursively() }
    }
}.flowOn(Dispatchers.IO)

// ---------------- activity ----------------
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crash = File(getExternalFilesDir(null), "crash.txt")
        if (crash.exists()) { show(crash.readText()); return }
        try {
            setContent { Theme { Root() } }
        } catch (t: Throwable) {
            val text = android.util.Log.getStackTraceString(t)
            runCatching { crash.writeText(text) }
            show(text)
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
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("crash", s))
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

// ---------------- ui ----------------
@Composable
private fun Theme(c: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Gold, background = Grey900, surface = Grey850)) { c() }
}

sealed interface Screen {
    data object Home : Screen
    data object Apps : Screen
    data object Busy : Screen
    data class Found(val rep: Report) : Screen
    data object Options : Screen
    data object Run : Screen
    data object Logs : Screen
    data object Backups : Screen
}

@Composable
private fun Field(value: String, onValue: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(hint, fontSize = 9.sp) },
        singleLine = true,
        textStyle = LocalTextStyle.current.copy(fontSize = 11.sp),
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Gold,
            unfocusedBorderColor = Grey700,
            focusedTextColor = Ink,
            unfocusedTextColor = Ink,
            cursorColor = Gold,
            focusedLabelColor = Gold,
            unfocusedLabelColor = Muted
        )
    )
}

@Composable
private fun Root() {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var apps by remember { mutableStateOf<List<App>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<Report?>(null) }
    var menuSo by remember { mutableStateOf<File?>(null) }
    var mode by remember { mutableStateOf(Mode.BYPASS) }
    var force by remember { mutableStateOf(true) }
    var digest by remember { mutableStateOf("") }
    var extra by remember { mutableStateOf("") }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var soUri by remember { mutableStateOf<Uri?>(null) }
    var target by remember { mutableStateOf<App?>(null) }
    var running by remember { mutableStateOf(false) }
    var prog by remember { mutableStateOf<Progress?>(null) }
    var err by remember { mutableStateOf<String?>(null) }

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pickedUri = it }
    val pickSo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { soUri = it }

    LaunchedEffect(Unit) {
        loading = true
        apps = withContext(Dispatchers.IO) { runCatching { installedApps(ctx) }.getOrDefault(emptyList()) }
        loading = false
    }

    LaunchedEffect(pickedUri) {
        val u = pickedUri ?: return@LaunchedEffect
        pickedUri = null
        val f = withContext(Dispatchers.IO) {
            runCatching {
                File(ctx.cacheDir, "picked.apk").also { dst ->
                    ctx.contentResolver.openInputStream(u)?.use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
                }
            }.getOrNull()
        }
        if (f == null || f.length() == 0L) { err = "could not open that file"; return@LaunchedEffect }
        target = App("picked", f.name, f.absolutePath)
        screen = Screen.Busy
    }

    LaunchedEffect(soUri) {
        val u = soUri ?: return@LaunchedEffect
        soUri = null
        val f = withContext(Dispatchers.IO) {
            runCatching {
                File(ctx.cacheDir, "menu.so").also { dst ->
                    ctx.contentResolver.openInputStream(u)?.use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
                }
            }.getOrNull()
        }
        if (f != null && f.length() > 0) menuSo = f
    }

    LaunchedEffect(target) {
        val a = target ?: return@LaunchedEffect
        err = null
        screen = Screen.Busy
        val res = withContext(Dispatchers.IO) { runCatching { scan(a, rule(a)) } }
        target = null
        val r = res.getOrNull()
        if (r == null) {
            err = "could not read that app — use pick apk instead"
            screen = Screen.Home
        } else {
            report = r
            screen = Screen.Found(r)
        }
    }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val r = report ?: return@LaunchedEffect
        try {
            pipeline(ctx, r, Options(mode, force, menuSo, digest.ifBlank { null }, extra.ifBlank { null })).collect { prog = it }
        } catch (t: Throwable) {
            err = t.message
        }
    }

    Column(Modifier.fillMaxSize().background(Grey900).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("GOLDENEYES", color = Gold, fontWeight = FontWeight.Bold, fontSize = 19.sp)
            Spacer(Modifier.weight(1f))
            if (screen != Screen.Home) GoldBtn("home", fill = false) { screen = Screen.Home }
        }
        Text("anti-cheat remover", color = Muted, fontSize = 10.sp)
        Spacer(Modifier.height(12.dp))

        when (val cur = screen) {
            Screen.Home -> {
                err?.let { Text(it, color = Color(0xFFFF8888), fontSize = 11.sp); Spacer(Modifier.height(8.dp)) }
                GoldBtn("installed apps") { screen = Screen.Apps }
                Spacer(Modifier.height(7.dp))
                GoldBtn("pick apk file") { pickApk.launch(arrayOf("application/vnd.android.package-archive", "*/*")) }
                Spacer(Modifier.height(7.dp))
                GoldBtn("logs") { screen = Screen.Logs }
                Spacer(Modifier.height(7.dp))
                GoldBtn("backups") { screen = Screen.Backups }
            }

            Screen.Apps -> {
                if (loading) Text("reading installed apps…", color = Muted, fontSize = 11.sp)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    apps.forEach { a ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(a.label, color = Ink, fontSize = 12.sp)
                                Text(a.packageName, color = Muted, fontSize = 9.sp)
                            }
                            GoldBtn("scan", fill = false) {
                                err = null
                                target = a
                            }
                        }
                    }
                    if (!loading && apps.isEmpty()) Text("none readable — use pick apk", color = Muted, fontSize = 11.sp)
                }
                Spacer(Modifier.height(7.dp))
                GoldBtn("pick apk instead") { pickApk.launch(arrayOf("application/vnd.android.package-archive", "*/*")) }
            }

            Screen.Busy -> {
                Text("scanning…", color = Gold, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold)
            }

            is Screen.Found -> {
                Text("${cur.rep.app.label}", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("${cur.rep.findings.size} findings", color = Muted, fontSize = 10.sp)
                Spacer(Modifier.height(8.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (cur.rep.findings.isEmpty()) Text("nothing matched", color = Muted, fontSize = 11.sp)
                    cur.rep.findings.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                f.enabled,
                                onCheckedChange = { f.enabled = it },
                                colors = CheckboxDefaults.colors(checkedColor = Gold, uncheckedColor = Grey700)
                            )
                            Column {
                                Text(f.entry, color = Ink, fontSize = 10.sp)
                                Text("${f.kind} · ${f.note}", color = Muted, fontSize = 9.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                GoldBtn("continue") { screen = Screen.Options }
            }

            Screen.Options -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Panel {
                        Text("mode", color = Gold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Mode.values().forEach { m ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = mode == m,
                                    onClick = { mode = m },
                                    colors = RadioButtonDefaults.colors(selectedColor = Gold, unselectedColor = Grey700)
                                )
                                Column {
                                    Text(m.label, color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    Text(m.note, color = Muted, fontSize = 9.sp)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                force,
                                onCheckedChange = { force = it },
                                colors = CheckboxDefaults.colors(checkedColor = Gold, uncheckedColor = Grey700)
                            )
                            Column {
                                Text("ban patch", color = Ink, fontSize = 11.sp)
                                Text("stub ban checks to false", color = Muted, fontSize = 9.sp)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        GoldBtn(if (menuSo == null) "pick menu .so" else "menu: ${menuSo?.name}") {
                            pickSo.launch(arrayOf("*/*"))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Panel {
                        Text("signature spoof", color = Gold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text(
                            "paste the official certificate sha256 (mt manager → apk → view certificate). leave blank to read it from the picked apk.",
                            color = Muted, fontSize = 9.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Field(digest, { digest = it }, "official sha256")
                        Spacer(Modifier.height(6.dp))
                        Field(extra, { extra = it }, "extra class / method words, comma separated")
                    }
                }
                Spacer(Modifier.height(10.dp))
                GoldBtn("start patch") {
                    err = null
                    prog = null
                    running = true
                    screen = Screen.Run
                }
            }

            Screen.Run -> {
                val p = prog
                Text(p?.stage?.label ?: "starting", color = Gold, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { p?.fraction ?: 0f }, modifier = Modifier.fillMaxWidth(), color = Gold)
                Spacer(Modifier.height(10.dp))
                Text(p?.note.orEmpty(), color = Muted, fontSize = 10.sp)
                err?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Color(0xFFFF8888), fontSize = 11.sp) }
                Spacer(Modifier.height(12.dp))
                if (p?.stage == Stage.DONE) {
                    GoldBtn("done") {
                        running = false
                        prog = null
                        err = null
                        screen = Screen.Home
                    }
                }
            }

            Screen.Logs -> {
                val lines by Log.lines.collectAsState()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Text(lines.joinToString("\n"), color = Ink, fontSize = 9.sp)
                }
                Spacer(Modifier.height(7.dp))
                GoldBtn("clear") { Log.clear() }
            }

            Screen.Backups -> {
                val files = File(ctx.filesDir, "backups").listFiles()?.toList().orEmpty()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (files.isEmpty()) Text("none", color = Muted, fontSize = 11.sp)
                    files.forEach {
                        Text("${it.name} · ${it.length() / 1024} kb", color = Ink, fontSize = 11.sp)
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Panel(c: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Grey850, RoundedCornerShape(12.dp)).padding(14.dp), content = c)
}

@Composable
private fun GoldBtn(t: String, fill: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick,
        shape = RoundedCornerShape(9.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Grey900),
        modifier = if (fill) Modifier.fillMaxWidth() else Modifier
    ) { Text(t, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
}
