package ai.venice.goldeneyes

import android.content.Context
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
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
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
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
private const val ATTR_VERSION_CODE = 0x0101021b
private const val TYPE_INT_BOOLEAN = 0x12
private const val TYPE_INT_DEC = 0x10
private const val MAX_APK = 2L * 1024 * 1024 * 1024
private const val BLOCK_V2 = 0x7109871a
private const val BLOCK_V3: Int = -262969152
private const val PLAY = "com.android.vending"
private const val MIN_SDK = 29
private const val BUF = 1 shl 16

// Bit 3 of the general purpose flags says "a data descriptor follows the data".
// We always know the crc and both sizes before the header goes out, so the flag
// has to be clear. Leaving it set made some parsers wait for a descriptor that
// was never written.
private const val GP_FLAGS = 0x0000

private val DEX_NAME = Regex("classes\\d*\\.dex")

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

object Log {
    private val _l = MutableStateFlow<List<String>>(emptyList())
    val lines = _l
    fun d(m: String) { _l.value = (_l.value + m).takeLast(300) }
    fun clear() { _l.value = emptyList() }
}

data class Target(val pkg: String, val label: String, val apk: String, val runtime: String = "il2cpp")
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

private fun hexToBytes(h: String): ByteArray? = runCatching {
    h.trim().chunked(2).map { c -> c.toInt(16).toByte() }.toByteArray()
}.getOrNull()

fun certFile(ctx: Context, pkg: String): File = File(ctx.filesDir, "origcert-$pkg.hex")

// The cert the store copy was signed with. Per package now, with the single
// global file from 1.7 and earlier as a fallback so old installs keep working.
private fun origCertFor(ctx: Context, pkg: String): ByteArray? {
    val hex = runCatching { certFile(ctx, pkg).readText() }.getOrNull()
        ?: runCatching { File(ctx.filesDir, "origcert.hex").readText() }.getOrNull()
    return hex?.let { hexToBytes(it) }
}

// True when the installed copy carries either our cert or that package's
// original one. Uses the signing history so a rotated store key still matches.
fun patchedInstalled(ctx: Context, pkg: String): Boolean = runCatching {
    val want = ArrayList<ByteArray>()
    runCatching { want += File(ctx.filesDir, "ge.crt").readBytes() }
    origCertFor(ctx, pkg)?.let { want += it }
    if (want.isEmpty()) return@runCatching false
    val si = ctx.packageManager
        .getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        ?: return@runCatching false
    val got = ArrayList<ByteArray>()
    if (si.hasMultipleSigners()) {
        si.apkContentsSigners?.forEach { got += it.toByteArray() }
    } else {
        si.signingCertificateHistory?.forEach { got += it.toByteArray() }
    }
    got.any { g -> want.any { it.contentEquals(g) } }
}.getOrDefault(false)

// ------------------------------------------------------------------ axml
object Axml {
    class Out(val bytes: ByteArray, val ok: Boolean, val notes: List<String>)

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
            if (p < 0 || p + 2 > b.size) {
                out += ""
                continue
            }
            runCatching {
                if (utf8) {
                    var i = p
                    var len = b[i].toInt() and 0xFF
                    if (len and 0x80 != 0) {
                        if (i + 1 >= b.size) { out += ""; return@runCatching }
                        len = ((len and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
                        i += 2
                    } else {
                        i += 1
                    }
                    if (i >= b.size) { out += ""; return@runCatching }
                    var bl = b[i].toInt() and 0xFF
                    if (bl and 0x80 != 0) {
                        if (i + 1 >= b.size) { out += ""; return@runCatching }
                        bl = ((bl and 0x7F) shl 8) or (b[i + 1].toInt() and 0xFF)
                        i += 2
                    } else {
                        i += 1
                    }
                    if (i + bl > b.size) { out += ""; return@runCatching }
                    out += String(b, i, bl, Charsets.UTF_8)
                } else {
                    val len = i16(b, p)
                    if (len < 0 || p + 2 + len * 2 > b.size) { out += ""; return@runCatching }
                    out += String(b, p + 2, len * 2, Charsets.UTF_16LE)
                }
            }.onFailure { out += "" }
        }
        val list: List<String> = out
        return Pair(off, list)
    }

    fun patch(b: ByteArray): Out {
        val notes = ArrayList<String>()
        val pool = poolAt(b)
            ?: return Out(b, false, listOf("manifest string pool unreadable"))
        val (poolOff, strings) = pool
        val poolSize = i32(b, poolOff + 4)
        val poolEnd = poolOff + poolSize
        if (poolSize <= 0 || poolEnd > b.size) {
            return Out(b, false, listOf("manifest pool malformed"))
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
            if (type < 0 || size <= 0 || i + size > out.size) break
            if (type == 0x0180) {
                val n = (size - 8) / 4
                if (n > 0) map = IntArray(n) { k -> i32(out, i + 8 + k * 4) }
            } else if (type == 0x0102) {
                val el = strings.getOrNull(i32(out, i + 20)) ?: ""
                if (el == "application") sawApplication = true
                val astart = i16(out, i + 24).let { if (it < 0) 20 else it }
                val asize = i16(out, i + 26).let { if (it < 20) 20 else it }
                val acount = i16(out, i + 28).let { if (it < 0) 0 else it }
                var j = i + 16 + astart
                for (k in 0 until acount) {
                    if (j + 20 > out.size) break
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
                return Out(out, false, notes + "no application element found")
            }
        }
        if (!bumped) notes += "versionCode not bumped"
        return Out(out, true, notes)
    }
}

// ------------------------------------------------------------------ dex
object Dex {
    private fun load(f: File): DexFile = DexFileFactory.loadDexFile(f, Opcodes.forApi(34))

    private fun already(m: Method, lib: String): Boolean {
        val impl = m.implementation ?: return false
        for (ins in impl.instructions) {
            if (ins !is ReferenceInstruction) continue
            val op = ins.opcode
            if (op != Opcode.CONST_STRING && op != Opcode.CONST_STRING_JUMBO) continue
            val ref = ins.reference
            if (ref is StringReference && ref.string == lib) return true
        }
        return false
    }

    private fun descends(type: String, supers: Map<String, String>, targets: Set<String>): Boolean {
        var t: String = type
        var n = 0
        val seen = HashSet<String>()
        while (n < 64 && seen.add(t)) {
            if (targets.contains(t)) return true
            val next: String? = supers[t]
            if (next == null) return false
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
            if (starts[mid] <= addr) lo = mid else hi = mid - 1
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
            if (sc != null) supers[c.type] = sc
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
                // const-string only addresses v0..v255, so wide register sets need
                // the jumbo form or the dex will not verify.
                if (slot > 255) {
                    injected.add(
                        ImmutableInstruction31c(Opcode.CONST_STRING_JUMBO, slot, ImmutableStringReference(lib))
                    )
                } else {
                    injected.add(
                        ImmutableInstruction21c(Opcode.CONST_STRING, slot, ImmutableStringReference(lib))
                    )
                }
                if (slot > 15) {
                    injected.add(ImmutableInstruction3rc(Opcode.INVOKE_STATIC_RANGE, slot, 1, ref))
                } else {
                    injected.add(ImmutableInstruction35c(Opcode.INVOKE_STATIC, 1, slot, 0, 0, 0, 0, ref))
                }
                var units: Int = 0
                for (ins in injected) units += ins.codeUnits
                val original: List<Instruction> = impl.instructions.toList()
                val points = ArrayList<Int>()
                if (late) {
                    for (i in original.indices) {
                        if (original[i].opcode == Opcode.RETURN_VOID) points.add(i)
                    }
                }
                if (points.isEmpty()) points.add(0)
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
                        if (e <= s) continue
                        val handlers = ArrayList<ImmutableExceptionHandler>()
                        for (h in block.exceptionHandlers) {
                            val at: Int = move(starts, shift, last, h.handlerCodeAddress)
                            handlers.add(ImmutableExceptionHandler(h.exceptionType, at))
                        }
                        blocks.add(ImmutableTryBlock(s, e - s, handlers))
                    }
                }
                // Line numbers point at the old code offsets, so they are dropped
                // rather than remapped. An empty list is not the same as null here.
                val built: ImmutableMethodImplementation =
                    ImmutableMethodImplementation(reg + grow, body, blocks, emptyList())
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
        if (hits == 0) return 0
        pool.writeTo(FileDataStore(outFile))
        return hits
    }
}

// ------------------------------------------------------------------ der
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
            for (k in st.indices.reversed()) o.write(st[k])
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
            for (k in 0 until n) len = (len shl 8) or (b[i + 1 + k].toInt() and 0xFF)
            i += n
        }
        val total = i + 1 - p + len
        return if (p + total <= b.size) total else -1
    }
}

// ------------------------------------------------------------------ signer
class Signer(private val ctx: Context) {
    private val kf = File(ctx.filesDir, "ge.pk8")
    private val cf = File(ctx.filesDir, "ge.crt")
    private val vf = File(ctx.filesDir, "ge.keyver")

    private fun valid(priv: RSAPrivateKey, certBytes: ByteArray): Boolean = runCatching {
        val c = certOf(certBytes)
        val pub = c.publicKey as java.security.interfaces.RSAPublicKey
        val crt = priv as RSAPrivateCrtKey
        if (pub.modulus != crt.modulus) return false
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

// ------------------------------------------------------------------ original cert
fun originalCert(apk: File): ByteArray? =
    signingBlockCert(apk, BLOCK_V2) ?: signingBlockCert(apk, BLOCK_V3) ?: v1Cert(apk)

private fun v1Cert(apk: File): ByteArray? = runCatching {
    ZipFile(apk).use { z ->
        val all = ArrayList<java.util.zip.ZipEntry>()
        val it = z.entries()
        while (it.hasMoreElements()) all.add(it.nextElement())
        val e = all.firstOrNull {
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
        if (cdOff < 24 || cdOff > len) return@runCatching null
        val foot = ByteArray(24)
        raf.seek((cdOff - 24).toLong())
        raf.readFully(foot)
        if (String(foot, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") return@runCatching null
        val size: Long = ByteBuffer.wrap(foot, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val start: Int = cdOff - 8 - size.toInt()
        if (start < 0 || cdOff - start > len) return@runCatching null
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
            if (pairLen <= 4) break
            if (i32(p + 8) == blockId) {
                var q = p + 12
                val signersLen: Int = i32(q)
                if (signersLen <= 0) return@runCatching null
                q += 4
                val signerLen: Int = i32(q)
                if (signerLen <= 0) return@runCatching null
                q += 4
                val signedLen: Int = i32(q)
                if (signedLen <= 0) return@runCatching null
                q += 4
                val digestsLen: Int = i32(q)
                if (digestsLen < 0) return@runCatching null
                q += 4 + digestsLen
                val certsLen: Int = i32(q)
                if (certsLen <= 0) return@runCatching null
                q += 4
                val certLen: Int = i32(q)
                if (certLen <= 0) return@runCatching null
                q += 4
                if (q + certLen > blk.size) return@runCatching null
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
    if (tail.size < 22) return null
    for (i in tail.size - 22 downTo 0) {
        if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
            tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
        ) {
            val c = ByteBuffer.wrap(tail, i + 20, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            if (i + 22 + c == tail.size) return i
        }
    }
    return null
}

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
    if (q < cert.size && cert[q] == 0xA0.toByte()) {
        val l = Der.tlvLen(cert, q)
        if (l < 0) return@runCatching null
        q += l
    }
    var step = 0
    while (step < 4) {
        val l = Der.tlvLen(cert, q)
        if (l < 0) return@runCatching null
        q += l
        step++
    }
    val sl = Der.tlvLen(cert, q)
    if (sl < 0) return@runCatching null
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
        if (idx < 0 || idx + 16 > tailSize) return@runCatching false
        String(tail, idx, 16, Charsets.US_ASCII) == "APK Sig Block 42"
    } finally {
        raf.close()
    }
}.getOrDefault(false)

// ------------------------------------------------------------------ zip writer
class ZipWriter(private val out: File) {
    private val raf = RandomAccessFile(out, "rw").apply { setLength(0) }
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
                if (need in 1..3) need += align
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
    if (!name.startsWith("META-INF/")) return false
    val n = name.substring(9)
    if (n.contains('/')) return false
    return n.endsWith(".SF", true) || n.endsWith(".RSA", true) ||
        n.endsWith(".DSA", true) || n.endsWith(".EC", true) ||
        n.equals("MANIFEST.MF", true)
}

// ------------------------------------------------------------------ guard
fun guardScript(pkg: String, cert: ByteArray, delay: Int): String {
    val hex = cert.joinToString("") { "%02x".format(it) }
    return """
// GoldenEyes guard - generated, do not edit
const GE_PKG = "$pkg";
const GE_HEX = "$hex";
const GE_DELAY = $delay;
const GE_PLAY = "$PLAY";
const GE_NOISE = /frida|gum-js|linjector|unityext|gadget|libhook/i;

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

function geScrubThreads() {
  try {
    const self = Module.getExportByName(null, 'pthread_self');
    const setName = Module.getExportByName(null, 'pthread_setname_np');
    const fSelf = new NativeFunction(self, 'pointer', []);
    const fSet = new NativeFunction(setName, 'int', ['pointer', 'pointer']);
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
        if (!target) continue;
        const nf = new File('/proc/self/task/' + tid + '/comm', 'w');
        nf.write(target + '\n');
        nf.flush();
        nf.close();
      } catch (e) {}
    }
  } catch (e) {}
}

function geScrubMaps() {
  try {
    const src = new File('/proc/self/maps', 'r');
    const text = src.readAll().toString();
    src.close();
    const keep = text.split('\n').filter(function (line) {
      return line.length > 0 && !GE_NOISE.test(line);
    }).join('\n') + '\n';
    const dst = new File('/data/local/tmp/.gm', 'w');
    dst.write(keep);
    dst.flush();
    dst.close();
    const open = Module.getExportByName(null, 'open');
    const fOpen = new NativeFunction(open, 'int', ['pointer', 'int']);
    Interceptor.replace(open, new NativeCallback(function (path, flags) {
      try {
        if (path !== null) {
          const p = path.readUtf8String();
          if (p === '/proc/self/maps') {
            const fd = fOpen(Memory.allocUtf8String('/data/local/tmp/.gm'), flags);
            if (fd >= 0) return fd;
          }
        }
      } catch (e) {}
      return fOpen(path, flags);
    }, 'int', ['pointer', 'int']));
  } catch (e) {}
}

function geCertOk() {
  try {
    if (GE_HEX.length < 32) return true;
    const ActivityThread = Java.use('android.app.ActivityThread');
    const app = ActivityThread.currentApplication();
    if (app === null) return true;
    const pm = app.getPackageManager();
    const info = pm.getPackageInfo(GE_PKG, 0x08000000);
    const si = info.signingInfo.value;
    const want = geBytes(GE_HEX);
    const got = [];
    if (si.hasMultipleSigners()) {
      const arr = si.getApkContentsSigners();
      for (let i = 0; i < arr.length; i++) got.push(arr[i].toByteArray());
    } else {
      const hist = si.getSigningCertificateHistory();
      for (let i = 0; i < hist.length; i++) got.push(hist[i].toByteArray());
    }
    for (const g of got) if (geSame(want, g)) return true;
    return false;
  } catch (e) {
    return true;
  }
}

function geCheck() {
  try {
    if (!geCertOk()) console.log('[ge] signature does not match the store copy');
  } catch (e) {}
}

geScrubThreads();
geScrubMaps();
if (GE_DELAY > 0) setTimeout(geCheck, GE_DELAY); else geCheck();
""".trimIndent()
}

// ------------------------------------------------------------------ save
// Writes into the public Download folder. The bytes have to go into the stream
// the resolver hands back; the row is dropped again if the write fails so no
// empty apk is left behind.
private fun saveToDownloads(ctx: Context, name: String, from: File): String {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
    }
    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: return "could not reach the download folder"
    try {
        val sink = ctx.contentResolver.openOutputStream(uri)
            ?: error("could not open the download folder")
        sink.use { o -> from.inputStream().use { i -> i.copyTo(o) } }
    } catch (t: Throwable) {
        runCatching { ctx.contentResolver.delete(uri, null, null) }
        throw t
    }
    return uri.toString()
}

// ------------------------------------------------------------------ pipeline
fun pipeline(ctx: Context, o: Options): Flow<Progress> = flow {
    val pkg = o.target.pkg
    val src = File(o.target.apk)
    val work = File(ctx.cacheDir, "ge")
    work.deleteRecursively()
    work.mkdirs()
    try {
        emit(Progress(Stage.PREPARE, 0.02f, "reading ${o.target.label}"))
        if (!src.canRead()) throw IllegalStateException("the apk cannot be read, is the game still installed?")
        if (src.length() > MAX_APK) throw IllegalStateException("the apk is larger than 2 GiB")

        // an earlier run leaves its copy behind, and the cache is not cleaned for us
        runCatching {
            ctx.cacheDir.listFiles { f -> f.name.startsWith("ge-") && f.name.endsWith(".apk") }
                ?.forEach { it.delete() }
        }

        val orig = originalCert(src)
        if (orig == null) {
            emit(Progress(Stage.PREPARE, 0.04f, "no store signature found, the guard will have nothing to match"))
        } else {
            certFile(ctx, pkg).writeText(orig.joinToString("") { "%02x".format(it) })
            emit(Progress(Stage.PREPARE, 0.05f, "kept the store certificate"))
        }
        if (patchedInstalled(ctx, pkg)) {
            emit(Progress(Stage.PREPARE, 0.06f, "the installed copy is already patched, rebuilding anyway"))
        }

        val manifest = File(work, "AndroidManifest.in.xml")
        val dexIn = ArrayList<Pair<String, File>>()
        val dump = File(work, "in")
        dump.mkdirs()
        ZipFile(src).use { z ->
            val entries = z.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                val n = e.name
                if (n == "AndroidManifest.xml") {
                    z.getInputStream(e).use { i -> manifest.outputStream().use { w -> i.copyTo(w) } }
                } else if (!e.isDirectory && DEX_NAME.matches(n)) {
                    val f = File(dump, n)
                    z.getInputStream(e).use { i -> f.outputStream().use { w -> i.copyTo(w) } }
                    dexIn += n to f
                }
            }
        }
        if (!manifest.exists()) throw IllegalStateException("the apk has no manifest")

        emit(Progress(Stage.MANIFEST, 0.10f, "patching the manifest"))
        val patched = Axml.patch(manifest.readBytes())
        patched.notes.forEach { Log.d(it) }
        if (!patched.ok) {
            throw IllegalStateException("the manifest could not be patched: ${patched.notes.lastOrNull() ?: "unknown reason"}")
        }
        val manifestOut = File(work, "AndroidManifest.out.xml")
        manifestOut.writeBytes(patched.bytes)

        emit(Progress(Stage.DEX, 0.14f, "injecting the loader"))
        val dexOut = HashMap<String, File>()
        var hits = 0
        dexIn.forEachIndexed { idx, pair ->
            val name = pair.first
            val f = pair.second
            val outF = File(work, "dex-$idx.bin")
            val h = Dex.injectLoad(f, outF, GADGET, false)
            if (h > 0) {
                dexOut[name] = outF
                hits += h
            }
            val step = 0.14f + 0.10f * (idx + 1).toFloat() / dexIn.size.coerceAtLeast(1).toFloat()
            emit(Progress(Stage.DEX, step, "$name: $h"))
        }
        if (hits == 0) throw IllegalStateException("no activity or application class was found to load the gadget")

        emit(Progress(Stage.LIB, 0.28f, "embedding the gadget"))
        val libDir = File(work, "lib")
        libDir.mkdirs()
        val gadget = File(libDir, "lib$GADGET.so")
        ctx.assets.open("unityext.so").use { i -> gadget.outputStream().use { w -> i.copyTo(w) } }
        val cfg = File(libDir, "lib$GADGET.config.so")
        cfg.writeText(
            "{\"interaction\":{\"type\":\"script\",\"path\":\"libhook.so\",\"on_change\":\"reload\"}," +
                "\"runtime\":{\"type\":\"qjs\"}}"
        )
        val body = if (o.guard && orig != null) guardScript(pkg, orig, o.delay) + "\n" + o.script else o.script
        val script = File(libDir, "libhook.so")
        script.writeText(body)

        emit(Progress(Stage.BUILD, 0.40f, "rebuilding the apk"))
        val built = File(work, "built.apk")
        val zw = ZipWriter(built)
        try {
            ZipFile(src).use { z ->
                val entries = z.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    val name = e.name
                    when {
                        name == "AndroidManifest.xml" -> zw.addFile(name, manifestOut, false)
                        dexOut.containsKey(name) -> zw.addFile(name, dexOut.getValue(name), false)
                        name == GADGET_FILE -> zw.addFile(name, gadget, true, 4096)
                        name == CFG_FILE -> zw.addFile(name, cfg, true, 4096)
                        name == SCRIPT_FILE -> zw.addFile(name, script, true, 4096)
                        isSignatureFile(name) -> {}
                        e.isDirectory -> zw.add(name, ByteArray(0), false)
                        else -> {
                            val tmp = File(work, "entry.bin")
                            z.getInputStream(e).use { i -> tmp.outputStream().use { w -> i.copyTo(w) } }
                            zw.addFile(name, tmp, false)
                            tmp.delete()
                        }
                    }
                }
            }
            zw.finish()
        } finally {
            zw.close()
        }

        emit(Progress(Stage.SIGN, 0.62f, "signing"))
        val signer = Signer(ctx)
        val triple = signer.identity(orig?.let { certSubject(it) })
        val priv = triple.first
        val certBytes = triple.second
        val pub = triple.third
        val cert = signer.certOf(certBytes)
        val signed = File(work, "signed.apk")
        val okSign = runCatching {
            val sc = ApkSigner.SignerConfig.Builder("CERT", priv, listOf(cert)).build()
            ApkSigner.Builder(listOf(sc))
                .setInputApk(built)
                .setOutputApk(signed)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(false)
                .setMinSdkVersion(MIN_SDK)
                .setCreatedBy("1.0 (Android)")
                .build()
                .sign()
        }.isSuccess
        if (!okSign) {
            emit(Progress(Stage.SIGN, 0.66f, "the full signer refused it, using the fallback"))
            built.copyTo(signed, overwrite = true)
            V2.sign(signed, priv, certBytes, pub)
        }

        emit(Progress(Stage.VERIFY, 0.72f, "checking the signature"))
        val check = ApkVerifier.Builder(signed).build().verify()
        if (!check.isVerified) {
            throw IllegalStateException("the rebuilt apk did not verify: ${check.errors.firstOrNull() ?: "unknown reason"}")
        }

        emit(Progress(Stage.SAVE, 0.80f, "saving"))
        val name = "ge-$pkg-${System.currentTimeMillis() / 1000}.apk"
        val kept = File(ctx.cacheDir, name)
        signed.copyTo(kept, overwrite = true)
        runCatching { saveToDownloads(ctx, name, kept) }
            .onSuccess { emit(Progress(Stage.SAVE, 0.86f, "saved to Downloads")) }
            .onFailure { emit(Progress(Stage.SAVE, 0.86f, "download save failed: ${it.message}")) }

        emit(Progress(Stage.SAVE, 0.90f, "handing it to the installer"))
        val res = Installer.install(ctx, kept, pkg)
        Log.d(res)
        emit(Progress(Stage.DONE, 1f, "done, the installer should be up"))
    } finally {
        work.deleteRecursively()
    }
}.flowOn(Dispatchers.IO)

// ------------------------------------------------------------------ activity
class MainActivity : ComponentActivity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        runCatching { seedPresets(this) }
        setContent { App(this) }
    }
}
