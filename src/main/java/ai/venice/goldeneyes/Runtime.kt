package ai.venice.goldeneyes

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Drives the injector on the device so a stock, unmodified game can be attached to while it runs.
 *
 * With root the app runs frida-inject straight from the root shell: no helper
 * server and no wireless debugging link are needed. Wireless stays as a fallback
 * for a rooted adb shell. Everything lands in /data/local/tmp under dot names,
 * so a file scan sees nothing familiar.
 */
object Runtime {
    private const val DIR = "/data/local/tmp"
    const val INJECT = "$DIR/.fi"
    private const val SCRIPT = "$DIR/.s.js"
    private const val LOG = "$DIR/.fi.log"
    private const val PREFS = "ge_runtime"
    private const val KEY_ROOT = "rootmode"

    @Volatile private var rootMode = false
    @Volatile private var localRoot = false
    @Volatile private var appCtx: Context? = null
    /** Serializes injector starts so only one helper is launched at a time. */
    internal val launchGate = Mutex()

    /** Restores the saved backend choice. */
    fun restore(ctx: Context) {
        appCtx = ctx.applicationContext
        rootMode = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ROOT, false)
    }

    private fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun setRoot(ctx: Context, on: Boolean) {
        rootMode = on
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ROOT, on).apply()
    }

    /** True when the helper can be reached, by root or by the wireless link. */
    fun linked(): Boolean = (localRoot && Root.ready()) || Wireless.live()

    /** Probes root and wires the backend without pushing any binary yet. */
    suspend fun prepare(ctx: Context): String? = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        acquire(ctx)
    }

    /** Runs one helper command with the best backend that is up. */
    internal suspend fun shell(cmd: String): String = sh(cmd)

    /** Runs one helper command with the best backend that is up. */
    private suspend fun sh(cmd: String): String {
        if (localRoot) {
            // Root can go away when temp root stops. Do not keep sending
            // commands to a dead root backend.
            if (Root.ready()) return Root.exec(cmd).out.trim()
            localRoot = false
        }
        if (!Wireless.live()) return ""
        return if (rootMode) Wireless.exec("su -c " + sq(cmd)).trim() else Wireless.exec(cmd).trim()
    }

    /**
     * Makes sure commands reach the device as root. Returns null on success,
     * otherwise a reason the user can act on.
     */
    private suspend fun acquire(ctx: Context): String? {
        // Root is already up. Skip a fresh probe and temp root round trip on
        // every attach, so adding mods does not stall for seconds.
        if (Root.ready()) {
            localRoot = true
            if (!rootMode) setRoot(ctx, true)
            return null
        }
        if (Root.check(ctx)) {
            localRoot = true
            setRoot(ctx, true)
            return null
        }
        localRoot = false
        if (Wireless.live()) {
            val out = runCatching { Wireless.exec("su -c id 2>/dev/null || echo no") }.getOrDefault("")
            val ok = out.contains("uid=0")
            setRoot(ctx, ok)
            return if (ok) null
            else "no root: allow this app in your root manager, or use patch a game (no root)"
        }
        return when (Root.status.value) {
            Root.St.READY -> "app root is off. Open root headset and tap Turn on app root, then try again"
            Root.St.DENIED -> "root was denied; allow this app in your root manager, then try again (or use patch a game)"
            Root.St.ABSENT -> "no root found; live attach needs root. use patch a game, it needs no root"
            else -> "root is not ready; try again"
        }
    }

    private fun firstPid(raw: String): String =
        raw.trim().split(Regex("\\s+")).firstOrNull { it.isNotEmpty() && it.all { c -> c in '0'..'9' } } ?: ""

    private suspend fun executable(path: String): Boolean =
        sh("test -x '$path' && echo y || echo n") == "y"

    suspend fun installed(): Boolean = withContext(Dispatchers.IO) {
        executable(INJECT)
    }

    suspend fun pushAsset(ctx: Context, asset: String, dest: String): String =
        withContext(Dispatchers.IO) {
            appCtx = ctx.applicationContext
            var tmp: File? = null
            try {
                tmp = File.createTempFile("ge-rt", ".bin", ctx.cacheDir)
                ctx.assets.open(asset).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                if (localRoot) {
                    val r = Root.exec(
                        "cp " + sq(tmp.absolutePath) + " " + sq(dest) +
                            " && chmod 755 " + sq(dest) + " && echo y || echo n",
                        120_000
                    )
                    val ok = r.out.trim().lines().lastOrNull { it.isNotBlank() }?.trim() == "y"
                    if (ok && executable(dest)) "$asset pushed ${tmp.length()} bytes (root)"
                    else "$asset could not be copied to $dest"
                } else {
                    val r = Wireless.pushFile(tmp, dest)
                    if (!r.startsWith("pushed")) return@withContext "$asset $r"
                    val chmod = sh("chmod 755 '$dest' >/dev/null 2>&1 && echo y || echo n")
                    if (chmod != "y") "$asset uploaded but could not be made executable"
                    else "$asset $r"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                "$asset missing from the build: ${t.message}"
            } finally {
                runCatching { tmp?.delete() }
            }
        }

    /** Writes a text file for the helper and checks it landed. */
    suspend fun pushText(ctx: Context, remote: String, text: String): String = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        if (!localRoot) return@withContext Wireless.pushText(remote, text)
        var tmp: File? = null
        try {
            tmp = File.createTempFile("ge-js", ".js", ctx.cacheDir)
            val bytes = text.toByteArray(Charsets.UTF_8)
            tmp.writeBytes(bytes)
            val r = Root.exec(
                "cp " + sq(tmp.absolutePath) + " " + sq(remote) +
                    " && chmod 644 " + sq(remote) + " && echo y || echo n"
            )
            val ok = r.out.trim().lines().lastOrNull { it.isNotBlank() }?.trim() == "y"
            if (ok) "pushed ${bytes.size} bytes (root)"
            else "push failed: the file could not be copied to $remote"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "push failed: ${e.message ?: "unknown error"}"
        } finally {
            runCatching { tmp?.delete() }
        }
    }

    /** Switches to the wireless link only, with no root prompt. True when the link is up. */
    suspend fun wirelessOnly(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        localRoot = false
        setRoot(ctx, false)
        Wireless.live()
    }

    /** Payload that tells the guard in a patched copy to unload the running menu. */
    const val LIVE_STOP = "// ge-live-stop\n"

    private fun liveDir(pkg: String) = "/sdcard/Android/data/$pkg/files"

    /**
     * Writes a script into the live channel of a patched game copy. The guard
     * in that copy polls the file and swaps the running menu. No root needed.
     */
    suspend fun pushLive(ctx: Context, pkg: String, text: String): String = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        if (!Wireless.validPackageName(pkg)) return@withContext "invalid package name"
        if (!Wireless.live()) return@withContext "wireless debugging is not linked; tap the chain link icon and pair it"
        val dir = liveDir(pkg)
        val stopping = text.trimStart().startsWith("// ge-live-stop")
        // A script sent while the game is closed is staged for its next start.
        // Cleanup watches pending packages and takes over when the game opens.
        val running = if (stopping) false else pidOf(pkg).isNotBlank()
        runCatching { Wireless.exec("mkdir -p " + sq(dir) + " 2>/dev/null; echo") }
        val sent = Wireless.pushText(liveDir(pkg) + "/.ge-live.js", text)
        if (sent.startsWith("pushed")) {
            if (stopping) {
                GameCleanup.untrackLive(ctx, pkg)
            } else if (running) {
                GameCleanup.trackLive(ctx, pkg)
            } else {
                GameCleanup.stageLive(ctx, pkg)
            }
            "sent to the patched game (live swap)"
        } else sent
    }

    /**
     * Pushes the injector if it is missing. frida-inject attaches straight to
     * the pid on the device it runs on, so no helper server has to run and no
     * port stays open, with local root or with root over the wireless shell.
     */
    suspend fun ensure(ctx: Context): String = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        val why = acquire(ctx)
        if (why != null) return@withContext why
        if (!installed()) {
            val r = pushAsset(ctx, "frida-inject", INJECT)
            if (!r.contains("pushed")) return@withContext r
        }
        "ready, root shell is up"
    }

    suspend fun pidOf(pkg: String): String {
        if (!Wireless.validPackageName(pkg)) return ""
        return pidOfName(pkg)
    }

    /** Resolves a process name as well as a package name. */
    suspend fun pidOfName(name: String): String {
        if (name.length !in 1..128 || !name.matches(Regex("[A-Za-z0-9_.@:-]+"))) return ""
        // pidof can list a child process too. The main process is the
        // oldest one, so the lowest pid is the right target.
        return sh("pidof '${name.replace("'", "'\\''")}' 2>/dev/null || echo")
            .trim().split(Regex("\\s+"))
            .mapNotNull { it.toIntOrNull() }
            .minOrNull()?.toString() ?: ""
    }

    /** The injector process id, or empty when it is not attached. */
    suspend fun injectorPid(): String = firstPid(sh("pidof .fi 2>/dev/null || echo"))

    /** True while the injector process is still attached. */
    suspend fun injectorAlive(): Boolean = injectorPid().isNotBlank()

    /** True when a process with that id exists. */
    suspend fun pidAlive(pid: String): Boolean {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return false
        return sh("test -d /proc/$pid && echo y || echo n") == "y"
    }

    suspend fun launch(pkg: String): String {
        if (!Wireless.validPackageName(pkg)) return "invalid package name"
        val q = sq(pkg)
        val m = sh("monkey -p $q -c android.intent.category.LAUNCHER 1 2>&1")
        if (m.contains("Events injected") || m.contains(":Monkey")) return m
        val comp = sh(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER $q 2>/dev/null | tail -n 1"
        ).trim()
        if (comp.contains("/") && !comp.contains(" ")) {
            val a = sh("am start -n " + sq(comp) + " 2>&1")
            if (a.contains("Starting:") || a.contains("Warning: Activity not started") || a.contains("Error: Activity not started")) {
                return a
            }
        }
        return m
    }

    private suspend fun stockGuardOwnsLocked(pid: String, pkg: String): Boolean {
        val out = sh(
            "for F in \$(pidof .fi 2>/dev/null); do tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null; echo; done"
        )
        return out.lines().any { raw ->
            val line = raw.trim()
            line.contains(StockGuard.SCRIPT) && (line.contains(" -p $pid ") ||
                (pkg.isNotEmpty() && line.contains(" -f $pkg ")))
        }
    }

    suspend fun attach(
        pid: String,
        script: String,
        protectStockGuard: Boolean = false,
        pkg: String = ""
    ): String = launchGate.withLock {
        if (!linked()) return@withLock "no link to the device"
        if (!pid.matches(Regex("[0-9]{1,7}")) || (pid.toIntOrNull() ?: 0) <= 0) return@withLock "invalid process id"
        val ctx = appCtx ?: return@withLock "the app is not ready"
        if (!executable(INJECT)) return@withLock "the injector is not on the device, tap arm first"
        if (protectStockGuard && stockGuardOwnsLocked(pid, pkg)) {
            return@withLock "stock guard is active on ${pkg.ifBlank { "pid $pid" }}; no second script was injected"
        }
        detach()
        var old = injectorPid()
        var wait = 0
        while (old.isNotBlank() && wait < 15) {
            delay(100)
            old = injectorPid()
            wait++
        }
        if (old.isNotBlank()) return@withLock "the old injector did not stop"
        // Give the target time to unload the old script before a new agent attaches.
        if (wait > 0) delay(300)
        val pushed = pushText(ctx, SCRIPT, script)
        if (!pushed.startsWith("pushed")) return@withLock pushed
        launchInjector(pid, SCRIPT, LOG)
        var alive = ""
        var n = 0
        while (alive.isBlank() && n < 60) {
            delay(400)
            alive = injectorPid()
            n++
        }
        val out = logOf(LOG).trim()
        if (alive.isBlank()) {
            return@withLock "injector exited after ${n * 400}ms: ${out.ifBlank { "no output" }}"
        }
        return@withLock if (out.isBlank()) "attached to pid $pid, injector $alive"
        else "attached to pid $pid, injector $alive: ${out.take(200)}"
    }

    /** Starts the injector on a script already on the device. */
    suspend fun launchInjector(pid: String, scriptPath: String, logPath: String) {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return
        sh("rm -f " + sq(logPath) + "; echo")
        // frida-inject 17 attaches with the local device: no -H host flag.
        sh(
            "setsid '$INJECT' -p $pid -s " + sq(scriptPath) +
                " > " + sq(logPath) + " 2>&1 &"
        )
        appCtx?.let { runCatching { GameCleanupService.start(it) } }
    }

    /**
     * Starts a stock app under Frida spawn with a script already on the device.
     * On Android, frida-inject -f takes the package name: it stops the app if
     * it is running, starts it frozen, loads the script, then resumes it. The
     * script runs before the app's first instruction, so the guard is in place
     * before any launch-time check.
     */
    suspend fun spawnWithScript(pkg: String, scriptPath: String, logPath: String) {
        if (!Wireless.validPackageName(pkg)) return
        sh("rm -f " + sq(logPath) + "; echo")
        sh(
            "setsid '$INJECT' -f " + sq(pkg) + " -s " + sq(scriptPath) +
                " > " + sq(logPath) + " 2>&1 < /dev/null &"
        )
        appCtx?.let { runCatching { GameCleanupService.start(it) } }
    }

    /** Stops only the injector running the given script, so other sessions stay alive. */
    suspend fun killInjectorWithScript(scriptPath: String): String = sh(
        "for F in \$(pidof .fi 2>/dev/null); do " +
            "if tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null | grep -qF " + sq(scriptPath) +
            "; then kill -9 \$F 2>/dev/null; fi; done; echo"
    )

    suspend fun logOf(path: String): String = sh("cat " + sq(path) + " 2>/dev/null")

    suspend fun detach(): String = sh("kill -9 \$(pidof .fi 2>/dev/null) 2>/dev/null; echo")
}
