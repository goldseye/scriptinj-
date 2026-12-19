package ai.venice.goldeneyes

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * A temporary root shell for this app.
 *
 * Start from a root source that already works: the root manager grant the app
 * already has, the su in a rooted wireless adb shell, or the local root shell
 * of the Kugel exploit on Quest 2. It starts a small root agent
 * from /data/local/tmp under a dot name. The agent watches a folder in the
 * app's own cache, and the app writes commands there and reads the output
 * back. That gives the app shell access as root with no new su prompt.
 *
 * While temp root is active, [Root.ready] and [Root.exec] use this shell, so
 * live attach, inject and the installer all see it as root.
 *
 * Stop writes the stop marker, kills the agent and its process group when
 * needed, and removes the session folder and the cache channel.
 */
object TempRoot {
    enum class St { STOPPED, STARTING, ACTIVE, STOPPING, FAILED }

    data class Info(
        val st: St,
        val detail: String = "",
        val pid: Int = 0,
        val source: String = ""
    )

    val state = MutableStateFlow(Info(St.STOPPED, "temp root is off"))

    private const val PREFS = "ge_temproot"
    private const val OFF_PREFS = "ge_temproot_off"
    private const val ROOT_DIR = "/data/local/tmp"
    private const val ADB_SOURCE = "rooted adb shell"
    private const val KUGEL_SOURCE = "Kugel root shell"
    private const val BEAT_FRESH_MS = 20_000L
    private const val ACTIVE_DETAIL = "shell access granted, commands run as root"

    private data class Session(
        val id: String,
        val dir: String,
        val comm: String,
        val pid: Int,
        val source: String,
        val viaAdb: Boolean,
        val adbUid0: Boolean,
        val viaKugel: Boolean = false
    )

    private val gate = Mutex()
    private val execGate = Mutex()
    private val seq = AtomicLong(0)

    @Volatile private var session: Session? = null
    @Volatile private var activeLogged = ""

    // Bootstrap picked by findBootstrap for the start command.
    @Volatile private var usingAdb = false
    @Volatile private var adbUid0 = false
    @Volatile private var usingKugel = false

    private fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun readPid(f: File): Int =
        runCatching { f.readText().trim().toInt() }.getOrDefault(0)

    /**
     * Loads a saved session on app start. The state stays stopped until
     * [refresh] checks that the agent is really alive.
     */
    fun restore(ctx: Context) {
        val app = ctx.applicationContext
        val s = load(app) ?: return
        session = s
        if (state.value.st == St.STOPPED) {
            state.value = Info(St.STOPPED, "checking the temp root agent")
        }
    }

    private fun bootId(): String {
        val id = runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrDefault("")
        if (id.isNotBlank()) return id
        // Fallback for a blocked boot_id file: the current boot time, rounded.
        val up = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
        return "up-" + ((System.currentTimeMillis() - up) / 10_000L)
    }

    /** True when the saved session came from before the last headset restart. */
    private fun rebooted(ctx: Context): Boolean {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("boot", null)
        return !saved.isNullOrBlank() && saved != bootId()
    }

    /** True when the user turned app root off during this boot. */
    fun stoppedByUser(ctx: Context): Boolean {
        val saved = ctx.applicationContext.getSharedPreferences(OFF_PREFS, Context.MODE_PRIVATE)
            .getString("boot", null)
        return !saved.isNullOrBlank() && saved == bootId()
    }

    private fun markStopped(ctx: Context, on: Boolean) {
        val p = ctx.applicationContext.getSharedPreferences(OFF_PREFS, Context.MODE_PRIVATE)
        if (on) p.edit().putString("boot", bootId()).apply() else p.edit().remove("boot").apply()
    }

    /** Called at boot and on app start after a restart. Temp root never survives a restart. */
    fun resetOnBoot(ctx: Context) {
        val app = ctx.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cache = app.cacheDir.absolutePath + "/"
        val commPath = p.getString("comm", null)?.takeIf { path ->
            path.startsWith(cache) && path.substringAfterLast('/').matches(Regex("ge-tr-[0-9a-f]{8}"))
        }
        if (commPath != null) runCatching { File(commPath).deleteRecursively() }
        runCatching {
            app.cacheDir.listFiles()?.filter { it.name.startsWith("ge-tr-") }?.forEach { it.deleteRecursively() }
        }
        p.edit().clear().commit()
        session = null
        activeLogged = ""
        markStopped(app, false)
        state.value = Info(St.STOPPED, "temp root is off: the headset restarted")
        Root.syncTemp(false)
    }

    /** True while the temp root shell is up and checked. */
    fun active(): Boolean = state.value.st == St.ACTIVE && session != null

    /** True when a temp root session is saved or running, even if its state cannot be checked now. */
    fun hasSession(): Boolean = session != null

    private fun load(ctx: Context): Session? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean("active", false)) return null
        if (rebooted(ctx)) {
            Log.d("temp root: the headset restarted, temp root is off")
            resetOnBoot(ctx)
            return null
        }
        val id = p.getString("id", null) ?: return null
        if (!id.matches(Regex("[0-9a-f]{8}"))) return null
        val dir = "$ROOT_DIR/.ge-tr-$id"
        val comm = File(ctx.cacheDir, "ge-tr-$id").absolutePath
        if (p.getString("dir", null) != dir || p.getString("comm", null) != comm) return null
        return Session(
            id = id,
            dir = dir,
            comm = comm,
            pid = p.getInt("pid", 0),
            source = p.getString("source", "") ?: "",
            viaAdb = p.getBoolean("viaadb", false),
            adbUid0 = p.getBoolean("adbuid0", false),
            viaKugel = p.getBoolean("viakugel", false)
        )
    }

    private fun save(ctx: Context, s: Session) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("active", true)
            .putString("id", s.id)
            .putString("dir", s.dir)
            .putString("comm", s.comm)
            .putInt("pid", s.pid)
            .putString("source", s.source)
            .putBoolean("viaadb", s.viaAdb)
            .putBoolean("adbuid0", s.adbUid0)
            .putBoolean("viakugel", s.viaKugel)
            .putString("boot", bootId())
            .apply()
    }

    private fun clear(ctx: Context) {
        activeLogged = ""
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /**
     * Finds a su that already works: a root manager grant first, then a
     * rooted adb shell, then the root manager prompt. The adb shell is checked
     * before the app-uid prompt because a temporary MagiskSU policy may allow
     * only the shell (uid 2000) and would hang the app's own su request.
     */
    private suspend fun findBootstrap(): String? {
        usingKugel = false
        if (Root.suReady()) {
            usingAdb = false
            adbUid0 = false
            return "root manager"
        }
        if (Kugel.rootAlive()) {
            usingAdb = false
            adbUid0 = false
            usingKugel = true
            return KUGEL_SOURCE
        }
        if (Wireless.live()) {
            val viaSu = runCatching { Wireless.exec("su -c id 2>&1") }.getOrDefault("")
            if (viaSu.contains("uid=0")) {
                usingAdb = true
                adbUid0 = false
                return ADB_SOURCE
            }
            val direct = runCatching { Wireless.exec("id") }.getOrDefault("")
            if (direct.contains("uid=0")) {
                usingAdb = true
                adbUid0 = true
                return ADB_SOURCE
            }
        }
        if (Root.probe(true)) {
            usingAdb = false
            adbUid0 = false
            return "root manager"
        }
        usingAdb = false
        adbUid0 = false
        return null
    }

    private suspend fun adbCommand(cmd: String, uid0: Boolean): Root.Res {
        // Keep the exit code; Wireless.exec only returns standard output.
        val wrapped = "(\n$cmd\n) 2>&1; __ge_rc=\$?; echo \"__GE_RC__=\$__ge_rc\""
        val remote = if (uid0) wrapped else "su -c " + Wireless.shellQuote(wrapped) + " 2>&1"
        val raw = runCatching { Wireless.exec(remote) }.getOrElse {
            return Root.Res(127, it.message ?: "adb shell failed")
        }
        val marker = Regex("__GE_RC__=(\\d+)").findAll(raw).lastOrNull()
        val code = marker?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 127
        val out = if (marker != null) raw.substring(0, marker.range.first).trimEnd('\n', '\r') else raw
        return Root.Res(code, out)
    }

    /** Runs a bootstrap command with the su that started temp root. Never uses the agent. */
    private suspend fun runBootstrap(
        cmd: String,
        timeoutMs: Long,
        viaAdb: Boolean,
        uid0: Boolean,
        viaKugel: Boolean = false
    ): Root.Res {
        if (viaKugel) {
            val r = Kugel.exec(cmd, timeoutMs)
            if (r.code != 127) return r
            // Only fall back to a real su grant. An unprivileged adb shell
            // cannot see root processes, so it must not answer for them.
            if (Root.suReady()) return Root.suExec(cmd, timeoutMs)
            return r
        }
        if (!viaAdb) {
            if (Root.suReady()) return Root.suExec(cmd, timeoutMs)
            if (Wireless.live()) return adbCommand(cmd, uid0 = false)
            return Root.Res(127, "the root manager grant is not ready")
        }
        if (Wireless.live()) return adbCommand(cmd, uid0)
        if (Root.suReady()) return Root.suExec(cmd, timeoutMs)
        return Root.Res(127, "the rooted adb shell is not linked")
    }

    private fun bootstrapAvailable(): Boolean = Root.suReady() || Wireless.live()

    /** True when a one-boot root shell of this kind still answers. */
    private suspend fun shellAlive(viaAdb: Boolean, uid0: Boolean, viaKugel: Boolean): Boolean {
        if (viaKugel) return runCatching { Kugel.rootAlive() }.getOrDefault(false)
        if (!viaAdb || !Wireless.live()) return false
        return runCatching {
            val out = if (uid0) Wireless.exec("id 2>&1") else Wireless.exec("su -c id 2>&1")
            out.contains("uid=0")
        }.getOrDefault(false)
    }

    /** True when the one-boot root shell behind this session still answers. */
    private suspend fun rootShellAlive(s: Session): Boolean = shellAlive(s.viaAdb, s.adbUid0, s.viaKugel)

    /** Records a failed start and keeps the rooted state only when its root shell is still alive. */
    private suspend fun failStart(
        why: String,
        viaAdb: Boolean = false,
        uid0: Boolean = false,
        viaKugel: Boolean = false
    ): String {
        Log.d("temp root failed: $why")
        state.value = Info(St.FAILED, why)
        val keep = runCatching { shellAlive(viaAdb, uid0, viaKugel) }.getOrDefault(false)
        Root.syncTemp(false, keepReady = keep)
        return why
    }

    private fun beatFresh(s: Session): Boolean {
        val f = File(s.comm, "beat")
        if (!f.exists()) return false
        val age = System.currentTimeMillis() - f.lastModified()
        return age in 0..BEAT_FRESH_MS
    }

    /** 1 when the agent is alive, 0 when it is gone, -1 when that cannot be checked now. */
    private suspend fun pidState(s: Session): Int {
        val p = s.pid.takeIf { it > 0 } ?: readPid(File(s.comm, "pid"))
        if (p <= 0) return if (File(s.comm, "ready").exists()) -1 else 0
        if (!bootstrapAvailable() && !s.viaKugel) return -1
        val tag = s.dir.substringAfterLast('/').removePrefix(".ge-tr-")
        if (!tag.matches(Regex("[0-9a-f]{8}"))) return -1
        val r = runBootstrap(
            "if kill -0 $p 2>/dev/null && grep -q ${sq(tag)} /proc/$p/cmdline 2>/dev/null; then echo GE_ALIVE; else echo GE_DEAD; fi",
            8_000, s.viaAdb, s.adbUid0, s.viaKugel
        )
        return when {
            r.out.contains("GE_ALIVE") -> 1
            r.out.contains("GE_DEAD") -> 0
            else -> -1
        }
    }

    /** Command part that kills the agent only when the pid still belongs to this session. */
    private fun killAgentCmd(pid: Int, dir: String): String {
        val tag = dir.substringAfterLast('/').removePrefix(".ge-tr-")
        if (pid <= 0 || !tag.matches(Regex("[0-9a-f]{8}"))) return ""
        return "P=$pid; if kill -0 \$P 2>/dev/null && grep -q ${sq(tag)} /proc/\$P/cmdline 2>/dev/null; then " +
            "kill -9 -\$P 2>/dev/null; kill -9 \$P 2>/dev/null; fi; "
    }

    /** Kills leftover agents whose session folders are still in /data/local/tmp, then removes those folders. */
    private fun staleCleanupCmd(): String =
        "for d in $ROOT_DIR/.ge-tr-*; do [ -d \"\$d\" ] || continue; T=\${d##*/.ge-tr-}; " +
            "case \"\$T\" in [0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]) ;; " +
            "*) rm -rf \"\$d\"; continue ;; esac; " +
            "P=\$(cat \"\$d/pid\" 2>/dev/null); case \"\$P\" in ''|*[!0-9]*) ;; *) " +
            "if kill -0 \"\$P\" 2>/dev/null && grep -q \"\$T\" \"/proc/\$P/cmdline\" 2>/dev/null; then " +
            "kill -9 -\$P 2>/dev/null; kill -9 \$P 2>/dev/null; fi ;; esac; " +
            "rm -rf \"\$d\"; done; echo cleaned"

    /** The script the root agent runs. It watches the app cache channel. */
    private fun agentScript(comm: String, sess: String): String = buildString {
        append("#!/system/bin/sh\n")
        append("# GoldenEyes temp root agent. Started by TempRoot.start, removed by TempRoot.stop.\n")
        append("umask 022\n")
        append("COMM=").append(sq(comm)).append("\n")
        append("SESS=").append(sq(sess)).append("\n")
        append("echo \$\$ > \"\$SESS/pid\" 2>/dev/null\n")
        append("echo \$\$ > \"\$COMM/pid\" 2>/dev/null\n")
        append("date +%s > \"\$COMM/beat\" 2>/dev/null\n")
        append(": > \"\$COMM/ready\"\n")
        append("LAST=''\n")
        append("BEAT=0\n")
        append("while true; do\n")
        append("  if [ -f \"\$COMM/stop\" ]; then break; fi\n")
        append("  if [ -f \"\$COMM/req\" ]; then\n")
        append("    SEQ=\$(sed -n '1p' \"\$COMM/req\" 2>/dev/null)\n")
        append("    if [ -n \"\$SEQ\" ] && [ \"\$SEQ\" != \"\$LAST\" ]; then\n")
        append("      LAST=\"\$SEQ\"\n")
        append("      sed '1d' \"\$COMM/req\" > \"\$COMM/run.sh\" 2>/dev/null\n")
        append("      sh \"\$COMM/run.sh\" > \"\$COMM/out.tmp\" 2>&1\n")
        append("      echo \$? > \"\$COMM/code.tmp\"\n")
        append("      echo \"\$SEQ\" > \"\$COMM/done.tmp\"\n")
        append("      mv \"\$COMM/out.tmp\" \"\$COMM/out\" 2>/dev/null\n")
        append("      mv \"\$COMM/code.tmp\" \"\$COMM/code\" 2>/dev/null\n")
        append("      mv \"\$COMM/done.tmp\" \"\$COMM/done\" 2>/dev/null\n")
        append("      date +%s > \"\$COMM/beat\" 2>/dev/null\n")
        append("      BEAT=0\n")
        append("    fi\n")
        append("  fi\n")
        append("  BEAT=\$((BEAT + 1))\n")
        append("  if [ \"\$BEAT\" -ge 10 ]; then BEAT=0; date +%s > \"\$COMM/beat\" 2>/dev/null; fi\n")
        append("  sleep 0.1\n")
        append("done\n")
        append("rm -rf \"\$SESS\" 2>/dev/null\n")
        append("rm -f \"\$COMM/req\" \"\$COMM/run.sh\" \"\$COMM/out\" \"\$COMM/code\" \"\$COMM/done\" ")
        append("\"\$COMM/out.tmp\" \"\$COMM/code.tmp\" \"\$COMM/done.tmp\" \"\$COMM/ready\" ")
        append("\"\$COMM/beat\" \"\$COMM/pid\" \"\$COMM/stop\" 2>/dev/null\n")
        append("exit 0\n")
    }

    /** Sends one command to the agent and waits for its output and exit code. */
    private suspend fun agentExec(s: Session, cmd: String, timeoutMs: Long): Root.Res {
        val comm = File(s.comm)
        if (!comm.isDirectory || !File(comm, "ready").exists()) {
            return Root.Res(127, "the temp root agent is gone")
        }
        val n = "r${seq.incrementAndGet()}-${System.currentTimeMillis()}"
        val tmp = File(comm, "req.tmp")
        val req = File(comm, "req")
        return try {
            tmp.writeText("$n\n$cmd\n")
            if (!tmp.renameTo(req)) {
                tmp.delete()
                return Root.Res(127, "could not send the command to temp root")
            }
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                val done = runCatching { File(comm, "done").readText().trim() }.getOrNull()
                if (done == n) {
                    val out = runCatching { File(comm, "out").readText() }.getOrDefault("")
                    val code = runCatching { File(comm, "code").readText().trim().toInt() }.getOrDefault(1)
                    return Root.Res(code, out.trimEnd('\n', '\r'))
                }
                if (!comm.isDirectory || !File(comm, "ready").exists()) {
                    Log.d("temp root: the agent is gone")
                    return Root.Res(127, "the temp root agent is gone")
                }
                delay(30)
            }
            Log.d("temp root: command timed out")
            Root.Res(124, "the temp root command timed out")
        } catch (e: Exception) {
            Root.Res(127, "the temp root command failed: " + (e.message ?: "unknown error"))
        }
    }

    /** Kills the agent process group and removes its session folder with the su that started it. */
    private suspend fun forceClean(dir: String, comm: String, pid: Int, viaAdb: Boolean, uid0: Boolean, viaKugel: Boolean = false) {
        val p = if (pid > 0) pid else readPid(File(comm, "pid"))
        val kill = killAgentCmd(p, dir)
        runCatching {
            runBootstrap("$kill rm -rf ${sq(dir)} ${sq(comm)}; echo cleaned", 15_000, viaAdb, uid0, viaKugel)
        }
    }

    /** Starts temp root from a su that already runs. Returns what happened. */
    suspend fun start(ctx: Context, auto: Boolean = false): String = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            val app = ctx.applicationContext
            if (state.value.st == St.STARTING || state.value.st == St.STOPPING) {
                return@withLock "temp root is busy"
            }
            if (auto && stoppedByUser(app)) {
                return@withLock "app root is off until the headset restarts"
            }
            // Check a saved or running session first so a restart does not leave one behind.
            val old = session ?: load(app)
            if (old != null) {
                val ps = pidState(old)
                if (ps == 1 || (ps == -1 && beatFresh(old))) {
                    session = old
                    val livePid = old.pid.takeIf { it > 0 } ?: readPid(File(old.comm, "pid"))
                    markStopped(app, false)
                    state.value = Info(St.ACTIVE, ACTIVE_DETAIL, livePid, old.source)
                    Root.syncTemp(true)
                    return@withLock "temp root is already on"
                }
                if (ps == -1) {
                    // Cannot check or kill the old agent right now. Keep its session so it is never orphaned.
                    session = old
                    val why = "temp root cannot be checked right now: link wireless debugging or allow root, then try again"
                    val keep = runCatching { rootShellAlive(old) }.getOrDefault(false)
                    state.value = Info(St.FAILED, why)
                    Root.syncTemp(false, keepReady = keep)
                    return@withLock why
                }
                Log.d("temp root: the old agent was gone, cleaning up")
                forceClean(old.dir, old.comm, old.pid, old.viaAdb, old.adbUid0, old.viaKugel)
                runCatching { File(old.comm).deleteRecursively() }
                session = null
                clear(app)
                val keep = runCatching { rootShellAlive(old) }.getOrDefault(false)
                state.value = Info(St.STOPPED, "temp root is off")
                Root.syncTemp(false, keepReady = keep)
            }
            state.value = Info(St.STARTING, "looking for a su that works")
            val source = findBootstrap()
            if (source == null) {
                val why = "no root shell is available: allow this app in your root manager, link a rooted adb shell, or start Kugel on Quest 2"
                return@withLock failStart(why)
            }
            Log.d("temp root: using $source")
            val viaAdb = usingAdb
            val uid0 = adbUid0
            val viaKugel = usingKugel
            // Remove session folders and leftover agents from older runs, including runs before a restart.
            runCatching {
                runBootstrap(staleCleanupCmd(), 8_000, viaAdb, uid0, viaKugel)
            }
            val id = UUID.randomUUID().toString().take(8)
            val dir = "$ROOT_DIR/.ge-tr-$id"
            val comm = File(app.cacheDir, "ge-tr-$id")
            val commPath = comm.absolutePath
            runCatching { comm.deleteRecursively() }
            if (!comm.mkdirs()) {
                val why = "could not make the temp root channel"
                return@withLock failStart(why, viaAdb, uid0, viaKugel)
            }
            val agentLocal = File(comm, "agent.sh")
            runCatching { agentLocal.writeText(agentScript(commPath, dir)) }.onFailure {
                runCatching { comm.deleteRecursively() }
                val why = "could not write the temp root agent: ${it.message}"
                return@withLock failStart(why, viaAdb, uid0, viaKugel)
            }
            val cmd =
                "rm -rf ${sq(dir)} 2>/dev/null; mkdir -p ${sq(dir)} && chmod 700 ${sq(dir)} && " +
                    "cp ${sq(agentLocal.absolutePath)} ${sq("$dir/agent.sh")} && chmod 700 ${sq("$dir/agent.sh")} && " +
                    "(setsid sh ${sq("$dir/agent.sh")} ${sq(commPath)} ${sq(dir)} >/dev/null 2>&1 </dev/null &) && " +
                    "echo started"
            usingAdb = viaAdb
            adbUid0 = uid0
            usingKugel = viaKugel
            val launch = runBootstrap(cmd, 30_000, viaAdb, uid0, viaKugel)
            if (launch.code == 127 || !launch.out.contains("started")) {
                // A timeout can hide a start that did happen, so always ask the
                // bootstrap to remove the session it may have made.
                forceClean(dir, commPath, 0, viaAdb, uid0, viaKugel)
                runCatching { comm.deleteRecursively() }
                val reason = launch.out.lines().lastOrNull { it.isNotBlank() }?.trim()
                val why = "the temp root agent did not start: " + (reason ?: "exit ${launch.code}")
                return@withLock failStart(why, viaAdb, uid0, viaKugel)
            }
            // Wait for the agent to write its pid and ready marker.
            var pid = 0
            var ready = false
            var waited = 0
            while (waited < 6000) {
                pid = readPid(File(comm, "pid"))
                if (File(comm, "ready").exists() && pid > 0) {
                    ready = true
                    break
                }
                delay(80)
                waited += 80
            }
            if (!ready) {
                runCatching { File(comm, "stop").writeText("1") }
                forceClean(dir, commPath, pid, viaAdb, uid0, viaKugel)
                runCatching { comm.deleteRecursively() }
                val why = "the temp root agent did not come up"
                return@withLock failStart(why, viaAdb, uid0, viaKugel)
            }
            val s = Session(id, dir, commPath, pid, source, viaAdb, uid0, viaKugel)
            session = s
            // Grant check: the app now has a shell through the agent.
            val probe = execGate.withLock { agentExec(s, "id", 8000) }
            if (probe.code != 0 || !probe.out.contains("uid=0")) {
                runCatching { File(commPath, "stop").writeText("1") }
                delay(300)
                forceClean(dir, commPath, pid, viaAdb, uid0, viaKugel)
                runCatching { comm.deleteRecursively() }
                session = null
                val why = "the temp root shell did not answer as root"
                return@withLock failStart(why, viaAdb, uid0, viaKugel)
            }
            markStopped(app, false)
            save(app, s)
            state.value = Info(St.ACTIVE, ACTIVE_DETAIL, pid, source)
            Root.syncTemp(true)
            Log.d("temp root on: pid $pid via $source")
            "temp root on: shell access granted (pid $pid, via $source)"
        }
    }

    /** Stops temp root and removes its files. Works without su when the agent is idle. */
    suspend fun stop(ctx: Context): String = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            val app = ctx.applicationContext
            val s = session ?: load(app)?.also { session = it }
            if (s == null) {
                state.value = Info(St.STOPPED, "temp root is off")
                clear(app)
                markStopped(app, true)
                Root.syncTemp(false)
                return@withLock "temp root is already off"
            }
            state.value = Info(St.STOPPING, "stopping the temp root agent", s.pid, s.source)
            // The stop marker needs no su; an idle agent exits and cleans up on its own.
            runCatching { File(s.comm, "stop").writeText("1") }
            var gone = waitReadyGone(s, 2500)
            if (!gone && (bootstrapAvailable() || s.viaKugel)) {
                // The agent may be inside a command. Kill its whole process group,
                // but only when the pid still belongs to this session.
                val p = s.pid.takeIf { it > 0 } ?: readPid(File(s.comm, "pid"))
                val kill = killAgentCmd(p, s.dir)
                if (kill.isNotEmpty()) runBootstrap("$kill echo killed", 15_000, s.viaAdb, s.adbUid0, s.viaKugel)
                gone = waitReadyGone(s, 1200) || pidState(s) == 0
            }
            if (!gone) {
                Log.d("temp root stop: the agent is still busy with a command")
                state.value = Info(
                    St.ACTIVE, "stop requested, the agent is still busy with a command",
                    s.pid, s.source
                )
                Root.syncTemp(true)
                return@withLock "temp root is still running a command, try stop again"
            }
            if (bootstrapAvailable() || s.viaKugel) {
                runCatching {
                    runBootstrap(
                        "rm -rf ${sq(s.dir)} ${sq(s.comm)}; echo cleaned",
                        15_000, s.viaAdb, s.adbUid0, s.viaKugel
                    )
                }
            }
            runCatching { File(s.comm).deleteRecursively() }
            session = null
            clear(app)
            markStopped(app, true)
            val keepReady = runCatching { rootShellAlive(s) }.getOrDefault(false)
            state.value = Info(St.STOPPED, "temp root stopped, temp files removed")
            Root.syncTemp(false, keepReady = keepReady)
            Log.d("temp root stopped, temp files removed")
            "temp root stopped"
        }
    }

    private suspend fun waitReadyGone(s: Session, ms: Long): Boolean {
        var waited = 0L
        while (waited < ms) {
            if (!File(s.comm, "ready").exists()) return true
            delay(50)
            waited += 50
        }
        return !File(s.comm, "ready").exists()
    }

    /**
     * Checks the saved session against the agent and updates the state.
     * Called at app start and when the menu opens.
     */
    suspend fun refresh(ctx: Context): String = withContext(Dispatchers.IO + NonCancellable) {
        gate.withLock {
            val app = ctx.applicationContext
            val s = session ?: load(app)?.also { session = it }
            if (s == null) {
                if (state.value.st != St.STARTING && state.value.st != St.STOPPING) {
                    state.value = Info(St.STOPPED, "temp root is off")
                }
                // Remove old session folders once a root shell is already ready.
                if (Root.suReady()) {
                    runCatching {
                        Root.suExec(staleCleanupCmd(), 8_000)
                    }
                }
                return@withLock state.value.detail
            }
            if (state.value.st == St.STARTING || state.value.st == St.STOPPING) {
                return@withLock state.value.detail
            }
            val ps = pidState(s)
            if (ps == 1 || (ps == -1 && beatFresh(s))) {
                val pid = s.pid.takeIf { it > 0 } ?: readPid(File(s.comm, "pid"))
                state.value = Info(St.ACTIVE, ACTIVE_DETAIL, pid, s.source)
                Root.syncTemp(true)
                val tag = "$pid|${s.source}"
                if (activeLogged != tag) {
                    activeLogged = tag
                    Log.d("temp root active: pid $pid via ${s.source}")
                }
                return@withLock "temp root is active"
            }
            if (ps == -1) {
                // The agent may still be alive. Keep the saved session so it is not orphaned;
                // a later check with a working shell will confirm and clean it.
                state.value = Info(St.STOPPED, "temp root is not confirmed: link wireless debugging or allow root, then check again")
                Root.syncTemp(false)
                return@withLock state.value.detail
            }
            Log.d("temp root: old agent gone, cleaning its files")
            state.value = Info(St.STOPPING, "clearing an old temp root session", s.pid, s.source)
            if (bootstrapAvailable() || s.viaKugel) {
                runCatching { forceClean(s.dir, s.comm, s.pid, s.viaAdb, s.adbUid0, s.viaKugel) }
            }
            runCatching { File(s.comm).deleteRecursively() }
            session = null
            clear(app)
            val keepReady = runCatching { rootShellAlive(s) }.getOrDefault(false)
            state.value = Info(St.STOPPED, "the temp root agent is gone")
            Root.syncTemp(false, keepReady = keepReady)
            "temp root is off"
        }
    }

    /** Runs one command through the temp root shell. Returns its output and exit code. */
    suspend fun exec(cmd: String, timeoutMs: Long = 30_000): Root.Res = withContext(Dispatchers.IO) {
        val s = session
        if (s == null || state.value.st != St.ACTIVE) {
            return@withContext Root.Res(127, "temp root is off")
        }
        execGate.withLock { agentExec(s, cmd, timeoutMs) }
    }
}
