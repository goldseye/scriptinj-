package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

private const val MAX_APPS = 120
private const val MAX_GUARD_APPS = 240
private val unityCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
private val gameCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
private const val SP_SCRIPT = "/data/local/tmp/.sp.js"
private const val SP_LOG = "/data/local/tmp/.sp.log"

private val UNITY_ENTRIES = listOf(
    "lib/arm64-v8a/libil2cpp.so",
    "lib/arm64-v8a/libmonobdwgc-2.0.so",
    "lib/arm64-v8a/libunity.so"
)

private val GAME_ENTRIES = UNITY_ENTRIES + listOf(
    "lib/arm64-v8a/libUE4.so",
    "lib/arm64-v8a/libUnreal.so",
    "lib/arm64-v8a/libgodot_android.so",
    "lib/arm64-v8a/libcocos2dcpp.so",
    "lib/arm64-v8a/libcocos2djs.so",
    "lib/arm64-v8a/libcocos2dlua.so",
    "lib/arm64-v8a/libcocos.so",
    "lib/arm64-v8a/libyoyo.so",
    "lib/arm64-v8a/libdmengine.so",
    "lib/arm64-v8a/libgmw.so",
    "lib/arm64-v8a/liblck_core.so"
)

private fun looksLikeGame(ai: ApplicationInfo, f: File, apk: String): Boolean {
    if (ai.packageName == "com.playgilla.gilla") return true
    if (ai.category == ApplicationInfo.CATEGORY_GAME) return true
    val stamp = f.length() * 31L + f.lastModified()
    return gameCache[apk]?.takeIf { it.first == stamp }?.second ?: runCatching {
        ZipFile(apk).use { z -> GAME_ENTRIES.any { z.getEntry(it) != null } }
    }.getOrDefault(false).also { gameCache[apk] = stamp to it }
}

private fun launchApps(ctx: Context, max: Int, unityOnly: Boolean): List<Target> {
    val pm = ctx.packageManager
    val res = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
    )
    val out = mutableListOf<Target>()
    for (ri in res) {
        if (out.size >= max) break
        val ai: ApplicationInfo = ri.activityInfo.applicationInfo
        if (ai.packageName == ctx.packageName) continue
        if (ai.flags and ApplicationInfo.FLAG_SYSTEM != 0) continue
        val apk = ai.sourceDir ?: continue
        val f = File(apk)
        if (!f.canRead()) continue
        if (unityOnly) {
            val stamp = f.length() * 31L + f.lastModified()
            val unity = unityCache[apk]?.takeIf { it.first == stamp }?.second ?: runCatching {
                ZipFile(apk).use { z -> UNITY_ENTRIES.any { z.getEntry(it) != null } }
            }.getOrDefault(false).also { unityCache[apk] = stamp to it }
            if (!unity) continue
        } else if (!looksLikeGame(ai, f, apk)) {
            continue
        }
        out += Target(ai.packageName, pm.getApplicationLabel(ai).toString(), apk)
    }
    return out.sortedBy { it.label.lowercase() }
}

/** Unity games with a launcher entry on this device. */
fun listApps(ctx: Context): List<Target> = launchApps(ctx, MAX_APPS, true)

/** Launchable user games, for the engine-independent stock guard. */
fun listGuardApps(ctx: Context): List<Target> = launchApps(ctx, MAX_GUARD_APPS, false)

internal data class SpawnCheck(val ok: Boolean, val pid: String, val msg: String)

internal fun isShellPkg(p: String): Boolean =
    p == "android" || p.startsWith("android.") || p.startsWith("com.android.") ||
        p.startsWith("com.oculus.vrshell") || p.startsWith("com.oculus.systemux") ||
        p.startsWith("com.oculus.shellenv") || p.startsWith("com.oculus.panelapp") ||
        p.startsWith("com.oculus.guardian")

internal const val FG_CMD =
    "dumpsys window 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 3; " +
        "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity' | head -n 3"

/** Packages named on the active, resumed or focused activity lines right now. */
internal suspend fun visiblePackages(): List<String> {
    var out = runCatching { Runtime.shell(FG_CMD) }.getOrDefault("")
    if (out.isBlank()) out = runCatching { Root.exec(FG_CMD, 3500).out.trim() }.getOrDefault("")
    if (out.isBlank()) return emptyList()
    val re = Regex("([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/")
    return re.findAll(out).map { it.groupValues[1] }.distinct().toList()
}

/** Games that already have a running process, with the visible one first. */
suspend fun listRunningTargets(ctx: Context): List<Target> {
    val all = runCatching { listGuardApps(ctx) }.getOrDefault(emptyList())
    if (all.isEmpty()) return emptyList()
    var out = runCatching { Runtime.shell("ps -A 2>/dev/null") }.getOrDefault("")
    if (out.isBlank()) out = runCatching { Root.exec("ps -A 2>/dev/null", 3500).out.trim() }.getOrDefault("")
    if (out.isBlank()) return emptyList()
    val names = HashSet<String>()
    for (line in out.lines()) {
        val tok = line.trim().split(Regex("\\s+")).lastOrNull() ?: continue
        if (tok.isNotBlank()) names += tok.substringBefore(':')
    }
    val vis = visiblePackages()
    val found = all.filter { it.pkg in names }
    return found.sortedBy { t ->
        val idx = vis.indexOf(t.pkg)
        if (idx >= 0) idx else if (t.pkg == vis.firstOrNull { !isShellPkg(it) }) 0 else 1000
    }
}

// Returns whether the target package is on a resumed or focused line, and the
// first package seen when it is not.
private suspend fun foregroundOf(target: String): Pair<Boolean, String> {
    val list = visiblePackages()
    if (list.isEmpty()) return false to ""
    if (target in list) return true to target
    val other = list.firstOrNull { !it.startsWith("android/") } ?: ""
    return false to other
}

// Waits for a spawned app to show up, then checks that the game and the guard
// stay alive and that the game is actually in front. If Frida spawn leaves the
// task behind the shell, it brings that same task forward once.
internal suspend fun checkSpawned(pkg: String, label: String, logPath: String, guardPid: String = ""): SpawnCheck {
    var pid = ""
    var w = 0
    while (pid.isBlank() && w < 60) {
        delay(250)
        pid = Runtime.pidOf(pkg)
        w++
    }
    if (pid.isBlank()) {
        val why = runCatching { Runtime.logOf(logPath) }.getOrDefault("").replace('\n', ' ').trim()
        return SpawnCheck(false, "", "The game did not start" + (if (why.isBlank()) "" else ": ${why.take(240)}"))
    }
    var alive = true
    var front = false
    var other = ""
    var round = 0
    while (round < 12) {
        delay(500)
        if (!Runtime.pidAlive(pid)) { alive = false; break }
        val fg = foregroundOf(pkg)
        front = fg.first
        other = fg.second
        if (front) break
        round++
    }
    if (alive && !front && other.isNotBlank() && Runtime.injectorPidForPkg(pkg).isNotBlank()) {
        Runtime.launch(pkg)
        var r = 0
        while (r < 12) {
            delay(500)
            if (!Runtime.pidAlive(pid)) { alive = false; break }
            val fg = foregroundOf(pkg)
            front = fg.first
            other = fg.second
            if (front) break
            r++
        }
    }
    val guardNow = Runtime.injectorPidForPkg(pkg)
    val guardAlive = guardNow.isNotBlank() && (guardPid.isBlank() || guardNow == guardPid)
    val stillAlive = alive && Runtime.pidAlive(pid)
    if (!stillAlive) {
        val why = runCatching { Runtime.logOf(logPath) }.getOrDefault("").replace('\n', ' ').trim()
        return SpawnCheck(false, pid, "The game closed right after it started" + (if (why.isBlank()) "" else ": ${why.take(240)}"))
    }
    if (!guardAlive) {
        val why = runCatching { Runtime.logOf(logPath) }.getOrDefault("").replace('\n', ' ').trim()
        return SpawnCheck(false, pid, "The hiding guard did not stay on" + (if (why.isBlank()) "" else ": ${why.take(240)}"))
    }
    if (!front && other.isNotBlank() && !isShellPkg(other)) {
        val why = runCatching { Runtime.logOf(logPath) }.getOrDefault("").replace('\n', ' ').trim()
        return SpawnCheck(false, pid, "The game is running, but it did not come to the front. The screen still shows $other" +
            (if (why.isBlank()) "" else ": ${why.take(240)}"))
    }
    return SpawnCheck(true, pid, "Mods are on $label. Hiding was loaded before the game's first check.")
}

/**
 * Launches the game under Frida spawn and loads the guard before the game's
 * first instruction, so root and anti-cheat checks never run unguarded. The
 * script loads synchronously before frida-inject resumes the app, and it draws
 * no overlay. The whole guard stays on the stock app; no patched copy is used.
 * Success is reported only after the game stays alive and comes to the front.
 */
suspend fun spawnAndHide(ctx: Context, t: Target, script: String, stealth: Int, delay: Int): String =
    withContext(Dispatchers.IO) {
        if (!Wireless.validPackageName(t.pkg)) return@withContext "That app name is not valid"
        val armed = Runtime.ensure(ctx)
        if (!armed.startsWith("ready")) return@withContext armed

        Runtime.launchGate.withLock {
            // Stop old user scripts only. A live stock guard on another game
            // stays attached, so its hooks are not left behind in that game.
            Runtime.detach()
            var old = Runtime.userInjectorPid()
            var wait = 0
            while (old.isNotBlank() && wait < 15) {
                delay(100)
                old = Runtime.userInjectorPid()
                wait++
            }
            if (old.isNotBlank()) return@withLock "The old mod did not stop"

            val body = guardFor(ctx, t.pkg, t.apk, script, delay, stealth, true)
            val pushed = Runtime.pushText(ctx, SP_SCRIPT, withJavaBridge(ctx, body))
            if (!pushed.startsWith("pushed")) return@withLock pushed

            // Spawn mode stops the app if it is already open, starts it frozen,
            // loads the guard and scripts, then resumes it. This closes the gap
            // where a stock launch reached its first check before an attach.
            val oldGuard = Runtime.injectorPidForPkg(t.pkg)
            if (oldGuard.isNotBlank() && Runtime.pidOf(t.pkg).isBlank()) {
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
            Runtime.spawnWithScript(t.pkg, SP_SCRIPT, SP_LOG)
            var alive = ""
            var n = 0
            while (alive.isBlank() && n < 60) {
                delay(300)
                val now = Runtime.injectorPidForPkg(t.pkg)
                alive = if (now != oldGuard) now else ""
                n++
            }
            val log = Runtime.logOf(SP_LOG).replace('\n', ' ').trim()
            if (alive.isBlank()) {
                val base = "Could not start ${t.label} with the hiding guard" + if (log.isBlank()) "" else ": ${log.take(240)}"
                // A failed Frida spawn can leave the app stopped before it opens.
                // Clear the spawn injector and frozen process, then open the app
                // normally, so a guard problem never makes the game fail to launch.
                val openPid = Runtime.recoverLaunch(t.pkg, SP_SCRIPT)
                return@withLock if (openPid.isNotBlank())
                    "$base. ${t.label} opened without the hiding guard."
                else "$base. ${t.label} did not open. Without root, use Mod a game instead."
            }
            val spawnedPid = Runtime.pidOf(t.pkg)
            if (spawnedPid.isNotBlank()) StockGuard.markJavaHooked(ctx, t.pkg, spawnedPid)
            val check = checkSpawned(t.pkg, t.label, SP_LOG, alive)
            if (!check.ok) {
                if (Runtime.pidOf(t.pkg).isBlank() || (check.pid.isNotBlank() && !Runtime.pidAlive(check.pid))) {
                    val openPid = Runtime.recoverLaunch(t.pkg, SP_SCRIPT, alive)
                    if (openPid.isNotBlank()) {
                        return@withLock "${check.msg} ${t.label} was opened again without the hiding guard."
                    }
                }
                return@withLock check.msg
            }
            val nowLog = Runtime.logOf(SP_LOG).replace('\n', ' ').trim()
            check.msg + if (nowLog.isBlank()) "" else " (${nowLog.take(160)})"
        }
    }
