package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Temporary root for a Meta Quest 2, Quest 3 or Quest 3S, for one boot only.
 *
 * Every device goes through this app's own wireless debugging shell and the
 * same strict gates:
 *
 *  - Quest 3 (eureka) build 53145330037100520 and Quest 3S (panther) build
 *    4183210024500610 run the ReLapse one.sh runner with the embedded uar466
 *    kernel-race payload on the known 5.10.252 kernels;
 *  - Quest 2 (hollywood) runs the Kugel root exploit on the builds in
 *    [Q2_KERNELS], each with its matching 4.19.325 kernel. Kugel leaves a
 *    root shell on 127.0.0.1:4444 until the headset restarts, and [TempRoot]
 *    uses that shell to start its agent;
 *  - one exploit run per boot (marker /data/local/tmp/.relapse.boot), after
 *    Android boot completes and the battery and heat gates pass;
 *  - nothing is flashed and no boot or system partition is written. The root
 *    processes live in memory only and are gone after a restart.
 *
 * When root comes up, this app starts [TempRoot] through the root shell. That
 * gives the app root access until the headset restarts.
 */
object RootTool {
    private const val BUILD_PANTHER = "4183210024500610"
    private const val BUILD_EUREKA = "53145330037100520"
    private const val KERNEL_PREFIX = "5.10.252"
    private val KNOWN_KERNELS = setOf(
        "5.10.252-g5f77d6a0d7d3", "5.10.252-g6deb404545b9", "5.10.252-g3da587732ff5"
    )
    internal const val Q2_MAX_BUILD = "52371960014100150"
    // Quest 2 builds covered by the Kugel target table, mapped to the kernel each
    // build ships with. The Kugel runner refuses anything else.
    private val Q2_KERNELS = mapOf(
        "51831760062400150" to "4.19.325-cip121-st5-g6decdbac6f50",
        "51831760072500150" to "4.19.325-cip121-st5-g6decdbac6f50",
        "51831760079800150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760088900150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760093700150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760094500150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760100400150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760104300150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760109800150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760119500150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760127800150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760133100150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760134100150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51831760138500150" to "4.19.325-cip121-st5-gc8c33a1a2005",
        "51978090049700150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090066900150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090078200150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090092400150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090093900150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090098300150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090103000150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "51978090107800150" to "4.19.325-cip123-st7-gd887c2bdd052",
        "52056330072800150" to "4.19.325-cip124-st8-gfb98196337c5",
        "52056330088900150" to "4.19.325-cip124-st8-gca1c761b6064",
        "52056330093100150" to "4.19.325-cip124-st8-gca1c761b6064",
        "52056330100500150" to "4.19.325-cip124-st8-gca1c761b6064",
        "52056330104200150" to "4.19.325-cip124-st8-gca1c761b6064",
        "52106880032500150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52106880035500150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52106880036800150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52106880038100150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52106880041300150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52106880041500150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52106880052400150" to "4.19.325-cip124-st8-g42f3e978eeed",
        "52150470014600150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52150470020900150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52150470026300150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52150470027100150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52150470030200150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52150470034100150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52150470034600150" to "4.19.325-cip128-st12-g48f31e2db128",
        "52175280016700150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52175280018900150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52175280022600150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52175280027400150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52175280028600150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52175280031200150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52175280039900150" to "4.19.325-cip128-st12-g634385c6b2f6",
        "52202280016300150" to "4.19.325-cip128-st12-g4b63ca9fd613",
        "52202280019500150" to "4.19.325-cip128-st12-g4b63ca9fd613",
        "52202280021800150" to "4.19.325-cip128-st12-g4b63ca9fd613",
        "52202280025400150" to "4.19.325-cip128-st12-g4b63ca9fd613",
        "52202280027400150" to "4.19.325-cip128-st12-g4b63ca9fd613",
        "52202280028100150" to "4.19.325-cip128-st12-g4b63ca9fd613",
        "52222680019700150" to "4.19.325-cip128-st12-g48fa2afec075",
        "52222680020900150" to "4.19.325-cip128-st12-g48fa2afec075",
        "52222680023900150" to "4.19.325-cip128-st12-g48fa2afec075",
        "52222680024500150" to "4.19.325-cip128-st12-g48fa2afec075",
        "52222680026600150" to "4.19.325-cip128-st12-g48fa2afec075",
        "52222680028100150" to "4.19.325-cip128-st12-g48fa2afec075",
        "52222680032600150" to "4.19.325-cip128-st12-ge800e8897554",
        "52242990012600150" to "4.19.325-cip128-st12-g4fd154c5a6ec",
        "52242990017700150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990018400150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990019700150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990021400150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990023000150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990023400150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990024200150" to "4.19.325-cip128-st12-g49638c7a8637",
        "52242990035800150" to "4.19.325-cip128-st12-g143e84087e21",
        "52322490007600150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490010300150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490011100150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490011900150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490015900150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490017100150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490019200150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490019800150" to "4.19.325-cip132-st16-g01e3f6ad6993",
        "52322490022300150" to "4.19.325-cip132-st16-g429559e91fe8",
        "52371960008900150" to "4.19.325-cip132-st16-g023a62479ec4",
        "52371960011100150" to "4.19.325-cip132-st16-g023a62479ec4",
        "52371960011800150" to "4.19.325-cip132-st16-g023a62479ec4",
        "52371960014100150" to "4.19.325-cip132-st16-g023a62479ec4"
    )
    private const val RUNNER_SHA = "41414bfe0f880fb26769b18f2277b71e71f805e06c9d38f8cda7eccf88382a2e"
    private const val SAFE_PREFS = "ge_root_safety"
    internal const val MIN_BATTERY = 25
    internal const val MAX_TEMP_C = 42
    private const val MIN_TEMP_TENTHS = 50
    private const val MAX_TEMP_TENTHS_READ = 800
    private const val MAX_TEMP_TENTHS = MAX_TEMP_C * 10
    private const val ASSET = "root/one.sh"
    private const val SCRIPT = "/data/local/tmp/ge_one.sh"
    private const val OUT = "/data/local/tmp/ge_one.out"
    private const val RC = "/data/local/tmp/ge_one.rc"
    private const val LOG = "/data/local/tmp/one_root.log"
    private const val BIN = "/data/local/tmp/uar/uar466_panther"
    private const val KUGEL_ASSET = "root/kugel_q2"
    private const val KUGEL_SHA = "d6480ee973e0d902668685a735165c034cef80d6c9587bea6e29882796383d66"
    private const val KUGEL_BIN = "/data/local/tmp/ge_kugel"
    private const val KUGEL_OUT = "/data/local/tmp/ge_kugel.out"
    private const val KUGEL_LOG = "/data/local/tmp/ge_kugel.log"
    private const val KUGEL_WINDOW_MS = 10 * 60_000L
    private const val MARK = "/data/local/tmp/.relapse.boot"
    private const val WINDOW_MS = 20 * 60_000L
    private const val CRASH_WAIT_MS = 5 * 60_000L
    private const val PERF_OFF = "cmd power set-fixed-performance-mode-enabled false 2>/dev/null"

    enum class St { IDLE, UNSUPPORTED, WAIT, READY, WORKING, SUCCESS, FAILED }

    data class Check(
        val linked: Boolean = false,
        val device: String = "",
        val model: String = "",
        val build: String = "",
        val kernel: String = "",
        val android: String = "",
        val deviceLabel: String = "",
        val wanted: String = "",
        val bootDone: Boolean = false,
        val bootId: String = "",
        val marker: String = "",
        val shellUid: String = "",
        val suUid: String = "",
        val rooted: Boolean = false,
        val supported: Boolean = false,
        val buildOk: Boolean = false,
        val kernelOk: Boolean = false,
        val kernelKnown: Boolean = false,
        val kernelNeed: String = "",
        val vendor: String = "",
        val vendorOk: Boolean = false,
        val batteryLevel: Int = -1,
        val batteryTempC: Double = -1.0,
        val batteryOk: Boolean = true,
        val thermalOk: Boolean = true,
        val bootUsed: Boolean = false,
        val ok: Boolean = false,
        val why: String = ""
    )

    data class Info(
        val st: St = St.IDLE,
        val phase: String = "",
        val detail: String = "",
        val elapsed: Long = 0L,
        val tail: List<String> = emptyList(),
        val check: Check? = null,
        val battery: Int = -1,
        val tempC: Double = -1.0
    )

    val state = MutableStateFlow(Info(detail = "tap check my headset"))
    val lastRun = MutableStateFlow<LastRun.Item?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    @Volatile private var job: Job? = null
    @Volatile private var marked: Check? = null
    @Volatile private var kugelLaunched = false

    private fun sha256(file: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) d.update(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun knownKernel(k: String): Boolean =
        KNOWN_KERNELS.any { k == it || k.startsWith("$it-") }

    private fun fmtTemp(c: Double): String = String.format(Locale.US, "%.1f", c)

    private const val BATTERY_PROBE =
        "echo \"BL=\$(dumpsys battery 2>/dev/null | grep -m1 'level:' | tr -dc '0-9')\"; " +
            "echo \"BT=\$(dumpsys battery 2>/dev/null | grep -m1 'temperature:' | tr -dc '0-9')\"; "

    private fun parse(raw: String): Map<String, String> {
        val m = HashMap<String, String>()
        for (line in raw.lineSequence()) {
            val i = line.indexOf('=')
            if (i <= 0) continue
            val k = line.substring(0, i).trim()
            if (k.isEmpty() || k.length > 8) continue
            if (!k.all { it.isLetterOrDigit() || it == '_' }) continue
            m[k] = line.substring(i + 1).trim()
        }
        return m
    }

    private suspend fun exec(cmd: String, timeoutMs: Long = 30_000): String =
        try {
            Wireless.execResult(cmd, timeoutMs)?.out ?: ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ""
        }

    private suspend fun readCheck(ctx: Context): Check {
        if (!Wireless.live()) {
            return Check(linked = false, why = "wireless debugging is not linked. tap the chain link icon at the top and pair it first.")
        }
        val cmd = "echo \"D=\$(getprop ro.product.device 2>/dev/null)\"; " +
            "echo \"M=\$(getprop ro.product.model 2>/dev/null)\"; " +
            "echo \"V=\$(getprop ro.product.manufacturer 2>/dev/null)\"; " +
            BATTERY_PROBE +
            "echo \"B=\$(getprop ro.build.version.incremental 2>/dev/null)\"; " +
            "echo \"K=\$(uname -r 2>/dev/null)\"; " +
            "echo \"A=\$(getprop ro.build.version.release 2>/dev/null)\"; " +
            "echo \"C=\$(getprop sys.boot_completed 2>/dev/null)\"; " +
            "echo \"I=\$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)\"; " +
            "echo \"R=\$(cat $MARK 2>/dev/null)\"; " +
            "echo \"S1=\$(/system/bin/su -c 'id -u' 2>/dev/null)\"; " +
            "echo \"S2=\$(/data/local/tmp/su -c 'id -u' 2>/dev/null)\"; " +
            "echo \"U=\$(id -u 2>/dev/null)\""
        val res = try {
            Wireless.execResult(cmd, 15_000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return Check(linked = false, why = "the adb shell did not answer. reconnect wireless debugging and try again.")
        if (res.code != 0 && res.out.isBlank()) {
            return Check(linked = false, why = "the adb shell did not answer. reconnect wireless debugging and try again.")
        }
        val m = parse(res.out)
        if (m["D"].isNullOrBlank() || m["B"].isNullOrBlank() || m["K"].isNullOrBlank()) {
            return Check(linked = false, why = "the adb shell did not answer correctly. reconnect wireless debugging and try again.")
        }
        val dev = m["D"].orEmpty()
        val build = m["B"].orEmpty()
        val kernel = m["K"].orEmpty()
        val vendor = m["V"].orEmpty()
        val bootDone = m["C"] == "1"
        val bootId = m["I"].orEmpty()
        val marker = m["R"].orEmpty()
        val localMarker = ctx.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE)
            .getString("boot", null).orEmpty()
        val s1 = m["S1"].orEmpty()
        val s2 = m["S2"].orEmpty()
        val shell = m["U"].orEmpty()
        val isQ2 = dev == "hollywood"
        val vendorOk = vendor.lowercase(Locale.US).let {
            it.contains("oculus") || it.contains("meta") || it.contains("facebook")
        }
        val q2Kernel = if (isQ2) Q2_KERNELS[build] else null
        val supported = dev == "panther" || dev == "eureka" || isQ2
        val want = when (dev) {
            "panther" -> BUILD_PANTHER
            "eureka" -> BUILD_EUREKA
            "hollywood" -> "a supported build (up to $Q2_MAX_BUILD)"
            else -> ""
        }
        val buildOk = when (dev) {
            "panther" -> build == BUILD_PANTHER
            "eureka" -> build == BUILD_EUREKA
            "hollywood" -> q2Kernel != null
            else -> false
        }
        val kernelTreeOk = if (isQ2) kernel.startsWith("4.19.325") else kernel.startsWith(KERNEL_PREFIX)
        val kernelKnown = if (isQ2) {
            q2Kernel != null && (kernel == q2Kernel || kernel.startsWith("$q2Kernel-"))
        } else {
            knownKernel(kernel)
        }
        val kernelOk = kernelTreeOk && kernelKnown
        val kernelNeed = if (isQ2) q2Kernel ?: "4.19.325" else KERNEL_PREFIX
        val kugelRoot = isQ2 && runCatching { Kugel.rootAlive() }.getOrDefault(false)
        val rooted = s1 == "0" || s2 == "0" || shell == "0" || kugelRoot
        val batteryLevel = m["BL"]?.toIntOrNull()?.takeIf { it in 1..100 } ?: -1
        val tempTenths = m["BT"]?.toIntOrNull()?.takeIf { it in MIN_TEMP_TENTHS..MAX_TEMP_TENTHS_READ } ?: -1
        val batteryTempC = if (tempTenths > 0) tempTenths / 10.0 else -1.0
        val powerKnown = batteryLevel >= 0 && tempTenths > 0
        val batteryOk = batteryLevel >= 0 && batteryLevel >= MIN_BATTERY
        val thermalOk = tempTenths > 0 && tempTenths < MAX_TEMP_TENTHS
        val bootUsed = bootId.isNotEmpty() && (bootId == marker || bootId == localMarker)
        val bootIdOk = bootId.matches(Regex("[0-9A-Za-z-]{8,64}"))
        val label = when (dev) {
            "panther" -> "Quest 3S (panther)"
            "eureka" -> "Quest 3 (eureka)"
            "hollywood" -> "Quest 2 (hollywood)"
            else -> dev.ifBlank { "unknown device" }
        }
        val crashedAt = ctx.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE).getLong("crashed_at", 0L)
        val crashLeftMs = (CRASH_WAIT_MS - (System.currentTimeMillis() - crashedAt)).coerceAtLeast(0L)
        val crashLeftMin = ((crashLeftMs + 59_999L) / 60_000L).toInt()
        val why = when {
            rooted -> "already rooted this boot"
            !vendorOk -> "this is not a Meta Quest headset (maker: ${vendor.ifBlank { "unknown" }}), so it is refused"
            !supported -> "this device is not a supported Quest 2, Quest 3 or Quest 3S ($label), so it is refused"
            !buildOk -> if (isQ2) {
                "this build is not covered by Kugel. $label needs $want; this one is ${build.ifBlank { "unknown" }}"
            } else {
                "this build is not supported. $label needs build ${want.ifEmpty { "?" }}; this one is ${build.ifBlank { "unknown" }}"
            }
            !kernelTreeOk -> if (isQ2) {
                "kernel ${kernel.ifBlank { "unknown" }} is not the 4.19.325 kernel for this Quest 2 build, so it is refused"
            } else {
                "kernel ${kernel.ifBlank { "unknown" }} is not the 5.10.252 tree, so it is refused"
            }
            !kernelKnown -> if (isQ2) {
                "kernel ${kernel.ifBlank { "unknown" }} is not the kernel for build $build, so it is refused"
            } else {
                "kernel ${kernel.ifBlank { "unknown" }} is not a known Quest 3 or Quest 3S kernel, so it is refused"
            }
            !bootDone -> "Android is still booting. wait a moment, then check again"
            !bootIdOk -> "could not read the boot id. restart the headset, then try again"
            bootUsed -> "this boot already used its one exploit attempt. restart the headset, then try again"
            !powerKnown -> "could not read the battery and heat from the headset, so it is refused"
            !batteryOk -> "battery is at $batteryLevel%. charge the headset to at least $MIN_BATTERY% first"
            !thermalOk -> "the headset is at ${fmtTemp(batteryTempC)}°C. let it cool below $MAX_TEMP_C°C first"
            crashLeftMin > 0 -> "the headset restarted during the last root run. wait $crashLeftMin more minute(s) for it to cool, then check again"
            else -> "ready to root this boot"
        }
        val ok = rooted || (vendorOk && supported && buildOk && kernelOk && bootDone && bootIdOk && !bootUsed && batteryOk && thermalOk && crashLeftMin == 0)
        return Check(
            linked = true, device = dev, model = m["M"].orEmpty(), build = build, kernel = kernel,
            android = m["A"].orEmpty(), deviceLabel = label, wanted = want, bootDone = bootDone,
            bootId = bootId, marker = marker, shellUid = shell, suUid = s1.ifEmpty { s2 },
            rooted = rooted, supported = supported, buildOk = buildOk, kernelOk = kernelOk,
            kernelKnown = kernelKnown, kernelNeed = kernelNeed, vendor = vendor, vendorOk = vendorOk,
            batteryLevel = batteryLevel, batteryTempC = batteryTempC, batteryOk = batteryOk, thermalOk = thermalOk,
            bootUsed = bootUsed, ok = ok, why = why
        )
    }

    private fun hardUnsupported(c: Check): Boolean =
        c.linked && !c.rooted && (!c.vendorOk || !c.supported || !c.buildOk || !c.kernelOk)

    private fun blockSt(c: Check): St = when {
        !c.linked -> St.IDLE
        hardUnsupported(c) -> St.UNSUPPORTED
        else -> St.WAIT
    }

    /** Reads the headset model, build, kernel, power and root state, and says whether root can run. */
    suspend fun inspect(ctx: Context): Check = withContext(Dispatchers.IO) {
        val c = readCheck(ctx)
        if (!running.get()) {
            val st = when {
                c.ok -> St.READY
                !c.linked -> St.IDLE
                hardUnsupported(c) -> St.UNSUPPORTED
                else -> St.WAIT
            }
            val phase = when (st) {
                St.READY -> "checked"
                St.UNSUPPORTED -> "not supported"
                else -> "not ready"
            }
            state.value = Info(st, phase, c.why.ifBlank { "checked" }, check = c)
        }
        c
    }

    // Watches the ReLapse one.sh runner output files without probing the CPU
    // or calling su during the race. one.sh itself waits on the payload log.
    private val RUNNER_WATCH =
        "echo \"RC=\$(cat $RC 2>/dev/null)\"; " +
            "echo \"OUT=\$(tail -n 2 $OUT 2>/dev/null | tr '\\n' '|')\"; " +
            "echo \"LOG=\$(tail -n 2 $LOG 2>/dev/null | tr '\\n' '|')\""

    // Stops the one.sh runner and the payload started by this run, removes the
    // runner, payload and log files, restores performance mode, and keeps the
    // one-try marker so this boot cannot run the exploit again. Processes are
    // killed only when their cmdline still names the runner or the payload.
    private fun cleanupCmd(): String =
        "SELF=\$\$; PAR=\$PPID; " +
            "for p in /proc/[0-9]*; do P=\${p##*/}; " +
            "[ \"\$P\" = \"\$SELF\" ] && continue; [ \"\$P\" = \"\$PAR\" ] && continue; " +
            "grep -qaE 'ge_one\\.sh|uar466_panther' \"\$p/cmdline\" 2>/dev/null && kill -9 \"\$P\" 2>/dev/null; done; " +
            "rm -f /data/local/tmp/ge_root.pid /data/local/tmp/ge_root.log $SCRIPT $OUT $RC $LOG $BIN 2>/dev/null; " +
            "rmdir /data/local/tmp/uar 2>/dev/null; $PERF_OFF; echo cleaned"

    // Watches the Kugel output and log without probing the root shell itself.
    private val KUGEL_WATCH =
        "echo \"PROC=\$(pidof ge_kugel 2>/dev/null)\"; " +
            "tail -n 2 $KUGEL_OUT 2>/dev/null | sed 's/^/OUT=/'; " +
            "tail -n 2 $KUGEL_LOG 2>/dev/null | sed 's/^/LOG=/'; echo END"

    private fun q2CleanupCmd(): String =
        "SELF=\$\$; PAR=\$PPID; " +
            "for p in /proc/[0-9]*; do P=\${p##*/}; " +
            "[ \"\$P\" = \"\$SELF\" ] && continue; [ \"\$P\" = \"\$PAR\" ] && continue; " +
            "grep -qaE 'ge_kugel' \"\$p/cmdline\" 2>/dev/null && kill -9 \"\$P\" 2>/dev/null; done; " +
            "rm -f $KUGEL_BIN $KUGEL_OUT $KUGEL_LOG /data/local/tmp/kugel.log 2>/dev/null; " +
            "$PERF_OFF; echo cleaned"

    /**
     * Cleans up after a run. A Kugel process with a live root shell must never
     * be killed: its root credential points into a socket buffer, so its exit
     * path would write to freed kernel memory. In that case only files go.
     */
    private suspend fun cleanupPayload(dev: String, keepRoot: Boolean = false): String {
        if (dev == "hollywood") {
            // Once Kugel was launched it is never killed: after success its exit
            // path writes to freed kernel memory. If it did not root, the user
            // restarts the headset. Removing files is safe at any time.
            val alive = runCatching { Kugel.rootAlive() }.getOrDefault(false)
            if (keepRoot || kugelLaunched || alive) {
                return exec("rm -f $KUGEL_BIN $KUGEL_OUT $KUGEL_LOG 2>/dev/null; echo cleaned", 10_000)
            }
            return exec(q2CleanupCmd(), 15_000)
        }
        return exec(cleanupCmd(), 15_000)
    }

    private suspend fun ensureTempRoot(ctx: Context): String {
        if (TempRoot.active()) return "temp root is already on"
        val msg = try {
            TempRoot.start(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.message ?: "temp root did not start"
        }
        if (!TempRoot.active()) runCatching { Root.check(ctx) }
        return msg
    }

    /** True while a root run is in progress. Watchers must not touch apps. */
    fun working(): Boolean = running.get()

    /** Clears a "close other apps" wait when no other app is in front now. */
    suspend fun clearWait(ctx: Context): Boolean {
        if (running.get() || state.value.st != St.WAIT) return false
        val c = state.value.check ?: return false
        if (!c.ok) return false
        if (openOtherApp(ctx).isNotEmpty()) return false
        if (running.get() || state.value.st != St.WAIT) return false
        state.value = Info(St.READY, "checked", c.why.ifBlank { "checked" }, check = c)
        return true
    }

    /** Starts the one exploit run for this boot in the background. Safe to call twice. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return
        marked = null
        kugelLaunched = false
        // Foreground service with a wake lock and wifi lock, so the headset
        // stays awake and the polling process stays alive for the whole race.
        runCatching { app.startForegroundService(Intent(app, RootKeepService::class.java)) }
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                rootLocked(app)
            } catch (e: CancellationException) {
                val wasKugel = kugelLaunched && (marked ?: state.value.check)?.device == "hollywood"
                val cleaned = withContext(NonCancellable) { cleanUp(app) }
                val detail = when {
                    wasKugel -> "rooting was stopped. the Kugel exploit process was not killed, so restart the headset before you try root again."
                    cleaned -> "rooting was stopped and the payload was cleaned up. restart the headset before you try root again."
                    else -> "rooting was stopped, but cleanup could not be confirmed. restart the headset now so the payload cannot run."
                }
                state.value = Info(St.FAILED, "stopped", detail, check = marked ?: state.value.check)
            } catch (e: Throwable) {
                val dev = (marked ?: state.value.check)?.device.orEmpty()
                withContext(NonCancellable) { runCatching { cleanupPayload(dev) } }
                state.value = Info(
                    St.FAILED, "failed",
                    (e.message ?: e.javaClass.simpleName) + ". restart the headset, then try again.",
                    check = marked ?: state.value.check
                )
            } finally {
                // Clear the in-flight markers before saving the result, so a
                // crash in between cannot overwrite a real saved result.
                runCatching {
                    app.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE).edit()
                        .remove("run_boot").remove("run_at").apply()
                }
                val final = state.value
                if (final.st == St.SUCCESS || final.st == St.FAILED || final.st == St.UNSUPPORTED || final.st == St.WAIT) {
                    val saved = runCatching {
                        LastRun.save(
                            app, "root",
                            final.phase.ifBlank { if (final.st == St.SUCCESS) "root ready" else "root not ready" },
                            final.st == St.SUCCESS,
                            final.detail + if (final.tail.isNotEmpty()) "\n" + final.tail.joinToString("\n") else ""
                        )
                    }.getOrNull()
                    lastRun.value = saved ?: runCatching { LastRun.load(app) }.getOrNull()
                }
                running.set(false)
                if (job === self) job = null
                runCatching { app.stopService(Intent(app, RootKeepService::class.java)) }
            }
        }
        job = task
        task.start()
    }

    // Kills the payload and removes it. Retries once after reconnecting adb,
    // because the kernel race can restart adb. True only when the shell answered.
    private suspend fun cleanUp(ctx: Context): Boolean {
        val dev = (marked ?: state.value.check)?.device.orEmpty()
        var out = runCatching { cleanupPayload(dev) }.getOrDefault("")
        if (!out.contains("cleaned")) {
            runCatching { Wireless.connect(ctx, 0) }
            out = runCatching { cleanupPayload(dev) }.getOrDefault("")
        }
        return out.contains("cleaned")
    }

    /** Stops the running root attempt: kills the payload, cleans up, and keeps the one-try marker. */
    fun stop(): Boolean {
        val j = job ?: return false
        if (!j.isActive) return false
        j.cancel()
        return true
    }

    /**
     * Called on app start. If a root run was active when the app or the headset
     * stopped, record it, so the user is told that a headset restart removed
     * temp root instead of only seeing "no root".
     */
    fun recover(ctx: Context) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE)
        val runAt = p.getLong("run_at", 0L)
        val runBoot = p.getString("run_boot", null).orEmpty()
        if ((runAt <= 0L && runBoot.isEmpty()) || running.get()) return
        val bootWall = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        var restarted = runAt in 1L until (bootWall - 5000L)
        if (!restarted && runBoot.isNotEmpty()) {
            val nowBoot = runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull().orEmpty()
            if (nowBoot.isNotEmpty()) restarted = nowBoot != runBoot
        }
        val e = p.edit().remove("run_boot").remove("run_at")
        if (restarted) e.putLong("crashed_at", System.currentTimeMillis())
        e.apply()
        val msg = if (restarted) {
            "the headset restarted during the root run, so the run stopped. temp root lasts only until a restart, and there is no root on this boot yet. wait 5 minutes for the headset to cool, then check it and run root again."
        } else {
            "the root run stopped before it finished, because the app closed. temp root may be off. check the headset again before you try root."
        }
        val saved = runCatching {
            LastRun.save(app, "root", if (restarted) "headset restarted during root" else "root run interrupted", false, msg)
        }.getOrNull()
        if (saved != null) lastRun.value = saved
    }

    private suspend fun fail(msg: String, st: St = St.FAILED, start: Long = 0L, tail: List<String> = emptyList(), check: Check? = null) {
        state.value = Info(
            st, when (st) {
                St.UNSUPPORTED -> "not supported"
                St.WAIT -> "not ready"
                else -> "failed"
            }, msg,
            if (start > 0L) (System.currentTimeMillis() - start) / 1000 else 0L, tail, check ?: state.value.check
        )
    }


    private suspend fun useExistingRoot(ctx: Context, c: Check) {
        state.value = Info(St.WORKING, "root is already live", "starting temp root", 0, emptyList(), c)
        val msg = ensureTempRoot(ctx)
        if (TempRoot.active()) {
            // Remove leftover helper files on Quest 2 but keep the live Kugel process.
            if (c.device == "hollywood") runCatching { cleanupPayload("hollywood", keepRoot = true) }
            state.value = Info(St.SUCCESS, "root ready", "this boot is already rooted. $msg", 0, emptyList(), c)
        } else {
            fail("this boot is rooted, but temp root did not start: $msg", check = c)
        }
    }

    /**
     * Runs the Kugel exploit on Quest 2 and turns its local root shell into
     * temp root. The Kugel process stays alive after success: it is the root
     * shell until the headset restarts and must never exit or be killed.
     */
    private suspend fun rootKugel(ctx: Context, start: Long) {
        var pushed = false
        val local = File(ctx.cacheDir, "ge_kugel")
        // Frees the boot try when the exploit never started.
        fun notStarted() {
            runCatching {
                ctx.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE).edit()
                    .remove("boot").remove("run_boot").remove("run_at").apply()
            }
            marked = state.value.check
        }
        try {
            state.value = Info(St.WORKING, "reading the Kugel root runner", "", 0, emptyList(), state.value.check)
            val asset = runCatching { ctx.assets.open(KUGEL_ASSET) }.getOrNull()
            if (asset == null) {
                notStarted()
                fail("the Kugel root runner is missing from this build", check = state.value.check)
                return
            }
            try {
                asset.use { ins -> local.outputStream().use { out -> ins.copyTo(out, 64 * 1024) } }
            } catch (e: Exception) {
                notStarted()
                fail("could not unpack the Kugel root runner: ${e.message ?: e.javaClass.simpleName}", check = state.value.check)
                return
            }
            if (sha256(local) != KUGEL_SHA) {
                notStarted()
                fail("the Kugel root runner failed its local hash check", check = state.value.check)
                return
            }
            val c0 = state.value.check
            state.value = Info(
                St.WORKING, "pushing the Kugel root runner (136 KB)", "this takes a few seconds", 0, emptyList(), c0,
                battery = c0?.batteryLevel ?: -1, tempC = c0?.batteryTempC ?: -1.0
            )
            val pushRes = Wireless.pushFile(local, KUGEL_BIN)
            if (!pushRes.startsWith("pushed ")) {
                notStarted()
                fail("could not push the Kugel root runner: $pushRes", check = state.value.check)
                return
            }
            pushed = true
            val prep = exec("rm -f $KUGEL_OUT $KUGEL_LOG 2>/dev/null; chmod 755 $KUGEL_BIN 2>/dev/null; sha256sum $KUGEL_BIN 2>/dev/null")
            if (!prep.contains(KUGEL_SHA)) {
                notStarted()
                fail("the Kugel root runner on the headset failed its hash check", check = state.value.check)
                return
            }
            for (i in 0 until 12) {
                val load = exec("cat /proc/loadavg 2>/dev/null").trim().substringBefore(' ').toDoubleOrNull()
                if (load == null || load <= 1.5) break
                delay(700)
            }
            // Check again right before the one allowed run, in case anything changed.
            val c1 = readCheck(ctx)
            if (c1.rooted) {
                useExistingRoot(ctx, c1)
                return
            }
            if (!c1.ok) {
                fail(c1.why, blockSt(c1), check = c1)
                return
            }
            if (!c1.bootId.matches(Regex("[0-9A-Za-z-]{8,64}"))) {
                fail("could not read the boot id. restart the headset, then try again.", check = c1)
                return
            }
            val openApp = openOtherApp(ctx)
            if (openApp.isNotEmpty()) {
                fail("close $openApp before you start root. an open app can close or crash when root turns on. nothing was started.", St.WAIT, check = c1)
                return
            }
            // From here on the one try is spent, whatever the outcome. one.sh
            // writes its own marker, so write the same marker here before Kugel
            // starts, with a local copy in case the headset restarts.
            val markedCheck = c1.copy(bootUsed = true)
            marked = markedCheck
            val localSaved = ctx.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE)
                .edit().putString("boot", c1.bootId).putString("run_boot", c1.bootId).putLong("run_at", System.currentTimeMillis()).commit()
            if (!localSaved) {
                marked = c1
                fail("could not save the one-try marker. nothing was started. restart the headset, then try again.", check = c1)
                return
            }
            val mark = exec("echo '${c1.bootId}' > $MARK 2>/dev/null; cat $MARK 2>/dev/null").trim()
            if (mark != c1.bootId) {
                notStarted()
                fail("could not save the one-try marker. nothing was started. check the link, then try again.", check = state.value.check)
                return
            }
            val lastBattery = markedCheck.batteryLevel
            val lastTempC = markedCheck.batteryTempC
            state.value = Info(
                St.WORKING, "starting the Kugel exploit (one try this boot)", "Quest 2 root method", 0, emptyList(), markedCheck,
                battery = lastBattery, tempC = lastTempC
            )
            // From here on the Kugel process must never be killed, even if the
            // launch answer is lost: it may already be running.
            kugelLaunched = true
            val launch = exec(
                "nohup setsid sh -c 'exec $KUGEL_BIN -l $KUGEL_LOG > $KUGEL_OUT 2>&1' </dev/null >/dev/null 2>&1 & " +
                    "sleep 1; echo LAUNCHED"
            )
            val launchedAt = System.currentTimeMillis()
            if (!launch.contains("LAUNCHED")) {
                fail("could not start the Kugel exploit. check that wireless debugging is still linked, then restart the headset.", start = start, check = markedCheck)
                return
            }
            val deadline = launchedAt + KUGEL_WINDOW_MS
            var lastTail = emptyList<String>()
            var success = false
            var failReason = ""
            var missing = 0
            while (System.currentTimeMillis() < deadline) {
                delay(1500)
                // The root shell is local, so this works even when adb drops.
                if (Kugel.rootAlive()) {
                    success = true
                    break
                }
                var elapsed = (System.currentTimeMillis() - start) / 1000
                var r = try { Wireless.execResult(KUGEL_WATCH, 15_000) } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }
                if (r == null) {
                    state.value = Info(
                        St.WORKING, "reconnecting wireless debugging after the race",
                        "the exploit can restart adb. keep the headset awake.",
                        elapsed, lastTail, markedCheck, battery = lastBattery, tempC = lastTempC
                    )
                    try { Wireless.connect(ctx, 0) } catch (e: CancellationException) { throw e } catch (e: Throwable) {}
                    delay(1500)
                    continue
                }
                val lines = r.out.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val proc = lines.firstOrNull { it.startsWith("PROC=") }?.substringAfter('=').orEmpty().trim()
                val outLines = lines.filter { it.startsWith("OUT=") }.map { it.removePrefix("OUT=").trim() }.filter { it.isNotEmpty() }
                val logLines = lines.filter { it.startsWith("LOG=") }.map { it.removePrefix("LOG=").trim() }.filter { it.isNotEmpty() }
                if (outLines.isNotEmpty() || logLines.isNotEmpty()) lastTail = (outLines + logLines).takeLast(3)
                if (proc.isEmpty()) {
                    missing++
                    if (missing >= 2) {
                        if (Kugel.rootAlive()) {
                            success = true
                        } else {
                            failReason = "the Kugel exploit stopped before the root shell started"
                        }
                        break
                    }
                } else {
                    missing = 0
                }
                elapsed = (System.currentTimeMillis() - start) / 1000
                val mins = elapsed / 60
                val secs = elapsed % 60
                state.value = Info(
                    St.WORKING, "Kugel race running — ${mins}m ${secs}s",
                    "Kugel is running on this Quest 2. one try this boot. keep the headset awake.",
                    elapsed, lastTail, markedCheck, battery = lastBattery, tempC = lastTempC
                )
            }
            // Close the race at the deadline: root may come up after the last poll.
            if (!success && Kugel.rootAlive()) success = true
            val spent = (System.currentTimeMillis() - start) / 1000
            if (success) {
                val finalTail = exec("tail -n 4 $KUGEL_LOG 2>/dev/null; tail -n 2 $KUGEL_OUT 2>/dev/null", 10_000)
                    .lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5).ifEmpty { lastTail }
                state.value = Info(
                    St.WORKING, "root is live, starting temp root", "wiring the app's root shell", spent, finalTail, markedCheck,
                    battery = lastBattery, tempC = lastTempC
                )
                val trMsg = ensureTempRoot(ctx)
                if (TempRoot.active()) {
                    val doneCheck = readCheck(ctx)
                    cleanupPayload("hollywood", keepRoot = true)
                    state.value = Info(
                        St.SUCCESS, "root ready",
                        "the Kugel root method finished and temp root is on. root is live until this headset restarts, and " +
                            "live attach and every root feature work now. $trMsg",
                        spent, finalTail, doneCheck
                    )
                } else {
                    exec(PERF_OFF, 8_000)
                    state.value = Info(
                        St.FAILED, "rooted, temp root off",
                        "the headset is rooted until restart, but temp root did not start: $trMsg. " +
                            "open settings and tap start temp root, or check root again.",
                        spent, finalTail, readCheck(ctx)
                    )
                }
            } else {
                val failOut = exec("tail -n 4 $KUGEL_OUT 2>/dev/null; tail -n 4 $KUGEL_LOG 2>/dev/null", 10_000)
                    .lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5).ifEmpty { lastTail }
                cleanupPayload("hollywood")
                val why = if (failReason.isNotEmpty()) failReason
                else "the Kugel exploit did not finish in ${KUGEL_WINDOW_MS / 60_000} minutes"
                // The marker was confirmed written before launch, so this boot's try is spent.
                state.value = Info(
                    St.FAILED, "not rooted",
                    "$why. restart the headset, then try again. one try per boot.",
                    spent, failOut, markedCheck
                )
            }
        } finally {
            runCatching { local.delete() }
            if (pushed) {
                runCatching { withContext(NonCancellable) { cleanupPayload("hollywood") } }
            }
        }
    }

    private val FG_PKG_RE = Regex("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/")

    /** Shell windows that are always part of the headset UI, not open apps. */
    private fun isRootShellPkg(p: String): Boolean =
        p == "android" || p.startsWith("android.") || p.startsWith("com.android.") ||
            p.startsWith("com.oculus.vrshell") || p.startsWith("com.oculus.systemux") ||
            p.startsWith("com.oculus.shellenv") || p.startsWith("com.oculus.guardian")

    /**
     * Returns a label for another app that is in front right now, or "" when
     * only Goldeneyes and headset shell windows are visible. The kernel race
     * and the new root can close or crash an open app, so root waits for it.
     */
    private suspend fun openOtherApp(ctx: Context): String {
        // Read dumpsys through the wireless shell directly. Runtime.shell may
        // still think an old root backend is active and then returns nothing.
        val out = exec(FG_CMD, 6000)
        // Without an answer about the screen, do not risk closing an open app.
        if (out.isBlank()) return "the app in front (the screen check gave no answer)"
        val own = ctx.packageName
        val pm = ctx.packageManager
        val pkg = FG_PKG_RE.findAll(out).map { it.groupValues[1] }.distinct().firstOrNull { p ->
            if (p == own || isRootShellPkg(p)) return@firstOrNull false
            runCatching { pm.getApplicationInfo(p, 0) }.getOrNull() != null
        } ?: return ""
        val label = runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()?.trim().orEmpty()
        return label.ifEmpty { pkg }
    }

    private suspend fun rootLocked(ctx: Context) {
        val start = System.currentTimeMillis()
        var local: File? = null
        var pushed = false
        var keepPayload = false
        try {
            if (!Wireless.live()) {
                fail("wireless debugging is not linked. tap the chain link icon at the top and pair it, then try again.", St.IDLE)
                return
            }
            state.value = Info(St.WORKING, "checking the headset", "reading model, build and kernel", 0, emptyList(), state.value.check)
            val c0 = readCheck(ctx)
            state.value = Info(St.WORKING, "checking the headset", "reading model, build, kernel and power", 0, emptyList(), c0)
            if (c0.rooted) {
                useExistingRoot(ctx, c0)
                return
            }
            if (!c0.ok) {
                fail(c0.why, blockSt(c0), check = c0)
                return
            }
            if (c0.device == "hollywood") {
                rootKugel(ctx, start)
                return
            }

            state.value = Info(St.WORKING, "reading the ReLapse root runner", "", 0, emptyList(), c0)
            val asset = runCatching { ctx.assets.open(ASSET) }.getOrNull()
            if (asset == null) {
                fail("the ReLapse root runner is missing from this build", check = c0)
                return
            }
            val f = File(ctx.cacheDir, "ge_one.sh")
            local = f
            try {
                asset.use { ins -> f.outputStream().use { out -> ins.copyTo(out, 64 * 1024) } }
            } catch (e: Exception) {
                fail("could not unpack the root runner: ${e.message ?: e.javaClass.simpleName}", check = c0)
                return
            }
            if (sha256(f) != RUNNER_SHA) {
                fail("the root runner failed its local hash check", check = c0)
                return
            }

            state.value = Info(St.WORKING, "pushing the ReLapse root runner (12 MB)", "this takes a few seconds", 0, emptyList(), c0)
            val pushRes = Wireless.pushFile(f, SCRIPT)
            if (!pushRes.startsWith("pushed ")) {
                fail("could not push the root runner: $pushRes", check = c0)
                return
            }
            pushed = true
            val prep = exec("rm -f $OUT $RC $LOG 2>/dev/null; chmod 755 $SCRIPT 2>/dev/null; sha256sum $SCRIPT 2>/dev/null")
            if (!prep.contains(RUNNER_SHA)) {
                fail("the root runner on the headset failed its hash check", check = c0)
                return
            }
            for (i in 0 until 12) {
                val load = exec("cat /proc/loadavg 2>/dev/null").trim().substringBefore(' ').toDoubleOrNull()
                if (load == null || load <= 1.5) break
                delay(700)
            }

            // Check again right before the one allowed run, in case anything changed.
            val c1 = readCheck(ctx)
            if (c1.rooted) {
                useExistingRoot(ctx, c1)
                return
            }
            if (!c1.ok) {
                fail(c1.why, blockSt(c1), check = c1)
                return
            }
            if (!c1.bootId.matches(Regex("[0-9A-Za-z-]{8,64}"))) {
                fail("could not read the boot id. restart the headset, then try again.", check = c1)
                return
            }
            val openApp = openOtherApp(ctx)
            if (openApp.isNotEmpty()) {
                fail("close $openApp before you start root. an open app can close or crash when root turns on. nothing was started.", St.WAIT, check = c1)
                return
            }
            // From here on the one try is spent, whatever the outcome. one.sh
            // writes the shell marker itself; the app copy keeps the one-try
            // rule even if the shell marker is removed before the next check.
            val markedCheck = c1.copy(bootUsed = true)
            marked = markedCheck
            val localSaved = ctx.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE)
                .edit().putString("boot", c1.bootId).putString("run_boot", c1.bootId).putLong("run_at", System.currentTimeMillis()).commit()
            if (!localSaved) {
                marked = c1
                fail("could not save the one-try marker. nothing was started. restart the headset, then try again.", check = c1)
                return
            }
            state.value = Info(
                St.WORKING, "starting the exploit (one try this boot)", "ReLapse one.sh method", 0, emptyList(), markedCheck,
                battery = markedCheck.batteryLevel, tempC = markedCheck.batteryTempC
            )
            // Run the ReLapse one.sh runner itself, detached, and watch its
            // output files. The script extracts and hashes the payload, writes
            // the marker, starts the race, waits on the log, then checks su.
            val launch = exec(
                "rm -f $OUT $RC $LOG 2>/dev/null; " +
                    "nohup setsid sh -c 'sh $SCRIPT > $OUT 2>&1; echo \$? > $RC' </dev/null >/dev/null 2>&1 & " +
                    "sleep 1; echo LAUNCHED"
            )
            if (!launch.contains("LAUNCHED")) {
                fail("could not start the root runner. check that wireless debugging is still linked, then restart the headset.", start = start, check = markedCheck)
                return
            }

            val deadline = start + WINDOW_MS
            var lastTail = emptyList<String>()
            var success = false
            var failReason = ""
            val lastBattery = markedCheck.batteryLevel
            val lastTempC = markedCheck.batteryTempC
            while (System.currentTimeMillis() < deadline) {
                delay(2000)
                var elapsed = (System.currentTimeMillis() - start) / 1000
                var r = try { Wireless.execResult(RUNNER_WATCH, 15_000) } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }
                if (r == null) {
                    state.value = Info(
                        St.WORKING, "reconnecting wireless debugging after the race",
                        "the kernel race can restart adb. keep the headset awake.", elapsed, lastTail, markedCheck,
                        battery = lastBattery, tempC = lastTempC
                    )
                    try { Wireless.connect(ctx, 0) } catch (e: CancellationException) { throw e } catch (e: Throwable) {}
                    delay(1500)
                    r = try { Wireless.execResult(RUNNER_WATCH, 15_000) } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }
                }
                if (r == null) {
                    state.value = Info(
                        St.WORKING, "waiting for wireless debugging to come back",
                        "keep the headset awake and near your router or phone hotspot.", elapsed, lastTail, markedCheck,
                        battery = lastBattery, tempC = lastTempC
                    )
                    continue
                }
                val lines = r.out.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val rc = lines.firstOrNull { it.startsWith("RC=") }?.substringAfter('=').orEmpty()
                val outLines = lines.firstOrNull { it.startsWith("OUT=") }?.substringAfter('=')?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                val logLines = lines.firstOrNull { it.startsWith("LOG=") }?.substringAfter('=')?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                if (outLines.isNotEmpty() || logLines.isNotEmpty()) lastTail = (outLines + logLines).takeLast(3)
                if (rc.isNotEmpty()) {
                    success = rc == "0"
                    if (!success) failReason = "the ReLapse root script failed"
                    break
                }
                elapsed = (System.currentTimeMillis() - start) / 1000
                val mins = elapsed / 60
                val secs = elapsed % 60
                state.value = Info(
                    St.WORKING, "kernel race running — ${mins}m ${secs}s",
                    "ReLapse one.sh is running. one try this boot. keep the headset awake. typical time is about 1 to 3 minutes.",
                    elapsed, lastTail, markedCheck, battery = lastBattery, tempC = lastTempC
                )
            }

            val spent = (System.currentTimeMillis() - start) / 1000
            if (success) {
                val finalTail = exec("tail -n 4 $OUT 2>/dev/null; grep -E 'RESULT|SU_READY|CAPS_ALL_OK|ROOT_FULL_OK' $LOG 2>/dev/null | tail -n 3", 10_000)
                    .lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5).ifEmpty { lastTail }
                state.value = Info(
                    St.WORKING, "root is live, starting temp root", "wiring the app's root shell", spent, finalTail, markedCheck,
                    battery = lastBattery, tempC = lastTempC
                )
                val trMsg = ensureTempRoot(ctx)
                if (TempRoot.active()) {
                    // Temp root is its own root process now, so the runner files
                    // and payload copy can go. Read the check before cleanup, so
                    // the result still shows the headset as rooted.
                    val doneCheck = readCheck(ctx)
                    exec(cleanupCmd(), 15_000)
                    state.value = Info(
                        St.SUCCESS, "root ready",
                        "the ReLapse root method finished and temp root is on. root is live until this headset restarts, and " +
                            "live attach and every root feature work now. $trMsg",
                        spent, finalTail, doneCheck
                    )
                } else {
                    // Keep the su daemon and runner files alive so start temp root
                    // can work again in this boot. Only restore performance mode.
                    keepPayload = true
                    exec(PERF_OFF, 8_000)
                    state.value = Info(
                        St.FAILED, "rooted, temp root off",
                        "the headset is rooted until restart, but temp root did not start: $trMsg. " +
                            "open settings and tap start temp root, or check root again.",
                        spent, finalTail, readCheck(ctx)
                    )
                }
            } else {
                val failOut = exec("tail -n 4 $OUT 2>/dev/null; tail -n 4 $LOG 2>/dev/null", 10_000)
                    .lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(5).ifEmpty { lastTail }
                val markNow = exec("cat $MARK 2>/dev/null", 8_000).trim()
                val started = markNow == c1.bootId
                exec(cleanupCmd(), 15_000)
                val why = when {
                    failReason.isNotEmpty() -> failReason
                    else -> "the root runner did not finish in ${WINDOW_MS / 60_000} minutes"
                }
                if (started) {
                    state.value = Info(
                        St.FAILED, "not rooted",
                        "$why. restart the headset, then try again. one try per boot.",
                        spent, failOut, markedCheck
                    )
                } else {
                    // one.sh writes the marker just before it starts the
                    // payload. No marker means nothing ran, so free the boot.
                    runCatching {
                        ctx.getSharedPreferences(SAFE_PREFS, Context.MODE_PRIVATE).edit().remove("boot").apply()
                    }
                    marked = c1
                    state.value = Info(
                        St.FAILED, "not rooted",
                        "$why. the exploit did not start, so this boot's try is still free. check the headset, then try again.",
                        spent, failOut, c1
                    )
                }
            }
        } finally {
            if (pushed) {
                if (keepPayload) {
                    runCatching { withContext(NonCancellable) { exec(PERF_OFF, 8_000) } }
                } else {
                    runCatching { withContext(NonCancellable) { exec(cleanupCmd(), 15_000) } }
                }
            }
            runCatching { local?.delete() }
        }
    }
}
