package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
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
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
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
    BUILD("rebuilding"), SIGN("signing"), INSTALL("installing"), DONE("done")
}
data class Progress(val stage: Stage, val fraction: Float, val note: String = "")

class Rule(
    val pkgs: List<String>, val labels: List<Regex>, val libs: List<Regex>, val dex: List<Regex>,
    val man: List<Regex>, val assets: List<Regex>, val loaders: Set<String>, val bans: List<Regex>
)

val GENERIC = Rule(
    emptyList(), emptyList(),
    listOf("(?i)anti.?cheat", "(?i)^ac$", "(?i)guard", "(?i)integrity"),
    listOf("(?i)^L.*(AntiCheat|CheatGuard|IntegrityCheck|SecureClient).*;$"),
    listOf("(?i)anti.?cheat", "(?i)integrity", "(?i)attestation"),
    listOf("(?i)integrity", "(?i)attest", "(?i)checksum"),
    setOf("ac", "anticheat", "guard", "integrity"),
    listOf("(?i)(isBanned|getBanned|banned)")
)

val YEEPS = Rule(
    listOf("com.trassgames.yeeps", "com.TrassGames.Yeeps"), listOf("(?i)^yeeps"),
    listOf("(?i)anti.?cheat", "(?i)^ac", "(?i)guard", "(?i)integrity", "(?i)hermes"),
    listOf("(?i)^L.*(AntiCheat|CheatDetect|Integrity|Attestation|BanManager|BanState).*;$"),
    listOf("(?i)anti.?cheat", "(?i)integrity", "(?i)attestation"),
    listOf("(?i)anticheat", "(?i)integrity", "(?i)attest", "(?i)checksum"),
    setOf("ac", "anticheat", "guard", "yeepsac"),
    listOf("(?i)(isBanned|getBanned|isAccountBanned|checkBan|banned)")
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
    private fun load(f: File) = DexFileFactory.loadDexFile(f, 34)

    private fun <T> tmp(b: ByteArray, block: (org.jf.dexlib2.iface.DexFile) -> T): T {
        val f = File.createTempFile("ge", ".dex")
        try { f.writeBytes(b); return block(load(f)) } finally { f.delete() }
    }

    fun classes(b: ByteArray): List<String> = tmp(b) { d -> d.classes.map { it.type } }

    fun loaders(b: ByteArray): List<String> = tmp(b) { d ->
        val out = mutableListOf<String>()
        d.classes.forEach { c -> c.methods.forEach { m ->
            var pend: String? = null
            m.implementation?.instructions?.forEach { i ->
                if (i.opcode == Opcode.CONST_STRING) pend = (i.reference as? StringReference)?.string
                else if (i.opcode == Opcode.INVOKE_STATIC || i.opcode == Opcode.INVOKE_STATIC_RANGE) {
                    val r = i.reference as? MethodReference
                    if (r?.definingClass == "Ljava/lang/System;" && r.name == "loadLibrary") pend?.let { out += it }
                    pend = null
                }
            }
        } }
        out.distinct()
    }

    class Cfg(val classes: List<Regex>, val methods: List<Regex>, val force: String?, val loaders: Set<String>, val replace: String?)

    fun patch(b: ByteArray, cfg: Cfg): ByteArray {
        val f = File.createTempFile("ge", ".dex")
        f.writeBytes(b)
        try {
            val file = load(f)
            val mod = object : RewriterModule() {
                override fun getMethodRewriter(rw: Rewriters): MethodRewriter = object : MethodRewriter(rw) {
                    override fun rewriteMethod(m: Method): Method {
                        val base = super.rewrite
