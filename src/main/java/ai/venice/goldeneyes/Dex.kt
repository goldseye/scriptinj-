package ai.venice.goldeneyes

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.HiddenApiRestriction
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.iface.Annotation
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.iface.DexFile
import org.jf.dexlib2.iface.Method
import org.jf.dexlib2.iface.MethodImplementation
import org.jf.dexlib2.iface.MethodParameter
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.immutable.ImmutableExceptionHandler
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.ImmutableTryBlock
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.io.FileDataStore
import org.jf.dexlib2.writer.pool.DexPool
import java.io.File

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
private const val HELPER_PREFIX = "__geLoad"

// ------------------------------------------------------------------ dex
object Dex {
    data class Stats(val loaderHits: Int, val talsecOff: Int)

    private fun load(f: File): DexFile = DexFileFactory.loadDexFile(f, Opcodes.forApi(34))

    private fun refsLib(impl: MethodImplementation, lib: String): Boolean {
        for (ins in impl.instructions) {
            if (ins !is ReferenceInstruction) continue
            val op = ins.opcode
            if (op != Opcode.CONST_STRING && op != Opcode.CONST_STRING_JUMBO) continue
            val ref = ins.reference
            if (ref is StringReference && ref.string == lib) return true
        }
        return false
    }

    /** Superclass map for a group of DEX files, so cross-DEX inheritance works. */
    fun superMap(files: List<File>): Map<String, String> {
        val supers = HashMap<String, String>()
        for (f in files) {
            val dex = load(f)
            for (c in dex.classes) c.superclass?.let { supers[c.type] = it }
        }
        return supers
    }

    private fun callsHelper(m: Method, owner: String, helperName: String): Boolean {
        val impl = m.implementation ?: return false
        for (ins in impl.instructions) {
            if (ins !is ReferenceInstruction) continue
            val op = ins.opcode
            if (op != Opcode.INVOKE_STATIC && op != Opcode.INVOKE_STATIC_RANGE) continue
            val ref = ins.reference
            if (ref is MethodReference && ref.definingClass == owner && ref.name == helperName &&
                ref.parameterTypes.isEmpty() && ref.returnType == "V"
            ) return true
        }
        return false
    }

    // The helper has its own register frame, so the target method keeps its
    // original register count and parameter registers stay valid.
    private fun helperMethod(owner: String, name: String, lib: String): ImmutableMethod {
        val loadRef = ImmutableMethodReference(
            "Ljava/lang/System;", "loadLibrary",
            listOf("Ljava/lang/String;"), "V"
        )
        val body = ArrayList<Instruction>(3)
        // Jumbo only widens the string index; v0 is always a valid register.
        body.add(ImmutableInstruction31c(Opcode.CONST_STRING_JUMBO, 0, ImmutableStringReference(lib)))
        body.add(ImmutableInstruction35c(Opcode.INVOKE_STATIC, 1, 0, 0, 0, 0, 0, loadRef))
        body.add(ImmutableInstruction10x(Opcode.RETURN_VOID))
        val impl = ImmutableMethodImplementation(2, body, ArrayList<ImmutableTryBlock>(), emptyList())
        val flags = AccessFlags.PRIVATE.value or AccessFlags.STATIC.value or AccessFlags.SYNTHETIC.value
        return ImmutableMethod(
            owner, name, emptyList<MethodParameter>(), "V", flags,
            emptySet<Annotation>(), emptySet<HiddenApiRestriction>(), impl
        )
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

    private fun isDirect(m: Method): Boolean {
        val f = m.accessFlags
        return f and AccessFlags.STATIC.value != 0 ||
            f and AccessFlags.PRIVATE.value != 0 ||
            f and AccessFlags.CONSTRUCTOR.value != 0
    }

    // Talsec (freeRASP) fingerprints the signing certificate and Frida hooks.
    // A re-signed copy always fails that check, so its start method is turned
    // into a no-op before the app can arm it.
    private fun isTalsec(type: String): Boolean = type.endsWith("/Talsec;", ignoreCase = true)

    private fun isStartVoid(m: Method): Boolean =
        (m.name == "start" || m.name == "start\$default") && m.returnType == "V"

    // Only inject into real lifecycle overrides. A game method that happens to
    // share the name but has other parameters or a return value is left alone.
    private fun isInjectTarget(m: Method, act: Boolean): Boolean {
        if (m.returnType != "V") return false
        val p = m.parameters
        return if (act) {
            when (m.name) {
                "onCreate" -> p.size == 1 && p[0].type == "Landroid/os/Bundle;"
                "onStart", "onResume" -> p.isEmpty()
                else -> false
            }
        } else {
            when (m.name) {
                "onCreate", "<clinit>" -> p.isEmpty()
                "attachBaseContext" -> p.size == 1 && p[0].type == "Landroid/content/Context;"
                else -> false
            }
        }
    }

    private fun noopVoid(m: Method): ImmutableMethod {
        val impl = m.implementation!!
        val body = listOf<Instruction>(ImmutableInstruction10x(Opcode.RETURN_VOID))
        val built = ImmutableMethodImplementation(
            impl.registerCount, body, emptyList<ImmutableTryBlock>(), emptyList()
        )
        return ImmutableMethod(
            m.definingClass, m.name, m.parameters, m.returnType, m.accessFlags,
            m.annotations, m.hiddenApiRestrictions, built
        )
    }

    private fun rebuild(c: ClassDef, methods: Collection<Method>): ClassDef {
        val direct = java.util.TreeSet<Method>()
        val virtual = java.util.TreeSet<Method>()
        for (m in methods) {
            if (isDirect(m)) direct.add(m) else virtual.add(m)
        }
        return object : ClassDef by c {
            override fun getMethods(): MutableSet<out Method> = (direct + virtual).toMutableSet()
            override fun getDirectMethods(): MutableSet<out Method> = direct
            override fun getVirtualMethods(): MutableSet<out Method> = virtual
        }
    }

    @JvmOverloads
    fun injectLoad(inFile: File, outFile: File, lib: String, extraSupers: Map<String, String> = emptyMap()): Stats {
        var hits = 0
        var talsecOff = 0
        val dex: DexFile = load(inFile)
        val supers = HashMap<String, String>(extraSupers)
        for (c in dex.classes) {
            val sc: String? = c.superclass
            if (sc != null) supers[c.type] = sc
        }
        val pool = DexPool(Opcodes.forApi(34))
        for (c in dex.classes) {
            val act: Boolean = c.type.endsWith("Activity;") || descends(c.type, supers, ACTIVITY_BASES)
            val app: Boolean = c.type.endsWith("Application;") || descends(c.type, supers, APPLICATION_BASES)
            val talsec = isTalsec(c.type)
            if (!act && !app && !talsec) {
                pool.internClass(c)
                continue
            }
            if (!act && !app) {
                var off = 0
                val methods = ArrayList<Method>()
                for (m in c.methods) {
                    if (isStartVoid(m) && m.implementation != null) {
                        methods.add(noopVoid(m))
                        off++
                    } else {
                        methods.add(m)
                    }
                }
                if (off == 0) {
                    pool.internClass(c)
                    continue
                }
                talsecOff += off
                pool.internClass(rebuild(c, methods))
                continue
            }

            val names = HashSet<String>()
            for (m in c.methods) names.add(m.name)
            var helper: Method? = null
            var helperName: String? = null
            for (m in c.methods) {
                if (m.name.startsWith(HELPER_PREFIX) && m.parameterTypes.isEmpty() && m.returnType == "V" &&
                    m.accessFlags and AccessFlags.STATIC.value != 0
                ) {
                    val impl = m.implementation
                    if (impl != null && refsLib(impl, lib)) {
                        helper = m
                        helperName = m.name
                        break
                    }
                }
            }
            if (helperName == null) {
                var candidate = HELPER_PREFIX
                var n = 1
                while (names.contains(candidate)) {
                    n++
                    candidate = HELPER_PREFIX + n
                }
                helperName = candidate
            }
            val helperRef = ImmutableMethodReference(c.type, helperName, emptyList(), "V")
            val hasPrimary = c.methods.any { m ->
                m.implementation != null && isInjectTarget(m, act)
            }

            val methods = ArrayList<Method>()
            var added = 0
            var existing = 0
            for (m in c.methods) {
                val impl: MethodImplementation? = m.implementation
                if (impl == null) {
                    methods.add(m)
                    continue
                }
                if (m.name == helperName) {
                    methods.add(m)
                    continue
                }
                if (talsec && isStartVoid(m)) {
                    methods.add(noopVoid(m))
                    talsecOff++
                    continue
                }
                if (callsHelper(m, c.type, helperName)) {
                    existing++
                    methods.add(m)
                    continue
                }
                val primary = isInjectTarget(m, act)
                // A class with no lifecycle override still needs a hook. Its
                // constructor is always called before the component is used.
                val fallback = !hasPrimary && (m.name == "<init>" || m.name == "<clinit>")
                if (!primary && !fallback) {
                    methods.add(m)
                    continue
                }
                val injected = ImmutableInstruction35c(Opcode.INVOKE_STATIC, 0, 0, 0, 0, 0, 0, helperRef)
                val units = injected.codeUnits
                val original: List<Instruction> = impl.instructions.toList()
                val body = ArrayList<Instruction>(original.size + 1)
                body.add(injected)
                body.addAll(original)
                val blocks = ArrayList<ImmutableTryBlock>()
                if (impl.tryBlocks.isNotEmpty()) {
                    for (block in impl.tryBlocks) {
                        val handlers = ArrayList<ImmutableExceptionHandler>()
                        for (h in block.exceptionHandlers) {
                            handlers.add(ImmutableExceptionHandler(h.exceptionType, h.handlerCodeAddress + units))
                        }
                        blocks.add(
                            ImmutableTryBlock(
                                block.startCodeAddress + units,
                                block.codeUnitCount,
                                handlers
                            )
                        )
                    }
                }
                // Line numbers point at old code offsets, so they are dropped
                // rather than remapped. Register count is kept unchanged.
                val built: ImmutableMethodImplementation =
                    ImmutableMethodImplementation(impl.registerCount, body, blocks, emptyList())
                methods.add(
                    ImmutableMethod(
                        m.definingClass, m.name, m.parameters, m.returnType, m.accessFlags,
                        m.annotations, m.hiddenApiRestrictions, built
                    )
                )
                added++
            }
            if (added > 0) {
                if (helper == null) methods.add(helperMethod(c.type, helperName, lib))
                hits += added
            } else if (existing > 0) {
                // Already patched: count the existing hook so the caller keeps
                // this DEX file instead of treating it as unpatched.
                hits += existing
            }
            pool.internClass(rebuild(c, methods))
        }
        if (hits == 0 && talsecOff == 0) return Stats(0, 0)
        pool.writeTo(FileDataStore(outFile))
        return Stats(hits, talsecOff)
    }
}
