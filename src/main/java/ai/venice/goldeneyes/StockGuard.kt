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
 * Guards stock Gilla without patching it.
 *
 * Gilla checks for root as it launches. Frida spawn (`frida-inject -f`) starts
 * the app frozen, loads the script, and only then resumes it. The guard is
 * therefore installed before Gilla's first instruction and before its first
 * root check. The same guard-only script is used when root comes up while
 * Gilla is already running: the running stock copy is stopped and started
 * again under spawn with the guard in place.
 */
object StockGuard {
    const val PKG = "com.playgilla.gilla"
    const val LABEL = "Gilla"
    const val SCRIPT = "/data/local/tmp/.gg.js"
    const val LOG = "/data/local/tmp/.gg.log"
    private const val PREFS = "ge_stock_guard"
    private const val KEY_ON = "on"

    data class Info(
        val on: Boolean = true,
        val active: Boolean = false,
        val guarded: Boolean = false,
        val pid: String = "",
        val mode: String = "",
        val note: String = "turn root on to guard stock Gilla"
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
            state.value = state.value.copy(on = false, active = false, guarded = false, pid = "", mode = "", note = "stock Gilla guard is off")
            stopService(c)
        } else if (Root.ready()) {
            state.value = state.value.copy(on = true, note = "starting the stock Gilla guard")
            start(c)
        } else {
            state.value = state.value.copy(on = true, active = false, guarded = false, pid = "", mode = "", note = "turns on when root is ready")
        }
    }

    fun start(ctx: Context) {
        val c = ctx.applicationContext
        if (!enabledFlow.value || !Root.ready()) return
        val r = runCatching { StockGuardService.start(c) }
        if (r.isFailure) {
            state.value = state.value.copy(
                on = true, active = false,
                note = "could not start the stock Gilla guard: " + (r.exceptionOrNull()?.message ?: "unknown error")
            )
        }
    }

    fun stopService(ctx: Context) {
        runCatching { ctx.applicationContext.stopService(Intent(ctx.applicationContext, StockGuardService::class.java)) }
        val on = enabledFlow.value
        state.value = Info(
            on = on, active = false, guarded = false,
            note = if (on) "waiting for root" else "stock Gilla guard is off"
        )
    }

    internal fun apkPath(ctx: Context): String = runCatching {
        ctx.packageManager.getApplicationInfo(PKG, 0).sourceDir ?: ""
    }.getOrDefault("")

    /** Makes sure the injector is present and pushes the guard-only script. */
    internal suspend fun stage(ctx: Context): String {
        val armed = Runtime.ensure(ctx)
        if (!armed.startsWith("ready")) return armed
        val apk = apkPath(ctx)
        val body = withContext(Dispatchers.IO) {
            withJavaBridge(ctx, guardFor(ctx, PKG, apk, "", Prefs.delay(ctx), Prefs.stealth(ctx), true))
        }
        val pushed = Runtime.pushText(ctx, SCRIPT, body)
        if (!pushed.startsWith("pushed")) return pushed
        return ""
    }

    /** Starts stock Gilla under Frida spawn, with the guard loaded before it runs. */
    suspend fun launchGuarded(ctx: Context): String = withContext(Dispatchers.IO) {
        val c = ctx.applicationContext
        if (!Root.ready()) return@withContext "root is not ready; get temporary root first"
        val err = Runtime.launchGate.withLock {
            val e = stage(c)
            if (e.isEmpty()) Runtime.spawnWithScript(PKG, SCRIPT, LOG)
            e
        }
        if (err.isNotEmpty()) return@withContext err
        delay(1100)
        val alive = Runtime.injectorPid()
        val log = Runtime.logOf(LOG).replace('\n', ' ').trim()
        if (alive.isBlank()) {
            "Gilla did not start" + if (log.isBlank()) "" else ": ${log.take(200)}"
        } else {
            "Gilla is starting under the guard before its first check"
        }
    }

    internal fun setState(info: Info) {
        if (state.value != info) state.value = info
    }
}

/**
 * Foreground watcher for stock Gilla. It starts when root is ready and the
 * stock Gilla guard is on. While Gilla runs without the guard injector, it
 * starts Gilla under Frida spawn with the guard script. If the spawn fails, it
 * falls back to attaching the guard to the running copy so the headset is not
 * left exposed.
 */
class StockGuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var nm: NotificationManager
    @Volatile private var lastNotif = ""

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
            .setContentText("watching for stock Gilla")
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
            info.guarded -> "Gilla guarded" + (if (info.pid.isNotBlank()) " (pid ${info.pid})" else "")
            info.active -> info.note.take(70)
            else -> info.note.take(70)
        }
        updateNotif(text)
    }

    private data class Snap(val pid: String, val fis: List<Pair<String, String>>)

    /** Reads Gilla's main pid and the command line of every running frida-inject helper. */
    private suspend fun query(): Snap? {
        val cmd = "P=\$(pidof ${StockGuard.PKG} 2>/dev/null | tr ' ' '\\n' | sort -n | head -n1); " +
            "if [ -n \"\$P\" ]; then echo \"PID=\$P\"; fi; " +
            "for F in \$(pidof .fi 2>/dev/null); do " +
            "C=\$(tr '\\0' ' ' < /proc/\$F/cmdline 2>/dev/null); echo \"FI=\$F|\$C\"; done; echo END"
        val r = Root.exec(cmd, 5000)
        if (!r.out.contains("END")) return null
        var pid = ""
        val fis = ArrayList<Pair<String, String>>()
        for (l in r.out.lines()) {
            when {
                l.startsWith("PID=") -> pid = l.substringAfter("PID=").trim()
                l.startsWith("FI=") -> {
                    val rest = l.substringAfter("FI=")
                    val i = rest.indexOf('|')
                    if (i > 0) fis += rest.substring(0, i).trim() to rest.substring(i + 1)
                }
            }
        }
        return Snap(pid, fis)
    }

    private suspend fun watch() {
        val app = applicationContext
        var staged = false
        var stageTryAt = 0L
        // 0 = idle, 1 = spawn requested, 2 = attach fallback requested
        var pendingMode = 0
        var pendingAt = 0L
        var cooldownUntil = 0L
        var lastNote = "watching for Gilla"
        var spawnFailedPid = ""
        var spawnDisabled = false
        var pmCheckAt = 0L
        try {
            while (currentCoroutineContext().isActive) {
                if (!StockGuard.enabledFlow.value) {
                    publish(StockGuard.Info(on = false, note = "stock Gilla guard is off"))
                    break
                }
                if (!Root.ready()) {
                    runCatching { TempRoot.refresh(app) }
                }
                if (!Root.ready()) {
                    publish(StockGuard.Info(on = true, active = false, note = "waiting for root"))
                    break
                }
                val pmNow = SystemClock.elapsedRealtime()
                if (pmNow - pmCheckAt > 4000) {
                    pmCheckAt = pmNow
                    val installed = runCatching { app.packageManager.getApplicationInfo(StockGuard.PKG, 0) }.isSuccess
                    if (!installed) {
                        publish(StockGuard.Info(on = true, active = false, note = "Gilla is not installed on this headset"))
                        delay(2500)
                        continue
                    }
                    if (patchedInstalled(app, StockGuard.PKG)) {
                        publish(StockGuard.Info(on = true, active = false, note = "patched Gilla already has the guard at launch"))
                        delay(2500)
                        continue
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (!staged) {
                    val err = StockGuard.stage(app)
                    if (err.isNotEmpty()) {
                        if (now - stageTryAt > 5000) {
                            stageTryAt = now
                            lastNote = "guard setup: ${err.take(120)}"
                            publish(StockGuard.Info(on = true, active = true, note = lastNote))
                        }
                        delay(400)
                        continue
                    }
                    staged = true
                }
                val snap = query()
                if (snap == null) {
                    lastNote = "the root shell did not answer"
                    publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    delay(600)
                    continue
                }
                val pid = snap.pid
                val guardFi = snap.fis.firstOrNull { it.second.contains(StockGuard.SCRIPT) }
                val otherFi = snap.fis.firstOrNull { !it.second.contains(StockGuard.SCRIPT) }
                val tick = SystemClock.elapsedRealtime()

                if (pid.isBlank()) {
                    if (pendingMode == 2) {
                        pendingMode = 0
                        pendingAt = 0
                    }
                    if (guardFi != null) {
                        // Spawn may have stopped the old Gilla and not started the new one yet.
                        if (pendingMode == 1 && pendingAt > 0 && tick - pendingAt < 5000) {
                            publish(StockGuard.Info(on = true, active = true, note = "starting Gilla under the guard"))
                        } else {
                            // A guard injector with no target left is stale. Do not leave it for the next launch.
                            Runtime.launchGate.withLock { runCatching { Runtime.killInjectorWithScript(StockGuard.SCRIPT) } }
                            if (pendingMode == 1 && pendingAt > 0) {
                                val log = Runtime.logOf(StockGuard.LOG).replace('\n', ' ').trim()
                                spawnDisabled = true
                                spawnFailedPid = ""
                                runCatching { Runtime.launch(StockGuard.PKG) }
                                lastNote = "spawn failed: " + log.ifBlank { "no output" }.take(100) + "; reopening Gilla to attach the guard"
                                cooldownUntil = tick + 3000
                            } else {
                                lastNote = "watching for Gilla"
                            }
                            pendingMode = 0
                            pendingAt = 0
                            publish(StockGuard.Info(on = true, active = true, note = lastNote))
                        }
                    } else {
                        if (pendingMode == 1 && pendingAt > 0 && tick - pendingAt > 4500) {
                            val log = Runtime.logOf(StockGuard.LOG).replace('\n', ' ').trim()
                            spawnDisabled = true
                            spawnFailedPid = ""
                            runCatching { Runtime.launch(StockGuard.PKG) }
                            lastNote = "spawn failed: " + log.ifBlank { "no output" }.take(100) + "; reopening Gilla to attach the guard"
                            pendingMode = 0
                            pendingAt = 0
                            cooldownUntil = tick + 3000
                        } else if (pendingMode == 0 && lastNote != "watching for Gilla" && tick >= cooldownUntil) {
                            lastNote = "watching for Gilla"
                        }
                        publish(StockGuard.Info(on = true, active = true, note = lastNote))
                    }
                    delay(150)
                    continue
                }

                if (guardFi != null) {
                    pendingMode = 0
                    pendingAt = 0
                    val cmd = guardFi.second
                    val oldPid = Regex("(?:^|\\s)-p\\s+([0-9]+)").find(cmd)?.groupValues?.getOrNull(1) ?: ""
                    if (oldPid.isNotEmpty() && oldPid != pid) {
                        // Guard is attached to an older Gilla process; replace it.
                        Runtime.launchGate.withLock { runCatching { Runtime.killInjectorWithScript(StockGuard.SCRIPT) } }
                        lastNote = "guard was attached to an old Gilla pid"
                        publish(StockGuard.Info(on = true, active = true, note = lastNote))
                        delay(150)
                        continue
                    }
                    val mode = if (cmd.contains("-f")) "spawn" else "attach"
                    lastNote = if (mode == "spawn") "Gilla is guarded before its first check" else "Gilla guard is attached"
                    publish(
                        StockGuard.Info(
                            on = true, active = true, guarded = true, pid = pid, mode = mode, note = lastNote
                        )
                    )
                    delay(900)
                    continue
                }

                if (otherFi != null) {
                    pendingMode = 0
                    pendingAt = 0
                    lastNote = "another injector is running; stock guard waits"
                    publish(StockGuard.Info(on = true, active = true, pid = pid, note = lastNote))
                    delay(900)
                    continue
                }
                if (Runtime.launchGate.isLocked) {
                    // spawn and hide, a manual launch, or an attach is already using the injector.
                    delay(180)
                    continue
                }

                // Guard not in Gilla and no other injector. Start Gilla under spawn.
                if (pendingMode != 0) {
                    val waited = tick - pendingAt
                    if (waited < 2600) {
                        publish(StockGuard.Info(on = true, active = true, pid = pid, note = "starting the guard for Gilla"))
                        delay(150)
                        continue
                    }
                    val log = Runtime.logOf(StockGuard.LOG).replace('\n', ' ').trim()
                    if (pendingMode == 1) {
                        // Spawn did not stay alive. Attach the guard to the running copy instead.
                        lastNote = "spawn failed" + (if (log.isBlank()) "" else ": ${log.take(100)}") + "; attaching guard"
                        Runtime.launchGate.withLock { Runtime.launchInjector(pid, StockGuard.SCRIPT, StockGuard.LOG) }
                        spawnDisabled = true
                        spawnFailedPid = pid
                        pendingMode = 2
                        pendingAt = SystemClock.elapsedRealtime()
                        publish(StockGuard.Info(on = true, active = true, pid = pid, note = lastNote))
                        delay(150)
                        continue
                    }
                    // Attach fallback failed too. Wait before trying again so Gilla is not restarted in a loop.
                    lastNote = "guard did not start" + (if (log.isBlank()) "" else ": ${log.take(120)}")
                    spawnDisabled = true
                    spawnFailedPid = pid
                    cooldownUntil = SystemClock.elapsedRealtime() + 8000
                    pendingMode = 0
                    pendingAt = 0
                    publish(StockGuard.Info(on = true, active = true, pid = pid, note = lastNote))
                    delay(200)
                    continue
                }
                if (tick < cooldownUntil) {
                    publish(StockGuard.Info(on = true, active = true, pid = pid, note = lastNote))
                    delay(250)
                    continue
                }
                if (!Runtime.launchGate.tryLock()) {
                    delay(140)
                    continue
                }
                var acted = false
                try {
                    // Read again under the lock, so a launch or attach that just ran is seen.
                    val fresh = query()
                    val fp = fresh?.pid ?: ""
                    val busy = fresh == null || fp.isBlank() || fresh.fis.isNotEmpty()
                    if (!busy) {
                        if (spawnDisabled || fp == spawnFailedPid) {
                            // This service saw spawn fail. Do not restart Gilla in a loop; attach only.
                            Runtime.launchInjector(fp, StockGuard.SCRIPT, StockGuard.LOG)
                            pendingMode = 2
                            pendingAt = SystemClock.elapsedRealtime()
                            lastNote = "attaching the guard to Gilla"
                        } else {
                            Runtime.spawnWithScript(StockGuard.PKG, StockGuard.SCRIPT, StockGuard.LOG)
                            pendingMode = 1
                            pendingAt = SystemClock.elapsedRealtime()
                            lastNote = "starting Gilla under the guard"
                        }
                        acted = true
                    }
                } finally {
                    Runtime.launchGate.unlock()
                }
                if (!acted) {
                    delay(160)
                    continue
                }
                publish(StockGuard.Info(on = true, active = true, pid = pid, note = lastNote))
                delay(220)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            StockGuard.setState(
                StockGuard.Info(
                    on = StockGuard.enabledFlow.value, active = false,
                    note = "stock Gilla guard stopped: " + (e.message ?: e.javaClass.simpleName)
                )
            )
        } finally {
            stopSelf()
        }
    }

    companion object {
        private const val CHANNEL = "ge_stock_guard"
        private const val NOTIF = 4
        fun start(c: Context) {
            c.applicationContext.startForegroundService(Intent(c.applicationContext, StockGuardService::class.java))
        }
    }
}
