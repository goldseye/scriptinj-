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
 * Guards stock games of any engine without patching them.
 *
 * A game checks for root as it launches. Frida spawn (`frida-inject -f`) starts
 * the game frozen, loads the guard, and only then resumes it. The guard is
 * therefore installed before the game's first instruction and before its
 * first root check. Only the hiding guard is loaded here; no anti-ban layer,
 * Tomahawk bypass or mod script is injected.
 *
 * If root comes up while a stock game is already running, the guard attaches
 * to the running game without restarting it and without loading a mod script.
 * If a new game launch is seen while root is ready, the game is restarted
 * under Frida spawn with the guard loaded before it runs.
 */
object StockGuard {
    const val SCRIPT = "/data/local/tmp/.gg.js"
    const val LOG = "/data/local/tmp/.gg.log"
    private const val PREFS = "ge_stock_guard"
    private const val KEY_ON = "on"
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
        val note: String = "turn root on to guard stock games"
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
        if (!Wireless.validPackageName(t.pkg)) return@withContext "invalid package name"
        Runtime.launchGate.withLock {
            val armed = Runtime.ensure(ctx)
            if (!armed.startsWith("ready")) return@withLock armed
            Runtime.detach()
            var old = Runtime.injectorPid()
            var w = 0
            while (old.isNotBlank() && w < 15) {
                delay(100)
                old = Runtime.injectorPid()
                w++
            }
            if (old.isNotBlank()) return@withLock "the old injector did not stop"
            val err = stage(ctx, t.pkg)
            if (err.isNotEmpty()) return@withLock err
            Runtime.spawnWithScript(t.pkg, SCRIPT, LOG)
            var alive = ""
            var n = 0
            while (alive.isBlank() && n < 60) {
                delay(300)
                alive = Runtime.injectorPid()
                n++
            }
            val log = Runtime.logOf(LOG).replace('\n', ' ').trim()
            if (alive.isBlank()) {
                "spawn failed" + if (log.isBlank()) "" else ": ${log.take(200)}"
            } else {
                val check = checkSpawned(t.pkg, t.label, LOG)
                if (!check.ok) check.msg
                else "${t.label} is starting under the guard only, before its first check"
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
 * Foreground watcher for stock games. It starts when root is ready and the
 * stock game guard is on.
 *
 * A game that starts while the watcher runs is restarted under Frida spawn
 * with the guard loaded before its first instruction. A game that is already
 * running when root comes up gets the guard attached to its running process,
 * with no restart and no mod script. If another injector (the user's script)
 * is running, the watcher waits instead of replacing it.
 */
class StockGuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var nm: NotificationManager
    @Volatile private var lastNotif = ""

    private data class GameProc(val pid: String, val pkg: String, val name: String, val oom: Int, val start: Long)
    private data class Fi(val pid: String, val cmd: String)
    private data class Snap(val games: List<GameProc>, val fis: List<Fi>)

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Goldeneyes stock game guard", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Goldeneyes stock game guard")
            .setContentText("watching for stock games")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF, notif)
            }
        } catch (_: Throwable) {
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
                .setContentTitle("Goldeneyes stock game guard")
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
            "C=\$(tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null); echo \"FI=\$F|\$C\"; done; echo END"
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
                    val rest = l.substringAfter("FI=")
                    val i = rest.indexOf('|')
                    if (i > 0) fis += Fi(rest.substring(0, i).trim(), rest.substring(i + 1))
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

    private fun guardMatches(cmd: String, target: GameProc): Boolean {
        val f = fArg(cmd)
        if (f.isNotEmpty()) return f == target.pkg
        return pArg(cmd) == target.pid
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
        var knownPids: Set<String> = emptySet()
        var firstScan = true
        var gillaSpawnDue = true
        // 0 = idle, 1 = spawn requested, 2 = attach requested
        var pendingMode = 0
        var pendingPkg = ""
        var pendingPid = ""
        var pendingOldPid = ""
        var pendingAt = 0L
        var spawnBlockedPkg = ""
        var spawnBlockedUntil = 0L
        var orphanGuardPkg = ""
        var orphanGuardSince = 0L
        var cooldownUntil = 0L
        var lastNote = "watching for stock games"
        try {
            while (currentCoroutineContext().isActive) {
                if (!StockGuard.enabledFlow.value) {
                    publish(StockGuard.Info(on = false, note = "stock game guard is off"))
                    break
                }
                if (!Root.ready()) {
                    runCatching { TempRoot.refresh(app) }
                }
                if (!Root.ready()) {
                    publish(StockGuard.Info(on = true, active = false, note = "waiting for root"))
                    break
                }
                val tick = SystemClock.elapsedRealtime()
                if (gamesAt == 0L || tick - gamesAt > (if (knownPids.isEmpty()) 30000 else 120000)) {
                    val loaded = withContext(Dispatchers.IO) {
                        runCatching { listGuardApps(app) }.getOrDefault(emptyList())
                    }
                    gamesAt = tick
                    if (loaded.isNotEmpty()) {
                        games = loaded
                        patchedCache.clear()
                        patchedPid.clear()
                    }
                }
                if (games.isEmpty()) {
                    lastNote = "no games found on this headset"
                    publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    delay(2000)
                    continue
                }
                val byPkg = games.associateBy { it.pkg }
                val snap = query(byPkg)
                if (snap == null) {
                    lastNote = "the root shell did not answer"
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
                val guardFi = snap.fis.firstOrNull { it.cmd.contains(StockGuard.SCRIPT) }
                val otherFi = snap.fis.firstOrNull { !it.cmd.contains(StockGuard.SCRIPT) }
                val curPids = stockGames.map { it.pid }.toSet()
                val wasFirst = firstScan
                val prevKnown = knownPids
                firstScan = false
                knownPids = curPids

                // A spawn or attach that was just requested gets a moment to start the injector.
                if (pendingMode == 1) {
                    val spawnGuard = guardFi != null && fArg(guardFi.cmd) == pendingPkg
                    val runningPending = snap.games.firstOrNull { it.pkg == pendingPkg }
                    val newPidReady = runningPending != null &&
                        (pendingOldPid.isBlank() || runningPending.pid != pendingOldPid)
                    if (spawnGuard && newPidReady) {
                        pendingMode = 0
                        pendingPkg = ""
                        pendingOldPid = ""
                        pendingAt = 0
                    } else if (now - pendingAt < StockGuard.SPAWN_TIMEOUT_MS && (spawnGuard || now - pendingAt < 5000)) {
                        val label = byPkg[pendingPkg]?.label ?: pendingPkg
                        publish(
                            StockGuard.Info(
                                on = true, active = true, pkg = pendingPkg, label = label,
                                pid = if (newPidReady) runningPending?.pid ?: "" else "",
                                note = "starting $label under the guard"
                            )
                        )
                        delay(200)
                        continue
                    } else {
                        val pkg = pendingPkg
                        val label = byPkg[pkg]?.label ?: pkg
                        val log = Runtime.logOf(StockGuard.LOG).replace('\n', ' ').trim()
                        spawnBlockedPkg = pkg
                        spawnBlockedUntil = SystemClock.elapsedRealtime() + 60000
                        Runtime.launchGate.withLock { runCatching { Runtime.killInjectorWithScript(StockGuard.SCRIPT) } }
                        // Spawn stops the game first; reopen it so the guard can attach to the running copy.
                        runCatching { Runtime.launch(pkg) }
                        lastNote = "spawn failed" + (if (log.isBlank()) "" else ": ${log.take(90)}") +
                            "; reopening $label to attach the guard"
                        pendingMode = 0
                        pendingPkg = ""
                        pendingPid = ""
                        pendingOldPid = ""
                        pendingAt = 0
                        cooldownUntil = SystemClock.elapsedRealtime() + 2500
                        publish(StockGuard.Info(on = true, active = true, pkg = pkg, label = label, note = lastNote))
                        delay(250)
                        continue
                    }
                }
                if (pendingMode == 2) {
                    if (guardFi != null && pArg(guardFi.cmd) == pendingPid) {
                        pendingMode = 0
                        pendingPkg = ""
                        pendingPid = ""
                        pendingAt = 0
                    } else if (now - pendingAt < 12000) {
                        val label = byPkg[pendingPkg]?.label ?: pendingPkg
                        if (snap.games.none { it.pid == pendingPid }) {
                            val closedPkg = pendingPkg
                            pendingMode = 0
                            pendingPkg = ""
                            pendingPid = ""
                            pendingAt = 0
                            cooldownUntil = now + 3000
                            lastNote = "the game closed before the guard attached"
                            publish(StockGuard.Info(on = true, active = true, pkg = closedPkg, label = label, note = lastNote))
                            delay(200)
                            continue
                        }
                        publish(
                            StockGuard.Info(
                                on = true, active = true, pkg = pendingPkg, label = label, pid = pendingPid,
                                note = "attaching the guard to $label"
                            )
                        )
                        delay(160)
                        continue
                    } else {
                        val pkg = pendingPkg
                        val label = byPkg[pkg]?.label ?: pkg
                        val log = Runtime.logOf(StockGuard.LOG).replace('\n', ' ').trim()
                        lastNote = "guard did not start" + (if (log.isBlank()) "" else ": ${log.take(100)}")
                        spawnBlockedPkg = pkg
                        spawnBlockedUntil = now + 30000
                        pendingMode = 0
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
                    lastNote = "another injector is running; stock guard waits"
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
                                lastNote = "starting $fl under the guard"
                                publish(StockGuard.Info(on = true, active = true, pkg = fp, label = fl, note = lastNote))
                                delay(250)
                                continue
                            }
                            if (!Runtime.launchGate.tryLock()) {
                                delay(150)
                                continue
                            }
                            try {
                                runCatching { Runtime.killInjectorWithScript(StockGuard.SCRIPT) }
                                spawnBlockedPkg = fp
                                spawnBlockedUntil = now + 60000
                                runCatching { Runtime.launch(fp) }
                                cooldownUntil = now + 2500
                                lastNote = "spawn timed out; reopening ${byPkg[fp]?.label ?: fp} to attach the guard"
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
                        "$pl is a patched copy and has the guard at launch"
                    } else {
                        "watching for stock games"
                    }
                    if (note != lastNote) lastNote = note
                    publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    delay(650)
                    continue
                }
                orphanGuardPkg = ""
                orphanGuardSince = 0
                val label = byPkg[target.pkg]?.label ?: target.pkg

                if (guardFi != null && guardMatches(guardFi.cmd, target)) {
                    val mode = if (fArg(guardFi.cmd).isNotEmpty()) "spawn" else "attach"
                    lastNote = if (mode == "spawn") "$label is guarded before its first check" else "$label guard is attached"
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
                            note = lastNote.ifBlank { "waiting to guard $label" }
                        )
                    )
                    delay(250)
                    continue
                }
                if (!Runtime.launchGate.tryLock()) {
                    delay(140)
                    continue
                }
                var acted = 0 // 1 = spawned, 2 = attached, 3 = already guarded, 0 = skipped
                try {
                    // Read again under the lock, so a launch or attach that just ran is seen.
                    val fresh = query(byPkg)
                    if (fresh != null) {
                        val fOther = fresh.fis.firstOrNull { !it.cmd.contains(StockGuard.SCRIPT) }
                        val fGuard = fresh.fis.firstOrNull { it.cmd.contains(StockGuard.SCRIPT) }
                        val fStock = fresh.games.filter { p -> !isPatched(p) }
                        val ft = pickTarget(fStock)
                        if (fOther == null && ft != null) {
                            if (fGuard != null && guardMatches(fGuard.cmd, ft)) {
                                acted = 3
                            } else {
                                if (fGuard != null) {
                                    Runtime.killInjectorWithScript(StockGuard.SCRIPT)
                                    var w = 0
                                    while (Runtime.injectorPid().isNotBlank() && w < 12) {
                                        delay(80)
                                        w++
                                    }
                                }
                                val isNewNow = !wasFirst && ft.pid !in prevKnown
                                // Gilla reads root early. Always start a fresh
                                // guarded copy of it when hide root is on, even if
                                // the watcher started while Gilla was already open.
                                val gillaFresh = ft.pkg == StockGuard.FORCE_SPAWN_PKG && (isNewNow || gillaSpawnDue)
                                val spawnBlockedNow = spawnBlockedPkg == ft.pkg && now < spawnBlockedUntil
                                val wantSpawn = (isNewNow || gillaFresh) && !spawnBlockedNow
                                val key = ft.pkg + (if (wantSpawn) "|s" else "|a")
                                val err = if (stagedKey == key) "" else StockGuard.stage(app, ft.pkg, wantSpawn)
                                if (err.isEmpty()) {
                                    stagedKey = key
                                    if (wantSpawn) {
                                        if (ft.pkg == StockGuard.FORCE_SPAWN_PKG) gillaSpawnDue = false
                                        Runtime.spawnWithScript(ft.pkg, StockGuard.SCRIPT, StockGuard.LOG)
                                        pendingMode = 1
                                        pendingPkg = ft.pkg
                                        pendingPid = ""
                                        pendingOldPid = ft.pid
                                        pendingAt = SystemClock.elapsedRealtime()
                                        acted = 1
                                    } else {
                                        Runtime.launchInjector(ft.pid, StockGuard.SCRIPT, StockGuard.LOG)
                                        pendingMode = 2
                                        pendingPkg = ft.pkg
                                        pendingPid = ft.pid
                                        pendingOldPid = ""
                                        pendingAt = SystemClock.elapsedRealtime()
                                        acted = 2
                                    }
                                } else {
                                    if (tick - stageTryAt > 5000) {
                                        stageTryAt = tick
                                        lastNote = "guard setup: ${err.take(110)}"
                                    }
                                    publish(StockGuard.Info(on = true, active = true, pkg = ft.pkg, label = byPkg[ft.pkg]?.label ?: ft.pkg, pid = ft.pid, note = lastNote))
                                }
                            }
                        }
                    }
                } finally {
                    Runtime.launchGate.unlock()
                }
                if (acted == 2) {
                    lastNote = "attaching the guard to $label"
                    publish(StockGuard.Info(on = true, active = true, pkg = target.pkg, label = label, pid = target.pid, note = lastNote))
                } else if (acted == 1) {
                    lastNote = "starting $label under the guard"
                    publish(StockGuard.Info(on = true, active = true, pkg = target.pkg, label = label, pid = target.pid, note = lastNote))
                } else if (acted == 3) {
                    delay(160)
                } else if (acted == 0 && lastNote.isBlank()) {
                    lastNote = "watching for stock games"
                }
                delay(if (acted == 0) 180 else 220)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            StockGuard.setState(
                StockGuard.Info(
                    on = StockGuard.enabledFlow.value, active = false,
                    note = "stock game guard stopped: " + (e.message ?: e.javaClass.simpleName)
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
