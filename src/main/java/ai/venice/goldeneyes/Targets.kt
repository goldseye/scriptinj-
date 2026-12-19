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

/**
 * Launches the game under Frida spawn and loads the guard before the game's
 * first instruction, so root and anti-cheat checks never run unguarded. The
 * script loads synchronously before frida-inject resumes the app, and it draws
 * no overlay. The whole guard stays on the stock app; no patched copy is used.
 */
suspend fun spawnAndHide(ctx: Context, t: Target, script: String, stealth: Int, delay: Int): String =
    withContext(Dispatchers.IO) {
        if (!Wireless.validPackageName(t.pkg)) return@withContext "invalid package name"
        val armed = Runtime.ensure(ctx)
        if (!armed.startsWith("ready")) return@withContext armed

        Runtime.launchGate.withLock {
            // one agent at a time, or the old attach keeps a stale process alive
            Runtime.detach()
            var old = Runtime.injectorPid()
            var wait = 0
            while (old.isNotEmpty() && wait < 15) {
                delay(100)
                old = Runtime.injectorPid()
                wait++
            }
            if (old.isNotEmpty()) return@withLock "the old injector did not stop"

            val body = guardFor(ctx, t.pkg, t.apk, script, delay, stealth, true)
            val pushed = Runtime.pushText(ctx, SP_SCRIPT, withJavaBridge(ctx, body))
            if (!pushed.startsWith("pushed")) return@withLock pushed

            // Spawn mode stops the app if it is already open, starts it frozen,
            // loads the guard and scripts, then resumes it. This closes the gap
            // where a stock launch reached its first check before an attach.
            Runtime.spawnWithScript(t.pkg, SP_SCRIPT, SP_LOG)
            var alive = ""
            var n = 0
            while (alive.isBlank() && n < 25) {
                delay(300)
                alive = Runtime.injectorPid()
                n++
            }
            val log = Runtime.logOf(SP_LOG).replace('\n', ' ').trim()
            if (alive.isBlank()) {
                return@withLock "injector failed" + if (log.isBlank()) "" else ": ${log.take(240)}" +
                    " (without root use patch a game instead)"
            }
            var pid = ""
            var w = 0
            while (pid.isBlank() && w < 20) {
                delay(250)
                pid = Runtime.pidOf(t.pkg)
                w++
            }
            "attached to ${t.label} before its first check" + if (pid.isNotBlank()) " (pid $pid)" else "" +
                if (log.isBlank()) "" else " (${log.take(160)})"
        }
    }
