package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Temporary root for a Meta Quest 3 or Quest 3S, for one boot only.
 *
 * It runs the same kernel-race payload as the ReLapse tool (uar466), with the
 * same strict gates, through this app's own wireless debugging shell:
 *
 *  - only Quest 3 (eureka) build 53145330037100520 and Quest 3S (panther)
 *    build 4183210024500610, kernel 5.10.252, after Android boot completes;
 *  - one exploit run per boot (marker /data/local/tmp/.relapse.boot);
 *  - the payload must match its SHA-256 before and after the push;
 *  - nothing is flashed and no boot or system partition is written. The root
 *    daemon and su live in tmpfs and are gone after a restart.
 *
 * When root comes up, the seeded MagiskSU policy allows the adb shell (uid
 * 2000) only, so this app starts [TempRoot] through that shell. That gives
 * the app a root shell until the headset restarts.
 */
object RootTool {
    private const val BUILD_PANTHER = "4183210024500610"
    private const val BUILD_EUREKA = "53145330037100520"
    private const val KERNEL_PREFIX = "5.10.252"
    private val KNOWN_KERNELS = setOf(
        "5.10.252-g5f77d6a0d7d3", "5.10.252-g6deb404545b9", "5.10.252-g3da587732ff5"
    )
    private const val EXPECTED_SHA = "766d17edfe67562361c8a0ac6a4d25ad6f68634b3dc03ee19fa17b8242ef49c9"
    private const val ASSET = "root/uar466"
    private const val BIN = "/data/local/tmp/uar/uar466_panther"
    private const val LOG = "/data/local/tmp/ge_root.log"
    private const val PIDF = "/data/local/tmp/ge_root.pid"
    private const val MARK = "/data/local/tmp/.relapse.boot"
    private const val WINDOW_MS = 20 * 60_000L
    private const val PATH = "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:" +
        "/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin"

    enum class St { IDLE, UNSUPPORTED, READY, WORKING, SUCCESS, FAILED }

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
        val check: Check? = null
    )

    val state = MutableStateFlow(Info(detail = "tap check my headset"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)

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
        runCatching { Wireless.execResult(cmd, timeoutMs) }.getOrNull()?.out ?: ""

    private suspend fun readCheck(): Check {
        if (!Wireless.live()) {
            return Check(linked = false, why = "wireless debugging is not linked. pair it in settings first.")
        }
        val cmd = "echo \"D=\$(getprop ro.product.device 2>/dev/null)\"; " +
            "echo \"M=\$(getprop ro.product.model 2>/dev/null)\"; " +
            "echo \"B=\$(getprop ro.build.version.incremental 2>/dev/null)\"; " +
            "echo \"K=\$(uname -r 2>/dev/null)\"; " +
            "echo \"A=\$(getprop ro.build.version.release 2>/dev/null)\"; " +
            "echo \"C=\$(getprop sys.boot_completed 2>/dev/null)\"; " +
            "echo \"I=\$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)\"; " +
            "echo \"R=\$(cat $MARK 2>/dev/null)\"; " +
            "echo \"S1=\$(/system/bin/su -c 'id -u' 2>/dev/null)\"; " +
            "echo \"S2=\$(/data/local/tmp/su -c 'id -u' 2>/dev/null)\"; " +
            "echo \"U=\$(id -u 2>/dev/null)\""
        val res = runCatching { Wireless.execResult(cmd, 15_000) }.getOrNull()
            ?: return Check(linked = false, why = "the adb shell did not answer. reconnect wireless debugging and try again.")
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
        val bootDone = m["C"] == "1"
        val bootId = m["I"].orEmpty()
        val marker = m["R"].orEmpty()
        val s1 = m["S1"].orEmpty()
        val s2 = m["S2"].orEmpty()
        val shell = m["U"].orEmpty()
        val rooted = s1 == "0" || s2 == "0" || shell == "0"
        val supported = dev == "panther" || dev == "eureka"
        val want = when (dev) {
            "panther" -> BUILD_PANTHER
            "eureka" -> BUILD_EUREKA
            else -> ""
        }
        val buildOk = supported && build == want
        val kernelOk = kernel.startsWith(KERNEL_PREFIX)
        val kernelKnown = kernel in KNOWN_KERNELS
        val bootUsed = bootId.isNotEmpty() && bootId == marker
        val bootIdOk = bootId.matches(Regex("[0-9A-Za-z-]{8,64}"))
        val label = when (dev) {
            "panther" -> "Quest 3S (panther)"
            "eureka" -> "Quest 3 (eureka)"
            else -> dev.ifBlank { "unknown device" }
        }
        val why = when {
            rooted -> "already rooted this boot"
            !supported -> "this device is not a Quest 3 or Quest 3S ($label)"
            !buildOk -> "this build is not supported. $label needs build ${want.ifEmpty { "?" }}; this one is ${build.ifBlank { "unknown" }}"
            !kernelOk -> "kernel ${kernel.ifBlank { "unknown" }} is not the 5.10.252 tree"
            !bootDone -> "Android is still booting. wait a moment, then check again"
            !bootIdOk -> "could not read the boot id. restart the headset, then try again"
            bootUsed -> "this boot already used its one exploit attempt. restart the headset, then try again"
            else -> "ready to root this boot"
        }
        val ok = rooted || (supported && buildOk && kernelOk && bootDone && bootIdOk && !bootUsed)
        return Check(
            linked = true, device = dev, model = m["M"].orEmpty(), build = build, kernel = kernel,
            android = m["A"].orEmpty(), deviceLabel = label, wanted = want, bootDone = bootDone,
            bootId = bootId, marker = marker, shellUid = shell, suUid = s1.ifEmpty { s2 },
            rooted = rooted, supported = supported, buildOk = buildOk, kernelOk = kernelOk,
            kernelKnown = kernelKnown, bootUsed = bootUsed, ok = ok, why = why
        )
    }

    /** Reads the headset model, build, kernel and root state, and says whether root can run. */
    suspend fun inspect(): Check = withContext(Dispatchers.IO) {
        val c = readCheck()
        if (!running.get()) {
            val st = when {
                c.ok -> St.READY
                !c.linked -> St.IDLE
                else -> St.UNSUPPORTED
            }
            state.value = Info(st, if (c.ok) "checked" else "not ready", c.why.ifBlank { "checked" }, check = c)
        }
        c
    }

    private val WATCH = "L=$LOG; " +
        "U=''; if [ -x /system/bin/su ]; then U=\$(/system/bin/su -c 'id -u' 2>/dev/null); fi; " +
        "echo \"UID=\$U\"; " +
        "if grep -q 'RESULT caps=all' \"\$L\" 2>/dev/null && grep -q 'traditional /system/bin/su rc=0' \"\$L\" 2>/dev/null && " +
        "grep -q 'UI-safe /system/bin/sh untouched' \"\$L\" 2>/dev/null && grep -q 'SU_READY' \"\$L\" 2>/dev/null; then echo 'STATE=success'; " +
        "elif grep -qE 'exploit attempts exhausted|caps phase failed|SELinux enforcing write exhausted|cred leak / KASLR slide failed|SU_NOT_READY' \"\$L\" 2>/dev/null; then echo 'STATE=failed'; " +
        "elif [ \"\$U\" = '0' ]; then echo 'STATE=success'; " +
        "elif [ -f $PIDF ] && [ ! -d \"/proc/\$(cat $PIDF 2>/dev/null)\" ]; then echo 'STATE=exited'; " +
        "else echo 'STATE=running'; fi; " +
        "tail -n 2 \"\$L\" 2>/dev/null"

    // Stops the payload started by this run, removes the payload and its logs,
    // restores performance mode, and keeps the one-try marker so this boot
    // cannot run the exploit again. The launch command rewrites the pid file
    // right before it starts, so the recorded pid belongs to this run.
    private fun cleanupCmd(): String =
        "P=\$(cat $PIDF 2>/dev/null); case \"\$P\" in ''|*[!0-9]*) ;; *) " +
            "kill \"\$P\" 2>/dev/null; sleep 0.2; kill -9 \"\$P\" 2>/dev/null ;; esac; " +
            "rm -f $PIDF $LOG $BIN 2>/dev/null; rmdir /data/local/tmp/uar 2>/dev/null; " +
            "cmd power set-fixed-performance-mode-enabled false 2>/dev/null; echo cleaned"

    private suspend fun ensureTempRoot(ctx: Context): String {
        if (TempRoot.active()) return "temp root is already on"
        val msg = runCatching { TempRoot.start(ctx) }.getOrElse { it.message ?: "temp root did not start" }
        if (!TempRoot.active()) runCatching { Root.check(ctx) }
        return msg
    }

    /** Starts the one exploit run for this boot in the background. Safe to call twice. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return
        // Foreground service with a wake lock and wifi lock, so the headset
        // stays awake and the polling process stays alive for the whole race.
        runCatching { app.startForegroundService(Intent(app, RootKeepService::class.java)) }
        scope.launch {
            try {
                rootLocked(app)
            } catch (e: CancellationException) {
                runCatching { withContext(NonCancellable) { exec(cleanupCmd()) } }
                state.value = Info(St.FAILED, "stopped", "rooting was stopped. restart the headset if the exploit had already started.", check = state.value.check)
            } catch (e: Throwable) {
                runCatching { exec(cleanupCmd()) }
                state.value = Info(
                    St.FAILED, "failed",
                    (e.message ?: e.javaClass.simpleName) + ". restart the headset, then try again.",
                    check = state.value.check
                )
            } finally {
                running.set(false)
                runCatching { app.stopService(Intent(app, RootKeepService::class.java)) }
            }
        }
    }

    private suspend fun fail(msg: String, st: St = St.FAILED, start: Long = 0L, tail: List<String> = emptyList(), check: Check? = null) {
        state.value = Info(
            st, if (st == St.UNSUPPORTED) "not supported" else "failed", msg,
            if (start > 0L) (System.currentTimeMillis() - start) / 1000 else 0L, tail, check ?: state.value.check
        )
    }

    private suspend fun useExistingRoot(ctx: Context, c: Check) {
        state.value = Info(St.WORKING, "root is already live", "starting temp root", 0, emptyList(), c)
        val msg = ensureTempRoot(ctx)
        if (TempRoot.active()) {
            state.value = Info(St.SUCCESS, "root ready", "this boot is already rooted. $msg", 0, emptyList(), c)
        } else {
            fail("this boot is rooted, but temp root did not start: $msg", check = c)
        }
    }

    private suspend fun rootLocked(ctx: Context) {
        val start = System.currentTimeMillis()
        var local: File? = null
        var perfOn = false
        var pushed = false
        try {
            if (!Wireless.live()) {
                fail("wireless debugging is not linked. pair it in settings, then try again.", St.IDLE)
                return
            }
            state.value = Info(St.WORKING, "checking the headset", "reading model, build and kernel", 0, emptyList(), state.value.check)
            val c0 = readCheck()
            state.value = Info(St.WORKING, "checking the headset", "reading model, build and kernel", 0, emptyList(), c0)
            if (c0.rooted) {
                useExistingRoot(ctx, c0)
                return
            }
            if (!c0.ok) {
                fail(c0.why, if (c0.linked) St.UNSUPPORTED else St.IDLE, check = c0)
                return
            }

            state.value = Info(St.WORKING, "reading the root payload", "", 0, emptyList(), c0)
            val asset = runCatching { ctx.assets.open(ASSET) }.getOrNull()
            if (asset == null) {
                fail("the root payload is missing from this build", check = c0)
                return
            }
            val f = File(ctx.cacheDir, "ge_uar466.bin")
            local = f
            try {
                asset.use { ins -> f.outputStream().use { out -> ins.copyTo(out, 64 * 1024) } }
            } catch (e: Exception) {
                fail("could not unpack the root payload: ${e.message ?: e.javaClass.simpleName}", check = c0)
                return
            }
            if (sha256(f) != EXPECTED_SHA) {
                fail("the root payload failed its local hash check", check = c0)
                return
            }

            state.value = Info(St.WORKING, "pushing the root payload (9 MB)", "this takes a few seconds", 0, emptyList(), c0)
            val pushRes = Wireless.pushFile(f, BIN)
            if (!pushRes.startsWith("pushed ")) {
                fail("could not push the root payload: $pushRes", check = c0)
                return
            }
            pushed = true
            val prep = exec("mkdir -p /data/local/tmp/uar; chmod 755 $BIN; sha256sum $BIN 2>/dev/null")
            if (!prep.contains(EXPECTED_SHA)) {
                fail("the root payload on the headset failed its hash check", check = c0)
                return
            }

            state.value = Info(St.WORKING, "preparing performance mode", "the race needs a quiet CPU", 0, emptyList(), c0)
            exec("cmd power set-fixed-performance-mode-enabled true 2>&1")
            perfOn = true
            for (i in 0 until 12) {
                val load = exec("cat /proc/loadavg 2>/dev/null").trim().substringBefore(' ').toDoubleOrNull()
                if (load == null || load <= 1.5) break
                delay(700)
            }

            // Check again right before the one allowed run, in case anything changed.
            val c1 = readCheck()
            if (c1.rooted) {
                useExistingRoot(ctx, c1)
                return
            }
            if (!c1.ok) {
                fail(c1.why, if (c1.linked) St.UNSUPPORTED else St.IDLE, check = c1)
                return
            }
            if (!c1.bootId.matches(Regex("[0-9A-Za-z-]{8,64}"))) {
                fail("could not read the boot id. restart the headset, then try again.", check = c1)
                return
            }
            val markOut = exec("printf '%s\\n' '${c1.bootId}' > $MARK && cat $MARK 2>/dev/null").trim()
            if (markOut != c1.bootId) {
                fail("could not write the one-try marker. nothing was started.", check = c1)
                return
            }
            // From here on the one try is spent, whatever the outcome.
            val markedCheck = c1.copy(bootUsed = true)

            state.value = Info(St.WORKING, "starting the exploit (one try this boot)", "", 0, emptyList(), markedCheck)
            val launch = exec(
                "export PATH=$PATH; rm -f $LOG $PIDF 2>/dev/null; " +
                    "nohup setsid /system/bin/sh -c 'echo \$\$ > $PIDF; exec $BIN' </dev/null >$LOG 2>&1 & " +
                    "sleep 1; P=\$(cat $PIDF 2>/dev/null); " +
                    "if [ -n \"\$P\" ] && [ -d /proc/\$P ]; then echo LAUNCHED; else echo NOSTART; fi"
            )
            if (!launch.contains("LAUNCHED")) {
                val lt = exec("tail -n 2 $LOG 2>/dev/null", 8_000).lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(2)
                fail(
                    "could not start the exploit process. check that wireless debugging is still linked, restart the headset, then try again.",
                    start = start, tail = lt, check = markedCheck
                )
                return
            }

            val deadline = start + WINDOW_MS
            var lastTail = emptyList<String>()
            var success = false
            var failReason = ""
            while (System.currentTimeMillis() < deadline) {
                delay(3500)
                var elapsed = (System.currentTimeMillis() - start) / 1000
                var r = runCatching { Wireless.execResult(WATCH, 15_000) }.getOrNull()
                if (r == null) {
                    state.value = Info(
                        St.WORKING, "reconnecting wireless debugging after the race",
                        "the kernel race can restart adb. keep the headset awake.", elapsed, lastTail, c1
                    )
                    runCatching { Wireless.connect(ctx, 0) }
                    elapsed = (System.currentTimeMillis() - start) / 1000
                    r = runCatching { Wireless.execResult(WATCH, 15_000) }.getOrNull()
                }
                if (r == null) {
                    state.value = Info(
                        St.WORKING, "waiting for wireless debugging to come back",
                        "keep the headset awake and near your router or phone hotspot.", elapsed, lastTail, c1
                    )
                    continue
                }
                val lines = r.out.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val st = lines.firstOrNull { it.startsWith("STATE=") }?.substringAfter('=') ?: "running"
                val uid = lines.firstOrNull { it.startsWith("UID=") }?.substringAfter('=').orEmpty()
                val tail = lines.filter { !it.startsWith("UID=") && !it.startsWith("STATE=") }.takeLast(3)
                if (tail.isNotEmpty()) lastTail = tail
                if (st == "success" || uid == "0") {
                    success = true
                    break
                }
                if (st == "failed") {
                    failReason = "the exploit reported a failure"
                    break
                }
                if (st == "exited") {
                    delay(1200)
                    val r2 = runCatching { Wireless.execResult(WATCH, 15_000) }.getOrNull()
                    val l2 = r2?.out?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                    val st2 = l2.firstOrNull { it.startsWith("STATE=") }?.substringAfter('=') ?: ""
                    val uid2 = l2.firstOrNull { it.startsWith("UID=") }?.substringAfter('=').orEmpty()
                    val t2 = l2.filter { !it.startsWith("UID=") && !it.startsWith("STATE=") }.takeLast(3)
                    if (st2 == "success" || uid2 == "0") {
                        success = true
                        break
                    }
                    if (t2.isNotEmpty()) lastTail = t2
                    failReason = "the exploit exited before root"
                    break
                }
                val mins = elapsed / 60
                val secs = elapsed % 60
                state.value = Info(
                    St.WORKING, "kernel race running — ${mins}m ${secs}s",
                    "one try this boot. keep the headset awake. typical time is about 1 to 3 minutes.",
                    elapsed, lastTail, c1
                )
            }

            val spent = (System.currentTimeMillis() - start) / 1000
            exec(cleanupCmd(), 15_000)
            if (success) {
                var rootUp = false
                for (i in 0 until 6) {
                    val idOut = exec("/system/bin/su -c id 2>&1", 8_000)
                    if (Regex("(^|\\s)uid=0\\b").containsMatchIn(idOut)) {
                        rootUp = true
                        break
                    }
                    delay(500)
                }
                if (!rootUp) {
                    fail("the exploit finished, but su did not answer as root. restart the headset, then try again.", start = start, tail = lastTail, check = markedCheck)
                    return
                }
                state.value = Info(St.WORKING, "root is live, starting temp root", "wiring the app's root shell", spent, lastTail, c1)
                val trMsg = ensureTempRoot(ctx)
                if (TempRoot.active()) {
                    state.value = Info(
                        St.SUCCESS, "root ready",
                        "root is live until this headset restarts, and temp root is on. live attach and every root feature " +
                            "work now. $trMsg",
                        spent, lastTail, readCheck()
                    )
                } else {
                    state.value = Info(
                        St.FAILED, "rooted, temp root off",
                        "the headset is rooted until restart, but temp root did not start: $trMsg. " +
                            "open settings and tap start temp root, or check root again.",
                        spent, lastTail, readCheck()
                    )
                }
            } else {
                val why = if (failReason.isNotEmpty()) failReason else "the exploit did not finish in ${WINDOW_MS / 60_000} minutes"
                state.value = Info(
                    St.FAILED, "not rooted",
                    "$why. restart the headset, then try again. one try per boot.",
                    spent, lastTail, markedCheck
                )
            }
        } finally {
            if (perfOn || pushed) {
                runCatching { withContext(NonCancellable) { exec(cleanupCmd(), 15_000) } }
            }
            runCatching { local?.delete() }
        }
    }
}
