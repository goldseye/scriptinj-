package ai.venice.goldeneyes

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Random

/**
 * Drives the injector on the device so a stock, unmodified game can be attached to while it runs.
 *
 * With root the app talks to the helper directly: no wireless debugging link is needed.
 * Wireless stays as a fallback for a rooted adb shell. Everything lands in
 * /data/local/tmp under dot names, so a file scan sees nothing familiar.
 */
object Runtime {
    private const val DIR = "/data/local/tmp"
    const val SERVER = "$DIR/.fs"
    const val INJECT = "$DIR/.fi"
    private const val SCRIPT = "$DIR/.s.js"
    private const val LOG = "$DIR/.fi.log"
    private const val PREFS = "ge_runtime"
    private const val KEY_PORT = "port"
    private const val KEY_ROOT = "rootmode"

    @Volatile private var rootMode = false
    @Volatile private var localRoot = false
    @Volatile private var appCtx: Context? = null

    private fun pickPort(): Int = 30000 + Random().nextInt(25000)

    /** The port the helper was actually started on. Attaching has to match it. */
    @Volatile
    var port: Int = pickPort()
        private set

    /** Restores the last port, or picks a fresh random one so it is not the well known 27042. */
    fun restore(ctx: Context) {
        appCtx = ctx.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        rootMode = prefs.getBoolean(KEY_ROOT, false)
        val saved = prefs.getInt(KEY_PORT, 0)
        if (saved in 1..65535) {
            port = saved
            return
        }
        port = pickPort()
        prefs.edit().putInt(KEY_PORT, port).apply()
    }

    private fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun setRoot(ctx: Context, on: Boolean) {
        rootMode = on
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ROOT, on).apply()
    }

    /** True when the helper can be reached, by root or by the wireless link. */
    fun linked(): Boolean = localRoot || Wireless.live()

    /** Probes root and wires the backend without pushing any binary yet. */
    suspend fun prepare(ctx: Context): String? = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        acquire(ctx)
    }

    /** Runs one helper command with the best backend that is up. */
    private suspend fun sh(cmd: String): String {
        if (localRoot) return Root.exec(cmd).out.trim()
        if (!Wireless.live()) return ""
        return if (rootMode) Wireless.exec("su -c " + sq(cmd)).trim() else Wireless.exec(cmd).trim()
    }

    /**
     * Makes sure commands reach the device as root. Returns null on success,
     * otherwise a reason the user can act on.
     */
    private suspend fun acquire(ctx: Context): String? {
        if (Root.probe(true)) {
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
            Root.St.DENIED -> "root was denied; allow this app in your root manager, then try again (or use patch a game)"
            Root.St.ABSENT -> "no root found; live attach needs root. use patch a game, it needs no root"
            else -> "root is not ready; try again"
        }
    }

    private fun firstPid(raw: String): String =
        raw.trim().split(Regex("\\s+")).firstOrNull { it.isNotEmpty() && it.all { c -> c in '0'..'9' } } ?: ""

    private suspend fun procUid(pid: String): Int {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return -1
        val out = sh("cat /proc/$pid/status 2>/dev/null | grep '^Uid:'")
        return Regex("Uid:\\s+(\\d+)").find(out)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
    }

    private suspend fun executable(path: String): Boolean =
        sh("test -x '$path' && echo y || echo n") == "y"

    suspend fun installed(): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        executable(SERVER) to executable(INJECT)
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
        if (!Wireless.live()) return@withContext "wireless debugging is not linked; pair it in settings"
        val dir = liveDir(pkg)
        runCatching { Wireless.exec("mkdir -p " + sq(dir) + " 2>/dev/null; echo") }
        val sent = Wireless.pushText(liveDir(pkg) + "/.ge-live.js", text)
        if (sent.startsWith("pushed")) "sent to the patched game (live swap)" else sent
    }

    suspend fun serverPid(): String = sh("pidof .fs 2>/dev/null || echo")

    /** Reads the listen port of the running helper from its own command line. */
    private suspend fun serverPort(rawPid: String): Int {
        val pid = firstPid(rawPid)
        if (pid.isEmpty()) return 0
        val cmd = sh("tr '\\0' ' ' < /proc/$pid/cmdline 2>/dev/null || echo")
        val mm = Regex("""-l\s+(?:127\.0\.0\.1|0\.0\.0\.0|::1|\[::1\]):(\d+)""").find(cmd)
        return mm?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    /** Pushes what is missing and starts the helper if it is not running. */
    suspend fun ensure(ctx: Context, p: Int): String = withContext(Dispatchers.IO) {
        appCtx = ctx.applicationContext
        val why = acquire(ctx)
        if (why != null) return@withContext why
        val (srv, inj) = installed()
        if (!inj) {
            val r = pushAsset(ctx, "frida-inject", INJECT)
            if (!r.contains("pushed")) return@withContext r
        }
        if (localRoot) {
            // On-device root: frida-inject attaches straight to the pid, so
            // no helper server has to run and no port stays open.
            return@withContext "server direct on $port (root)"
        }
        if (!srv) {
            val r = pushAsset(ctx, "frida-server", SERVER)
            if (!r.contains("pushed")) return@withContext r
        }
        val running = firstPid(serverPid())
        if (running.isNotBlank()) {
            // A helper started without root cannot attach to normal games. If
            // root is granted now, restart it as root.
            if (procUid(running) != 0) {
                sh("kill $running 2>/dev/null; echo")
                var n = 0
                while (serverPid().isNotBlank() && n < 10) {
                    delay(150)
                    n++
                }
                if (serverPid().isNotBlank()) {
                    return@withContext "a helper without root did not stop; stop the helper and try again"
                }
                return@withContext start(ctx, p)
            }
            // A helper from an older session may listen on a different port
            // than the saved one. Trust its command line, not the old prefs.
            val actual = serverPort(running)
            val tag = if (localRoot || rootMode) " (root)" else ""
            if (actual in 1..65535) {
                port = actual
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, actual).apply()
                return@withContext "server already running on $actual$tag"
            }
            return@withContext "server already running on $port$tag"
        }
        start(ctx, p)
    }

    suspend fun start(ctx: Context, p: Int): String {
        if (p !in 1..65535) return "invalid port, use a number from 1 to 65535"
        appCtx = ctx.applicationContext
        if (!localRoot && !(Wireless.live() && rootMode)) {
            val why = acquire(ctx)
            if (why != null) return why
        }
        sh("setsid '$SERVER' -l 127.0.0.1:$p > /dev/null 2>&1 &")
        delay(1200)
        var pid = firstPid(serverPid())
        var n = 0
        while (pid.isBlank() && n < 10) {
            delay(400)
            pid = firstPid(serverPid())
            n++
        }
        if (pid.isBlank()) return "helper did not start"
        port = p
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, p).apply()
        val mode = if (localRoot || rootMode) " (root)" else ""
        return "server pid $pid on $p$mode"
    }

    suspend fun stop(): String {
        val pid = firstPid(serverPid())
        if (pid.isBlank()) return "the helper is not running"
        sh("kill $pid 2>/dev/null; echo")
        var left = serverPid()
        var n = 0
        while (left.isNotBlank() && n < 10) {
            delay(150)
            left = serverPid()
            n++
        }
        return if (left.isBlank()) "helper stopped" else "the helper did not stop"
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

    suspend fun attach(pid: String, script: String, p: Int = port): String {
        if (!linked()) return "no link to the device"
        if (!pid.matches(Regex("[0-9]{1,7}")) || (pid.toIntOrNull() ?: 0) <= 0) return "invalid process id"
        val ctx = appCtx ?: return "the app is not ready"
        if (!executable(INJECT)) return "the injector is not on the device, tap arm first"
        if (!localRoot && serverPid().isBlank()) return "the server is not running, tap arm first"
        detach()
        var old = injectorPid()
        var wait = 0
        while (old.isNotBlank() && wait < 15) {
            delay(100)
            old = injectorPid()
            wait++
        }
        if (old.isNotBlank()) return "the old injector did not stop"
        val pushed = pushText(ctx, SCRIPT, script)
        if (!pushed.startsWith("pushed")) return pushed
        launchInjector(pid, SCRIPT, LOG, p)
        var alive = ""
        var n = 0
        while (alive.isBlank() && n < 30) {
            delay(400)
            alive = injectorPid()
            n++
        }
        val out = logOf(LOG).trim()
        if (alive.isBlank()) {
            return "injector exited after ${n * 400}ms: ${out.ifBlank { "no output" }}"
        }
        return if (out.isBlank()) "attached to pid $pid, injector $alive"
        else "attached to pid $pid, injector $alive: ${out.take(200)}"
    }

    /** Starts the injector on a script already on the device. */
    suspend fun launchInjector(pid: String, scriptPath: String, logPath: String, p: Int = port) {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return
        sh("rm -f " + sq(logPath) + "; echo")
        // frida-inject 17 attaches with the local device: no -H host flag.
        sh(
            "setsid '$INJECT' -p $pid -s " + sq(scriptPath) +
                " > " + sq(logPath) + " 2>&1 &"
        )
    }

    suspend fun logOf(path: String): String = sh("cat " + sq(path) + " 2>/dev/null")

    suspend fun detach(): String = sh("kill -9 \$(pidof .fi 2>/dev/null) 2>/dev/null; echo")
}
