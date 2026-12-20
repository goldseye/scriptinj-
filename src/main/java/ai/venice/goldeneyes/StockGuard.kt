package ai.venice.goldeneyes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Guards Gilla without patching it, and can start one other stock game under
 * the guard when the user asks for it.
 *
 * The automatic watcher attaches the guard to the running Gilla process with
 * full Java hiding on the first attach. A repeat attach to the same process
 * uses native and file hooks only, because a second full attach can crash
 * Gilla on a later Java call. It never stops, restarts or reopens Gilla, so a
 * Gilla launch is not broken by the guard. The watcher waits while a root run
 * is in progress, so rooting never closes an open app.
 *
 * Only the hiding guard is loaded here; no anti-ban layer, Tomahawk bypass or
 * mod script is injected. The automatic watcher only touches Gilla. Other
 * stock games are left alone, so launching them and adding mods to them does
 * not meet a second Frida agent. When the user asks for it, Frida spawn
 * (`frida-inject -f`) starts one game frozen, loads the guard, and only then
 * resumes it, so the guard is in place before the game's first check.
 */
object StockGuard {
    const val SCRIPT = "/data/local/tmp/.gg.js"
    const val LOG = "/data/local/tmp/.gg.log"
    private const val PREFS = "ge_stock_guard"
    private const val KEY_ON = "on"
    private const val KEY_JAVA_PID = "java_pid"
    private const val KEY_JAVA_BOOT = "java_pid_boot"
    internal const val FORCE_SPAWN_PKG = "com.playgilla.gilla"
    internal const val SPAWN_TIMEOUT_MS = 45000L

    data class Info(
        val on: Boolean = true,
        val active: Boolean = false,
        val guarded: Boolean = false,
        val pkg: String = "",
        val label: String = "",
        val pid: String = "",
        val mode: String = "",
        val note: String = "turn root on to guard Gilla"
    )

    val enabledFlow = MutableStateFlow(true)
    val state = MutableStateFlow(Info())

    fun restore(ctx: Context) {
        val c = ctx.applicationContext
        val on = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)
        enabledFlow.value = on
        val cur = state.value
        if (cur.on != on) state.value = cur.copy(on = on)
    }

    /**
     * True when full Java hooks were already loaded into this Gilla process.
     * A second full attach can crash Gilla on a later Java call, so a repeat
     * attach to the same pid uses native and file hooks only.
     */
    private fun bootId(): String =
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrDefault("")

    internal fun javaHooked(ctx: Context, pkg: String, pid: String): Boolean {
        if (pkg != FORCE_SPAWN_PKG || pid.isBlank()) return false
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString(KEY_JAVA_PID, "") != pid) return false
        val boot = bootId()
        val saved = p.getString(KEY_JAVA_BOOT, "").orEmpty()
        return boot.isEmpty() || saved.isEmpty() || boot == saved
    }

    internal fun markJavaHooked(ctx: Context, pkg: String, pid: String) {
        if (pkg != FORCE_SPAWN_PKG || pid.isBlank()) return
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_JAVA_PID, pid).putString(KEY_JAVA_BOOT, bootId()).apply()
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        val c = ctx.applicationContext
        enabledFlow.value = on
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
        if (!on) {
            state.value = Info(on = false, note = "stock game guard is off")
            stopService(c)
        } else if (Root.ready()) {
            state.value = state.value.copy(on = true, note = "starting the stock game guard")
            start(c)
        } else {
            state.value = Info(on = true, note = "turns on when root is ready")
        }
    }

    fun start(ctx: Context) {
        val c = ctx.applicationContext
        if (!enabledFlow.value || !Root.ready()) return
        val r = runCatching { StockGuardService.start(c) }
        if (r.isFailure) {
            state.value = state.value.copy(
                on = true, active = false,
                note = "could not start the stock game guard: " + (r.exceptionOrNull()?.message ?: "unknown error")
            )
        }
    }

    fun stopService(ctx: Context) {
        runCatching { ctx.applicationContext.stopService(Intent(ctx.applicationContext, StockGuardService::class.java)) }
        val on = enabledFlow.value
        state.value = Info(
            on = on, active = false, guarded = false,
            note = if (on) "waiting for root" else "stock game guard is off"
        )
    }

    internal fun apkPath(ctx: Context, pkg: String): String = runCatching {
        ctx.packageManager.getApplicationInfo(pkg, 0).sourceDir ?: ""
    }.getOrDefault("")

    /** Starts one game under Frida spawn with only the guard, no mod script. */
    suspend fun launchGuarded(ctx: Context, t: Target): String = withContext(Dispatchers.IO) {
        if (!Wireless.validPackageName(t.pkg)) return@withContext "That app name is not valid"
        if (RootTool.working()) return@withContext "wait for the root run to finish first"
        Runtime.launchGate.withLock {
            val armed = Runtime.ensure(ctx)
            if (!armed.startsWith("ready")) return@withLock armed
            Runtime.detach()
            var old = Runtime.userInjectorPid()
            var w = 0
            while (old.isNotBlank() && w < 15) {
                delay(100)
                old = Runtime.userInjectorPid()
                w++
            }
            if (old.isNotBlank()) return@withLock "The old mod did not stop"
            val pidNow = Runtime.pidOf(t.pkg)
            val oldGuard = Runtime.injectorPidForPkg(t.pkg)
            if (oldGuard.isNotBlank() && pidNow.isNotBlank()) {
                return@withLock "${t.label} already has the hiding guard"
            }
            if (oldGuard.isNotBlank()) {
                // The game is closed. Remove a stale guard before a new spawn,
                // so the old injector is not taken for the new guard.
                Runtime.killGuardForPkg(t.pkg)
                var w2 = 0
                while (Runtime.injectorPidForPkg(t.pkg).isNotBlank() && w2 < 15) {
                    delay(100)
                    w2++
                }
                if (Runtime.injectorPidForPkg(t.pkg).isNotBlank()) {
                    return@withLock "The old hiding guard did not stop"
                }
            }
            val err = stage(ctx, t.pkg)
            if (err.isNotEmpty()) return@withLock err
            Runtime.spawnWithScript(t.pkg, SCRIPT, LOG)
            var alive = ""
            var n = 0
            while (alive.isBlank() && n < 60) {
                delay(300)
                val now = Runtime.injectorPidForPkg(t.pkg)
                alive = if (now != oldGuard) now else ""
                n++
            }
            val log = Runtime.logOf(LOG).replace('\n', ' ').trim()
            if (alive.isBlank()) {
                val base = "Could not start ${t.label} with the hiding guard" + if (log.isBlank()) "" else ": ${log.take(200)}"
                // A failed Frida spawn can leave the app stopped before it opens,
                // so clear it and open the game normally. The app must still start.
                val openPid = Runtime.recoverLaunch(t.pkg, SCRIPT)
                if (openPid.isNotBlank()) "$base. ${t.label} opened without the hiding guard."
                else "$base. ${t.label} did not open."
            } else {
                val spawnedPid = Runtime.pidOf(t.pkg)
                if (spawnedPid.isNotBlank()) markJavaHooked(ctx, t.pkg, spawnedPid)
                val check = checkSpawned(t.pkg, t.label, LOG, alive)
                if (!check.ok) {
                    if (Runtime.pidOf(t.pkg).isBlank() || (check.pid.isNotBlank() && !Runtime.pidAlive(check.pid))) {
                        val openPid = Runtime.recoverLaunch(t.pkg, SCRIPT, alive)
                        if (openPid.isNotBlank()) {
                            return@withLock "${check.msg} ${t.label} was opened again without the hiding guard."
                        }
                    }
                    check.msg
                } else "${t.label} is starting with the hiding guard on, before its first check"
            }
        }
    }

    /** Makes sure the injector is present and pushes the guard-only script for one game. */
    internal suspend fun stage(ctx: Context, pkg: String, fullJava: Boolean = true): String {
        val armed = Runtime.ensure(ctx)
        if (!armed.startsWith("ready")) return armed
        val apk = apkPath(ctx, pkg)
        val body = withContext(Dispatchers.IO) {
            withJavaBridge(ctx, guardFor(ctx, pkg, apk, "", Prefs.delay(ctx), Prefs.stealth(ctx), fullJava, extras = false))
        }
        val pushed = Runtime.pushText(ctx, SCRIPT, body)
        if (!pushed.startsWith("pushed")) return pushed
        return ""
    }

    internal fun setState(info: Info) {
        if (state.value != info) state.value = info
    }
}

/**
 * Foreground watcher for Gilla. It starts when root is ready and the stock
 * game guard is on.
 *
 * The guard is attached to the running Gilla process. The watcher never stops,
 * restarts or reopens Gilla, so every launch is left to the game itself. If
 * another injector is running, the watcher waits instead of replacing it. The
 * watcher does not act while a root run is in progress. Other games are not
 * watched; launchGuarded can start one under the guard when the user asks for it.
 */
class StockGuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var nm: NotificationManager
    @Volatile private var lastNotif = ""

    private data class GameProc(val pid: String, val pkg: String, val name: String, val oom: Int, val start: Long)
    private data class Fi(val pid: String, val cmd: String, val start: Long)
    private data class Snap(val games: List<GameProc>, val fis: List<Fi>)

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Goldeneyes Gilla guard", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Goldeneyes Gilla guard")
            .setContentText("watching for Gilla")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        val started = try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF, notif)
            }
            true
        } catch (_: Throwable) { false }
        if (!started) {
            // Turn the guard off so the screen does not keep saying it is on.
            runCatching { StockGuard.setEnabled(applicationContext, false) }
            StockGuard.setState(
                StockGuard.Info(
                    on = false, active = false,
                    note = "could not start the stock game guard: could not show its notice"
                )
            )
            stopSelf()
            return
        }
        runCatching { Runtime.restore(applicationContext) }
        runCatching { TempRoot.restore(applicationContext) }
        StockGuard.restore(applicationContext)
        scope.launch { watch() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { TempRoot.restore(applicationContext) }
        StockGuard.restore(applicationContext)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotif(text: String) {
        if (text == lastNotif) return
        lastNotif = text
        runCatching {
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n: Notification = Notification.Builder(this, CHANNEL)
                .setContentTitle("Goldeneyes Gilla guard")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            nm.notify(NOTIF, n)
        }
    }

    private fun publish(info: StockGuard.Info) {
        StockGuard.setState(info)
        val text = when {
            !info.on -> "off"
            info.guarded -> (info.label.ifBlank { info.pkg }).take(24) + " guarded" +
                (if (info.pid.isNotBlank()) " (pid ${info.pid})" else "")
            else -> info.note.take(70)
        }
        updateNotif(text)
    }

    /** Finds running checked games and the command line of every running frida-inject helper. */
    private suspend fun query(games: Map<String, Target>): Snap? {
        if (games.isEmpty()) return Snap(emptyList(), emptyList())
        val re = games.keys.joinToString("|") { it.replace(".", "\\.") }
        val cmd = "ps -A 2>/dev/null | grep -E '($re)(:.*)?[[:space:]]*\$' | while read -r L; do " +
            "set -- \$L; P=\"\"; N=\"\"; for T in \"\$@\"; do N=\$T; case \"\$T\" in *[!0-9]*) ;; *) [ -z \"\$P\" ] && P=\$T ;; esac; done; " +
            "[ -n \"\$P\" ] || continue; " +
            "O=\$(cat /proc/\$P/oom_score_adj 2>/dev/null); " +
            "S=\$(awk '{print \$22}' /proc/\$P/stat 2>/dev/null); " +
            "echo \"G=\$P|\$N|\$O|\$S\"; done; " +
            "for F in \$(pidof .fi 2>/dev/null); do " +
            "C=\$(tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null); " +
            "S=\$(awk '{print \$22}' /proc/\$F/stat 2>/dev/null); " +
            "echo \"FI=\$F|\$S|\$C\"; done; echo END"
        val r = Root.exec(cmd, 6000)
        if (!r.out.contains("END")) return null
        val rawGames = ArrayList<GameProc>()
        val fis = ArrayList<Fi>()
        for (raw in r.out.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("G=") -> {
                    val p = l.substringAfter("G=").split('|')
                    if (p.size >= 4) {
                        val pid = p[0].trim()
                        val name = p[1].trim()
                        val oom = p[2].trim().toIntOrNull() ?: 999
                        val start = p[3].trim().toLongOrNull() ?: 0L
                        val pkg = name.substringBefore(':')
                        if (pid.isNotEmpty() && games.containsKey(pkg)) {
                            rawGames += GameProc(pid, pkg, name, oom, start)
                        }
                    }
                }
                l.startsWith("FI=") -> {
                    val parts = l.substringAfter("FI=").split('|', limit = 3)
                    if (parts.size == 3) {
                        val fpid = parts[0].trim()
                        if (fpid.isNotEmpty()) fis += Fi(fpid, parts[2], parts[1].trim().toLongOrNull() ?: 0L)
                    }
                }
            }
        }
        // One main process per app: skip helper subprocesses such as pkg:service.
        val unique = rawGames.groupBy { it.pkg }.values.mapNotNull { list ->
            val main = list.filter { it.name == it.pkg }
            val pool = if (main.isNotEmpty()) main else list.filter { it.oom <= FOREGROUND_OOM }
            pool.minByOrNull { it.pid.toIntOrNull() ?: Int.MAX_VALUE }
        }
        return Snap(unique, fis)
    }

    private fun fArg(cmd: String): String =
        Regex("(?:^|\\s)-f\\s+([A-Za-z0-9_.]+)").find(cmd)?.groupValues?.getOrNull(1) ?: ""

    private fun pArg(cmd: String): String =
        Regex("(?:^|\\s)-p\\s+([0-9]+)").find(cmd)?.groupValues?.getOrNull(1) ?: ""

    /** True for the guard helper that targets Gilla (spawn, or live attach). */
    private fun ownGuardCmd(cmd: String, gillaPid: String): Boolean {
        if (!cmd.contains(StockGuard.SCRIPT)) return false
        val f = fArg(cmd)
        if (f.isNotEmpty()) return f == StockGuard.FORCE_SPAWN_PKG
        val p = pArg(cmd)
        return p.isNotBlank() && (gillaPid.isBlank() || p == gillaPid)
    }

    private fun guardMatches(fi: Fi, target: GameProc): Boolean {
        val f = fArg(fi.cmd)
        if (f.isNotEmpty()) {
            if (f != target.pkg) return false
            // A spawn guard starts just before its game. An old guard from an
            // earlier process starts much earlier, so it is not this guard.
            if (fi.start <= 0L || target.start <= 0L) return true
            val diff = target.start - fi.start
            return diff in -100L..6000L
        }
        return pArg(fi.cmd) == target.pid
    }

    private fun pickTarget(list: List<GameProc>): GameProc? =
        list.sortedWith(
            compareBy<GameProc> { it.oom }
                .thenByDescending { it.start }
                .thenByDescending { it.pid.toIntOrNull() ?: 0 }
        ).firstOrNull()

    private suspend fun watch() {
        val app = applicationContext
        var stagedKey = ""
        var stageTryAt = 0L
        var games: List<Target> = emptyList()
        var gamesAt = 0L
        var gillaInstalled = true
        val patchedCache = HashMap<String, Boolean>()
        val patchedPid = HashMap<String, String>()
        // True when the running game is a patched copy. The check is tied to the
        // pid, so a reinstall and a new launch always get a fresh check.
        fun isPatched(p: GameProc): Boolean {
            if (patchedPid[p.pkg] != p.pid) {
                patchedPid[p.pkg] = p.pid
                patchedCache[p.pkg] = runCatching { patchedInstalled(app, p.pkg) }.getOrDefault(false)
            }
            return patchedCache[p.pkg] == true
        }
        var anyRunning = false
        var pendingAttach = false
        var pendingPkg = ""
        var pendingPid = ""
        var pendingAt = 0L
        var orphanGuardPkg = ""
        var orphanGuardSince = 0L
        var cooldownUntil = 0L
        var settlePid = ""
        var settleAt = 0L
        var lastNote = "watching for Gilla"
        try {
            while (currentCoroutineContext().isActive) {
                if (!StockGuard.enabledFlow.value) {
                    publish(StockGuard.Info(on = false, note = "stock game guard is off"))
                    break
                }
                if (RootTool.working()) {
                    publish(StockGuard.Info(on = true, active = false, note = "waiting for the root run to finish"))
                    delay(500)
                    continue
                }
                if (!Root.ready()) {
                    runCatching { TempRoot.refresh(app) }
                }
                if (!Root.ready()) {
                    publish(StockGuard.Info(on = true, active = false, note = "waiting for root"))
                    break
                }
                val tick = SystemClock.elapsedRealtime()
                if (gamesAt == 0L || tick - gamesAt > (if (!anyRunning) 30000 else 120000)) {
                    val loaded = withContext(Dispatchers.IO) {
                        runCatching { listGuardApps(app) }.getOrNull()
                    }
                    gamesAt = tick
                    if (loaded != null) {
                        // Only Gilla is guarded automatically. Other stock games
                        // stay untouched so mods and normal play keep working.
                        games = loaded.filter { it.pkg == StockGuard.FORCE_SPAWN_PKG }
                        gillaInstalled = games.isNotEmpty()
                        patchedCache.clear()
                        patchedPid.clear()
                    }
                }
                if (games.isEmpty()) {
                    lastNote = if (gillaInstalled) "watching for Gilla" else "Gilla is not installed on this headset"
                    publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    delay(4000)
                    continue
                }
                val byPkg = games.associateBy { it.pkg }
                val snap = query(byPkg)
                if (snap == null) {
                    lastNote = "The headset did not answer"
                    publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    delay(600)
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val fgGames = snap.games.filter { it.oom <= FOREGROUND_OOM }
                // Drop entries for games that are not running, so the next launch
                // checks the installed copy again.
                val runningPkgs = fgGames.map { it.pkg }.toSet()
                patchedCache.keys.retainAll(runningPkgs)
                patchedPid.keys.retainAll(runningPkgs)
                val patchedPkgs = fgGames.filter { isPatched(it) }.map { it.pkg }.toSet()
                val stockGames = fgGames.filter { it.pkg !in patchedPkgs }
                val patchedRunning = fgGames.filter { it.pkg in patchedPkgs }
                val gillaPid = snap.games.firstOrNull { it.pkg == StockGuard.FORCE_SPAWN_PKG }?.pid ?: ""
                val guardFi = snap.fis.firstOrNull { ownGuardCmd(it.cmd, gillaPid) }
                // A guard on another stock game is not a user script; ignore it
                // so it never blocks the Gilla guard.
                val otherFi = snap.fis.firstOrNull { !it.cmd.contains(StockGuard.SCRIPT) }
                anyRunning = snap.games.isNotEmpty()

                // An attach that was just requested gets a moment to start the injector.
                if (pendingAttach) {
                    if (guardFi != null && pArg(guardFi.cmd) == pendingPid) {
                        pendingAttach = false
                        pendingPkg = ""
                        pendingPid = ""
                        pendingAt = 0
                    } else if (now - pendingAt < 12000) {
                        val label = byPkg[pendingPkg]?.label ?: pendingPkg
                        if (snap.games.none { it.pid == pendingPid }) {
                            val closedPkg = pendingPkg
                            pendingAttach = false
                            pendingPkg = ""
                            pendingPid = ""
                            pendingAt = 0
                            cooldownUntil = now + 3000
                            lastNote = "The game closed before hiding started."
                            publish(StockGuard.Info(on = true, active = true, pkg = closedPkg, label = label, note = lastNote))
                            delay(200)
                            continue
                        }
                        publish(
                            StockGuard.Info(
                                on = true, active = true, pkg = pendingPkg, label = label, pid = pendingPid,
                                note = "Turning on hiding in $label..."
                            )
                        )
                        delay(160)
                        continue
                    } else {
                        val pkg = pendingPkg
                        val label = byPkg[pkg]?.label ?: pkg
                        val log = Runtime.logOf(StockGuard.LOG).replace('\n', ' ').trim()
                        lastNote = "Hiding did not start" + (if (log.isBlank()) "" else ": ${log.take(100)}")
                        pendingAttach = false
                        pendingPkg = ""
                        pendingPid = ""
                        pendingAt = 0
                        cooldownUntil = now + 8000
                        publish(StockGuard.Info(on = true, active = true, pkg = pkg, label = label, note = lastNote))
                        delay(200)
                        continue
                    }
                }

                if (otherFi != null) {
                    val t = pickTarget(stockGames)
                    val label = t?.let { byPkg[it.pkg]?.label ?: it.pkg } ?: ""
                    lastNote = "A mod is running. Protection waits until it stops."
                    publish(
                        StockGuard.Info(
                            on = true, active = true, pkg = t?.pkg ?: "", label = label,
                            pid = t?.pid ?: "", note = lastNote
                        )
                    )
                    delay(1400)
                    continue
                }

                val target = pickTarget(stockGames)
                if (target == null) {
                    settlePid = ""
                    settleAt = 0
                    if (guardFi != null) {
                        val fp = fArg(guardFi.cmd)
                        if (fp.isNotBlank() && byPkg.containsKey(fp)) {
                            // The service may have restarted while a guard spawn was
                            // still starting the game. Give the game time to appear.
                            if (orphanGuardPkg != fp) {
                                orphanGuardPkg = fp
                                orphanGuardSince = now
                            }
                            if (now - orphanGuardSince < StockGuard.SPAWN_TIMEOUT_MS) {
                                val fl = byPkg[fp]?.label ?: fp
                                lastNote = "Starting $fl with the hiding guard"
                                publish(StockGuard.Info(on = true, active = true, pkg = fp, label = fl, note = lastNote))
                                delay(250)
                                continue
                            }
                            if (Runtime.pidOf(fp).isNotBlank()) {
                                // The game process is alive but its window is not
                                // visible yet. Leave the guard and the game alone.
                                val fl = byPkg[fp]?.label ?: fp
                                lastNote = "Waiting for $fl to open"
                                publish(StockGuard.Info(on = true, active = true, pkg = fp, label = fl, note = lastNote))
                                delay(650)
                                continue
                            }
                            if (!Runtime.launchGate.tryLock()) {
                                delay(150)
                                continue
                            }
                            try {
                                // The game is gone. Remove only the stale guard; do
                                // not reopen Gilla or any other game.
                                runCatching { Runtime.killGuardForPkg(fp) }
                                cooldownUntil = now + 2500
                                lastNote = "Removed an old hiding guard from ${byPkg[fp]?.label ?: fp}"
                                publish(StockGuard.Info(on = true, active = true, pkg = fp, label = byPkg[fp]?.label ?: fp, note = lastNote))
                            } finally {
                                Runtime.launchGate.unlock()
                            }
                            orphanGuardPkg = ""
                            orphanGuardSince = 0
                            delay(200)
                            continue
                        }
                        if (fp.isBlank() && Runtime.launchGate.tryLock()) {
                            try {
                                runCatching { Runtime.killInjectorWithScript(StockGuard.SCRIPT) }
                            } finally {
                                Runtime.launchGate.unlock()
                            }
                        }
                    }
                    orphanGuardPkg = ""
                    orphanGuardSince = 0
                    val note = if (patchedRunning.isNotEmpty()) {
                        val pp = patchedRunning.first()
                        val pl = byPkg[pp.pkg]?.label ?: pp.pkg
                        "$pl is a modded copy. The hiding guard loads when the game starts."
                    } else {
                        "watching for Gilla"
                    }
                    if (note != lastNote) lastNote = note
                    publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    delay(2000)
                    continue
                }
                orphanGuardPkg = ""
                orphanGuardSince = 0
                val label = byPkg[target.pkg]?.label ?: target.pkg

                if (guardFi != null && guardMatches(guardFi, target)) {
                    StockGuard.markJavaHooked(app, target.pkg, target.pid)
                    val mode = if (fArg(guardFi.cmd).isNotEmpty()) "spawn" else "attach"
                    lastNote = if (mode == "spawn") "$label is protected. Hiding loaded before the game started."
                        else "$label is protected. Hiding is on for the running game."
                    publish(
                        StockGuard.Info(
                            on = true, active = true, guarded = true, pkg = target.pkg, label = label,
                            pid = target.pid, mode = mode, note = lastNote
                        )
                    )
                    delay(1200)
                    continue
                }

                if (now < cooldownUntil) {
                    publish(
                        StockGuard.Info(
                            on = true, active = true, pkg = target.pkg, label = label, pid = target.pid,
                            note = lastNote.ifBlank { "Waiting to protect $label" }
                        )
                    )
                    delay(250)
                    continue
                }
                // Let a freshly launched Gilla finish starting before a live guard
                // attach. Hooking its Java calls during startup can make the app
                // crash or fail to open, so wait a moment first.
                if (target.pkg == StockGuard.FORCE_SPAWN_PKG) {
                    if (settlePid != target.pid) {
                        settlePid = target.pid
                        settleAt = now
                    }
                    if (now - settleAt < 900L) {
                        publish(
                            StockGuard.Info(
                                on = true, active = true, pkg = target.pkg, label = label, pid = target.pid,
                                note = "letting $label finish starting"
                            )
                        )
                        delay(250)
                        continue
                    }
                } else {
                    settlePid = ""
                    settleAt = 0
                }
                if (!Runtime.launchGate.tryLock()) {
                    delay(140)
                    continue
                }
                var acted = 0 // 2 = attached, 3 = already guarded, 0 = skipped
                try {
                    // Read again under the lock, so a launch or attach that just ran is seen.
                    val fresh = query(byPkg)
                    if (fresh != null) {
                        val fGillaPid = fresh.games.firstOrNull { it.pkg == StockGuard.FORCE_SPAWN_PKG }?.pid ?: ""
                        val fOther = fresh.fis.firstOrNull { !it.cmd.contains(StockGuard.SCRIPT) }
                        val fGuard = fresh.fis.firstOrNull { ownGuardCmd(it.cmd, fGillaPid) }
                        val fStock = fresh.games.filter { p -> p.oom <= FOREGROUND_OOM && !isPatched(p) }
                        val ft = pickTarget(fStock)
                        if (fOther == null && ft != null) {
                            if (fGuard != null && guardMatches(fGuard, ft)) {
                                acted = 3
                            } else {
                                val settleOk = if (ft.pkg == StockGuard.FORCE_SPAWN_PKG) {
                                    if (settlePid != ft.pid) {
                                        settlePid = ft.pid
                                        settleAt = SystemClock.elapsedRealtime()
                                    }
                                    SystemClock.elapsedRealtime() - settleAt >= 900L
                                } else {
                                    settlePid = ""
                                    settleAt = 0
                                    true
                                }
                                if (!settleOk) {
                                    // The app restarted while the lock was taken, so
                                    // let the new process finish starting first.
                                    val fl = byPkg[ft.pkg]?.label ?: ft.pkg
                                    lastNote = "letting $fl finish starting"
                                    publish(StockGuard.Info(on = true, active = true, pkg = ft.pkg, label = fl, pid = ft.pid, note = lastNote))
                                } else {
                                var guardClear = true
                                if (fGuard != null) {
                                    // Never kill a guard on a live Gilla process.
                                    // Only an attach guard whose target process is
                                    // already gone is safe to remove.
                                    val oldPid = pArg(fGuard.cmd)
                                    if (oldPid.isNotBlank() && oldPid != ft.pid &&
                                        !Runtime.pidAlive(oldPid)
                                    ) {
                                        Runtime.killInjectorPid(fGuard.pid)
                                    } else {
                                        guardClear = false
                                    }
                                }
                                if (!guardClear) {
                                    // Never stack a second guard on a live process.
                                    if (tick - stageTryAt > 5000) {
                                        stageTryAt = tick
                                        lastNote = "Waiting for the old hiding guard to stop"
                                    }
                                    publish(StockGuard.Info(on = true, active = true, pkg = ft.pkg, label = byPkg[ft.pkg]?.label ?: ft.pkg, pid = ft.pid, note = lastNote))
                                } else {
                                    // Attach only. Full Java hiding is used on the
                                    // first attach to a Gilla process. A repeat
                                    // attach to the same pid uses native and file
                                    // hooks only, because a second full attach can
                                    // crash Gilla on a later Java call. The watcher
                                    // never stops or restarts Gilla.
                                    val fullJava = !StockGuard.javaHooked(app, ft.pkg, ft.pid)
                                    val key = "${ft.pkg}|${ft.pid}|${if (fullJava) "j" else "n"}"
                                    val err = if (stagedKey == key) "" else StockGuard.stage(app, ft.pkg, fullJava)
                                    if (err.isEmpty()) {
                                        stagedKey = key
                                        Runtime.launchInjector(ft.pid, StockGuard.SCRIPT, StockGuard.LOG)
                                        if (fullJava) StockGuard.markJavaHooked(app, ft.pkg, ft.pid)
                                        pendingAttach = true
                                        pendingPkg = ft.pkg
                                        pendingPid = ft.pid
                                        pendingAt = SystemClock.elapsedRealtime()
                                        acted = 2
                                    } else {
                                        if (tick - stageTryAt > 5000) {
                                            stageTryAt = tick
                                            lastNote = "Could not prepare hiding: ${err.take(110)}"
                                        }
                                        publish(StockGuard.Info(on = true, active = true, pkg = ft.pkg, label = byPkg[ft.pkg]?.label ?: ft.pkg, pid = ft.pid, note = lastNote))
                                    }
                                }
                                }
                            }
                        }
                    }
                } finally {
                    Runtime.launchGate.unlock()
                }
                if (acted == 2) {
                    lastNote = "Turning on hiding in $label..."
                    publish(StockGuard.Info(on = true, active = true, pkg = target.pkg, label = label, pid = target.pid, note = lastNote))
                } else if (acted == 3) {
                    delay(160)
                } else if (acted == 0 && lastNote.isBlank()) {
                    lastNote = "watching for Gilla"
                }
                delay(if (acted == 0) 180 else 220)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            StockGuard.setState(
                StockGuard.Info(
                    on = StockGuard.enabledFlow.value, active = false,
                    note = "Hiding stopped: " + (e.message ?: e.javaClass.simpleName)
                )
            )
        } finally {
            stopSelf()
        }
    }

    companion object {
        private const val CHANNEL = "ge_stock_guard"
        private const val NOTIF = 4
        // Foreground, visible and perceptible processes. Background services stay untouched.
        private const val FOREGROUND_OOM = 200
        fun start(c: Context) {
            c.applicationContext.startForegroundService(Intent(c.applicationContext, StockGuardService::class.java))
        }
    }
}
