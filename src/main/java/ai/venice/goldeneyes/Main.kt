package ai.venice.goldeneyes

import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import com.android.apksig.ApkVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.DexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.io.FileDataStore
import org.jf.dexlib2.writer.pool.DexPool
import java.io.BufferedInputStream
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
import java.util.zip.ZipInputStream

private const val GADGET = "unityext"
private const val GADGET_FILE = "lib/arm64-v8a/lib$GADGET.so"
private const val CFG_FILE = "lib/arm64-v8a/lib$GADGET.config.so"
private const val SCRIPT_FILE = "lib/arm64-v8a/libhook.so"
private const val ATTR_EXTRACT = 0x010104ea
private const val ATTR_VERSION_CODE = 0x0101021b
private const val TYPE_INT_BOOLEAN = 0x12
private const val TYPE_INT_DEC = 0x10
private const val MAX_APK = 2L * 1024 * 1024 * 1024
private const val BLOCK_V2 = 0x7109871a
private const val BLOCK_V3: Int = -262969152 // 0xf05368c0, overflows Int as a literal
private const val PLAY = "com.android.vending"
private const val MIN_SDK = 29

private const val ARM_EARLY = 0
private const val ARM_NORMAL = 15_000
private const val ARM_LATE = 60_000

private const val BUF = 1 shl 16
private const val GP_FLAGS = 0x0800

private val ACTIVITY_BASES = setOf(
    "Landroid/app/Activity;",
    "Landroid/app/ListActivity;",
    "Landroid/app/ExpandableListActivity;",
    "Landroid/app/NativeActivity;",
    "Landroidx/activity/ComponentActivity;",
    "Landroidx/fragment/app/FragmentActivity;",
    "Landroidx/appcompat/app/AppCompatActivity;",
    "Lcom/unity3d/player/UnityPlayerActivity;"
)

private val APPLICATION_BASES = setOf("Landroid/app/Application;")

private val Grey900 = Color(0xFF141414)
private val Grey800 = Color(0xFF242424)
private val Grey700 = Color(0xFF303030)
private val Muted = Color(0xFF8A8A8A)
private val Ink = Color(0xFFEDEDED)
private val Gold = Color(0xFFD4AF37)
private val Bad = Color(0xFFCF6679)

object Log {
    private val _l = MutableStateFlow<List<String>>(emptyList())
    val lines = _l
    fun d(m: String) { _l.value = (_l.value + m).takeLast(300) }
    fun clear() { _l.value = emptyList() }
}

data class Target(val pkg: String, val label: String, val apk: String)
data class Options(val target: Target, val script: String, val live: Boolean, val guard: Boolean, val delay: Int)

enum class Stage(val label: String) {
    PREPARE("reading the apk"),
    MANIFEST("patching manifest"),
    DEX("injecting the loader"),
    LIB("embedding the gadget"),
    BUILD("rebuilding the apk"),
    SIGN("signing"),
    VERIFY("checking the signature"),
    SAVE("saving"),
    DONE("done")
}

data class Progress(val stage: Stage, val fraction: Float, val note: String = "")

private fun copyStream(i: InputStream, f: File): Long {
    val buf = ByteArray(BUF)
    var t = 0L
    f.outputStream().use { o ->
        while (true) {
            val n = i.read(buf)
            if (n <= 0) break
            o.write(buf, 0, n)
            t += n
        }
    }
    return t
}

private fun hexToBytes(h: String): ByteArray? = runCatching {
    h.trim().chunked(2).map { c -> c.toInt(16).toByte() }.toByteArray()
}.getOrNull()

/** true when the installed package is one of our builds, whether the guard masks the cert or not */
fun patchedInstalled(ctx: Context, pkg: String): Boolean = runCatching {
    val want = ArrayList<ByteArray>()
    runCatching { want += File(ctx.filesDir, "ge.crt").readBytes() }
    runCatching { hexToBytes(File(ctx.filesDir, "origcert.hex").readText())?.let { want += it } }
    if (want.isEmpty()) {
        return@runCatching false
    }
    val pi = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
    val got = pi.signatures?.firstOrNull()?.toByteArray() ?: return@runCatching false
    want.any { it.contentEquals(got) }
}.getOrDefault(false)

// ---------------------------------------------------------------- axml

object Axml {
    private fun i16(b: ByteArray, o: Int): Int =
        if (o >= 0 && o + 2 <= b.size)
            ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        else -1

    private fun i32(b: ByteArray, o: Int): Int =
        if (o >= 0 && o + 4 <= b.size)
            ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int
        else -1

    private fun setAttr(b: ByteArray, j: Int, type: Int, data: Int) {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(j + 8, -1)
        bb.putShort(j + 12, 8.toShort())
        b[j + 14] = 0
        b[j + 15] = type.toByte()
        bb.putInt(j + 16, data)
    }

    private fun poolAt(b: ByteArray): Pair<Int, List<String>>? {
        if (b.size < 40) {
            return null
        }
        if (i16(b, 0) != 0x0003) {
            return null
        }
        val off = 8
        if (i16(b, off) != 0x0001) {
            return null
        }
        val hdr = i16(b, off + 2)
        val size = i32(b, off + 4)
        val count = i32(b, off + 8)
        if (hdr <= 0 || size <= 0 || count <= 0 || count > 400_000) {
            return null
        }
        if (hdr + count * 4 > size) {
            return null
        }
        val flags = i32(b, off + 16)
        val start = i32(b, off + 20)
        if (start < 0) {
            return null
        }
        val utf8 = flags and 0x100 != 0
        val out = ArrayList<String>(count)
        for (k in 0 until count) {
            val p = off + start + i32(b, off + hdr + k * 4)
            if (p < 0 || p + 2 > b.size) {
                out += ""
                continue
            }
            runCatching {
                if (utf8) {
                    var i = p
                    var len = b[i].toInt() and 0xFF
                    if (len and 0x80 != 0) {
                        if (i + 1 >= b.size) {
                            out += ""
                            return@runCatching
                        }
                        len = ((len and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
                        i += 2
                    } else {
                        i += 1
                    }
                    if (i >= b.size) {
                        out += ""
                        return@runCatching
                    }
                    var bl = b[i].toInt() and 0xFF
                    if (bl and 0x80 != 0) {
                        if (i + 1 >= b.size) {
                            out += ""
                            return@runCatching
                        }
                        bl = ((bl and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
                        i += 2
                    } else {
                        i += 1
                    }
                    if (i + bl > b.size) {
                        out += ""
                        return@runCatching
                    }
                    out += String(b, i, bl, Charsets.UTF_8)
                } else {
                    val len = i16(b, p)
                    if (len < 0 || p + 2 + len * 2 > b.size) {
                        out += ""
                        return@runCatching
                    }
                    out += String(b, p + 2, len * 2, Charsets.UTF_16LE)
                }
            }.onFailure { out += "" }
        }
        val list: List<String> = out
        return Pair(off, list)
    }

    fun patch(b: ByteArray): Pair<ByteArray, List<String>> {
        val notes = ArrayList<String>()
        val pool = poolAt(b) ?: return Pair(b, listOf("manifest string pool unreadable, left as is"))
        val (poolOff, strings) = pool
        val poolSize = i32(b, poolOff + 4)
        val poolEnd = poolOff + poolSize
        if (poolSize <= 0 || poolEnd > b.size) {
            return Pair(b, listOf("manifest pool malformed, left as is"))
        }

        val out = b.copyOf()
        var map: IntArray? = null
        var sawApplication = false
        var flipped = false
        var bumped = false
        var i = poolEnd
        while (i + 8 <= out.size) {
            val type = i16(out, i)
            val size = i32(out, i + 4)
            if (type < 0 || size <= 0 || i + size > out.size) {
                break
            }
            if (type == 0x0180) {
                val n = (size - 8) / 4
                if (n > 0) {
                    map = IntArray(n) { k -> i32(out, i + 8 + k * 4) }
                }
            } else if (type == 0x0002) {
                val el = strings.getOrNull(i32(out, i + 20)) ?: ""
                if (el == "application") {
                    sawApplication = true
                }
                val astart = i16(out, i + 24).let { if (it < 0) 20 else it }
                val asize = i16(out, i + 26).let { if (it < 20) 20 else it }
                val acount = i16(out, i + 28).let { if (it < 0) 0 else it }
                var j = i + 16 + astart
                for (k in 0 until acount) {
                    if (j + 20 > out.size) {
                        break
                    }
                    val idx = i32(out, j + 4)
                    val m = map
                    val id = if (m != null && idx >= 0 && idx < m.size) m[idx] else 0
                    val name = strings.getOrNull(idx) ?: ""

                    if (el == "application" && !flipped &&
                        (id == ATTR_EXTRACT || name == "extractNativeLibs")
                    ) {
                        setAttr(out, j, TYPE_INT_BOOLEAN, -1)
                        flipped = true
                        notes += "extractNativeLibs forced to true"
                    }

                    if (el == "manifest" && !bumped &&
                        (id == ATTR_VERSION_CODE || name == "versionCode")
                    ) {
                        val cur = i32(out, j + 16)
                        if (cur in 0..2_000_000_000) {
                            setAttr(out, j, TYPE_INT_DEC, cur + 1)
                            bumped = true
                            notes += "versionCode $cur bumped to ${cur + 1}"
                        }
                    }
                    j += asize
                }
            }
            i += size
        }
        if (!flipped) {
            if (sawApplication) {
                notes += "extractNativeLibs was not present, libs stay uncompressed but 4K aligned"
            } else {
                notes += "no application element found, manifest untouched"
            }
        }
        if (!bumped) {
            notes += "versionCode not bumped"
        }
        val list: List<String> = notes
        return Pair(out, list)
    }
}

// ---------------------------------------------------------------- dex

object Dex {
    private fun load(f: File): DexFile = DexFileFactory.loadDexFile(f, Opcodes.forApi(34))

    private fun already(m: Method, lib: String): Boolean {
        val impl = m.implementation ?: return false
        for (ins in impl.instructions) {
            if (ins !is ReferenceInstruction) {
                continue
            }
            val op = ins.opcode
            if (op != Opcode.CONST_STRING && op != Opcode.CONST_STRING_JUMBO) {
                continue
            }
            val ref = ins.reference
            if (ref is StringReference && ref.string == lib) {
                return true
            }
        }
        return false
    }

    private fun descends(type: String, supers: Map<String, String>, targets: Set<String>): Boolean {
        var t: String = type
        var n = 0
        val seen = HashSet<String>()
        while (n < 64 && seen.add(t)) {
            if (targets.contains(t)) {
                return true
            }
            val next: String? = supers[t]
            if (next == null) {
                return false
            }
            t = next
            n++
        }
        return false
    }

    private fun snap(starts: IntArray, last: Int, addr: Int): Int {
        var lo = 0
        var hi = last
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= addr) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        return lo
    }

    private fun move(starts: IntArray, shift: IntArray, last: Int, addr: Int): Int {
        val i = snap(starts, last, addr)
        return starts[i] + shift[i]
    }

    private fun isDirect(m: Method): Boolean {
        val f = m.accessFlags
        return f and AccessFlags.STATIC.value != 0 ||
            f and AccessFlags.PRIVATE.value != 0 ||
            f and AccessFlags.CONSTRUCTOR.value != 0
    }

    fun injectLoad(inFile: File, outFile: File, lib: String, late: Boolean): Int {
        var hits = 0
        val dex: DexFile = load(inFile)
        val supers = HashMap<String, String>()
        for (c in dex.classes) {
            val sc: String? = c.superclass
            if (sc != null) {
                supers[c.type] = sc
            }
        }

        val pool = DexPool(Opcodes.forApi(34))
        for (c in dex.classes) {
            val act: Boolean = c.type.endsWith("Activity;") || descends(c.type, supers, ACTIVITY_BASES)
            val app: Boolean = c.type.endsWith("Application;") || descends(c.type, supers, APPLICATION_BASES)
            if (!act && !app) {
                pool.internClass(c)
                continue
            }

            val methods = ArrayList<Method>()
            for (m in c.methods) {
                val impl: MethodImplementation? = m.implementation
                if (impl == null || already(m, lib)) {
                    methods.add(m)
                    continue
                }
                val wanted: Boolean
                if (act) {
                    wanted = m.name == "onCreate" || m.name == "onStart" || m.name == "onResume"
                } else {
                    wanted = m.name == "onCreate" || m.name == "attachBaseContext" || m.name == "<clinit>"
                }
                if (!wanted) {
                    methods.add(m)
                    continue
                }

                val reg: Int = impl.registerCount
                if (reg > 0xFFFC) {
                    methods.add(m)
                    continue
                }
                val grow = 2
                val slot = reg

                val ref = ImmutableMethodReference(
                    "Ljava/lang/System;", "loadLibrary",
                    listOf("Ljava/lang/String;"), "V"
                )
                val injected = ArrayList<Instruction>(2)
                injected.add(
                    ImmutableInstruction21c(Opcode.CONST_STRING, slot, ImmutableStringReference(lib))
                )
                if (slot > 15) {
                    injected.add(ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, slot, 1, ref))
                } else {
                    injected.add(
                        ImmutableInstruction35c(Opcode.INVOKE_STATIC, 1, slot, 0, 0, 0, 0, ref)
                    )
                }
                var units: Int = 0
                for (ins in injected) {
                    units += ins.codeUnits
                }

                val original: List<Instruction> = impl.instructions.toList()

                val points = ArrayList<Int>()
                if (late) {
                    for (i in original.indices) {
                        if (original[i].opcode == Opcode.RETURN_VOID) {
                            points.add(i)
                        }
                    }
                }
                if (points.isEmpty()) {
                    points.add(0)
                }

                val body = ArrayList<Instruction>(original.size + points.size * 2)
                var p = 0
                for (i in original.indices) {
                    while (p < points.size && points[p] == i) {
                        body.addAll(injected)
                        p++
                    }
                    body.add(original[i])
                }
                while (p < points.size) {
                    body.addAll(injected)
                    p++
                }

                val blocks = ArrayList<ImmutableTryBlock>()
                if (impl.tryBlocks.isNotEmpty()) {
                    val last: Int = original.size
                    val starts = IntArray(last + 1)
                    var cursor = 0
                    for (i in original.indices) {
                        starts[i] = cursor
                        cursor += original[i].codeUnits
                    }
                    starts[last] = cursor

                    val shift = IntArray(last + 1)
                    var count = 0
                    var k = 0
                    for (i in 0..last) {
                        while (k < points.size && points[k] == i) {
                            count++
                            k++
                        }
                        shift[i] = count * units
                    }

                    for (block in impl.tryBlocks) {
                        val s: Int = move(starts, shift, last, block.startCodeAddress)
                        val e: Int = move(starts, shift, last, block.startCodeAddress + block.codeUnitCount)
                        if (e <= s) {
                            continue
                        }
                        val handlers = ArrayList<ImmutableExceptionHandler>()
                        for (h in block.exceptionHandlers) {
                            val at: Int = move(starts, shift, last, h.handlerCodeAddress)
                            handlers.add(ImmutableExceptionHandler(h.exceptionType, at))
                        }
                        blocks.add(ImmutableTryBlock(s, e - s, handlers))
                    }
                }

                val built: ImmutableMethodImplementation =
                    ImmutableMethodImplementation(reg + grow, body, blocks, null)

                methods.add(
                    ImmutableMethod(
                        m.definingClass, m.name, m.parameters, m.returnType, m.accessFlags,
                        m.annotations, m.hiddenApiRestrictions, built
                    )
                )
                hits++
            }

            val direct = java.util.TreeSet<Method>()
            val virtual = java.util.TreeSet<Method>()
            for (m in methods) {
                if (isDirect(m)) direct.add(m) else virtual.add(m)
            }
            val rebuilt: ClassDef = object : ClassDef by c {
                override fun getMethods(): MutableSet<out Method> = (direct + virtual).toMutableSet()
                override fun getDirectMethods(): MutableSet<out Method> = direct
                override fun getVirtualMethods(): MutableSet<out Method> = virtual
            }
            pool.internClass(rebuilt)
        }

        if (hits == 0) {
            return 0
        }
        pool.writeTo(FileDataStore(outFile))
        return hits
    }
}

// ---------------------------------------------------------------- der

object Der {
    fun wrap(tag: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(tag)
        if (body.size < 0x80) {
            o.write(body.size)
        } else {
            var v = body.size
            val st = ArrayList<Int>()
            while (v > 0) {
                st.add(v and 0xFF)
                v = v shr 8
            }
            o.write(0x80 or st.size)
            for (k in st.indices.reversed()) {
                o.write(st[k])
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
    fun bitString(b: ByteArray) = wrap(0x03, byteArrayOf(0) + b)
    fun nullValue() = byteArrayOf(0x05, 0x00)
    fun explicit(n: Int, body: ByteArray) = wrap(0xA0 + n, body)
    fun utcTime(s: String) = wrap(0x17, s.toByteArray(Charsets.US_ASCII))

    fun int(v: BigInteger): ByteArray {
        var b = v.toByteArray()
        if (b.size > 1 && b[0] == 0.toByte() && b[1].toInt() and 0x80 == 0) {
            b = b.copyOfRange(1, b.size)
        }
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
            while (v > 0) {
                st.add((v and 0x7F) or 0x80)
                v = v shr 7
            }
            for (x in st.indices.reversed()) {
                o.write(st[x])
            }
        }
        return wrap(0x06, o.toByteArray())
    }

    fun tlvLen(b: ByteArray, p: Int): Int {
        if (p < 0 || p + 2 > b.size) {
            return -1
        }
        var i = p + 1
        var len = b[i].toInt() and 0xFF
        if (len and 0x80 != 0) {
            val n = len and 0x7F
            if (n <= 0 || n > 3 || i + 1 + n > b.size) {
                return -1
            }
            len = 0
            for (k in 0 until n) {
                len = (len shl 8) or (b[i + 1 + k].toInt() and 0xFF)
            }
            i += n
        }
        val total = i + 1 - p + len
        return if (p + total <= b.size) total else -1
    }
}

// ---------------------------------------------------------------- signer

class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")
    private val vf = File(ctx.filesDir, "ge.keyver")

    private fun valid(priv: RSAPrivateKey, certBytes: ByteArray): Boolean = runCatching {
        val c = certOf(certBytes)
        val pub = c.publicKey as java.security.interfaces.RSAPublicKey
        val crt = priv as RSAPrivateCrtKey
        if (pub.modulus != crt.modulus) {
            return false
        }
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
                if (valid(priv, cert)) {
                    return Triple(priv, cert, spki(priv))
                }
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
        CertificateFactory.getInstance("X.509")
            .generateCertificate(der.inputStream()) as X509Certificate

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
            Der.set(Der.seq(Der.oid(2, 5, 4, 3), Der.octet("GoldenEyes".toByteArray()))),
            Der.set(Der.seq(Der.oid(2, 5, 4, 6), Der.octet("GE".toByteArray())))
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

// ---------------------------------------------------------------- original cert

fun originalCert(apk: File): ByteArray? =
    signingBlockCert(apk, BLOCK_V2) ?: signingBlockCert(apk, BLOCK_V3) ?: v1Cert(apk)

private fun v1Cert(apk: File): ByteArray? = runCatching {
    ZipFile(apk).use { z ->
        val e = z.entries().toList().firstOrNull {
            val n: String = it.name
            n.startsWith("META-INF/") && !n.substring(9).contains('/') &&
                (n.endsWith(".RSA", true) || n.endsWith(".DSA", true) || n.endsWith(".EC", true))
        } ?: return@runCatching null
        val bytes: ByteArray = z.getInputStream(e).use { it.readBytes() }
        CertificateFactory.getInstance("X.509")
            .generateCertificates(bytes.inputStream()).firstOrNull()?.encoded
    }
}.getOrNull()

private fun signingBlockCert(apk: File, blockId: Int): ByteArray? = runCatching {
    val raf = RandomAccessFile(apk, "r")
    try {
        val len: Int = raf.length().toInt()
        val tailSize: Int = minOf(len, 66_000)
        val tail = ByteArray(tailSize)
        raf.seek((len - tailSize).toLong())
        raf.readFully(tail)
        val eocd = eocdOf(tail) ?: return@runCatching null
        val cdOff: Int = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (cdOff < 24 || cdOff > len) {
            return@runCatching null
        }
        val foot = ByteArray(24)
        raf.seek((cdOff - 24).toLong())
        raf.readFully(foot)
        if (String(foot, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") {
            return@runCatching null
        }
        val size: Long = ByteBuffer.wrap(foot, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val start: Int = cdOff - 8 - size.toInt()
        if (start < 0 || cdOff - start > len) {
            return@runCatching null
        }
        val blk = ByteArray(cdOff - start)
        raf.seek(start.toLong())
        raf.readFully(blk)

        fun i32(o: Int): Int {
            if (o >= 0 && o + 4 <= blk.size) {
                return ByteBuffer.wrap(blk, o, 4).order(ByteOrder.LITTLE_ENDIAN).int
            }
            return -1
        }

        var p = 8
        while (p + 12 <= blk.size - 24) {
            val pairLen: Int = ByteBuffer.wrap(blk, p, 8).order(ByteOrder.LITTLE_ENDIAN).long.toInt()
            if (pairLen <= 4) {
                break
            }
            if (i32(p + 8) == blockId) {
                var q = p + 12
                val signersLen: Int = i32(q)
                if (signersLen <= 0) {
                    return@runCatching null
                }
                q += 4
                val signerLen: Int = i32(q)
                if (signerLen <= 0) {
                    return@runCatching null
                }
                q += 4
                val signedLen: Int = i32(q)
                if (signedLen <= 0) {
                    return@runCatching null
                }
                q += 4
                val digestsLen: Int = i32(q)
                if (digestsLen < 0) {
                    return@runCatching null
                }
                q += 4 + digestsLen
                val certsLen: Int = i32(q)
                if (certsLen <= 0) {
                    return@runCatching null
                }
                q += 4
                val certLen: Int = i32(q)
                if (certLen <= 0) {
                    return@runCatching null
                }
                q += 4
                if (q + certLen > blk.size) {
                    return@runCatching null
                }
                return@runCatching blk.copyOfRange(q, q + certLen)
            } else {
                p += 8 + pairLen
            }
        }
        null
    } finally {
        raf.close()
    }
}.getOrNull()

private fun eocdOf(tail: ByteArray): Int? {
    if (tail.size < 22) {
        return null
    }
    for (i in tail.size - 22 downTo 0) {
        if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
            tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
        ) {
            val c = ByteBuffer.wrap(tail, i + 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            if (i + 22 + c == tail.size) {
                return i
            }
        }
    }
    return null
}

fun certSubject(cert: ByteArray): ByteArray? = runCatching {
    if (cert.size < 16) {
        return@runCatching null
    }
    val seqLen = Der.tlvLen(cert, 0)
    if (seqLen < 0) {
        return@runCatching null
    }
    var p = 2
    if (cert[1].toInt() and 0x80 != 0) {
        p += cert[1].toInt() and 0x7F
    }
    val tbs = Der.tlvLen(cert, p)
    if (tbs < 0) {
        return@runCatching null
    }
    var q = p + 2
    if (cert[p + 1].toInt() and 0x80 != 0) {
        q += cert[p + 1].toInt() and 0x7F
    }
    if (q < cert.size && cert[q] == 0xA0.toByte()) {
        val l = Der.tlvLen(cert, q)
        if (l < 0) {
            return@runCatching null
        }
        q += l
    }
    var step = 0
    while (step < 4) {
        val l = Der.tlvLen(cert, q)
        if (l < 0) {
            return@runCatching null
        }
        q += l
        step++
    }
    val sl = Der.tlvLen(cert, q)
    if (sl < 0) {
        return@runCatching null
    }
    cert.copyOfRange(q, q + sl)
}.getOrNull()

fun hasV2(apk: File): Boolean = runCatching {
    val raf = RandomAccessFile(apk, "r")
    try {
        val len: Int = raf.length().toInt()
        val tailSize: Int = minOf(len, 66_000)
        val tail = ByteArray(tailSize)
        raf.seek((len - tailSize).toLong())
        raf.readFully(tail)
        val eocd = eocdOf(tail) ?: return@runCatching false
        val cdOff: Int = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val idx: Int = cdOff - (len - tailSize) - 16
        if (idx < 0 || idx + 16 > tailSize) {
            return@runCatching false
        }
        String(tail, idx, 16, Charsets.US_ASCII) == "APK Sig Block 42"
    } finally {
        raf.close()
    }
}.getOrDefault(false)

// ---------------------------------------------------------------- v2 fallback

object V2 {
    private const val MAGIC = "APK Sig Block 42"
    private const val BLOCK_ID = 0x7109871a
    private const val PAD_ID = 0x42726577
    private const val DIGEST_ALG = 1 // CHUNKED_SHA256, not a signature algorithm id
    private const val SIG_ALG = 0x0103 // RSASSA-PKCS1-v1_5 with SHA-256
    private const val CHUNK = 1 shl 20

    private fun le32(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte())

    private fun le64(v: Long): ByteArray =
        ByteArray(8) { i -> ((v shr (8 * i)) and 0xFF).toByte() }

    private fun read32(b: ByteArray, o: Int): Int =
        ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int

    fun sign(file: File, key: RSAPrivateKey, cert: ByteArray, pub: ByteArray) {
        val raf = RandomAccessFile(file, "rw")
        try {
            val len = raf.length()
            val tailLen = minOf(len, 66_000L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(len - tailLen)
            raf.readFully(tail)
            val eocd = eocdOf(tail) ?: error("no end of central directory")
            val eocdAbs = (len - tailLen + eocd).toInt()
            val cdSize = read32(tail, eocd + 12)
            val cdOff = read32(tail, eocd + 16)
            require(cdOff > 0 && cdSize > 0 && cdOff.toLong() + cdSize <= eocdAbs) {
                "central directory out of range"
            }

            val sigLen = (key.modulus.bitLength() + 7) / 8
            val digestsLen = 12 + 32
            val certsLen = 4 + cert.size
            val signedBase = 24 + digestsLen + certsLen
            val signerBase = 4 + signedBase + 4 + 4 + sigLen + 4 + pub.size
            val base = 32 + 12 + 4 + signerBase
            val pad = (4096 - (base % 4096)) % 4096
            val blockLen = base + pad
            val newCdOff = cdOff + blockLen

            val patchedEocd = tail.copyOfRange(eocd, tailLen)
            ByteBuffer.wrap(patchedEocd, 16, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(newCdOff)

            val outer = MessageDigest.getInstance("SHA-256")
            fun chunk(from: Long, to: Long) {
                var p = from
                while (p < to) {
                    val n = minOf(CHUNK.toLong(), to - p).toInt()
                    val buf = ByteArray(n)
                    raf.seek(p)
                    raf.readFully(buf)
                    val h = MessageDigest.getInstance("SHA-256")
                    h.update(0xa5.toByte())
                    h.update(le32(n))
                    h.update(buf)
                    outer.update(h.digest())
                    p += n
                }
            }
            fun chunkBytes(buf: ByteArray) {
                var p = 0
                while (p < buf.size) {
                    val n = minOf(CHUNK, buf.size - p)
                    val h = MessageDigest.getInstance("SHA-256")
                    h.update(0xa5.toByte())
                    h.update(le32(n))
                    h.update(buf, p, n)
                    outer.update(h.digest())
                    p += n
                }
            }
            chunk(0L, cdOff.toLong())
            chunk(cdOff.toLong(), cdOff.toLong() + cdSize)
            chunkBytes(patchedEocd)
            val digest = outer.digest()

            val digests = ByteArrayOutputStream().apply {
                write(le32(DIGEST_ALG))
                write(le32(32))
                write(digest)
            }.toByteArray()
            val certs = ByteArrayOutputStream().apply {
                write(le32(cert.size))
                write(cert)
            }.toByteArray()
            val attrs = ByteArrayOutputStream().apply {
                write(le64((12 + pad - 8).toLong()))
                write(le32(PAD_ID))
                write(ByteArray(pad))
            }.toByteArray()

            val signedData = ByteArrayOutputStream().apply {
                write(le32(digests.size))
                write(digests)
                write(le32(certs.size))
                write(certs)
                write(le32(attrs.size))
                write(attrs)
            }.toByteArray()

            val toSign = ByteArrayOutputStream().apply {
                write(le32(signedData.size))
                write(signedData)
            }.toByteArray()
            val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(toSign) }.sign()
            val signatures = ByteArrayOutputStream().apply {
                write(le32(SIG_ALG))
                write(le32(sig.size))
                write(sig)
            }.toByteArray()
            val signer = ByteArrayOutputStream().apply {
                write(le32(signedData.size))
                write(signedData)
                write(le32(signatures.size))
                write(signatures)
                write(le32(pub.size))
                write(pub)
            }.toByteArray()
            val value = ByteArrayOutputStream().apply {
                write(le32(signer.size))
                write(signer)
            }.toByteArray()
            val pair = ByteArrayOutputStream().apply {
                write(le64((4 + value.size).toLong()))
                write(le32(BLOCK_ID))
                write(value)
            }.toByteArray()

            val pairsLen = pair.size
            val cd = ByteArray(cdSize)
            raf.seek(cdOff.toLong())
            raf.readFully(cd)

            val block = ByteArrayOutputStream().apply {
                write(le64((pairsLen + 8 + 16).toLong()))
                write(pair)
                write(le64((pairsLen + 8 + 16).toLong()))
                write(MAGIC.toByteArray(Charsets.US_ASCII))
            }.toByteArray()

            raf.seek(cdOff.toLong())
            raf.write(block)
            raf.write(cd)
            raf.write(patchedEocd)
            raf.setLength(raf.filePointer)
        } finally {
            raf.close()
        }
    }
}

// ---------------------------------------------------------------- zip writer

class ZipWriter(private val out: File) {
    private val raf = RandomAccessFile(out, "rw")
    private val cd = ByteArrayOutputStream()
    private val part = File(out.absoluteFile.parentFile, out.name + ".part")
    private var count = 0
    private var pos = 0L

    private fun w(b: ByteArray) {
        raf.write(b)
        pos += b.size
    }

    private fun wFile(f: File) {
        val buf = ByteArray(BUF)
        f.inputStream().use { i ->
            while (true) {
                val n = i.read(buf)
                if (n <= 0) break
                raf.write(buf, 0, n)
                pos += n
            }
        }
    }

    private fun u16(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
    }

    private fun u32(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
        o.write((v shr 16) and 0xFF)
        o.write((v shr 24) and 0xFF)
    }

    private fun copyCrc(src: File, dst: File): Long {
        val c = CRC32()
        val buf = ByteArray(BUF)
        src.inputStream().use { i ->
            dst.outputStream().use { o ->
                while (true) {
                    val n = i.read(buf)
                    if (n <= 0) break
                    c.update(buf, 0, n)
                    o.write(buf, 0, n)
                }
            }
        }
        return c.value
    }

    private fun deflateCrc(src: File, dst: File): Long {
        val c = CRC32()
        val def = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val buf = ByteArray(BUF)
        val ob = ByteArray(BUF)
        dst.outputStream().use { o ->
            src.inputStream().use { i ->
                while (true) {
                    val n = i.read(buf)
                    if (n <= 0) break
                    c.update(buf, 0, n)
                    def.setInput(buf, 0, n)
                    while (!def.needsInput()) {
                        val m = def.deflate(ob)
                        if (m > 0) o.write(ob, 0, m)
                    }
                }
            }
            def.finish()
            while (!def.finished()) {
                val m = def.deflate(ob)
                if (m > 0) o.write(ob, 0, m)
            }
        }
        def.end()
        return c.value
    }

    fun addFile(name: String, src: File, store: Boolean, align: Int = 0) {
        val nameB = name.toByteArray(Charsets.UTF_8)
        val rawSize = src.length()
        val crc: Long
        val compSize: Long
        if (store) {
            crc = copyCrc(src, part)
            compSize = rawSize
        } else {
            crc = deflateCrc(src, part)
            compSize = part.length()
        }
        try {
            var extra = ByteArray(0)
            if (align > 0) {
                val base = pos + 30 + nameB.size
                var need = ((align - (base % align)) % align).toInt()
                if (need in 1..3) {
                    need += align
                }
                if (need >= 4) {
                    extra = ByteArray(need)
                    extra[0] = 0x35
                    extra[1] = 0xD9.toByte()
                    val l = need - 4
                    extra[2] = (l and 0xFF).toByte()
                    extra[3] = ((l shr 8) and 0xFF).toByte()
                }
            }
            val method = if (store) 0 else 8
            val off = pos
            val h = ByteArrayOutputStream()
            u32(h, 0x04034b50)
            u16(h, 20)
            u16(h, GP_FLAGS)
            u16(h, method)
            u16(h, 0)
            u16(h, 0x5C21)
            u32(h, crc.toInt())
            u32(h, compSize.toInt())
            u32(h, rawSize.toInt())
            u16(h, nameB.size)
            u16(h, extra.size)
            w(h.toByteArray())
            w(nameB)
            w(extra)
            wFile(part)

            val e = ByteArrayOutputStream()
            u32(e, 0x02014b50)
            u16(e, 20)
            u16(e, 20)
            u16(e, GP_FLAGS)
            u16(e, method)
            u16(e, 0)
            u16(e, 0x5C21)
            u32(e, crc.toInt())
            u32(e, compSize.toInt())
            u32(e, rawSize.toInt())
            u16(e, nameB.size)
            u16(e, 0)
            u16(e, 0)
            u16(e, 0)
            u16(e, 0)
            u32(e, 0)
            u32(e, off.toInt())
            e.write(nameB)
            cd.write(e.toByteArray())
            count++
        } finally {
            part.delete()
        }
    }

    fun add(name: String, data: ByteArray, store: Boolean, align: Int = 0) {
        val t = File(part.absoluteFile.parentFile, part.name + ".d")
        t.writeBytes(data)
        try {
            addFile(name, t, store, align)
        } finally {
            t.delete()
        }
    }

    fun finish() {
        require(pos < 0xFFFFFFFFL) { "zip grew past 4 GiB" }
        val cdOff = pos
        w(cd.toByteArray())
        val cdSize = (pos - cdOff).toInt()
        val e = ByteArrayOutputStream()
        u32(e, 0x06054b50)
        u16(e, 0)
        u16(e, 0)
        u16(e, count)
        u16(e, count)
        u32(e, cdSize)
        u32(e, cdOff.toInt())
        u16(e, 0)
        w(e.toByteArray())
    }

    fun close() {
        runCatching { raf.close() }
        part.delete()
    }
}

private fun isSignatureFile(name: String): Boolean {
    if (!name.startsWith("META-INF/")) {
        return false
    }
    val n = name.substring(9)
    if (n.contains('/')) {
        return false
    }
    return n.endsWith(".SF", true) || n.endsWith(".RSA", true) ||
        n.endsWith(".DSA", true) || n.endsWith(".EC", true) ||
        n.equals("MANIFEST.MF", true)
}

// ---------------------------------------------------------------- guard

fun guardScript(pkg: String, cert: ByteArray, delay: Int): String {
    val hex = cert.joinToString("") { "%02x".format(it) }
    return """
// GoldenEyes guard - generated, do not edit
const GE_PKG = "$pkg";
const GE_HEX = "$hex";
const GE_DELAY = $delay;
const GE_PLAY = "$PLAY";

function geBytes(h) {
  const n = h.length / 2, a = [];
  for (let i = 0; i < n; i++) {
    let v = parseInt(h.substr(i * 2, 2), 16);
    if (v > 127) v -= 256;
    a.push(v);
  }
  return Java.array('byte', a);
}

function geSame(a, b) {
  if (!a || !b || a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}

function geReset() {
  try { Interceptor.detachAll(); } catch (e) {}
  const t = globalThis.__geTimers || [];
  for (const x of t) { try { clearTimeout(x); clearInterval(x); } catch (e) {} }
  globalThis.__geTimers = [];
}

geReset();

if (!globalThis.__geTimerWrapped) {
  globalThis.__geTimerWrapped = true;
  const st = globalThis.setTimeout;
  const si = globalThis.setInterval;
  const track = function (id) { globalThis.__geTimers.push(id); return id; };
  globalThis.setTimeout = function (fn, ms) {
    if (typeof fn === 'string') return track(st(fn, ms));
    return track(st(function () { try { fn(); } catch (e) {} }, ms));
  };
  globalThis.setInterval = function (fn, ms) {
    return track(si(fn, ms));
  };
}

const GE_NOISE = /frida|gum-js|libhook|linjector|unityext|gadget/i;

function geScrubThreads() {
  try {
    const setname = Module.getExportByName(null, 'pthread_setname_np');
    const self = Module.getExportByName(null, 'pthread_self');
    const fSet = new NativeFunction(setname, 'int', ['pointer', 'pointer']);
    const fSelf = new NativeFunction(self, 'pointer', []);
    fSet(fSelf(), Memory.allocUtf8String('UnityGfx'));
    const map = { 'gmain': 'UnityWorker', 'pool-frida': 'UnityJob' };
    const dir = new File('/proc/self/task', 'r');
    const tids = dir.readAll().toString().split('\n').filter(Boolean);
    dir.close();
    for (const tid of tids) {
      try {
        const c = new File('/proc/self/task/' + tid + '/comm', 'r');
        const name = c.readAll().toString().trim();
        c.close();
        let target = map[name];
        if (!target && GE_NOISE.test(name)) target = 'UnityThread';
        if (target) fSet(ptr(parseInt(tid, 10)), Memory.allocUtf8String(target));
      } catch (e) {}
    }
  } catch (e) {}
}

function geScrubMaps() {
  try {
    const app = Java.use('android.app.ActivityThread').currentApplication();
    const tmp = app.getCacheDir().getAbsolutePath() + '/.gmaps';
    const openF = new NativeFunction(Module.getExportByName(null, 'open'), 'int', ['pointer', 'int', 'int']);
    const readF = new NativeFunction(Module.getExportByName(null, 'read'), 'long', ['int', 'pointer', 'ulong']);
    const writeF = new NativeFunction(Module.getExportByName(null, 'write'), 'long', ['int', 'pointer', 'ulong']);
    const closeF = new NativeFunction(Module.getExportByName(null, 'close'), 'int', ['int']);

    const src = openF(Memory.allocUtf8String('/proc/self/maps'), 0, 0);
    if (src < 0) return;
    const buf = Memory.alloc(1 << 18);
    let text = '';
    while (true) {
      const n = readF(src, buf, 1 << 18);
      if (n <= 0) break;
      text += buf.readUtf8String(n);
    }
    closeF(src);
    const kept = text.split('\n')
      .filter((l) => l && !GE_NOISE.test(l))
      .join('\n') + '\n';

    const dst = openF(Memory.allocUtf8String(tmp), 0x241, 0x1a4);
    if (dst < 0) return;
    const kb = Memory.allocUtf8String(kept);
    let n = 0;
    while (kb.add(n).readU8() !== 0) n++;
    writeF(dst, kb, n);
    closeF(dst);
    globalThis.__geMapsTmp = tmp;
  } catch (e) {}
}

function geMapsHook() {
  try {
    if (!globalThis.__geMapsTmp) return;
    const addr = Module.getExportByName(null, 'fopen');
    const raw = new NativeFunction(addr, 'pointer', ['pointer', 'pointer']);
    const closeRaw = new NativeFunction(Module.getExportByName(null, 'fclose'), 'int', ['pointer']);
    Interceptor.attach(addr, {
      onEnter(a) {
        try { this.p = a[0].isNull() ? null : a[0].readUtf8String(); } catch (e) { this.p = null; }
      },
      onLeave(ret) {
        if (globalThis.__geMapsBusy || this.p !== '/proc/self/maps') return;
        try {
          globalThis.__geMapsBusy = true;
          const orig = ret;
          geScrubMaps();
          if (!globalThis.__geMapsTmp) return;
          const f = raw(
            Memory.allocUtf8String(globalThis.__geMapsTmp),
            Memory.allocUtf8String('r')
          );
          if (f && !f.isNull()) {
            ret.replace(f);
            try { closeRaw(orig); } catch (e) {}
          }
        } catch (e) {} finally { globalThis.__geMapsBusy = false; }
      }
    });
  } catch (e) {}
}

function geArm() {
  geReset();
  geScrubThreads();
  Java.perform(() => {
    geScrubMaps();
    let orig, origBytes, origHash, origChars;
    try {
      const Sig = Java.use('android.content.pm.Signature');
      orig = Sig.${'$'}new(geBytes(GE_HEX));
      origBytes = orig.toByteArray();
      origHash = orig.hashCode();
      origChars = orig.toCharsString();

      Sig.toByteArray.implementation = function () {
        const b = this.toByteArray();
        return geSame(b, origBytes) ? origBytes : b;
      };
      Sig.hashCode.implementation = function () {
        return geSame(this.toByteArray(), origBytes) ? origHash : this.hashCode();
      };
      Sig.toCharsString.implementation = function () {
        return geSame(this.toByteArray(), origBytes) ? origChars : this.toCharsString();
      };
      Sig.equals.implementation = function (o) {
        if (geSame(this.toByteArray(), origBytes)) {
          try { return geSame(o.toByteArray(), origBytes); } catch (e) { return false; }
        }
        return this.equals(o);
      };
    } catch (e) {}

    function geNoDebug(ai) {
      try { ai.flags.value = ai.flags.value & ~0x2; } catch (e) {}
    }

    function fix(pi) {
      try {
        if (!pi) return;
        pi.signatures.value = Java.array('android.content.pm.Signature', [orig]);
      } catch (e) {}
      try {
        const SD = Java.use('android.content.pm.SigningDetails');
        const SI = Java.use('android.content.pm.SigningInfo');
        const arr = Java.array('android.content.pm.Signature', [orig]);
        const d = SD.${'$'}new(arr, 3, null, arr, 0);
        pi.signingInfo.value = SI.${'$'}new(d);
      } catch (e) {}
      try { geNoDebug(pi.applicationInfo.value); } catch (e) {}
    }

    for (const n of ['android.app.ApplicationPackageManager', 'android.content.pm.PackageManager']) {
      try {
        const PM = Java.use(n);
        PM.getPackageInfo.overload('java.lang.String', 'int').implementation = function (p, f) {
          const r = this.getPackageInfo(p, f);
          if (p === GE_PKG) fix(r);
          return r;
        };
        try {
          PM.getPackageInfo.overload('java.lang.String', 'int', 'int').implementation = function (p, f, u) {
            const r = this.getPackageInfo(p, f, u);
            if (p === GE_PKG) fix(r);
            return r;
          };
        } catch (e) {}
        try {
          PM.getPackageArchiveInfo.overload('java.lang.String', 'int').implementation = function (p, f) {
            const r = this.getPackageArchiveInfo(p, f);
            if (r && r.packageName && r.packageName.value === GE_PKG) fix(r);
            return r;
          };
        } catch (e) {}
        try {
          PM.getApplicationInfo.overload('java.lang.String', 'int').implementation = function (p, f) {
            const r = this.getApplicationInfo(p, f);
            if (p === GE_PKG) geNoDebug(r);
            return r;
          };
        } catch (e) {}
        try {
          PM.getInstallerPackageName.overload('java.lang.String').implementation = function (p) {
            if (p === GE_PKG) return GE_PLAY;
            return this.getInstallerPackageName(p);
          };
        } catch (e) {}
        try {
          PM.getInstallSourceInfo.overload('java.lang.String').implementation = function (p) {
            const r = this.getInstallSourceInfo(p);
            if (p !== GE_PKG) return r;
            try {
              const ISI = Java.use('android.content.pm.InstallSourceInfo');
              return ISI.${'$'}new(GE_PLAY, GE_PLAY, GE_PLAY);
            } catch (e) { return r; }
          };
        } catch (e) {}
      } catch (e) {}
    }

    try {
      const D = Java.use('android.os.Debug');
      D.isDebuggerConnected.implementation = function () { return false; };
      D.isDebuggerWaiting.implementation = function () { return false; };
      D.waitingForDebugger.implementation = function () { return false; };
    } catch (e) {}

    try {
      const F = Java.use('java.io.File');
      const decoys = ['/data/local/tmp/frida-server', '/data/local/tmp/re.frida.server',
        '/data/local/tmp/frida', '/data/local/tmp/frida-server-16.0.0',
        '/system/lib/libfrida-gadget.so', '/system/lib64/libfrida-gadget.so'];
      function isDecoy(p) {
        for (let i = 0; i < decoys.length; i++) if (p === decoys[i]) return true;
        return false;
      }
      F.exists.implementation = function () {
        if (isDecoy(this.getAbsolutePath())) return false;
        return this.exists();
      };
      F.isFile.implementation = function () {
        if (isDecoy(this.getAbsolutePath())) return false;
        return this.isFile();
      };
      F.length.implementation = function () {
        if (isDecoy(this.getAbsolutePath())) return 0;
        return this.length();
      };
    } catch (e) {}

    geMapsHook();
    send('[ge] armed after ' + GE_DELAY + 'ms');
  });
}

setTimeout(geArm, GE_DELAY);
""".trimIndent()
}

// ---------------------------------------------------------------- presets

fun presetDir(ctx: Context) = File(ctx.filesDir, "presets").apply { mkdirs() }

fun seedPresets(ctx: Context) {
    val d = presetDir(ctx)
    val names = runCatching { ctx.assets.list("presets")?.toList() }.getOrNull() ?: return
    for (n in names) {
        val f = File(d, n)
        if (f.exists()) {
            continue
        }
        runCatching {
            ctx.assets.open("presets/$n").use { i -> f.outputStream().use { i.copyTo(it) } }
        }
    }
}

// ---------------------------------------------------------------- live helpers

suspend fun injectScript(ctx: Context, t: Target, script: String, launch: Boolean) {
    if (!patchedInstalled(ctx, t.pkg)) {
        Log.d("${t.pkg} is the store copy - install the built apk first, then inject")
        return
    }
    val hex = runCatching { File(ctx.filesDir, "origcert.hex").readText() }.getOrNull()
    val cert = hex?.let { hexToBytes(it) }
    val body = if (cert != null) guardScript(t.pkg, cert, 0) + "\n" + script else script
    val r = Wireless.push(t.pkg, body)
    Log.d(r)
    if (launch && r.startsWith("pushed") && !Wireless.running(t.pkg)) {
        runCatching {
            val i = ctx.packageManager.getLaunchIntentForPackage(t.pkg)
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            }
        }.onFailure { Log.d("launch failed: ${it.message}") }
    }
}

// ---------------------------------------------------------------- pipeline

fun pipeline(ctx: Context, o: Options) = flow {
    val work = File(ctx.cacheDir, "ge_${System.currentTimeMillis()}").apply { mkdirs() }
    try {
        emit(Progress(Stage.PREPARE, 0.03f))
        val src = File(work, "base.apk")
        val ok = withContext(Dispatchers.IO) { runCatching { File(o.target.apk).copyTo(src, true) }.isSuccess }
        require(ok && src.length() > 0) { "cannot read ${o.target.label}" }
        require(src.length() < MAX_APK) {
            "apk is ${src.length() / (1024 * 1024)} MiB, the writer is 32-bit so 2048 MiB is the ceiling"
        }
        Log.d("Source apk copied, ${src.length() / 1024} KiB.")

        emit(Progress(Stage.MANIFEST, 0.12f))
        val manEntry = ZipFile(src).use { z -> z.getEntry("AndroidManifest.xml") }
        require(manEntry != null) { "AndroidManifest.xml is missing" }
        val man = ZipFile(src).use { z -> z.getInputStream(manEntry).use { it.readBytes() } }
        val patched = Axml.patch(man)
        val manOut = patched.first
        patched.second.forEach { Log.d(it) }

        emit(Progress(Stage.LIB, 0.18f))
        val gadgetTmp = File(work, "gadget.so")
        val got = withContext(Dispatchers.IO) {
            runCatching { ctx.assets.open("unityext.so").use { copyStream(it, gadgetTmp) } }.isSuccess
        }
        if (!got || gadgetTmp.length() == 0L) {
            error("unityext.so is missing from the build, the workflow must fetch it")
        }
        Log.d("Gadget read, ${gadgetTmp.length() / 1024} KiB.")

        val dir = "/sdcard/Android/data/${o.target.pkg}/files"
        val scriptPath = if (o.live) "$dir/ge.js" else "libhook.so"
        val cfg = """{"interaction":{"type":"script","path":"$scriptPath","on_change":"reload"},"log":{"level":"info","file":"$dir/ge.log"}}"""

        val origCert = runCatching { originalCert(src) }.getOrNull()
        if (origCert != null) {
            runCatching {
                File(ctx.filesDir, "origcert.hex")
                    .writeText(origCert.joinToString("") { "%02x".format(it) })
            }
        } else if (o.guard) {
            Log.d("Guard is on but the source cert could not be read.")
        }
        val body = if (o.guard && origCert != null) guardScript(o.target.pkg, origCert, o.delay) + "\n" + o.script
        else o.script
        runCatching { File(ctx.filesDir, "armed.js").writeText(body) }

        val unsigned = File(work, "unsigned.apk")
        val zw = ZipWriter(unsigned)
        var seq = 0
        try {
            ZipInputStream(BufferedInputStream(src.inputStream(), 1 shl 20)).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    val name = e.name
                    if (isSignatureFile(name)) {
                        zis.closeEntry()
                        continue
                    }
                    if (name == "AndroidManifest.xml") {
                        zw.add(name, manOut, false)
                        zis.closeEntry()
                        continue
                    }
                    val tmp = File(work, "e${seq++}.tmp")
                    copyStream(zis, tmp)
                    val store = name.endsWith(".so") || name == "resources.arsc"
                    zw.addFile(name, tmp, store, if (store) 4096 else 0)
                    tmp.delete()
                    zis.closeEntry()
                }
            }

            emit(Progress(Stage.DEX, 0.30f))
            val dexes = ZipFile(src).use { z ->
                z.entries().toList().map { it.name }.filter { it.matches(Regex("classes\\d*\\.dex")) }
            }
            var injected = false
            for (name in dexes) {
                val inF = File(work, "in.dex")
                ZipFile(src).use { z -> z.getInputStream(z.getEntry(name)).use { copyStream(it, inF) } }
                val outF = File(work, "out.dex")
                outF.delete()
                val res = runCatching { Dex.injectLoad(inF, outF, GADGET, o.delay > 0) }
                inF.delete()
                if (res.isFailure) {
                    Log.d("$name could not be patched: ${res.exceptionOrNull()?.message}")
                    outF.delete()
                    continue
                }
                val hits = res.getOrThrow()
                if (hits > 0) {
                    zw.addFile(name, outF, false)
                    outF.delete()
                    injected = true
                    Log.d("Loader placed at the ${if (o.delay > 0) "exit" else "start"} of $hits method(s) in $name.")
                    break
                }
                outF.delete()
            }
            require(injected) { "no Activity or Application class to hook - nothing injected" }

            emit(Progress(Stage.BUILD, 0.60f))
            zw.addFile(GADGET_FILE, gadgetTmp, true, 4096)
            zw.add(CFG_FILE, cfg.toByteArray(), true, 4096)
            zw.add(SCRIPT_FILE, body.toByteArray(), true, 4096)
            Log.d("Gadget, config and ${body.length} bytes of script embedded, arming after ${o.delay}ms.")

            zw.finish()
        } finally {
            zw.close()
        }
        Log.d("Apk rebuilt, ${unsigned.length() / 1024} KiB.")

        emit(Progress(Stage.SIGN, 0.72f))
        val signer = Signer(ctx)
        val subject = if (origCert != null) runCatching { certSubject(origCert) }.getOrNull() else null
        val id = signer.identity(subject)
        if (origCert != null) {
            val d = MessageDigest.getInstance("SHA-256").digest(origCert)
                .joinToString("") { "%02x".format(it) }
            Log.d("Original signer cert sha256 $d (kept as the subject name).")
        } else {
            Log.d("No original cert, using the built in subject.")
        }

        val signed = File(work, "signed.apk")
        var signedOk = false
        runCatching {
            val cert = signer.certOf(id.second)
            ApkSigner.Builder(listOf(ApkSigner.SignerConfig.Builder("goldeneyes", id.first, listOf(cert)).build()))
                .setInputApk(unsigned).setOutputApk(signed)
                .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
                .setMinSdkVersion(MIN_SDK).build().sign()
            signed.copyTo(unsigned, true)
            signedOk = true
            Log.d("apksig signed v1, v2 and v3.")
        }.onFailure {
            Log.d("apksig failed (${it.javaClass.simpleName}: ${it.message}), using the built in v2 signer.")
            signed.delete()
        }
        if (!signedOk) {
            runCatching { V2.sign(unsigned, id.first, id.second, id.third) }
                .onFailure { e -> Log.d("v2 signer failed: ${e.message}") }
        }
        if (hasV2(unsigned)) {
            Log.d("v2 signature block present.")
        } else {
            Log.d("no v2 block written.")
        }

        emit(Progress(Stage.VERIFY, 0.82f))
        val verdict = runCatching {
            val r = ApkVerifier.Builder(unsigned)
                .setMinCheckedPlatformVersion(MIN_SDK)
                .build().verify()
            if (r.isVerified) null
            else r.allErrors.take(4).joinToString("; ") { it.toString() }
        }.getOrElse { "verifier threw: ${it.message}" }
        val good = verdict == null
        if (good) {
            Log.d("Signature self check passed.")
        } else {
            Log.d("Signature self check FAILED: $verdict")
        }

        val pi = runCatching {
            ctx.packageManager.getPackageArchiveInfo(unsigned.absolutePath, 0)
        }.getOrNull()
        val parsed = pi?.packageName != null
        if (parsed) {
            Log.d("Package parses as ${pi?.packageName}.")
        } else {
            Log.d("Package manager could not parse the apk.")
        }

        emit(Progress(Stage.SAVE, 0.92f))
        val saved = saveDownloads(ctx, unsigned, "${o.target.pkg}-ge.apk")
        if (saved != null) {
            Log.d("Saved to Downloads.")
        } else {
            Log.d("Save to Downloads failed.")
        }

        val usable = good && parsed && saved != null
        if (usable) {
            runCatching {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(Uri.parse(saved), "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { Log.d("Installer did not open: ${it.message}") }
        } else {
            Log.d("Not opening the installer, the build did not check out.")
        }

        emit(Progress(Stage.DONE, 1f, if (usable) "verified" else "unverified"))
    } catch (t: Throwable) {
        Log.d("Failed: ${t.javaClass.simpleName}: ${t.message}")
        throw t
    } finally {
        withContext(Dispatchers.IO) { work.deleteRecursively() }
    }
}.flowOn(Dispatchers.IO)

fun saveDownloads(ctx: Context, file: File, name: String): String? = runCatching {
    val v = ContentValues()
    v.put(MediaStore.Downloads.DISPLAY_NAME, name)
    v.put(
        MediaStore.Downloads.MIME_TYPE,
        if (name.endsWith(".js")) "text/javascript" else "application/vnd.android.package-archive"
    )
    v.put(MediaStore.Downloads.IS_PENDING, 1)
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
        ?: return@runCatching null
    ctx.contentResolver.openOutputStream(uri)?.use { os -> file.inputStream().use { it.copyTo(os) } }
    v.clear()
    v.put(MediaStore.Downloads.IS_PENDING, 0)
    ctx.contentResolver.update(uri, v, null, null)
    uri.toString()
}.getOrNull()

// ---------------------------------------------------------------- ui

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
    var guard by remember { mutableStateOf(true) }
    var delay by remember { mutableStateOf(ARM_LATE) }
    var prog by remember { mutableStateOf<Progress?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var lastApk by remember { mutableStateOf<String?>(null) }
    var pairCode by remember { mutableStateOf("") }
    var pairPort by remember { mutableStateOf("") }
    val logs by Log.lines.collectAsState()
    val wst by Wireless.state.collectAsState()
    val scope = rememberCoroutineScope()
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(Unit) {
        seedPresets(ctx)
        apps = withContext(Dispatchers.IO) { listTargets(ctx) }
    }

    LaunchedEffect(scr) {
        if (scr != Scr.RUN) {
            return@LaunchedEffect
        }
        val t = target ?: return@LaunchedEffect
        err = null
        lastApk = null
        runCatching { pipeline(ctx, Options(t, script, live, guard, delay)).collect { prog = it } }
            .onFailure { err = it.message }
        scr = Scr.DONE
    }

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) {
            return@rememberLauncherForActivityResult
        }
        runCatching {
            val f = File(ctx.cacheDir, "picked.apk")
            ctx.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { i.copyTo(it) } }
            val pi = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)
            val pkg = pi?.packageName ?: "picked"
            val ai = pi?.applicationInfo
            if (ai != null) {
                ai.sourceDir = f.absolutePath
            }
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
                        if (list == null) {
                            Text("reading apps…", color = Muted, fontSize = 12.sp)
                        } else if (list.isEmpty()) {
                            Text("nothing with arm64 il2cpp found", color = Muted, fontSize = 12.sp)
                        } else {
                            list.forEach { t ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { target = t; scr = Scr.EDIT }
                                        .padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(t.label, color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    Text("arm64", color = Muted, fontSize = 10.sp)
                                }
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
                            Switch(checked = guard, onCheckedChange = { guard = it })
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("signature guard", color = Ink, fontSize = 12.sp)
                                Text("serves the original cert, hides the gadget", color = Muted, fontSize = 10.sp)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("load timing", color = Ink, fontSize = 12.sp)
                        Text(
                            when (delay) {
                                ARM_EARLY -> "early: arms the moment the game starts"
                                ARM_NORMAL -> "normal: waits 15s after the first screen"
                                else -> "late: waits a minute, past the first anti sweep"
                            },
                            color = Muted, fontSize = 10.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        Row {
                            Btn(if (delay == ARM_EARLY) "[early]" else "early") { delay = ARM_EARLY }
                            Spacer(Modifier.width(6.dp))
                            Btn(if (delay == ARM_NORMAL) "[normal]" else "normal") { delay = ARM_NORMAL }
                            Spacer(Modifier.width(6.dp))
                            Btn(if (delay == ARM_LATE) "[late]" else "late") { delay = ARM_LATE }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = live, onCheckedChange = { live = it })
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("live scripts", color = Ink, fontSize = 12.sp)
                                Text("swap scripts without rebuilding", color = Muted, fontSize = 10.sp)
                            }
                        }
                        if (live) {
                            Spacer(Modifier.height(10.dp))
                            Text("wireless debugging", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(wst.note, color = if (wst.connected) Gold else Muted, fontSize = 10.sp)
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = pairCode,
                                    onValueChange = { pairCode = it.filter(Char::isDigit).take(6) },
                                    label = { Text("code", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Gold, unfocusedBorderColor = Grey700,
                                        focusedTextColor = Ink, unfocusedTextColor = Ink,
                                        focusedLabelColor = Gold, unfocusedLabelColor = Muted
                                    )
                                )
                                Spacer(Modifier.width(6.dp))
                                OutlinedTextField(
                                    value = pairPort,
                                    onValueChange = { pairPort = it.filter(Char::isDigit) },
                                    label = { Text("port", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.width(96.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Gold, unfocusedBorderColor = Grey700,
                                        focusedTextColor = Ink, unfocusedTextColor = Ink,
                                        focusedLabelColor = Gold, unfocusedLabelColor = Muted
                                    )
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row {
                                Btn("pair") {
                                    scope.launch {
                                        if (Build.VERSION.SDK_INT >= 33) {
                                            notifPerm.launch("android.permission.POST_NOTIFICATIONS")
                                        }
                                        LiveService.start(ctx)
                                        Wireless.pair(ctx, pairCode, pairPort.toIntOrNull() ?: 0)
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Btn("connect") {
                                    scope.launch { Wireless.connect(ctx, pairPort.toIntOrNull() ?: 0) }
                                }
                                Spacer(Modifier.width(6.dp))
                                Btn("off") { Wireless.close(); LiveService.stop(ctx) }
                            }
                            Text(
                                "settings > developer > wireless debugging > pair with code. " +
                                    "type the 6 digits and the pairing port, hit pair, then connect.",
                                color = Muted, fontSize = 9.sp
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("scripts", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        presetDir(ctx).listFiles()?.sortedBy { it.name }?.forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().clickable { script = f.readText() }
                                    .padding(vertical = 6.dp)
                            ) { Text(f.name, color = Ink, fontSize = 12.sp) }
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
                                    File(presetDir(ctx), "preset-${System.currentTimeMillis() % 100000}.js")
                                        .writeText(script)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Btn("build apk") {
                                Log.clear()
                                prog = null
                                scr = Scr.RUN
                            }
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
                        val okSign = logs.any { it.startsWith("Signature self check passed") }
                        val okParse = logs.any { it.startsWith("Package parses as") }
                        val saved = logs.any { it.startsWith("Saved to Downloads") }
                        val clean = okSign && okParse && saved
                        Text(
                            when {
                                err != null -> "failed"
                                clean -> "apk built and verified"
                                else -> "apk built, but it did not check out"
                            },
                            color = if (err == null && clean) Gold else Bad,
                            fontSize = 16.sp
                        )
                        err?.let { Text(it, color = Ink, fontSize = 12.sp) }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (clean) {
                                "1. uninstall the store copy. 2. install this apk. " +
                                    "3. launch it once so the gadget arms. 4. come back and inject scripts live."
                            } else {
                                "Read the log below before installing. An apk that fails either check " +
                                    "will be rejected as invalid."
                            },
                            color = Muted, fontSize = 11.sp
                        )
                        if (clean && live) {
                            Spacer(Modifier.height(12.dp))
                            Text("live", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(wst.note, color = if (wst.connected) Gold else Muted, fontSize = 10.sp)
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                presetDir(ctx).listFiles()?.sortedBy { it.name }?.forEach { f ->
                                    Btn(f.name.removeSuffix(".js")) {
                                        scope.launch {
                                            val t = target ?: return@launch
                                            injectScript(ctx, t, f.readText(), true)
                                        }
                                    }
                                    Spacer(Modifier.width(6.dp))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row {
                                Btn("inject editor") {
                                    scope.launch {
                                        val t = target ?: return@launch
                                        injectScript(ctx, t, script, true)
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Btn("unload") {
                                    scope.launch {
                                        val t = target ?: return@launch
                                        injectScript(ctx, t, "", false)
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Btn("push + launch") {
                                    scope.launch {
                                        val t = target ?: return@launch
                                        injectScript(ctx, t, script, true)
                                    }
                                }
                            }
                            Text(
                                "the game must be the installed build, launched at least once. " +
                                    "tapping a script replaces whatever was loaded, the game keeps running.",
                                color = Muted, fontSize = 9.sp
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("log", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        logs.forEach { Text(it, color = Ink, fontSize = 10.sp) }
                        Spacer(Modifier.height(14.dp))
                        Btn("done") {
                            Wireless.close()
                            LiveService.stop(ctx)
                            scr = Scr.HOME
                            Log.clear()
                        }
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
    val res = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
    )
    val out = mutableListOf<Target>()
    for (ri in res) {
        val ai: ApplicationInfo = ri.activityInfo.applicationInfo
        if (ai.packageName == ctx.packageName) {
            continue
        }
        val apk = ai.sourceDir ?: continue
        if (!File(apk).canRead()) {
            continue
        }
        val arm = runCatching {
            ZipFile(apk).use { z -> z.getEntry("lib/arm64-v8a/libil2cpp.so") != null }
        }.getOrDefault(false)
        if (!arm) {
            continue
        }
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
