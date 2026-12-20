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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Remembers patched games that have a live script in their side folder, so the
 * cleanup engine can stop that script when the game closes.
 */
object GameCleanup {
    private const val PREFS = "ge_sessions"
    private const val KEY_LIVE = "live_pkgs"
    private const val KEY_PENDING = "pending_pkgs"

    private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fallbackLock = Any()
    @Volatile private var fallbackJob: Job? = null

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readSet(p: android.content.SharedPreferences, key: String): MutableSet<String> =
        (p.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()

    /** A live mod is active in a running game. */
    fun trackLive(ctx: Context, pkg: String) {
        val p = prefs(ctx)
        val live = readSet(p, KEY_LIVE)
        val pending = readSet(p, KEY_PENDING)
        val added = live.add(pkg)
        val moved = pending.remove(pkg)
        if (added || moved) {
            p.edit().putStringSet(KEY_LIVE, live).putStringSet(KEY_PENDING, pending).apply()
        }
        GameCleanupService.start(ctx)
    }

    /** A live mod was sent while the game was closed, so it waits for the next launch. */
    fun stageLive(ctx: Context, pkg: String) {
        val p = prefs(ctx)
        val live = readSet(p, KEY_LIVE)
        val pending = readSet(p, KEY_PENDING)
        val added = pending.add(pkg)
        val removed = live.remove(pkg)
        if (added || removed) {
            p.edit().putStringSet(KEY_LIVE, live).putStringSet(KEY_PENDING, pending).apply()
        }
        GameCleanupService.start(ctx)
    }

    fun untrackLive(ctx: Context, pkg: String) {
        val p = prefs(ctx)
        val live = readSet(p, KEY_LIVE)
        val pending = readSet(p, KEY_PENDING)
        val a = live.remove(pkg)
        val b = pending.remove(pkg)
        if (a || b) {
            p.edit().putStringSet(KEY_LIVE, live).putStringSet(KEY_PENDING, pending).apply()
        }
    }

    /** Moves a staged mod to active without restarting the watch loop. */
    internal fun promotePending(ctx: Context, pkg: String): Boolean {
        val p = prefs(ctx)
        val live = readSet(p, KEY_LIVE)
        val pending = readSet(p, KEY_PENDING)
        if (!pending.remove(pkg)) return false
        live.add(pkg)
        p.edit().putStringSet(KEY_LIVE, live).putStringSet(KEY_PENDING, pending).apply()
        return true
    }

    fun livePackages(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_LIVE, emptySet())?.toSet() ?: emptySet()

    fun pendingPackages(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_PENDING, emptySet())?.toSet() ?: emptySet()

    /**
     * Runs cleanup inside the app process. Android 12 and newer can block a new
     * foreground service start from the background, even when another
     * Goldeneyes service is running. The fallback keeps cleanup working there.
     */
    internal fun startFallback(ctx: Context) {
        val app = ctx.applicationContext
        var old: Job?
        synchronized(fallbackLock) {
            // Replace an old loop so a new session never lands in its idle
            // shutdown window and loses cleanup.
            old = fallbackJob
            fallbackJob = fallbackScope.launch {
                val self = currentCoroutineContext()[Job]
                try {
                    CleanupEngine(app).runWatch()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                } finally {
                    synchronized(fallbackLock) {
                        if (fallbackJob === self) fallbackJob = null
                    }
                }
            }
        }
        old?.cancel()
    }

    internal fun stopFallback() {
        val job = synchronized(fallbackLock) {
            val j = fallbackJob
            fallbackJob = null
            j
        }
        job?.cancel()
    }
}

/**
 * One cleanup loop. It kills leftover injectors for dead or replaced games,
 * keeps new guards alive while a game starts, and sends the stop marker to
 * patched copies that were using a live script.
 */
internal class CleanupEngine(private val appCtx: Context) {
    private data class FiProc(val pid: String, val targetPid: String, val targetPkg: String, val script: String)

    private fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun argOf(cmd: String, flag: String): String =
        Regex("(?:^|\\s)" + Regex.escape(flag) + "\\s+(\\S+)").find(cmd)?.groupValues?.getOrNull(1) ?: ""

    /** Null means the shell did not answer, so the caller should try again. */
    private suspend fun readInjectors(): List<FiProc>? {
        val out = Runtime.shell(
            "for F in \$(pidof .fi 2>/dev/null); do " +
                "C=\$(tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null); " +
                "echo \"FI=\$F|\$C\"; done; echo END"
        )
        if (out.isBlank() || out.lines().none { it.trim() == "END" }) return null
        val list = ArrayList<FiProc>()
        for (raw in out.lines()) {
            val line = raw.trim()
            if (!line.startsWith("FI=")) continue
            val rest = line.substringAfter("FI=")
            val cut = rest.indexOf('|')
            if (cut <= 0) continue
            val fpid = rest.substring(0, cut).trim()
            if (!fpid.matches(Regex("[0-9]{1,7}"))) continue
            val cmd = rest.substring(cut + 1)
            val targetPid = argOf(cmd, "-p")
            val targetPkg = argOf(cmd, "-f")
            val script = argOf(cmd, "-s")
            list += FiProc(fpid, targetPid, targetPkg, script)
        }
        return list
    }

    private suspend fun pkgOfPid(pid: String): String {
        if (!pid.matches(Regex("[0-9]{1,7}"))) return ""
        val raw = Runtime.shell("tr '\\0' '\\n' < /proc/$pid/cmdline 2>/dev/null | head -n 1").trim()
        val pkg = raw.substringBefore(' ').substringBefore(':')
        return if (Wireless.validPackageName(pkg)) pkg else ""
    }

    private suspend fun killInjector(fi: FiProc) {
        val pid = fi.pid
        if (!pid.matches(Regex("[0-9]{1,7}"))) return
        // Check the command line again before kill, so a reused process id or
        // a different injector is never killed by mistake.
        val scriptCheck = if (fi.script.isNotBlank()) " && echo \"\$C\" | grep -qF " + sq(fi.script) else ""
        Runtime.shell(
            "C=\$(tr '\\0' ' ' < /proc/$pid/cmdline 2>/dev/null); " +
                "echo \"\$C\" | grep -q '[.]fi'$scriptCheck && kill -9 $pid 2>/dev/null; echo"
        )
    }

    /** True only when the stop marker was sent or the live file was removed. */
    private suspend fun stopLive(ctx: Context, pkg: String): Boolean {
        val res = runCatching { Runtime.pushLive(ctx, pkg, Runtime.LIVE_STOP) }.getOrDefault("")
        if (res.startsWith("sent")) return true
        val rm = runCatching {
            Runtime.shell("rm -f '/sdcard/Android/data/$pkg/files/.ge-live.js' 2>/dev/null && echo GONE")
        }.getOrDefault("")
        return rm.lines().any { it.trim() == "GONE" }
    }

    /**
     * True when the target left the screen for another app, another game, or
     * the headset home screen. A quick visit to Goldeneyes itself keeps it.
     */
    private fun switchedAway(
        targetPkg: String,
        vis: List<String>,
        key: String,
        miss: MutableMap<String, Int>,
        own: String
    ): Boolean {
        if (vis.isEmpty()) return false
        // The focused window comes first in vis. If another app or game has
        // the screen, stop even when a stale resumed line still names the game.
        val other = vis.firstOrNull { it != own && !isShellPkg(it) }
        if (other != null && other != targetPkg) return true
        if (vis.any { it == targetPkg }) {
            miss.remove(key)
            return false
        }
        if (vis.any { it == own }) {
            miss.remove(key)
            return false
        }
        val n = (miss[key] ?: 0) + 1
        miss[key] = n
        return n >= 2
    }

    private suspend fun step(
        ctx: Context,
        spawnMissingSince: MutableMap<String, Long>,
        spawnFirstSeen: MutableMap<String, Long>,
        spawnVisibleSeen: MutableSet<String>,
        miss: MutableMap<String, Int>,
        stopFails: MutableMap<String, Int>
    ): Boolean {
        val injectors = readInjectors() ?: return false
        val pending = GameCleanup.pendingPackages(ctx)
        val tracked = GameCleanup.livePackages(ctx).toMutableSet()
        val pendingRunning = ArrayList<String>()
        var pendingWaiting = false
        for (pkg in pending) {
            if (!Wireless.validPackageName(pkg)) {
                GameCleanup.untrackLive(ctx, pkg)
                continue
            }
            if (Runtime.pidOf(pkg).isNotBlank()) pendingRunning += pkg else pendingWaiting = true
        }
        val vis = if (injectors.isNotEmpty() || tracked.isNotEmpty() || pendingRunning.isNotEmpty()) visiblePackages() else emptyList()
        for (pkg in pendingRunning) {
            // Wait until the game window is really on screen. This avoids stopping
            // a staged mod while a slow game is still starting.
            if (vis.any { it == pkg }) {
                if (GameCleanup.promotePending(ctx, pkg)) tracked += pkg
            } else {
                pendingWaiting = true
            }
        }
        val liveFi = injectors.map { it.pid }.toSet()
        val liveKeys = injectors.map { "fi:${it.pid}" }.toSet() + tracked.map { "live:$it" }.toSet()
        val now = SystemClock.elapsedRealtime()
        spawnMissingSince.keys.retainAll(liveFi)
        spawnFirstSeen.keys.retainAll(liveFi)
        spawnVisibleSeen.retainAll(liveFi)
        miss.keys.retainAll(liveKeys)
        stopFails.keys.retainAll(tracked.map { "live:$it" }.toSet())

        var active = if (pendingWaiting) 1 else 0
        for (fi in injectors) {
            val key = "fi:${fi.pid}"
            val guardOnly = fi.script == StockGuard.SCRIPT
            if (fi.targetPid.isNotBlank()) {
                if (!Runtime.pidAlive(fi.targetPid)) {
                    killInjector(fi)
                    miss.remove(key)
                    continue
                }
                // Gilla keeps every injector while its process lives: its GOT
                // hooks leave raw callbacks if the agent dies. A stock guard
                // also stays while its game runs, even off screen.
                val pkg = pkgOfPid(fi.targetPid)
                val keep = guardOnly || pkg == StockGuard.FORCE_SPAWN_PKG
                if (!keep) {
                    if (pkg.isNotEmpty() && switchedAway(pkg, vis, key, miss, ctx.packageName)) {
                        killInjector(fi)
                        miss.remove(key)
                        continue
                    }
                    active++
                }
                // Kept injectors need no cleanup work while their game runs.
                // They exit with the game, so they do not keep this service alive.
            } else if (fi.targetPkg.isNotBlank()) {
                val pid = Runtime.pidOf(fi.targetPkg)
                if (pid.isBlank()) {
                    val since = spawnMissingSince.getOrPut(fi.pid) { now }
                    if (now - since > 60000L) {
                        killInjector(fi)
                        spawnMissingSince.remove(fi.pid)
                        spawnFirstSeen.remove(fi.pid)
                        spawnVisibleSeen.remove(fi.pid)
                        miss.remove(key)
                        continue
                    }
                    active++
                } else {
                    spawnMissingSince.remove(fi.pid)
                    val first = spawnFirstSeen.getOrPut(fi.pid) { now }
                    if (vis.any { it == fi.targetPkg }) spawnVisibleSeen.add(fi.pid)
                    // Gilla injectors and stock guards stay while the game runs.
                    val keep = guardOnly || fi.targetPkg == StockGuard.FORCE_SPAWN_PKG
                    if (!spawnVisibleSeen.contains(fi.pid)) {
                        // A cold start needs time before the game window shows. Big
                        // games can load for a long time. Kept injectors are left
                        // alone while their process runs. A spawn injector keeps
                        // the app frozen until it resumes it, so never kill it just
                        // because another app was still on screen during startup:
                        // that leaves the app unlaunched. It gets 60 seconds to
                        // show its window.
                        if (!keep && now - first > 60000L) {
                            killInjector(fi)
                            spawnFirstSeen.remove(fi.pid)
                            miss.remove(key)
                            continue
                        }
                        if (!keep) active++
                    } else {
                        if (!keep && switchedAway(fi.targetPkg, vis, key, miss, ctx.packageName)) {
                            killInjector(fi)
                            spawnFirstSeen.remove(fi.pid)
                            spawnVisibleSeen.remove(fi.pid)
                            miss.remove(key)
                            continue
                        }
                        if (!keep) active++
                    }
                }
            } else {
                active++
            }
        }

        for (pkg in tracked) {
            if (!Wireless.validPackageName(pkg)) {
                GameCleanup.untrackLive(ctx, pkg)
                continue
            }
            val key = "live:$pkg"
            val gone = Runtime.pidOf(pkg).isBlank()
            if (gone || switchedAway(pkg, vis, key, miss, ctx.packageName)) {
                if (stopLive(ctx, pkg)) {
                    stopFails.remove(key)
                    GameCleanup.untrackLive(ctx, pkg)
                    miss.remove(key)
                } else {
                    // Retry a few times, then drop tracking instead of looping forever.
                    val n = (stopFails[key] ?: 0) + 1
                    if (n >= 10) {
                        stopFails.remove(key)
                        GameCleanup.untrackLive(ctx, pkg)
                        miss.remove(key)
                    } else {
                        stopFails[key] = n
                        active++
                    }
                }
                continue
            }
            stopFails.remove(key)
            active++
        }
        return active > 0
    }

    suspend fun runWatch() {
        val ctx = appCtx
        // Wires the root or wireless shell after a process restart, before any
        // command is sent to look for injectors.
        runCatching { Runtime.prepare(ctx) }
        val spawnMissingSince = HashMap<String, Long>()
        val spawnFirstSeen = HashMap<String, Long>()
        val spawnVisibleSeen = HashSet<String>()
        val miss = HashMap<String, Int>()
        val stopFails = HashMap<String, Int>()
        var idle = 0
        try {
            while (currentCoroutineContext().isActive) {
                val active = runCatching { step(ctx, spawnMissingSince, spawnFirstSeen, spawnVisibleSeen, miss, stopFails) }.getOrDefault(false)
                // A shell read can fail for a moment while a session is still open.
                // Keep watching tracked or staged games instead of dropping cleanup.
                val waiting = GameCleanup.livePackages(ctx).isNotEmpty() || GameCleanup.pendingPackages(ctx).isNotEmpty()
                if (active || waiting) idle = 0 else idle++
                if (idle >= 3) break
                delay(1000)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
    }
}

/**
 * Foreground watcher for running mod sessions. When Android blocks this
 * service from starting in the background, GameCleanup runs the same engine
 * inside the app process instead.
 */
class GameCleanupService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watchJob: Job? = null
    @Volatile private var foregroundOk = false

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Goldeneyes mod cleanup", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Goldeneyes")
            .setContentText("Stopping mods automatically when a game closes")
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
        } catch (_: Throwable) {
            false
        }
        if (!started) {
            GameCleanup.startFallback(applicationContext)
            stopSelf()
            return
        }
        foregroundOk = true
        GameCleanup.stopFallback()
        runCatching { Runtime.restore(applicationContext) }
        runCatching { TempRoot.restore(applicationContext) }
        ensureWatch(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A new session may arrive while the old loop is about to stop.
        if (foregroundOk) ensureWatch(true)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureWatch(restart: Boolean) {
        val old = watchJob
        watchJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                CleanupEngine(applicationContext).runWatch()
            } finally {
                if (watchJob === self) {
                    watchJob = null
                    stopSelf()
                }
            }
        }
        if (restart) old?.cancel()
    }

    companion object {
        private const val CHANNEL = "ge_cleanup"
        private const val NOTIF = 5

        fun start(ctx: Context) {
            val app = ctx.applicationContext
            val ok = runCatching {
                app.startForegroundService(Intent(app, GameCleanupService::class.java))
            }.isSuccess
            if (ok) GameCleanup.stopFallback() else GameCleanup.startFallback(app)
        }
    }
}
