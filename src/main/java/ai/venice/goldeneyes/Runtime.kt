package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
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
            else "No root access. Allow Goldeneyes in your root app, or use Mod a game (no root needed)."
        }
        return when (Root.status.value) {
            Root.St.READY -> "App root is off. Open the root page and tap Turn on app root, then try again."
            Root.St.DENIED -> "Root was denied. Allow Goldeneyes in your root app, then try again, or use Mod a game."
            Root.St.ABSENT -> "No root found. Adding mods to a running game needs root. Use Mod a game; it needs no root."
            else -> "Root is not ready yet. Try again in a moment."
        }
    }

    private data class FiProc(val pid: String, val cmd: String, val start: Long = 0L)

    private fun fiArg(cmd: String, flag: String): String =
        Regex("(?:^|\\s)" + Regex.escape(flag) + "\\s+(\\S+)").find(cmd)?.groupValues?.getOrNull(1) ?: ""

    private suspend fun injectorList(): List<FiProc> {
        val out = sh(
            "for F in \$(pidof .fi 2>/dev/null); do " +
                "C=\$(tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null); " +
                "S=\$(awk '{print \$22}' /proc/\$F/stat 2>/dev/null); " +
                "echo \"FI=\$F|\$S|\$C\"; done; echo END"
        )
        if (out.lines().none { it.trim() == "END" }) return emptyList()
        val list = ArrayList<FiProc>()
        for (raw in out.lines()) {
            val line = raw.trim()
            if (!line.startsWith("FI=")) continue
            val parts = line.substringAfter("FI=").split('|', limit = 3)
            if (parts.size < 3) continue
            val fpid = parts[0].trim()
            if (!fpid.matches(Regex("[0-9]{1,7}"))) continue
            list += FiProc(fpid, parts[2], parts[1].trim().toLongOrNull() ?: 0L)
        }
        return list
    }

    private suspend fun startTicks(pid: String): Long {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return 0L
        return sh("awk '{print \$22}' /proc/$pid/stat 2>/dev/null").trim().toLongOrNull() ?: 0L
    }

    /** A spawn guard starts just before its game, so an older guard is stale. */
    private fun spawnGuardForTarget(guardStart: Long, targetStart: Long): Boolean {
        if (guardStart <= 0L || targetStart <= 0L) return true
        val diff = targetStart - guardStart
        return diff in -100L..6000L
    }

    /** The injector pid that targets this process id, or "" when none does. */
    internal suspend fun injectorPidForPid(pid: String): String =
        injectorList().firstOrNull { fiArg(it.cmd, "-p") == pid }?.pid ?: ""

    /** The injector pid that targets this package with Frida spawn or attach, or "". */
    internal suspend fun injectorPidForPkg(pkg: String): String {
        val pid = pidOf(pkg)
        val list = injectorList()
        val targetStart = if (pid.isNotBlank()) startTicks(pid) else 0L
        return list.firstOrNull { fi ->
            if (pid.isNotBlank() && fiArg(fi.cmd, "-p") == pid) true
            else fiArg(fi.cmd, "-f") == pkg && spawnGuardForTarget(fi.start, targetStart)
        }?.pid ?: ""
    }

    /** True for a live stock-game guard injector. It stays while the game runs. */
    private fun FiProc.isStockGuard(): Boolean = cmd.contains(StockGuard.SCRIPT)

    /** The first user script injector pid, ignoring stock-game guard injectors. */
    internal suspend fun userInjectorPid(): String =
        injectorList().firstOrNull { !it.isStockGuard() }?.pid ?: ""

    internal suspend fun userInjectorAlive(): Boolean = userInjectorPid().isNotBlank()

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
                    if (!r.startsWith("pushed")) return@withContext "Could not copy a helper file to the headset: $r"
                    val chmod = sh("chmod 755 '$dest' >/dev/null 2>&1 && echo y || echo n")
                    if (chmod != "y") "A helper file could not be prepared. Try again."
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
            else "Could not copy a file to the headset. Try again."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Could not copy a file to the headset: ${e.message ?: "unknown error"}"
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
        if (!Wireless.validPackageName(pkg)) return@withContext "That app name is not valid"
        if (!Wireless.live()) return@withContext "Wireless debugging is not linked. Tap the chain link icon at the top and pair it."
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
            "sent to the modded copy"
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
        "ready, root access is on"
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

    /** True when a process with that id exists. */
    suspend fun pidAlive(pid: String): Boolean {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return false
        return sh("test -d /proc/$pid && echo y || echo n") == "y"
    }

    private fun monkeyStarted(out: String): Boolean =
        Regex("Events injected:\\s*[1-9][0-9]*").containsMatchIn(out)

    private fun amStarted(out: String): Boolean =
        (out.contains("Starting:") || out.contains("Warning: Activity not started")) &&
            !out.contains("Error type") &&
            !out.contains("Error: Activity not started") &&
            !out.contains("Permission Denial")

    /** Waits for the launched app process to show up, so a launch command that
     *  reported success while the app failed to start is noticed and retried. */
    private suspend fun waitForPid(pkg: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (pidOf(pkg).isNotBlank()) return true
            if (System.currentTimeMillis() >= end) return false
            delay(500)
        }
    }

    /**
     * Opens an app. The app's own launcher entry is used first, because it needs
     * no root or wireless shell and cannot be broken by a root backend. The
     * shell launchers stay as a fallback when the intent gives no running app.
     * A success answer starts with "started".
     */
    suspend fun launch(pkg: String): String {
        if (!Wireless.validPackageName(pkg)) return "That app name is not valid"
        val shellUp = linked()
        val already = if (shellUp) pidOf(pkg).isNotBlank() else false
        var direct = false
        val ctx = appCtx
        if (ctx != null) {
            direct = runCatching {
                val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return@runCatching false
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
                true
            }.getOrDefault(false)
            if (direct && (!shellUp || already || waitForPid(pkg, 3500L))) {
                return "started $pkg from its launcher entry"
            }
        }
        if (!shellUp) return if (direct) "started $pkg (still loading)" else "no launcher entry for $pkg"
        val q = sq(pkg)
        val m = sh("monkey -p $q -c android.intent.category.LAUNCHER 1 2>&1")
        if (monkeyStarted(m) && (already || waitForPid(pkg, 3500L))) return "started $pkg via monkey"
        val comp = sh(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER $q 2>/dev/null | tail -n 1"
        ).trim()
        var a = ""
        if (comp.contains("/") && !comp.contains(" ")) {
            a = sh("am start -n " + sq(comp) + " 2>&1")
            if (amStarted(a) && (already || waitForPid(pkg, 3000L))) return "started $pkg via am start"
        }
        if (direct) return "started $pkg from its launcher entry"
        if (monkeyStarted(m)) return "started $pkg via monkey"
        if (amStarted(a)) return "started $pkg via am start"
        return listOf(m, a).map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(200)
            ?: "the launch command gave no answer"
    }

    /**
     * After a failed Frida spawn, removes the injector and any frozen process
     * for the package, then opens the app normally. Returns the new pid, or ""
     * when it did not come up.
     */
    internal suspend fun recoverLaunch(pkg: String, scriptPath: String, oldPid: String = ""): String {
        if (!Wireless.validPackageName(pkg)) return ""
        val gillaPid = if (pkg == StockGuard.FORCE_SPAWN_PKG) pidOf(StockGuard.FORCE_SPAWN_PKG) else ""
        val list = injectorList().filter { fi ->
            fi.cmd.contains(scriptPath) &&
                (fiArg(fi.cmd, "-f") == pkg || (oldPid.isNotBlank() && fiArg(fi.cmd, "-p") == oldPid))
        }
        for (fi in list) {
            val fPkg = fiArg(fi.cmd, "-f")
            val fPid = fiArg(fi.cmd, "-p")
            if (gillaPid.isNotBlank() && (fPkg == StockGuard.FORCE_SPAWN_PKG || fPid == gillaPid)) continue
            killVerified(fi.pid, scriptPath)
        }
        val dying = pidOf(pkg)
        stopFailedSpawn(pkg)
        // Wait for the killed process to vanish, so the new launch is seen as a
        // fresh start instead of the process that is still shutting down.
        var w = 0
        while (w < 20 && pidOf(pkg).isNotBlank()) {
            delay(100)
            w++
        }
        launch(pkg)
        var n = 0
        while (n < 20) {
            val now = pidOf(pkg)
            if (now.isNotBlank() && now != dying) return now
            delay(300)
            n++
        }
        return ""
    }

    /**
     * Stops one package's processes after a failed spawn left it frozen before
     * its first frame. Only processes whose command line names the package are
     * touched.
     */
    internal suspend fun stopFailedSpawn(pkg: String) {
        if (!Wireless.validPackageName(pkg)) return
        val q = sq(pkg)
        sh(
            "for P in \$(pidof $q 2>/dev/null); do " +
                "tr '\\0' ' ' < /proc/\$P/cmdline 2>/dev/null | grep -q $q && " +
                "kill -9 \$P 2>/dev/null; done; echo"
        )
    }

    private suspend fun stockGuardOwnsLocked(pid: String, pkg: String): Boolean {
        val targetPkg = pkg.ifEmpty {
            val raw = sh("tr '\\0' '\\n' < /proc/$pid/cmdline 2>/dev/null | head -n 1").trim()
            val name = raw.substringBefore(' ').substringBefore(':')
            if (Wireless.validPackageName(name)) name else ""
        }
        val out = sh(
            "for F in \$(pidof .fi 2>/dev/null); do tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null; echo; done"
        )
        return out.lines().any { raw ->
            val line = raw.trim()
            line.contains(StockGuard.SCRIPT) && (line.contains(" -p $pid ") ||
                (targetPkg.isNotEmpty() && line.contains(" -f $targetPkg ")))
        }
    }

    suspend fun attach(
        pid: String,
        script: String,
        protectStockGuard: Boolean = false,
        pkg: String = ""
    ): String = launchGate.withLock {
        if (!linked()) return@withLock "No connection to the headset."
        if (!pid.matches(Regex("[0-9]{1,7}")) || (pid.toIntOrNull() ?: 0) <= 0) return@withLock "That game is not open."
        val ctx = appCtx ?: return@withLock "The app is not ready yet. Try again."
        if (!executable(INJECT)) return@withLock "A helper file is missing. Close and open Goldeneyes, then try again."
        if (protectStockGuard && stockGuardOwnsLocked(pid, pkg)) {
            return@withLock "Protection is already on for ${pkg.ifBlank { "this game" }}. No second mod tool was added."
        }
        detach()
        var old = userInjectorPid()
        var wait = 0
        while (old.isNotBlank() && wait < 15) {
            delay(100)
            old = userInjectorPid()
            wait++
        }
        if (old.isNotBlank()) {
            return@withLock if (pkg == StockGuard.FORCE_SPAWN_PKG)
                "Mods are already on Gilla. Close Gilla to stop them."
            else "The old mod did not stop. Try again."
        }
        // Give the target time to unload the old script before a new agent attaches.
        if (wait > 0) delay(300)
        val pushed = pushText(ctx, SCRIPT, script)
        if (!pushed.startsWith("pushed")) return@withLock pushed
        launchInjector(pid, SCRIPT, LOG)
        var alive = ""
        var n = 0
        while (alive.isBlank() && n < 60) {
            delay(400)
            alive = injectorPidForPid(pid)
            n++
        }
        val out = logOf(LOG).trim()
        if (alive.isBlank()) {
            return@withLock "Mods did not start: ${out.ifBlank { "no answer from the headset" }}"
        }
        return@withLock if (out.isBlank()) "attached to the game"
        else "attached to the game: ${out.take(200)}"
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

    /** Kills an injector only when its command line still matches. */
    private suspend fun killVerified(pid: String, script: String? = null) {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return
        val scriptCheck = if (script.isNullOrEmpty()) "" else
            " && echo \"\$C\" | grep -qF " + sq(script)
        sh(
            "C=\$(tr '\\0' ' ' < /proc/$pid/cmdline 2>/dev/null); " +
                "echo \"\$C\" | grep -q '[.]fi'$scriptCheck && kill -9 $pid 2>/dev/null; echo"
        )
    }

    /** Stops one stale stock guard process by id, after checking what it is. */
    internal suspend fun killInjectorPid(pid: String) = killVerified(pid, StockGuard.SCRIPT)

    /**
     * Stops injectors running the given script, so other sessions stay alive.
     * An injector on a live Gilla process is never killed here: Gilla uses GOT
     * hooks, and raw callbacks stay behind if the agent dies. That injector
     * ends when Gilla closes.
     */
    suspend fun killInjectorWithScript(scriptPath: String): String {
        val gillaPid = pidOf(StockGuard.FORCE_SPAWN_PKG)
        val list = injectorList().filter { it.cmd.contains(scriptPath) }
        for (fi in list) {
            val fPkg = fiArg(fi.cmd, "-f")
            val fPid = fiArg(fi.cmd, "-p")
            val liveGillaInjector = gillaPid.isNotBlank() &&
                (fPkg == StockGuard.FORCE_SPAWN_PKG || fPid == gillaPid)
            if (liveGillaInjector) continue
            killVerified(fi.pid, scriptPath)
        }
        return ""
    }

    suspend fun logOf(path: String): String = sh("cat " + sq(path) + " 2>/dev/null")

    /**
     * Stops stale guard injectors for one package when its game is closed.
     * A guard on a live Gilla process is never killed here.
     */
    internal suspend fun killGuardForPkg(pkg: String) {
        if (!Wireless.validPackageName(pkg)) return
        val gillaPid = if (pkg == StockGuard.FORCE_SPAWN_PKG) pidOf(StockGuard.FORCE_SPAWN_PKG) else ""
        val list = injectorList().filter { fi ->
            fi.cmd.contains(StockGuard.SCRIPT) &&
                (fiArg(fi.cmd, "-f") == pkg || (gillaPid.isNotBlank() && fiArg(fi.cmd, "-p") == gillaPid))
        }
        for (fi in list) {
            val fPkg = fiArg(fi.cmd, "-f")
            val fPid = fiArg(fi.cmd, "-p")
            val liveGillaGuard = gillaPid.isNotBlank() &&
                (fPkg == StockGuard.FORCE_SPAWN_PKG || fPid == gillaPid)
            if (liveGillaGuard) continue
            killVerified(fi.pid, StockGuard.SCRIPT)
        }
    }

    /**
     * Stops user scripts. Stock-game guard injectors stay while their game
     * runs. Any injector on a live Gilla process also stays, because Gilla
     * uses GOT hooks that leave raw callbacks behind if the agent dies.
     */
    suspend fun detach(): String {
        val gillaPid = pidOf(StockGuard.FORCE_SPAWN_PKG)
        for (fi in injectorList()) {
            if (fi.cmd.contains(StockGuard.SCRIPT)) continue
            val fPkg = fiArg(fi.cmd, "-f")
            val fPid = fiArg(fi.cmd, "-p")
            if (gillaPid.isNotBlank() && (fPkg == StockGuard.FORCE_SPAWN_PKG || fPid == gillaPid)) continue
            killVerified(fi.pid)
        }
        return ""
    }
}
