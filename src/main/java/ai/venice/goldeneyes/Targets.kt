package ai.venice.goldeneyes

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

private const val MAX_APPS = 60
private const val SP_SCRIPT = "/data/local/tmp/.sp.js"
private const val SP_LOG = "/data/local/tmp/.sp.log"

private val UNITY_ENTRIES = listOf(
    "lib/arm64-v8a/libil2cpp.so",
    "lib/arm64-v8a/libmonobdwgc-2.0.so",
    "lib/arm64-v8a/libunity.so"
)

/** Unity games with a launcher entry on this device. */
fun listApps(ctx: Context): List<Target> {
    val pm = ctx.packageManager
    val res = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
    )
    val out = mutableListOf<Target>()
    for (ri in res) {
        if (out.size >= MAX_APPS) break
        val ai: ApplicationInfo = ri.activityInfo.applicationInfo
        if (ai.packageName == ctx.packageName) continue
        if (ai.flags and ApplicationInfo.FLAG_SYSTEM != 0) continue
        val apk = ai.sourceDir ?: continue
        if (!File(apk).canRead()) continue
        val unity = runCatching {
            ZipFile(apk).use { z -> UNITY_ENTRIES.any { z.getEntry(it) != null } }
        }.getOrDefault(false)
        if (!unity) continue
        out += Target(ai.packageName, pm.getApplicationLabel(ai).toString(), apk)
    }
    return out.sortedBy { it.label.lowercase() }
}

/**
 * Launches the game and attaches while it is still loading, so the guard is in
 * place before the first anti cheat sweep. Earlier than attaching to a game that
 * is already up, and it draws no overlay.
 */
suspend fun spawnAndHide(ctx: Context, t: Target, script: String, stealth: Int, delay: Int): String =
    withContext(Dispatchers.IO) {
        if (!Wireless.validPackageName(t.pkg)) return@withContext "invalid package name"
        val armed = Runtime.ensure(ctx, Runtime.port)
        if (!armed.startsWith("server")) return@withContext armed

        // one agent at a time, or the old attach keeps a stale process alive
        Runtime.detach()
        var old = Runtime.injectorPid()
        var wait = 0
        while (old.isNotEmpty() && wait < 15) {
            delay(100)
            old = Runtime.injectorPid()
            wait++
        }
        if (old.isNotEmpty()) return@withContext "the old injector did not stop"

        val body = guardFor(ctx, t.pkg, t.apk, script, delay, stealth, false)
        val pushed = Runtime.pushText(ctx, SP_SCRIPT, withJavaBridge(ctx, body))
        if (!pushed.startsWith("pushed")) return@withContext pushed

        Runtime.launch(t.pkg)
        var pid = ""
        var n = 0
        while (pid.isBlank() && n < 40) {
            delay(500)
            pid = Runtime.pidOf(t.pkg)
            n++
        }
        if (pid.isBlank()) return@withContext "the game did not start"

        Runtime.launchInjector(pid, SP_SCRIPT, SP_LOG)
        delay(1600)
        val alive = Runtime.injectorPid()
        val log = Runtime.logOf(SP_LOG).replace('\n', ' ')
        if (alive.isBlank()) {
            return@withContext "injector failed" + if (log.isBlank()) "" else ": ${log.take(240)}" +
                " (without root use patch a game instead)"
        }
        "attached to ${t.label} at pid $pid" + if (log.isBlank()) "" else " (${log.take(160)})"
    }
