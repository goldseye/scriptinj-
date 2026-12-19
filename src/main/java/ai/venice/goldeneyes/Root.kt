package ai.venice.goldeneyes

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The app's own superuser grant.
 *
 * A rooted headset lets the helper run straight from the app, so live attach
 * to a stock game needs no wireless debugging link. The root manager shows
 * one prompt the first time. Without root the state is ABSENT at once and
 * the patch path stays available.
 */
object Root {
    enum class St { UNKNOWN, READY, DENIED, ABSENT }

    val status = MutableStateFlow(St.UNKNOWN)

    @Volatile private var suPath: String? = null
    @Volatile private var legacy = false
    @Volatile private var beforeTemp: St? = null
    private val gate = Mutex()

    private val paths = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/debug_ramdisk/su",
        "/su/bin/su"
    )

    data class Res(val code: Int, val out: String)

    private fun run(cmd: List<String>, timeoutMs: Long): Res {
        var p: Process? = null
        return try {
            p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(1024)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            out.append(buf, 0, n)
                        }
                    }
                }
            }
            reader.isDaemon = true
            reader.start()
            val done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!done) {
                p.destroyForcibly()
                Res(124, "timed out")
            } else {
                reader.join(500)
                Res(p.exitValue(), out.toString())
            }
        } catch (e: Exception) {
            Res(127, e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { p?.destroy() }
        }
    }

    /**
     * Asks the root manager for access. A granted app returns at once with no
     * prompt. Call with ask=false to skip the prompt when the answer is not
     * needed yet.
     */
    suspend fun probe(ask: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        gate.withLock {
            if (TempRoot.active()) {
                status.value = St.READY
                return@withLock true
            }
            // ask=true re-checks, so a revoke from the root manager is noticed.
            if (!ask && status.value != St.UNKNOWN) return@withLock status.value == St.READY && suPath != null
            status.value = St.UNKNOWN
            val found = ArrayList<String>()
            for (p in paths) if (File(p).exists()) found += p
            if (found.isEmpty()) found += "su"
            var denied = false
            for (c in found) {
                var r = run(listOf(c, "-c", "id"), 60_000)
                if (r.code == 0 && r.out.contains("uid=0")) {
                    suPath = c
                    legacy = false
                    status.value = St.READY
                    return@withLock true
                }
                // Old AOSP su has no -c flag and takes a uid first.
                if (r.code != 127 && r.code != 126 &&
                    (r.out.contains("invalid uid/gid") || r.out.contains("unknown option", ignoreCase = true))
                ) {
                    val old = run(listOf(c, "0", "id"), 20_000)
                    if (old.code == 0 && old.out.contains("uid=0")) {
                        suPath = c
                        legacy = true
                        status.value = St.READY
                        return@withLock true
                    }
                    r = old
                }
                if (r.code != 127 && r.code != 126) denied = true
                if (r.code != 127 &&
                    (r.out.contains("denied", ignoreCase = true) || r.out.contains("not allowed", ignoreCase = true))
                ) {
                    denied = true
                }
            }
            suPath = null
            legacy = false
            status.value = when {
                TempRoot.active() -> St.READY
                denied -> St.DENIED
                else -> St.ABSENT
            }
            TempRoot.active()
        }
    }

    /**
     * Checks for root in the order that avoids an app su prompt: the root
     * manager grant, then a rooted adb shell (which starts temp root), then
     * the normal root manager probe. A temporary root that only allows the
     * adb shell (like the Quest one-boot root) works through this.
     */
    suspend fun check(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        // Pick up a temp root agent left alive by an earlier app process
        // before asking the app-uid su, which may have no manager to answer it.
        runCatching { TempRoot.refresh(ctx) }
        if (TempRoot.active()) {
            status.value = St.READY
            return@withContext true
        }
        if (suReady()) return@withContext true
        // Quest 2: a running Kugel root shell lasts until the headset restarts.
        if (Kugel.rootAlive()) {
            // Respect a user who turned app root off this boot. The headset is
            // still rooted until restart, so the state stays READY.
            if (TempRoot.stoppedByUser(ctx)) {
                status.value = St.READY
                return@withContext false
            }
            runCatching { TempRoot.start(ctx, auto = true) }
            if (TempRoot.active()) {
                status.value = St.READY
                return@withContext true
            }
            if (runCatching { Kugel.rootAlive() }.getOrDefault(false)) {
                status.value = St.READY
                return@withContext false
            }
        }
        if (Wireless.live()) {
            val via = runCatching { Wireless.exec("su -c id 2>&1") }.getOrDefault("")
            if (Regex("(^|\\s)uid=0\\b").containsMatchIn(via)) {
                if (TempRoot.stoppedByUser(ctx)) {
                    status.value = St.READY
                    return@withContext false
                }
                val msg = runCatching { TempRoot.start(ctx, auto = true) }.getOrNull()
                if (TempRoot.active()) {
                    status.value = St.READY
                    return@withContext true
                }
                val still = runCatching { Wireless.exec("su -c id 2>&1") }.getOrDefault("")
                if (Regex("(^|\\s)uid=0\\b").containsMatchIn(still)) {
                    status.value = St.READY
                    return@withContext false
                }
                Log.d("root check: the adb shell has su, but temp root did not start: ${msg ?: "unknown reason"}")
            }
        }
        probe(true)
    }

    /** Runs one command as root. Uses temp root when it is active, else the root manager. */
    suspend fun exec(cmd: String, timeoutMs: Long = 30_000): Res {
        if (TempRoot.active()) {
            val r = TempRoot.exec(cmd, timeoutMs)
            val transportFailed = r.code == 127 &&
                (r.out == "temp root is off" || r.out == "the temp root agent is gone" ||
                    r.out == "could not send the command to temp root" ||
                    r.out.startsWith("the temp root command failed"))
            if (!transportFailed) return r
            // The temp root agent vanished. Fall back only when a real su grant exists.
            if (!suReady()) return r
        }
        return suExec(cmd, timeoutMs)
    }

    /** Runs one command through the root manager grant, ignoring temp root. */
    internal suspend fun suExec(cmd: String, timeoutMs: Long = 30_000): Res = withContext(Dispatchers.IO) {
        val su = suPath ?: return@withContext Res(127, "no superuser")
        val argv = if (legacy) listOf(su, "0", "sh", "-c", cmd) else listOf(su, "-c", cmd)
        run(argv, timeoutMs)
    }

    /** True when the root manager grant alone can run commands right now. */
    internal fun suReady(): Boolean = status.value == St.READY && suPath != null

    /** Starts a long lived su process for cmd, or null when su is not available. */
    internal fun stream(cmd: String): Process? {
        val su = suPath ?: return null
        if (!suReady()) return null
        val argv = if (legacy) listOf(su, "0", "sh", "-c", cmd) else listOf(su, "-c", cmd)
        return runCatching { ProcessBuilder(argv).redirectErrorStream(true).start() }.getOrNull()
    }

    /**
     * Keeps the root state in step when temp root starts or stops.
     *
     * keepReady is true when the one-boot root shell that fed temp root is
     * still alive after temp root stops (Kugel on Quest 2, or a rooted adb
     * shell from the Quest 3/3S script). The headset is still rooted until
     * restart, so the state stays READY and temp root can start again.
     */
    fun syncTemp(active: Boolean, keepReady: Boolean = false) {
        if (active) {
            if (beforeTemp == null) beforeTemp = status.value
            status.value = St.READY
            return
        }
        val prev = beforeTemp
        beforeTemp = null
        if (suReady()) return
        if (keepReady) {
            status.value = St.READY
            return
        }
        // Put back the answer from before temp root when there is one. A fresh
        // startup probe result (DENIED, ABSENT, UNKNOWN) stays as it is.
        if (prev != null && prev != St.READY) {
            status.value = prev
        } else if (status.value == St.READY || prev == St.READY) {
            status.value = St.UNKNOWN
        }
    }

    /** True when the app can run commands as root right now, by su or by temp root. */
    fun ready(): Boolean = suReady() || TempRoot.active()

    fun label(): String = when (status.value) {
        St.READY -> "root ready"
        St.DENIED -> "root denied"
        St.ABSENT -> "no root"
        St.UNKNOWN -> "checking root"
    }
}
